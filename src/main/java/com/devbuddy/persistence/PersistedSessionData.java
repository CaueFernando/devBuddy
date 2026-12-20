package com.devbuddy.persistence;

import com.devbuddy.agent.AgentEvent;
import com.devbuddy.agent.AgentMode;
import com.devbuddy.agent.GoalState;
import com.devbuddy.agent.PlanStep;
import com.devbuddy.llm.dto.ChatMessage;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Serializable snapshot of an {@link com.devbuddy.agent.AgentSession} stored on disk.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class PersistedSessionData {
    private String id;
    private String title;
    private String workspacePath;
    private String model;
    private String plannerModel;
    private String reviewerModel;
    @Builder.Default
    private AgentMode mode = AgentMode.AUTONOMOUS_GOAL;
    private boolean autoApproveWrites;
    private boolean autoApproveCommands;
    private Boolean webAccessEnabled;
    private List<String> enabledSkills;
    private int lastPromptTokens;
    private long totalTokensUsed;
    private Integer orchestratorInferences;
    private Integer reviewerInferences;
    private Integer coderInferences;
    private Long orchestratorTokens;
    private Long reviewerTokens;
    private Long coderTokens;
    private String status;
    private Instant createdAt;
    private Instant updatedAt;
    @Builder.Default
    private List<ChatMessage> history = new ArrayList<>();
    @Builder.Default
    private List<PlanStep> plan = new ArrayList<>();
    private GoalState goalState;
    @Builder.Default
    private List<AgentEvent> events = new ArrayList<>();
}
