package com.devbuddy.persistence;

import com.devbuddy.agent.AgentEvent;
import com.devbuddy.agent.AgentSession;
import com.devbuddy.config.DevBuddyProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Persists DevBuddy sessions, milestone states, and recent timeline events as JSON files on disk
 * so long-running autonomous tasks survive application restarts.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SessionPersistenceService {

    private final DevBuddyProperties properties;
    private final ObjectMapper objectMapper;

    public void save(AgentSession session, List<AgentEvent> events) {
        if (session == null || session.getId() == null || session.getId().isBlank()) {
            return;
        }
        Path dir = resolveSessionsDir();
        if (dir == null) {
            return;
        }

        PersistedSessionData data = PersistedSessionData.builder()
                .id(session.getId())
                .title(session.getTitle())
                .workspacePath(session.getWorkspacePath())
                .model(session.getModel())
                .plannerModel(session.getPlannerModel())
                .reviewerModel(session.getReviewerModel())
                .mode(session.getMode())
                .autoApproveWrites(session.isAutoApproveWrites())
                .autoApproveCommands(session.isAutoApproveCommands())
                .webAccessEnabled(session.isWebAccessEnabled())
                .enabledSkills(session.getEnabledSkills() == null ? null : new ArrayList<>(session.getEnabledSkills()))
                .lastPromptTokens(session.getLastPromptTokens())
                .totalTokensUsed(session.getTotalTokensUsed())
                .orchestratorInferences(session.getOrchestratorInferences())
                .reviewerInferences(session.getReviewerInferences())
                .coderInferences(session.getCoderInferences())
                .orchestratorTokens(session.getOrchestratorTokens())
                .reviewerTokens(session.getReviewerTokens())
                .coderTokens(session.getCoderTokens())
                .status(session.getStatus().name())
                .createdAt(session.getCreatedAt())
                .updatedAt(session.getUpdatedAt())
                .history(session.snapshotHistory())
                .plan(session.getPlan() == null ? List.of() : new ArrayList<>(session.getPlan()))
                .goalState(session.getGoalState())
                .events(events == null ? List.of() : new ArrayList<>(events))
                .build();

        try {
            Files.createDirectories(dir);
            Path target = dir.resolve(safeFileName(session.getId()) + ".json");
            Path temp = dir.resolve(safeFileName(session.getId()) + ".json.tmp");
            String json = objectMapper.writeValueAsString(data);
            Files.writeString(temp, json, StandardCharsets.UTF_8);
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            log.warn("Failed to persist session {}: {}", session.getId(), e.getMessage());
        }
    }

    public List<PersistedSessionData> loadAll() {
        Path dir = resolveSessionsDir();
        if (dir == null || !Files.isDirectory(dir)) {
            return List.of();
        }

        List<PersistedSessionData> loaded = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            List<Path> files = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".json"))
                    .toList();

            for (Path file : files) {
                try {
                    String json = Files.readString(file, StandardCharsets.UTF_8);
                    PersistedSessionData data = objectMapper
                            .readerFor(PersistedSessionData.class)
                            .without(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                            .readValue(json);
                    if (data != null && data.getId() != null && !data.getId().isBlank()) {
                        loaded.add(data);
                    }
                } catch (Exception e) {
                    log.warn("Ignoring corrupted session file {}: {}", file, e.getMessage());
                }
            }
        } catch (IOException e) {
            log.warn("Failed to scan sessions directory {}: {}", dir, e.getMessage());
        }
        return loaded;
    }

    public void delete(String sessionId) {
        Path dir = resolveSessionsDir();
        if (dir == null || sessionId == null || sessionId.isBlank()) {
            return;
        }
        try {
            Files.deleteIfExists(dir.resolve(safeFileName(sessionId) + ".json"));
        } catch (IOException e) {
            log.warn("Failed to delete persisted session {}: {}", sessionId, e.getMessage());
        }
    }

    private Path resolveSessionsDir() {
        String configured = properties.getStorage().getSessionsDir();
        if (configured == null || configured.isBlank()) {
            return null;
        }
        return Path.of(configured.trim()).toAbsolutePath().normalize();
    }

    private String safeFileName(String sessionId) {
        return sessionId.replaceAll("[^a-zA-Z0-9_-]", "_");
    }
}
