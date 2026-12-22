package com.devbuddy.skills;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Discovers and installs on-demand Agent Skills from The Agent Skills Directory
 * ({@code https://skills.sh}) via the {@code npx skills} CLI.
 */
@Slf4j
@Service
public class SkillRegistryService {

    private static final int MAX_QUERIES = 3;
    private static final int MAX_PER_QUERY = 3;
    private static final int DEFAULT_MAX_TOTAL = 6;
    private static final int MAX_OUTPUT_BYTES = 128 * 1024;
    private static final int NPX_CHECK_TIMEOUT_SECONDS = 5;
    private static final int FIND_TIMEOUT_SECONDS = 25;
    private static final int INSTALL_TIMEOUT_SECONDS = 45;

    private static final Pattern ANSI_ESCAPE_PATTERN =
            Pattern.compile("\\u001B\\[[;\\d]*[ -/]*[@-~]");
    private static final Pattern SAFE_QUERY_PATTERN =
            Pattern.compile("^[A-Za-z0-9][A-Za-z0-9 ._+#/-]{0,39}$");
    private static final Pattern SAFE_REPO_PATTERN =
            Pattern.compile("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$");
    private static final Pattern SAFE_SKILL_NAME_PATTERN =
            Pattern.compile("^[A-Za-z0-9_.:-]+$");
    private static final Pattern CANDIDATE_LINE_PATTERN =
            Pattern.compile("^([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)@([A-Za-z0-9_.:-]+)\\s+([\\d.,]+[KMBkmb]?\\s+installs?)$");
    private static final Pattern SKILLS_SH_URL_PATTERN =
            Pattern.compile("(https://skills\\.sh/\\S+)");

    public record SkillCandidate(
            String source,
            String repo,
            String skillName,
            String installsLabel,
            String url
    ) {
    }

    public record InstallOutcome(
            String source,
            String skillName,
            boolean success,
            String message
    ) {
    }

    protected record CommandResult(int exitCode, String output, boolean timedOut) {
    }

    public boolean isNpxAvailable() {
        try {
            CommandResult result = executeNpxCommand(List.of("--version"), NPX_CHECK_TIMEOUT_SECONDS);
            return !result.timedOut() && result.exitCode() == 0;
        } catch (Exception e) {
            log.debug("npx availability check failed: {}", e.getMessage());
            return false;
        }
    }

    public List<SkillCandidate> searchSkills(
            List<String> queries,
            Set<String> installedSkillIdsLower,
            int maxTotal
    ) {
        if (queries == null || queries.isEmpty()) {
            return List.of();
        }
        int effectiveMax = maxTotal > 0 ? Math.min(maxTotal, 12) : DEFAULT_MAX_TOTAL;
        Set<String> normalizedInstalled = normalizeInstalledIds(installedSkillIdsLower);
        List<String> validQueries = sanitizeQueries(queries);
        if (validQueries.isEmpty()) {
            return List.of();
        }

        Map<String, SkillCandidate> bySourceLower = new LinkedHashMap<>();
        for (String query : validQueries) {
            if (bySourceLower.size() >= effectiveMax) {
                break;
            }
            try {
                CommandResult result = executeNpxCommand(
                        List.of("--yes", "skills", "find", query),
                        FIND_TIMEOUT_SECONDS
                );
                if (result.timedOut()) {
                    log.warn("skills.sh search timed out for query '{}'", query);
                    continue;
                }
                List<SkillCandidate> parsed = parseFindOutput(result.output());
                int addedForQuery = 0;
                for (SkillCandidate cand : parsed) {
                    if (addedForQuery >= MAX_PER_QUERY || bySourceLower.size() >= effectiveMax) {
                        break;
                    }
                    String sourceKey = cand.source().toLowerCase(Locale.ROOT);
                    if (bySourceLower.containsKey(sourceKey)) {
                        continue;
                    }
                    if (isAlreadyInstalled(cand.skillName(), normalizedInstalled)) {
                        continue;
                    }
                    bySourceLower.put(sourceKey, cand);
                    addedForQuery++;
                }
            } catch (Exception e) {
                log.warn("Failed searching skills.sh for '{}': {}", query, e.getMessage());
            }
        }
        return List.copyOf(bySourceLower.values());
    }

    public List<InstallOutcome> installSkills(List<String> sources) {
        if (sources == null || sources.isEmpty()) {
            return List.of();
        }
        Set<String> uniqueSources = new LinkedHashSet<>();
        for (String src : sources) {
            if (src != null && !src.isBlank()) {
                uniqueSources.add(src.trim());
                if (uniqueSources.size() >= DEFAULT_MAX_TOTAL) {
                    break;
                }
            }
        }

        List<InstallOutcome> outcomes = new ArrayList<>();
        for (String source : uniqueSources) {
            Optional<String[]> parsedOpt = parseValidSource(source);
            if (parsedOpt.isEmpty()) {
                outcomes.add(new InstallOutcome(source, source, false, "Identificador de skill inválido."));
                continue;
            }
            String repo = parsedOpt.get()[0];
            String skillName = parsedOpt.get()[1];
            try {
                CommandResult result = executeNpxCommand(
                        List.of("--yes", "skills", "add", repo, "--skill", skillName, "-g", "-y"),
                        INSTALL_TIMEOUT_SECONDS
                );
                if (result.timedOut()) {
                    outcomes.add(new InstallOutcome(source, skillName, false,
                            "Tempo esgotado (" + INSTALL_TIMEOUT_SECONDS + "s) ao instalar."));
                } else if (result.exitCode() == 0) {
                    outcomes.add(new InstallOutcome(source, skillName, true, "Instalada em ~/.agents/skills/"));
                } else {
                    outcomes.add(new InstallOutcome(source, skillName, false,
                            summarizeOutput(result.output(), "Código de saída " + result.exitCode())));
                }
            } catch (Exception e) {
                outcomes.add(new InstallOutcome(source, skillName, false,
                        e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            }
        }
        return List.copyOf(outcomes);
    }

    public static List<SkillCandidate> parseFindOutput(String rawOutput) {
        if (rawOutput == null || rawOutput.isBlank()) {
            return List.of();
        }
        String cleaned = stripAnsi(rawOutput);
        String[] lines = cleaned.split("\\R");
        Map<String, SkillCandidate> deduped = new LinkedHashMap<>();

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()
                    || line.startsWith("Install with")
                    || line.startsWith("npm notice")
                    || line.startsWith("npm warn")
                    || line.startsWith("└")
                    || line.startsWith("http")) {
                continue;
            }

            Matcher matcher = CANDIDATE_LINE_PATTERN.matcher(line);
            if (!matcher.matches()) {
                continue;
            }

            String repo = matcher.group(1).trim();
            String skillName = matcher.group(2).trim();
            String installsLabel = matcher.group(3).trim();

            if (!SAFE_REPO_PATTERN.matcher(repo).matches()
                    || !SAFE_SKILL_NAME_PATTERN.matcher(skillName).matches()) {
                continue;
            }

            String url = null;
            for (int j = i + 1; j < lines.length; j++) {
                String next = lines[j].trim();
                if (next.isEmpty()) {
                    continue;
                }
                Matcher urlMatcher = SKILLS_SH_URL_PATTERN.matcher(next);
                if (urlMatcher.find()) {
                    url = urlMatcher.group(1).trim();
                    i = j;
                }
                break;
            }
            if (url == null || url.isBlank()) {
                url = "https://skills.sh/" + repo + "/" + skillName;
            }

            String source = repo + "@" + skillName;
            deduped.putIfAbsent(
                    source.toLowerCase(Locale.ROOT),
                    new SkillCandidate(source, repo, skillName, installsLabel, url)
            );
        }
        return List.copyOf(deduped.values());
    }

    public static Optional<String[]> parseValidSource(String source) {
        if (source == null || source.isBlank()) {
            return Optional.empty();
        }
        String trimmed = source.trim();
        int atIdx = trimmed.lastIndexOf('@');
        if (atIdx <= 0 || atIdx >= trimmed.length() - 1) {
            return Optional.empty();
        }
        String repo = trimmed.substring(0, atIdx).trim();
        String skillName = trimmed.substring(atIdx + 1).trim();
        if (!SAFE_REPO_PATTERN.matcher(repo).matches()
                || !SAFE_SKILL_NAME_PATTERN.matcher(skillName).matches()) {
            return Optional.empty();
        }
        return Optional.of(new String[]{repo, skillName});
    }

    protected CommandResult executeNpxCommand(List<String> npxArgs, int timeoutSeconds)
            throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>();
        if (isWindows()) {
            cmd.add("cmd.exe");
            cmd.add("/c");
        }
        cmd.add("npx");
        cmd.addAll(npxArgs);

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        Map<String, String> env = pb.environment();
        env.put("CI", "true");
        env.put("NO_COLOR", "1");

        Process process = pb.start();
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        Thread reader = Thread.ofVirtual().start(() -> {
            try (InputStream in = process.getInputStream()) {
                byte[] chunk = new byte[4096];
                int read;
                while ((read = in.read(chunk)) != -1) {
                    if (buffer.size() < MAX_OUTPUT_BYTES) {
                        int allowed = Math.min(read, MAX_OUTPUT_BYTES - buffer.size());
                        buffer.write(chunk, 0, allowed);
                    }
                }
            } catch (IOException ignored) {
                // Stream closed on timeout/exit.
            }
        });

        boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            reader.join(2000);
            return new CommandResult(-1, buffer.toString(StandardCharsets.UTF_8), true);
        }
        reader.join(3000);
        return new CommandResult(process.exitValue(), buffer.toString(StandardCharsets.UTF_8), false);
    }

    private static List<String> sanitizeQueries(List<String> queries) {
        Set<String> result = new LinkedHashSet<>();
        for (String q : queries) {
            if (q == null) {
                continue;
            }
            String trimmed = q.trim().replaceAll("\\s+", " ");
            if (trimmed.isEmpty() || trimmed.length() > 40) {
                continue;
            }
            if (!SAFE_QUERY_PATTERN.matcher(trimmed).matches()) {
                continue;
            }
            result.add(trimmed);
            if (result.size() >= MAX_QUERIES) {
                break;
            }
        }
        return List.copyOf(result);
    }

    private static Set<String> normalizeInstalledIds(Set<String> installedSkillIdsLower) {
        if (installedSkillIdsLower == null || installedSkillIdsLower.isEmpty()) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String id : installedSkillIdsLower) {
            if (id == null || id.isBlank()) {
                continue;
            }
            String lower = id.trim().toLowerCase(Locale.ROOT);
            out.add(lower);
            out.add(lower.replace(":", ""));
        }
        return out;
    }

    private static boolean isAlreadyInstalled(String skillName, Set<String> normalizedInstalled) {
        if (normalizedInstalled.isEmpty() || skillName == null || skillName.isBlank()) {
            return false;
        }
        String lower = skillName.trim().toLowerCase(Locale.ROOT);
        if (normalizedInstalled.contains(lower) || normalizedInstalled.contains(lower.replace(":", ""))) {
            return true;
        }
        int colon = lower.indexOf(':');
        if (colon >= 0 && colon < lower.length() - 1) {
            return normalizedInstalled.contains(lower.substring(colon + 1));
        }
        return false;
    }

    private static String stripAnsi(String input) {
        return ANSI_ESCAPE_PATTERN.matcher(input).replaceAll("");
    }

    private static String summarizeOutput(String output, String fallback) {
        if (output == null || output.isBlank()) {
            return fallback;
        }
        String cleaned = stripAnsi(output).trim();
        if (cleaned.isEmpty()) {
            return fallback;
        }
        String[] lines = cleaned.split("\\R");
        for (int i = lines.length - 1; i >= 0; i--) {
            String line = lines[i].trim();
            if (!line.isEmpty() && !line.startsWith("npm notice")) {
                return line.length() > 160 ? line.substring(0, 160) + "..." : line;
            }
        }
        return fallback;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
