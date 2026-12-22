package com.devbuddy.agent;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Represents a structured requirement produced by the Architect & Requirements Analyst
 * before decomposing it into surgical developer tasks.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class RequirementSpec {
    private String id;
    private String title;
    private String description;
    private String acceptanceCriteria;
    @Builder.Default
    private String status = "pending"; // pending, in_progress, reviewing, done, failed, skipped
    private String reviewNotes;
    private String baselineCommitHash;
    @Builder.Default
    private List<String> taskIds = new ArrayList<>();
}
