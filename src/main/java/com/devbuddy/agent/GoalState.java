package com.devbuddy.agent;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Tracks the outer-loop milestone state for a long-running autonomous goal session.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class GoalState {
    private String goalPrompt;
    private boolean active;
    private boolean paused;
    private boolean completed;
    private int currentMilestoneIndex;
    @Builder.Default
    private List<Milestone> milestones = new ArrayList<>();
    private Instant startedAt;
    private Instant updatedAt;
}
