package com.devbuddy.agent;

import com.devbuddy.llm.dto.ChatMessage;
import lombok.Data;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Mutable in-memory state for a single DevBuddy conversation/project session.
 */
@Data
public class AgentSession {

    public enum Status {
        IDLE,
        RUNNING,
        WAITING_APPROVAL,
        ERROR
    }

    private final String id;
    private String title;
    private String workspacePath;
    private String model;
    private String plannerModel;
    private String reviewerModel;
    private AgentMode mode = AgentMode.AUTONOMOUS_GOAL;
    private boolean autoApproveWrites = true;
    private boolean autoApproveCommands = false;
    private boolean webAccessEnabled = true;
    /**
     * Explicit skill IDs enabled for this session. When {@code null}, SkillService uses
     * automatic detection based on workspace files and prompt keywords.
     */
    private List<String> enabledSkills;

    private final List<ChatMessage> history = Collections.synchronizedList(new ArrayList<>());
    private final List<String> recentInspectionScreenshots = Collections.synchronizedList(new ArrayList<>());
    private List<PlanStep> plan = new ArrayList<>();
    private GoalState goalState;

    private volatile int lastPromptTokens;
    private volatile long totalTokensUsed;
    private volatile int orchestratorInferences;
    private volatile int reviewerInferences;
    private volatile int coderInferences;
    private volatile long orchestratorTokens;
    private volatile long reviewerTokens;
    private volatile long coderTokens;
    private volatile Status status = Status.IDLE;
    private volatile CancellationToken activeCancellation;
    private final Instant createdAt = Instant.now();
    private volatile Instant updatedAt = Instant.now();

    public AgentSession(String id, String title, String workspacePath) {
        this.id = id;
        this.title = title;
        this.workspacePath = workspacePath;
    }

    public List<ChatMessage> snapshotHistory() {
        synchronized (history) {
            return new ArrayList<>(history);
        }
    }

    public void replaceHistory(List<ChatMessage> updated) {
        synchronized (history) {
            history.clear();
            history.addAll(updated);
        }
        this.updatedAt = Instant.now();
    }

    public void addMessage(ChatMessage message) {
        synchronized (history) {
            history.add(message);
        }
        this.updatedAt = Instant.now();
    }

    public synchronized void recordInference(String role, long tokens) {
        long safeTokens = Math.max(0L, tokens);
        if ("ORCHESTRATOR".equalsIgnoreCase(role)) {
            this.orchestratorInferences++;
            this.orchestratorTokens += safeTokens;
        } else if ("REVIEWER".equalsIgnoreCase(role)) {
            this.reviewerInferences++;
            this.reviewerTokens += safeTokens;
        } else {
            this.coderInferences++;
            this.coderTokens += safeTokens;
        }
        this.updatedAt = Instant.now();
    }

    public void recordInspectionScreenshots(List<String> images) {
        if (images == null || images.isEmpty()) {
            return;
        }
        synchronized (recentInspectionScreenshots) {
            for (String img : images) {
                if (img != null && !img.isBlank()) {
                    recentInspectionScreenshots.add(img);
                }
            }
            while (recentInspectionScreenshots.size() > 4) {
                recentInspectionScreenshots.removeFirst();
            }
        }
    }

    public List<String> snapshotInspectionScreenshots() {
        synchronized (recentInspectionScreenshots) {
            return new ArrayList<>(recentInspectionScreenshots);
        }
    }

    public void clearInspectionScreenshots() {
        synchronized (recentInspectionScreenshots) {
            recentInspectionScreenshots.clear();
        }
    }
}
