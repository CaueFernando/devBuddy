package com.devbuddy.tool;

import com.devbuddy.agent.AgentSession;
import com.devbuddy.agent.CancellationToken;

/**
 * Breaks direct Spring circular dependencies between {@link com.devbuddy.tool.impl.DelegateSubagentTool}
 * and {@link com.devbuddy.agent.AgentOrchestrator}.
 */
public interface SubagentRunner {

    String runSubagent(
            AgentSession parentSession,
            String role,
            String task,
            String extraContext,
            int subagentDepth,
            CancellationToken cancellationToken
    );
}
