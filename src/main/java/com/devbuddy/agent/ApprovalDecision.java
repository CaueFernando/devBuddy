package com.devbuddy.agent;

/**
 * Decision returned by the user when an approval-gated tool is invoked.
 */
public record ApprovalDecision(boolean approved, String reason) {
}
