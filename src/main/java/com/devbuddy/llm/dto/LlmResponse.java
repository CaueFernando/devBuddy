package com.devbuddy.llm.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Aggregated result of a streamed chat completion turn.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LlmResponse {

    private String content;
    private String reasoning;

    @Builder.Default
    private List<ToolCall> toolCalls = new ArrayList<>();

    private boolean fallbackToolCalls;
    private boolean imagesStripped;
    private String finishReason;
    private TokenUsage usage;
}
