package com.devbuddy.agent;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Single step in a live agent execution plan checklist.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class PlanStep {
    private String id;
    private String requirementId;
    private String requirementTitle;
    private List<String> targetFiles;
    private String title;
    @Builder.Default
    private String status = "pending"; // pending, in_progress, reviewing, done, failed, skipped
}
