package com.devbuddy.agent;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Represents a single autonomous milestone or surgical developer task executed in a fresh
 * context window with objective verification and optional Git checkpointing.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class Milestone {
    private String id;
    private String requirementId;
    private String requirementTitle;
    private String title;
    private String objective;
    private String technicalSpec;
    @Builder.Default
    private List<String> targetFiles = new ArrayList<>();
    private String acceptanceCriteria;
    @Builder.Default
    private String verificationCommand = "mvn test";
    private Integer maxIterations;
    @Builder.Default
    private String status = "pending"; // pending, in_progress, reviewing, done, failed, skipped
    private int attempts;
    private String checkpointHash;
    private String summary;
    private String reviewNotes;
}
