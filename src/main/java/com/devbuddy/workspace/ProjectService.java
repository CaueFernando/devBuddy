package com.devbuddy.workspace;

import com.devbuddy.agent.AgentMode;
import com.devbuddy.config.DevBuddySettingsService;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

/**
 * Creates Antigravity-style projects (directory scaffolding + optional Git init + automatic
 * GitHub repository creation and initial push).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProjectService {

    private static final Pattern VALID_PROJECT_NAME = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,99}$");

    private final DevBuddySettingsService settingsService;
    private final GitCheckpointService gitCheckpointService;
    private final GitHubService gitHubService;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CreateProjectRequest {
        private String name;
        private String parentPath;
        private String description;
        @Builder.Default
        private Boolean initGit = true;
        @Builder.Default
        private Boolean createGithubRepo = false;
        @Builder.Default
        private Boolean privateRepo = true;
        @Builder.Default
        private Boolean createSession = true;
        private String model;
        private String plannerModel;
        private AgentMode mode;

        public boolean shouldInitGit() {
            return initGit == null || initGit;
        }

        public boolean shouldCreateGithubRepo() {
            return Boolean.TRUE.equals(createGithubRepo);
        }

        public boolean shouldBePrivateRepo() {
            return privateRepo == null || privateRepo;
        }

        public boolean shouldCreateSession() {
            return createSession == null || createSession;
        }
    }

    public record CreateProjectResult(
            String name,
            String workspacePath,
            boolean gitInitialized,
            boolean githubCreated,
            String githubRepoUrl,
            String githubFullName,
            boolean githubPrivate,
            boolean pushed,
            String warning
    ) {
    }

    public CreateProjectResult createProject(CreateProjectRequest request) {
        if (request == null || request.getName() == null || request.getName().isBlank()) {
            throw new IllegalArgumentException("Informe o nome do projeto.");
        }
        String name = request.getName().trim();
        if (!VALID_PROJECT_NAME.matcher(name).matches() || name.contains("..")) {
            throw new IllegalArgumentException(
                    "Nome de projeto inválido: '" + name + "'. Use letras, números, '-', '_' ou '.' sem espaços."
            );
        }

        String parentRaw = (request.getParentPath() != null && !request.getParentPath().isBlank())
                ? request.getParentPath().trim()
                : settingsService.getEffectiveProjectsRoot();

        Path parentDir = Path.of(parentRaw).toAbsolutePath().normalize();
        try {
            Files.createDirectories(parentDir);
        } catch (IOException e) {
            throw new IllegalArgumentException("Não foi possível criar/acessar a pasta base: " + parentDir + " (" + e.getMessage() + ")");
        }

        Path projectDir = parentDir.resolve(name).normalize();
        if (!parentDir.equals(projectDir.getParent())) {
            throw new IllegalArgumentException("Nome de projeto inválido.");
        }
        if (Files.exists(projectDir)) {
            throw new IllegalArgumentException("Já existe uma pasta ou arquivo com esse nome: " + projectDir);
        }

        try {
            Files.createDirectories(projectDir);
        } catch (IOException e) {
            throw new IllegalStateException("Falha ao criar pasta do projeto: " + e.getMessage(), e);
        }

        settingsService.updateProjectsRoot(parentDir.toString());

        boolean shouldInitGit = request.shouldInitGit() || request.shouldCreateGithubRepo();
        boolean gitInitialized = false;
        boolean githubCreated = false;
        String githubRepoUrl = null;
        String githubFullName = null;
        boolean githubPrivate = request.shouldBePrivateRepo();
        boolean pushed = false;
        String warning = null;

        if (shouldInitGit) {
            if (!gitCheckpointService.isGitAvailable()) {
                warning = "Git não encontrado neste sistema; pasta criada sem repositório Git.";
            } else {
                gitInitialized = gitCheckpointService.initializeNewProjectRepository(
                        projectDir, name, request.getDescription());
                if (!gitInitialized) {
                    warning = "Pasta criada, mas não foi possível inicializar o repositório Git local.";
                }
            }
        }

        if (request.shouldCreateGithubRepo()) {
            GitHubService.CreatedRepo repo = gitHubService.createRepository(
                    name, request.getDescription(), request.shouldBePrivateRepo());
            githubCreated = true;
            githubRepoUrl = repo.htmlUrl();
            githubFullName = repo.fullName();
            githubPrivate = repo.isPrivate();

            if (gitInitialized) {
                String token = gitHubService.resolveActiveToken().orElse(null);
                GitCheckpointService.GitPushResult pushResult =
                        gitCheckpointService.configureRemoteAndPush(projectDir, repo.cloneUrl(), token);
                pushed = pushResult.success();
                if (!pushed) {
                    warning = "Repositório criado no GitHub (" + repo.fullName()
                            + "), mas o push inicial falhou: " + pushResult.message();
                }
            } else {
                warning = "Repositório criado no GitHub (" + repo.fullName()
                        + "), mas o Git local não pôde ser inicializado para fazer o push.";
            }
        }

        log.info("Created DevBuddy project '{}' at {} (git={}, github={}, pushed={})",
                name, projectDir, gitInitialized, githubCreated, pushed);

        return new CreateProjectResult(
                name,
                projectDir.toString(),
                gitInitialized,
                githubCreated,
                githubRepoUrl,
                githubFullName,
                githubPrivate,
                pushed,
                warning
        );
    }

    public GitCheckpointService.GitPushResult pushWorkspace(String workspacePath) {
        if (workspacePath == null || workspacePath.isBlank()) {
            throw new IllegalArgumentException("Workspace não informado.");
        }
        Path root = Path.of(workspacePath.trim()).toAbsolutePath().normalize();
        if (!Files.isDirectory(root)) {
            throw new IllegalArgumentException("Pasta do workspace não encontrada: " + root);
        }
        String token = gitHubService.resolveActiveToken().orElse(null);
        return gitCheckpointService.pushToOrigin(root, token);
    }
}
