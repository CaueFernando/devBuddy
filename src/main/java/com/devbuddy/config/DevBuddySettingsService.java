package com.devbuddy.config;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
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
            return Path.of(data.getProjectsRoot().trim()).toAbsolutePath().normalize().toString();
        }
        String configured = properties.getWorkspace().getProjectsRoot();
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured.trim()).toAbsolutePath().normalize().toString();
        }
        return Path.of(System.getProperty("user.home"), "DevBuddyProjects").toAbsolutePath().normalize().toString();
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
