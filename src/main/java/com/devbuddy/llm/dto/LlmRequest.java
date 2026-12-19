package com.devbuddy.llm.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

/**
 * Request payload for {@code POST /v1/chat/completions}.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class LlmRequest {

    private String model;
    private List<ChatMessage> messages;
    private List<ToolSpec> tools;

    @JsonProperty("tool_choice")
    private String toolChoice;

    private Double temperature;

    @JsonProperty("top_p")
    private Double topP;

    @JsonProperty("max_tokens")
    private Integer maxTokens;

    @Builder.Default
    private boolean stream = true;

    @JsonProperty("stream_options")
    private Map<String, Object> streamOptions;

    /**
     * Optional runtime base URL override (e.g. separate server for planner/orchestrator model).
     */
    @JsonIgnore
    private String baseUrlOverride;
}
