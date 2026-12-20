package com.devbuddy.config;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.annotation.PostConstruct;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Persists local DevBuddy settings (default projects folder and optional GitHub credentials)
 * inside a gitignored JSON file ({@code data/settings.json} by default).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DevBuddySettingsService {

    private final DevBuddyProperties properties;
    private final ObjectMapper objectMapper;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class SettingsData {
        private String projectsRoot;
        private String githubToken;
        private String githubUsername;
        private String githubDisplayName;
        private String githubProfileUrl;
        private String githubAvatarUrl;
        private Boolean githubDefaultPrivate;
        private String githubOauthClientId;
        private Integer contextWindowTokens;
        private Double compactThresholdRatio;
        private Integer maxOutputTokens;
        private Integer maxIterationsPerMilestone;
        private Integer maxAttemptsPerMilestone;
        private Integer orchestratorCheckInInterval;
        private Boolean reviewOnlyAtEnd;
        private Integer userInteractionTimeoutSeconds;
    }

    @PostConstruct
    void applyPersistedRuntimeSettings() {
        SettingsData data = load();
        if (data.getContextWindowTokens() != null
                && data.getContextWindowTokens() >= 4096
                && data.getContextWindowTokens() <= 262144) {
            properties.getLlm().setContextWindowTokens(data.getContextWindowTokens());
        }
        if (data.getCompactThresholdRatio() != null
                && data.getCompactThresholdRatio() >= 0.40
                && data.getCompactThresholdRatio() <= 0.95) {
            properties.getAgent().setCompactThresholdRatio(data.getCompactThresholdRatio());
        }
        if (data.getMaxOutputTokens() != null
                && data.getMaxOutputTokens() >= 512
                && data.getMaxOutputTokens() <= 65536) {
            properties.getLlm().setMaxOutputTokens(data.getMaxOutputTokens());
        }
        if (data.getMaxIterationsPerMilestone() != null
                && (data.getMaxIterationsPerMilestone() == 0
                || (data.getMaxIterationsPerMilestone() >= 10 && data.getMaxIterationsPerMilestone() <= 1000))) {
            properties.getGoal().setMaxIterationsPerMilestone(data.getMaxIterationsPerMilestone());
        }
        if (data.getMaxAttemptsPerMilestone() != null
                && data.getMaxAttemptsPerMilestone() >= 1
                && data.getMaxAttemptsPerMilestone() <= 10) {
            properties.getGoal().setMaxAttemptsPerMilestone(data.getMaxAttemptsPerMilestone());
        }
        if (data.getOrchestratorCheckInInterval() != null
                && (data.getOrchestratorCheckInInterval() == 0
                || (data.getOrchestratorCheckInInterval() >= 4 && data.getOrchestratorCheckInInterval() <= 100))) {
            properties.getGoal().setOrchestratorCheckInInterval(data.getOrchestratorCheckInInterval());
        }
        if (data.getReviewOnlyAtEnd() != null) {
            properties.getGoal().setReviewOnlyAtEnd(data.getReviewOnlyAtEnd());
        }
        if (data.getUserInteractionTimeoutSeconds() != null
                && isValidInteractionTimeout(data.getUserInteractionTimeoutSeconds())) {
            properties.getGoal().setUserInteractionTimeoutSeconds(data.getUserInteractionTimeoutSeconds());
        }
    }

    public synchronized void updateLlmContextSettings(
            Integer contextWindowTokens,
            Double compactThresholdRatio,
            Integer maxOutputTokens
    ) {
        SettingsData data = load();
        if (contextWindowTokens != null) {
            if (contextWindowTokens < 4096 || contextWindowTokens > 262144) {
                throw new IllegalArgumentException(
                        "A janela de contexto deve estar entre 4.096 e 262.144 tokens."
                );
            }
            data.setContextWindowTokens(contextWindowTokens);
            properties.getLlm().setContextWindowTokens(contextWindowTokens);
        }
        if (compactThresholdRatio != null) {
            if (compactThresholdRatio < 0.40 || compactThresholdRatio > 0.95) {
                throw new IllegalArgumentException(
                        "O limite de auto-compactação deve estar entre 40% e 95%."
                );
            }
            data.setCompactThresholdRatio(compactThresholdRatio);
            properties.getAgent().setCompactThresholdRatio(compactThresholdRatio);
        }
        if (maxOutputTokens != null) {
            if (maxOutputTokens < 512 || maxOutputTokens > 65536) {
                throw new IllegalArgumentException(
                        "O máximo de tokens de saída deve estar entre 512 e 65.536."
                );
            }
            data.setMaxOutputTokens(maxOutputTokens);
            properties.getLlm().setMaxOutputTokens(maxOutputTokens);
        }
        save(data);
    }

    public synchronized void updateExecutionSettings(
            Integer maxIterationsPerMilestone,
            Integer maxAttemptsPerMilestone,
            Integer orchestratorCheckInInterval
    ) {
        updateExecutionSettings(maxIterationsPerMilestone, maxAttemptsPerMilestone, orchestratorCheckInInterval, null);
    }

    public synchronized void updateExecutionSettings(
            Integer maxIterationsPerMilestone,
            Integer maxAttemptsPerMilestone,
            Integer orchestratorCheckInInterval,
            Boolean reviewOnlyAtEnd
    ) {
        updateExecutionSettings(maxIterationsPerMilestone, maxAttemptsPerMilestone, orchestratorCheckInInterval, reviewOnlyAtEnd, null);
    }

    public synchronized void updateExecutionSettings(
            Integer maxIterationsPerMilestone,
            Integer maxAttemptsPerMilestone,
            Integer orchestratorCheckInInterval,
            Boolean reviewOnlyAtEnd,
            Integer userInteractionTimeoutSeconds
    ) {
        SettingsData data = load();
        if (maxIterationsPerMilestone != null) {
            if (maxIterationsPerMilestone != 0
                    && (maxIterationsPerMilestone < 10 || maxIterationsPerMilestone > 1000)) {
                throw new IllegalArgumentException(
                        "Iterações por marco deve ser 0 (ilimitado) ou entre 10 e 1.000."
                );
            }
            data.setMaxIterationsPerMilestone(maxIterationsPerMilestone);
            properties.getGoal().setMaxIterationsPerMilestone(maxIterationsPerMilestone);
        }
        if (maxAttemptsPerMilestone != null) {
            if (maxAttemptsPerMilestone < 1 || maxAttemptsPerMilestone > 10) {
                throw new IllegalArgumentException(
                        "Tentativas por marco deve estar entre 1 e 10."
                );
            }
            data.setMaxAttemptsPerMilestone(maxAttemptsPerMilestone);
            properties.getGoal().setMaxAttemptsPerMilestone(maxAttemptsPerMilestone);
        }
        if (orchestratorCheckInInterval != null) {
            if (orchestratorCheckInInterval != 0
                    && (orchestratorCheckInInterval < 4 || orchestratorCheckInInterval > 100)) {
                throw new IllegalArgumentException(
                        "O intervalo de check-in do Orquestrador deve ser 0 (desativado) ou entre 4 e 100."
                );
            }
            data.setOrchestratorCheckInInterval(orchestratorCheckInInterval);
            properties.getGoal().setOrchestratorCheckInInterval(orchestratorCheckInInterval);
        }
        if (reviewOnlyAtEnd != null) {
            data.setReviewOnlyAtEnd(reviewOnlyAtEnd);
            properties.getGoal().setReviewOnlyAtEnd(reviewOnlyAtEnd);
        }
        if (userInteractionTimeoutSeconds != null) {
            if (!isValidInteractionTimeout(userInteractionTimeoutSeconds)) {
                throw new IllegalArgumentException(
                        "O timeout Human-in-the-Loop deve ser -1 (desativado), 0 (manual) ou entre 5 e 600 segundos."
                );
            }
            data.setUserInteractionTimeoutSeconds(userInteractionTimeoutSeconds);
            properties.getGoal().setUserInteractionTimeoutSeconds(userInteractionTimeoutSeconds);
        }
        save(data);
    }

    private boolean isValidInteractionTimeout(int value) {
        return value == -1 || value == 0 || (value >= 5 && value <= 600);
    }

    public synchronized SettingsData load() {
        Path file = resolveSettingsFile();
        if (file == null || !Files.isRegularFile(file)) {
            return new SettingsData();
        }
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            SettingsData data = objectMapper.readValue(json, SettingsData.class);
            return data != null ? data : new SettingsData();
        } catch (Exception e) {
            log.warn("Could not read settings file {}: {}", file, e.getMessage());
            return new SettingsData();
        }
    }

    public synchronized void save(SettingsData data) {
        Path file = resolveSettingsFile();
        if (file == null) {
            return;
        }
        SettingsData toWrite = data == null ? new SettingsData() : data;
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path temp = file.resolveSibling(file.getFileName().toString() + ".tmp");
            String json = objectMapper.writeValueAsString(toWrite);
            Files.writeString(temp, json, StandardCharsets.UTF_8);
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            log.warn("Failed to persist settings file {}: {}", file, e.getMessage());
        }
    }

    public synchronized String getEffectiveProjectsRoot() {
        SettingsData data = load();
        if (data.getProjectsRoot() != null && !data.getProjectsRoot().isBlank()) {
            Path saved = Path.of(data.getProjectsRoot().trim()).toAbsolutePath().normalize();
            if (!isStaleTempPath(saved)) {
                return saved.toString();
            }
            log.warn("Ignoring stale temp projectsRoot in settings.json: {}", saved);
        }
        String configured = properties.getWorkspace().getProjectsRoot();
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured.trim()).toAbsolutePath().normalize().toString();
        }
        return Path.of(System.getProperty("user.home"), "DevBuddyProjects").toAbsolutePath().normalize().toString();
    }

    private boolean isStaleTempPath(Path path) {
        if (Files.exists(path)) {
            return false;
        }
        String lower = path.toString().toLowerCase();
        String tmpDir = System.getProperty("java.io.tmpdir", "").toLowerCase();
        return lower.contains("junit-") || (!tmpDir.isBlank() && lower.startsWith(tmpDir));
    }

    public synchronized String getEffectiveGithubOauthClientId() {
        SettingsData data = load();
        if (data.getGithubOauthClientId() != null && !data.getGithubOauthClientId().isBlank()) {
            return data.getGithubOauthClientId().trim();
        }
        String configured = properties.getGithub().getOauthClientId();
        return (configured != null && !configured.isBlank()) ? configured.trim() : "";
    }

    public synchronized void updateGithubOauthClientId(String clientId) {
        SettingsData data = load();
        data.setGithubOauthClientId((clientId == null || clientId.isBlank()) ? null : clientId.trim());
        save(data);
    }

    public synchronized void updateProjectsRoot(String path) {
        if (path == null || path.isBlank()) {
            return;
        }
        SettingsData data = load();
        data.setProjectsRoot(Path.of(path.trim()).toAbsolutePath().normalize().toString());
        save(data);
    }

    public synchronized void saveGitHubAccount(
            String token,
            String username,
            String displayName,
            String profileUrl,
            String avatarUrl
    ) {
        SettingsData data = load();
        data.setGithubToken(token);
        data.setGithubUsername(username);
        data.setGithubDisplayName(displayName);
        data.setGithubProfileUrl(profileUrl);
        data.setGithubAvatarUrl(avatarUrl);
        if (data.getGithubDefaultPrivate() == null) {
            data.setGithubDefaultPrivate(properties.getGithub().isDefaultPrivateRepos());
        }
        save(data);
    }

    public synchronized void clearGitHubAccount() {
        SettingsData data = load();
        data.setGithubToken(null);
        data.setGithubUsername(null);
        data.setGithubDisplayName(null);
        data.setGithubProfileUrl(null);
        data.setGithubAvatarUrl(null);
        save(data);
    }

    private Path resolveSettingsFile() {
        String configured = properties.getStorage().getSettingsFile();
        if (configured == null || configured.isBlank()) {
            return null;
        }
        return Path.of(configured.trim()).toAbsolutePath().normalize();
    }
}
