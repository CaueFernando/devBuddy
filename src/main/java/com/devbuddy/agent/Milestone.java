package com.devbuddy.agent;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Represents a single autonomous milestone executed in a fresh context window
 * with objective verification and optional Git checkpointing.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class Milestone {
    private String id;
    private String title;
    private String objective;
    private String acceptanceCriteria;
    @Builder.Default
    private String verificationCommand = "mvn test";
    @Builder.Default
    private String status = "pending"; // pending, in_progress, reviewing, done, failed
    private int attempts;
    private String checkpointHash;
    private String summary;
    private String reviewNotes;
}
