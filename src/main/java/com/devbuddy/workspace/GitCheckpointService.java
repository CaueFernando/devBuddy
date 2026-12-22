package com.devbuddy.workspace;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Manages local Git checkpoints, rollbacks, initial project repos, and optional origin pushes
 * strictly inside the target project workspace. Never modifies DevBuddy's own repository unless
 * DevBuddy itself is explicitly selected as the workspace.
 */
@Slf4j
@Service
public class GitCheckpointService {

    private static final int GIT_TIMEOUT_SECONDS = 30;
    private static final int MAX_DIFF_CHARS = 12000;
    private static final String DEFAULT_GITIGNORE = """
            target/
            build/
            logs/
            node_modules/
            .idea/
            .vscode/
            .devbuddy/tmp/
            .devbuddy/logs/
            .devbuddy/screenshots/
            *.log
            """;

    public record GitPushResult(boolean success, String branch, String remoteUrl, String message) {
    }

    private record GitResult(int exitCode, String output) {
        boolean ok() {
            return exitCode == 0;
        }
    }

    public boolean isGitAvailable() {
        try {
            GitResult res = runGit(Path.of(System.getProperty("user.dir")), List.of("--version"));
            return res.ok();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Ensures {@code workspaceRoot} has a local Git repository and at least one initial commit.
     */
    public boolean ensureRepository(Path workspaceRoot) {
        if (workspaceRoot == null || !Files.isDirectory(workspaceRoot)) {
            return false;
        }
        Path root = workspaceRoot.toAbsolutePath().normalize();

        if (!Files.exists(root.resolve(".git"))) {
            GitResult init = runGit(root, List.of("init"));
            if (!init.ok()) {
                log.warn("git init failed in {}: {}", root, init.output());
                return false;
            }
            Path gitignore = root.resolve(".gitignore");
            if (!Files.exists(gitignore)) {
                try {
                    Files.writeString(gitignore, DEFAULT_GITIGNORE, StandardCharsets.UTF_8);
                } catch (IOException e) {
                    log.warn("Could not write default .gitignore in {}: {}", root, e.getMessage());
                }
            }
        }

        if (getHeadHash(root).isEmpty()) {
            runGit(root, List.of("add", "-A"));
            GitResult commit = runGit(root, List.of(
                    "-c", "user.name=DevBuddy",
                    "-c", "user.email=devbuddy@local",
                    "commit", "--allow-empty", "-m", "devbuddy: initial checkpoint"
            ));
            if (!commit.ok()) {
                log.warn("Initial checkpoint commit failed in {}: {}", root, commit.output());
                return false;
            }
        }
        return true;
    }

    /**
     * Scaffolds starter files ({@code .gitignore}, {@code README.md}), initializes a Git repository
     * on branch {@code main}, and creates the initial commit for a brand-new project.
     */
    public boolean initializeNewProjectRepository(Path projectRoot, String projectName, String description) {
        if (projectRoot == null) {
            return false;
        }
        Path root = projectRoot.toAbsolutePath().normalize();
        try {
            Files.createDirectories(root);

            Path gitignore = root.resolve(".gitignore");
            if (!Files.exists(gitignore)) {
                Files.writeString(gitignore, DEFAULT_GITIGNORE, StandardCharsets.UTF_8);
            }

            Path readme = root.resolve("README.md");
            if (!Files.exists(readme)) {
                String cleanName = (projectName == null || projectName.isBlank())
                        ? root.getFileName().toString()
                        : projectName.trim();
                String cleanDesc = (description == null || description.isBlank())
                        ? "Projeto criado com DevBuddy."
                        : description.trim();
                Files.writeString(readme, "# " + cleanName + "\n\n" + cleanDesc + "\n", StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            log.warn("Failed to write starter files in {}: {}", root, e.getMessage());
            return false;
        }

        if (!Files.exists(root.resolve(".git"))) {
            GitResult initMain = runGit(root, List.of("init", "-b", "main"));
            if (!initMain.ok()) {
                GitResult fallbackInit = runGit(root, List.of("init"));
                if (!fallbackInit.ok()) {
                    log.warn("git init failed in {}: {}", root, fallbackInit.output());
                    return false;
                }
                runGit(root, List.of("branch", "-M", "main"));
            }
        }

        if (getHeadHash(root).isEmpty()) {
            runGit(root, List.of("add", "-A"));
            List<String> commitArgs = new ArrayList<>();
            if (!hasGitConfigValue(root, "user.name")) {
                commitArgs.add("-c");
                commitArgs.add("user.name=DevBuddy");
            }
            if (!hasGitConfigValue(root, "user.email")) {
                commitArgs.add("-c");
                commitArgs.add("user.email=devbuddy@local");
            }
            commitArgs.addAll(List.of("commit", "--allow-empty", "-m", "chore: initial commit"));
            GitResult commit = runGit(root, commitArgs);
            if (!commit.ok()) {
                log.warn("Initial project commit failed in {}: {}", root, commit.output());
                return false;
            }
        }
        return true;
    }

    public Optional<String> getOriginRemoteUrl(Path workspaceRoot) {
        if (workspaceRoot == null || !Files.exists(workspaceRoot.resolve(".git"))) {
            return Optional.empty();
        }
        GitResult res = runGit(workspaceRoot.toAbsolutePath().normalize(), List.of("remote", "get-url", "origin"));
        if (!res.ok() || res.output().isBlank()) {
            return Optional.empty();
        }
        return Optional.of(stripCredentials(res.output().trim()));
    }

    public Optional<String> getOriginWebUrl(Path workspaceRoot) {
        return getOriginRemoteUrl(workspaceRoot).map(GitCheckpointService::toWebUrl).filter(s -> !s.isBlank());
    }

    public GitPushResult configureRemoteAndPush(Path workspaceRoot, String cloneUrl, String token) {
        if (workspaceRoot == null || !Files.exists(workspaceRoot.resolve(".git"))) {
            return new GitPushResult(false, "", "", "Repositório Git local não inicializado neste projeto.");
        }
        if (cloneUrl == null || cloneUrl.isBlank()) {
            return new GitPushResult(false, "", "", "URL do repositório remoto não informada.");
        }

        Path root = workspaceRoot.toAbsolutePath().normalize();
        String cleanUrl = stripCredentials(cloneUrl.trim());
        GitResult existing = runGit(root, List.of("remote", "get-url", "origin"));
        GitResult setRemote = existing.ok()
                ? runGit(root, List.of("remote", "set-url", "origin", cleanUrl))
                : runGit(root, List.of("remote", "add", "origin", cleanUrl));

        if (!setRemote.ok()) {
            return new GitPushResult(false, "", cleanUrl, "Falha ao configurar remote origin: " + sanitizeSecret(setRemote.output(), token));
        }
        return pushToOrigin(root, token);
    }

    public GitPushResult pushToOrigin(Path workspaceRoot, String token) {
        if (workspaceRoot == null || !Files.exists(workspaceRoot.resolve(".git"))) {
            return new GitPushResult(false, "", "", "Este workspace não possui um repositório Git.");
        }
        Path root = workspaceRoot.toAbsolutePath().normalize();
        Optional<String> originOpt = getOriginRemoteUrl(root);
        if (originOpt.isEmpty()) {
            return new GitPushResult(false, "", "", "Nenhum remote 'origin' configurado neste projeto.");
        }
        String originUrl = originOpt.get();

        GitResult branchRes = runGit(root, List.of("branch", "--show-current"));
        String branch = (branchRes.ok() && !branchRes.output().isBlank())
                ? branchRes.output().trim()
                : "main";

        List<String> args = new ArrayList<>();
        String trimmedToken = token == null ? "" : token.trim();
        if (!trimmedToken.isEmpty() && (originUrl.startsWith("https://") || originUrl.startsWith("http://"))) {
            String hostBase = extractHttpBase(originUrl);
            if (hostBase != null) {
                String basic = Base64.getEncoder()
                        .encodeToString(("x-access-token:" + trimmedToken).getBytes(StandardCharsets.UTF_8));
                args.add("-c");
                args.add("credential.helper=");
                args.add("-c");
                args.add("http." + hostBase + "/.extraheader=AUTHORIZATION: basic " + basic);
            }
        }
        args.addAll(List.of("push", "-u", "origin", branch));

        GitResult pushRes = runGit(root, args);
        String sanitizedOut = sanitizeSecret(pushRes.output(), trimmedToken);
        if (!pushRes.ok()) {
            return new GitPushResult(false, branch, originUrl,
                    sanitizedOut.isBlank() ? "Falha ao executar git push." : sanitizedOut);
        }
        return new GitPushResult(true, branch, originUrl,
                sanitizedOut.isBlank() ? "Push enviado para origin/" + branch + "." : sanitizedOut);
    }

    private boolean hasGitConfigValue(Path workDir, String key) {
        GitResult res = runGit(workDir, List.of("config", "--get", key));
        return res.ok() && !res.output().isBlank();
    }

    private static String extractHttpBase(String url) {
        try {
            URI uri = URI.create(url);
            if (uri.getScheme() == null || uri.getAuthority() == null) {
                return null;
            }
            return uri.getScheme() + "://" + uri.getAuthority();
        } catch (Exception e) {
            return null;
        }
    }

    private static String stripCredentials(String url) {
        if (url == null) {
            return "";
        }
        if (url.startsWith("https://") || url.startsWith("http://")) {
            return url.replaceFirst("^(https?://)[^/@]+@", "$1");
        }
        return url;
    }

    static String toWebUrl(String remoteUrl) {
        if (remoteUrl == null || remoteUrl.isBlank()) {
            return "";
        }
        String clean = stripCredentials(remoteUrl.trim());
        if (clean.startsWith("git@github.com:")) {
            clean = "https://github.com/" + clean.substring("git@github.com:".length());
        } else if (clean.startsWith("ssh://git@github.com/")) {
            clean = "https://github.com/" + clean.substring("ssh://git@github.com/".length());
        }
        if (clean.startsWith("https://") || clean.startsWith("http://")) {
            if (clean.endsWith(".git")) {
                clean = clean.substring(0, clean.length() - 4);
            }
            return clean;
        }
        return "";
    }

    private static String sanitizeSecret(String text, String secret) {
        if (text == null) {
            return "";
        }
        if (secret == null || secret.isBlank()) {
            return text;
        }
        return text.replace(secret, "***");
    }

    public Optional<String> getHeadHash(Path workspaceRoot) {
        if (workspaceRoot == null || !Files.exists(workspaceRoot.resolve(".git"))) {
            return Optional.empty();
        }
        GitResult res = runGit(workspaceRoot, List.of("rev-parse", "--short", "HEAD"));
        if (!res.ok() || res.output().isBlank()) {
            return Optional.empty();
        }
        return Optional.of(res.output().trim());
    }

    /**
     * Returns up to {@code limit} recent commits in {@code --oneline} format for workspace context injection.
     */
    public List<String> getRecentCommits(Path workspaceRoot, int limit) {
        if (workspaceRoot == null || !Files.exists(workspaceRoot.resolve(".git"))) {
            return List.of();
        }
        int safeLimit = Math.clamp(limit, 1, 20);
        GitResult res = runGit(
                workspaceRoot.toAbsolutePath().normalize(),
                List.of("log", "-n", String.valueOf(safeLimit), "--oneline", "--no-decorate")
        );
        if (!res.ok() || res.output().isBlank()) {
            return List.of();
        }
        return res.output().lines()
                .map(String::trim)
                .filter(line -> !line.isEmpty())
                .toList();
    }

    /**
     * Stages all workspace changes and commits a checkpoint if there are pending modifications.
     */
    public Optional<String> createCheckpoint(Path workspaceRoot, String message) {
        if (!ensureRepository(workspaceRoot)) {
            return Optional.empty();
        }
        Path root = workspaceRoot.toAbsolutePath().normalize();
        runGit(root, List.of("add", "-A"));

        GitResult status = runGit(root, List.of("status", "--porcelain"));
        if (status.ok() && !status.output().isBlank()) {
            String safeMsg = (message == null || message.isBlank()) ? "devbuddy: checkpoint" : message.trim();
            GitResult commit = runGit(root, List.of(
                    "-c", "user.name=DevBuddy",
                    "-c", "user.email=devbuddy@local",
                    "commit", "-m", safeMsg
            ));
            if (!commit.ok()) {
                log.warn("Checkpoint commit failed in {}: {}", root, commit.output());
            }
        }
        return getHeadHash(root);
    }

    /**
     * Reverts tracked and untracked changes back to {@code commitHash}, preserving {@code .devbuddy/progress.md}.
     */
    public boolean rollbackTo(Path workspaceRoot, String commitHash) {
        if (workspaceRoot == null || commitHash == null || commitHash.isBlank()) {
            return false;
        }
        Path root = workspaceRoot.toAbsolutePath().normalize();
        if (!Files.exists(root.resolve(".git"))) {
            return false;
        }

        GitResult reset = runGit(root, List.of("reset", "--hard", commitHash.trim()));
        if (!reset.ok()) {
            log.warn("git reset --hard {} failed in {}: {}", commitHash, root, reset.output());
            return false;
        }
        runGit(root, List.of("clean", "-fd", "-e", ".devbuddy"));
        return true;
    }

    /**
     * Builds a bounded diff summary against {@code baseCommitHash} for the Quality Gate Reviewer.
     */
    public String getDiffSummary(Path workspaceRoot, String baseCommitHash) {
        if (workspaceRoot == null || !Files.exists(workspaceRoot.resolve(".git"))) {
            return "(repositório git não disponível)";
        }
        Path root = workspaceRoot.toAbsolutePath().normalize();
        StringBuilder sb = new StringBuilder();

        GitResult status = runGit(root, List.of("status", "--short"));
        sb.append("### git status --short\n");
        sb.append(status.output().isBlank() ? "(sem alterações pendentes)" : status.output().trim()).append("\n\n");

        if (baseCommitHash != null && !baseCommitHash.isBlank()) {
            GitResult stat = runGit(root, List.of("diff", baseCommitHash.trim(), "--stat"));
            if (!stat.output().isBlank()) {
                sb.append("### git diff --stat\n").append(stat.output().trim()).append("\n\n");
            }
            GitResult diff = runGit(root, List.of("diff", baseCommitHash.trim()));
            if (!diff.output().isBlank()) {
                sb.append("### git diff\n").append(diff.output().trim());
            }
        } else {
            GitResult diff = runGit(root, List.of("diff"));
            if (!diff.output().isBlank()) {
                sb.append("### git diff\n").append(diff.output().trim());
            }
        }

        String text = sb.toString().trim();
        if (text.length() > MAX_DIFF_CHARS) {
            return text.substring(0, MAX_DIFF_CHARS) + "\n... (diff truncado)";
        }
        return text;
    }

    private GitResult runGit(Path workDir, List<String> args) {
        List<String> command = new ArrayList<>();
        command.add("git");
        command.addAll(args);

        ProcessBuilder pb = new ProcessBuilder(command);
        pb.directory(workDir.toFile());
        pb.redirectErrorStream(true);
        pb.environment().put("GIT_TERMINAL_PROMPT", "0");

        Process process;
        try {
            process = pb.start();
        } catch (IOException e) {
            return new GitResult(-1, e.getMessage() == null ? "git unavailable" : e.getMessage());
        }

        CompletableFuture<String> outFuture = CompletableFuture.supplyAsync(() -> {
            StringBuilder sb = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line).append("\n");
                }
            } catch (IOException ignored) {
                // Stream closed on termination.
            }
            return sb.toString();
        });

        try {
            boolean finished = process.waitFor(GIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!finished) {
                process.toHandle().descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                return new GitResult(-1, "git timeout after " + GIT_TIMEOUT_SECONDS + "s");
            }
            String out = outFuture.get(5, TimeUnit.SECONDS).trim();
            return new GitResult(process.exitValue(), out);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            return new GitResult(-1, "git interrupted");
        } catch (Exception e) {
            process.destroyForcibly();
            return new GitResult(-1, e.getMessage() == null ? "git error" : e.getMessage());
        }
    }
}
