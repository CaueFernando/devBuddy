package com.devbuddy.tool;

import com.devbuddy.agent.AgentSession;
import com.devbuddy.agent.CancellationToken;
import lombok.Builder;
import lombok.Value;

import java.nio.file.Path;

/**
 * Execution context passed to every {@link AgentTool} invocation.
 */
@Value
@Builder
public class ToolContext {
    AgentSession session;
    Path workspaceRoot;
    String agentName;
    int subagentDepth;
    CancellationToken cancellationToken;
}
