package com.devbuddy.tool;

import com.devbuddy.llm.dto.ToolSpec;
import tools.jackson.databind.JsonNode;

import java.util.Map;

/**
 * Contract implemented by every tool exposed to the DevBuddy agent.
 */
public interface AgentTool {

    String getName();

    String getDescription();

    Map<String, Object> getParametersSchema();

    /**
     * Read-only tools can be shared safely with researcher subagents without approval prompts.
     */
    default boolean isReadOnly() {
        return false;
    }

    /**
     * Write tools modify workspace files and can optionally require approval.
     */
    default boolean isWriteTool() {
        return false;
    }

    /**
     * Command tools execute arbitrary shell processes and require approval unless auto-approved.
     */
    default boolean isCommandTool() {
        return false;
    }

    /**
     * Web tools access the public internet and can be toggled off per session.
     */
    default boolean isWebTool() {
        return false;
    }

    ToolResult execute(JsonNode arguments, ToolContext context);

    default ToolSpec toToolSpec() {
        return ToolSpec.builder()
                .type("function")
                .function(ToolSpec.FunctionSpec.builder()
                        .name(getName())
                        .description(getDescription())
                        .parameters(getParametersSchema())
                        .build())
                .build();
    }
}
