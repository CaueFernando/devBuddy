package com.devbuddy.tool;

import java.util.List;

/**
 * Standardized outcome returned by an {@link AgentTool}.
 */
public record ToolResult(boolean success, String output, String diff, List<String> images) {

    public ToolResult {
        images = images == null ? List.of() : List.copyOf(images);
    }

    public ToolResult(boolean success, String output, String diff) {
        this(success, output, diff, List.of());
    }

    public static ToolResult ok(String output) {
        return new ToolResult(true, output == null ? "" : output, null, List.of());
    }

    public static ToolResult ok(String output, String diff) {
        return new ToolResult(true, output == null ? "" : output, diff, List.of());
    }

    public static ToolResult okWithImages(String output, List<String> images) {
        return new ToolResult(true, output == null ? "" : output, null, images);
    }

    public static ToolResult error(String message) {
        return new ToolResult(false, message == null ? "Unknown tool error" : message, null, List.of());
    }
}
