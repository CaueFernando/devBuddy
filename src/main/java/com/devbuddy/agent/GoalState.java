package com.devbuddy.agent;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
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
    private String baselineCommitHash;
    private String uiSpec;
    private String architectureContract;
    private String routeIntent;
    private Integer targetPort;
    private String productDocPath;
    private String productDoc;
    private String architectureDocPath;
    private String wireframeDocPath;
    private String requirementsDocPath;
    private String architectureDoc;
    private String wireframeDoc;
    private String requirementsDoc;
    @Builder.Default
    private Boolean specApproved = Boolean.FALSE;
    @Builder.Default
    private Boolean visualReviewCompleted = Boolean.FALSE;
    @Builder.Default
    private List<UserDecision> userDecisions = new ArrayList<>();
    @Builder.Default
    private List<RequirementSpec> requirements = new ArrayList<>();

    public boolean isSpecApproved() {
        return Boolean.TRUE.equals(specApproved);
    }

    @JsonSetter(value = "specApproved", nulls = Nulls.SKIP)
    public void setSpecApproved(Boolean specApproved) {
        this.specApproved = Boolean.TRUE.equals(specApproved);
    }

    public boolean isVisualReviewCompleted() {
        return Boolean.TRUE.equals(visualReviewCompleted);
    }

    @JsonSetter(value = "visualReviewCompleted", nulls = Nulls.SKIP)
    public void setVisualReviewCompleted(Boolean visualReviewCompleted) {
        this.visualReviewCompleted = Boolean.TRUE.equals(visualReviewCompleted);
    }
    @Builder.Default
    private List<Milestone> milestones = new ArrayList<>();
    private Instant startedAt;
    private Instant updatedAt;
}
