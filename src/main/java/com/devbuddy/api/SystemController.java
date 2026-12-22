package com.devbuddy.api;

import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.config.DevBuddySettingsService;
import com.devbuddy.llm.LlmClient;
import com.devbuddy.llm.dto.ModelInfo;
import com.devbuddy.skills.SkillService;
import com.devbuddy.workspace.GitCheckpointService;
import com.devbuddy.workspace.GitHubService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Exposes LM Studio / local inference backend status, models, and local folder navigation for the Web UI.
 */
@RestController
@RequestMapping("/api/system")
@RequiredArgsConstructor
public class SystemController {

    private static final Set<String> HIDDEN_SYSTEM_DIRS = Set.of(
            "$recycle.bin", "system volume information", "recovery", "perflogs"
    );

    private final LlmClient llmClient;
    private final DevBuddyProperties properties;
    private final SkillService skillService;
    private final GitCheckpointService gitCheckpointService;
    private final DevBuddySettingsService settingsService;
    private final GitHubService gitHubService;

    @GetMapping("/status")
    public Map<String, Object> status() {
        boolean online = false;
        List<ModelInfo> models = List.of();
        String error = null;

        try {
            models = llmClient.listModels();
            online = true;
        } catch (Exception e) {
            error = e.getMessage();
        }

        String baseUrl = properties.getLlm().getBaseUrl();
        String runtimeName = detectRuntimeName(baseUrl);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("lmStudioOnline", online);
        payload.put("llmOnline", online);
        payload.put("runtimeName", runtimeName);
        payload.put("baseUrl", baseUrl);
        payload.put("models", models);
        payload.put("defaultModel", properties.getLlm().getDefaultModel());
        payload.put("workerModel", properties.getLlm().getWorkerModel());
        payload.put("plannerModel", properties.getLlm().getPlannerModel());
        payload.put("reviewerModel", properties.getLlm().getReviewerModel());
        payload.put("plannerBaseUrl", properties.getLlm().getPlannerBaseUrl());
        payload.put("defaultWorkspace", properties.getWorkspace().getDefaultPath());
        payload.put("projectsRoot", settingsService.getEffectiveProjectsRoot());
        payload.put("contextWindowTokens", properties.getLlm().getContextWindowTokens());
        payload.put("compactThresholdRatio", properties.getAgent().getCompactThresholdRatio());
        payload.put("maxOutputTokens", properties.getLlm().getMaxOutputTokens());
        payload.put("maxIterationsPerMilestone", properties.getGoal().getMaxIterationsPerMilestone());
        payload.put("maxAttemptsPerMilestone", properties.getGoal().getMaxAttemptsPerMilestone());
        payload.put("orchestratorCheckInInterval", properties.getGoal().getOrchestratorCheckInInterval());
        payload.put("reviewOnlyAtEnd", properties.getGoal().isReviewOnlyAtEnd());
        payload.put("userInteractionTimeoutSeconds", properties.getGoal().getUserInteractionTimeoutSeconds());
        payload.put("gitAvailable", gitCheckpointService.isGitAvailable());
        payload.put("github", gitHubService.getStatus());
        payload.put("skillsCount", skillService.listSkills().size());
        payload.put("error", error);
        return payload;
    }

    @GetMapping("/settings")
    public Map<String, Object> getSettings() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("contextWindowTokens", properties.getLlm().getContextWindowTokens());
        payload.put("compactThresholdRatio", properties.getAgent().getCompactThresholdRatio());
        payload.put("maxOutputTokens", properties.getLlm().getMaxOutputTokens());
        payload.put("maxIterationsPerMilestone", properties.getGoal().getMaxIterationsPerMilestone());
        payload.put("maxAttemptsPerMilestone", properties.getGoal().getMaxAttemptsPerMilestone());
        payload.put("orchestratorCheckInInterval", properties.getGoal().getOrchestratorCheckInInterval());
        payload.put("reviewOnlyAtEnd", properties.getGoal().isReviewOnlyAtEnd());
        payload.put("userInteractionTimeoutSeconds", properties.getGoal().getUserInteractionTimeoutSeconds());
        return payload;
    }

    @PatchMapping("/settings")
    public Map<String, Object> updateSettings(@RequestBody UpdateSettingsRequest request) {
        if (request != null) {
            settingsService.updateLlmContextSettings(
                    request.getContextWindowTokens(),
                    request.getCompactThresholdRatio(),
                    request.getMaxOutputTokens()
            );
            settingsService.updateExecutionSettings(
                    request.getMaxIterationsPerMilestone(),
                    request.getMaxAttemptsPerMilestone(),
                    request.getOrchestratorCheckInInterval(),
                    request.getReviewOnlyAtEnd(),
                    request.getUserInteractionTimeoutSeconds()
            );
        }
        return getSettings();
    }

    @GetMapping("/skills")
    public List<Map<String, Object>> skills() {
        return skillService.listSkills().stream()
                .map(s -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", s.id());
                    item.put("title", s.title());
                    item.put("description", s.description() == null ? "" : s.description());
                    item.put("source", s.sourceLabel() == null ? "local" : s.sourceLabel());
                    return item;
                })
                .toList();
    }

    @GetMapping("/models")
    public List<ModelInfo> models() {
        return llmClient.listModels();
    }

    @GetMapping("/fs/list")
    public Map<String, Object> listDirectories(@RequestParam(required = false) String path) {
        Path current = resolveExistingDirectory(path);

        List<String> roots = new ArrayList<>();
        File[] rootFiles = File.listRoots();
        if (rootFiles != null) {
            for (File root : rootFiles) {
                if (root.exists()) {
                    roots.add(root.getAbsolutePath());
                }
            }
        }

        List<Map<String, String>> directories = new ArrayList<>();
        try (Stream<Path> stream = Files.list(current)) {
            directories = stream
                    .filter(Files::isDirectory)
                    .filter(Files::isReadable)
                    .filter(dir -> {
                        String name = dir.getFileName() == null ? "" : dir.getFileName().toString();
                        return !name.isEmpty() && !HIDDEN_SYSTEM_DIRS.contains(name.toLowerCase());
                    })
                    .sorted(Comparator.comparing(dir -> dir.getFileName().toString().toLowerCase()))
                    .map(dir -> Map.of(
                            "name", dir.getFileName().toString(),
                            "path", dir.toAbsolutePath().normalize().toString()
                    ))
                    .toList();
        } catch (IOException ignored) {
            // Return empty child list if a protected directory cannot be enumerated.
        }

        Path parent = current.getParent();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("currentPath", current.toString());
        result.put("parentPath", parent == null ? null : parent.toString());
        result.put("roots", roots);
        result.put("directories", directories);
        return result;
    }

    @PostMapping("/fs/mkdir")
    public Map<String, Object> createDirectory(@RequestBody CreateDirRequest request) throws IOException {
        if (request == null || request.getParentPath() == null || request.getParentPath().isBlank()) {
            throw new IllegalArgumentException("Diretório pai não informado.");
        }
        String rawName = request.getName() == null ? "" : request.getName().trim();
        if (rawName.isEmpty()
                || rawName.contains("/")
                || rawName.contains("\\")
                || rawName.contains("..")
                || rawName.contains(":")) {
            throw new IllegalArgumentException("Nome de pasta inválido: '" + rawName + "'.");
        }

        Path parent = Path.of(request.getParentPath().trim()).toAbsolutePath().normalize();
        if (!Files.exists(parent) || !Files.isDirectory(parent)) {
            throw new IllegalArgumentException("Diretório pai não encontrado: " + parent);
        }

        Path created = parent.resolve(rawName).normalize();
        if (!created.getParent().equals(parent)) {
            throw new IllegalArgumentException("Nome de pasta inválido.");
        }
        Files.createDirectories(created);

        return Map.of(
                "created", true,
                "path", created.toString()
        );
    }

    private Path resolveExistingDirectory(String requestedPath) {
        String candidateText = (requestedPath != null && !requestedPath.isBlank())
                ? requestedPath.trim()
                : properties.getWorkspace().getDefaultPath();

        if (candidateText == null || candidateText.isBlank()) {
            candidateText = System.getProperty("user.home");
        }

        Path candidate;
        try {
            candidate = Path.of(candidateText).toAbsolutePath().normalize();
        } catch (Exception e) {
            candidate = Path.of(System.getProperty("user.home")).toAbsolutePath().normalize();
        }

        while (candidate != null && (!Files.exists(candidate) || !Files.isDirectory(candidate))) {
            candidate = candidate.getParent();
        }
        if (candidate == null) {
            candidate = Path.of(System.getProperty("user.home")).toAbsolutePath().normalize();
        }
        return candidate;
    }

    private String detectRuntimeName(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return "Ollama";
        }
        if (baseUrl.contains(":11434")) {
            return "Ollama";
        }
        if (baseUrl.contains(":1234") || baseUrl.contains(":1235")) {
            return "LM Studio";
        }
        return "LLM Local";
    }

    @Data
    public static class CreateDirRequest {
        private String parentPath;
        private String name;
    }

    @Data
    public static class UpdateSettingsRequest {
        private Integer contextWindowTokens;
        private Double compactThresholdRatio;
        private Integer maxOutputTokens;
        private Integer maxIterationsPerMilestone;
        private Integer maxAttemptsPerMilestone;
        private Integer orchestratorCheckInInterval;
        private Boolean reviewOnlyAtEnd;
        private Integer userInteractionTimeoutSeconds;
    }
}
