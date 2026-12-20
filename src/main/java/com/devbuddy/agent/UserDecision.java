package com.devbuddy.agent;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * Persisted record of a Human-in-the-Loop decision (manual answer or automatic timeout fallback).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class UserDecision {
    private String id;
    private String stage; // clarification, escalation, visual_review
    private String question;
    private String selectedOptionId;
    private String selectedLabel;
    private String customResponse;
    private boolean timedOut;
    private Instant decidedAt;
}
