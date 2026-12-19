package com.devbuddy.tool;

/**
 * Standardized outcome returned by an {@link AgentTool}.
 */
public record ToolResult(boolean success, String output, String diff) {

    public static ToolResult ok(String output) {
        return new ToolResult(true, output == null ? "" : output, null);
    }

    public static ToolResult ok(String output, String diff) {
        return new ToolResult(true, output == null ? "" : output, diff);
    }

    public static ToolResult error(String message) {
        return new ToolResult(false, message == null ? "Unknown tool error" : message, null);
    }
}
