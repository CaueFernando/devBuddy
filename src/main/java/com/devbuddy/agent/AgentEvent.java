package com.devbuddy.agent;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.Map;

/**
 * Real-time event emitted over SSE and buffered in session history for replay.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AgentEvent {
    private String id;
    private String type;
    private String sessionId;
    private String agentName;
    private Instant timestamp;
    private Map<String, Object> data;
}
