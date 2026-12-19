package com.devbuddy.llm.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Represents a single chat message in an OpenAI-compatible conversation payload.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public class ChatMessage {

    private String role;
    private String content;

    /**
     * Optional image attachments stored as base64 data URLs ({@code data:image/...;base64,...}).
     * Transformed to OpenAI Vision content arrays on the wire by {@code OpenAiCompatibleLlmClient}.
     */
    private List<String> images;

    @JsonProperty("tool_call_id")
    private String toolCallId;

    private String name;

    @JsonProperty("tool_calls")
    private List<ToolCall> toolCalls;

    public static ChatMessage system(String content) {
        return ChatMessage.builder().role("system").content(content).build();
    }

    public static ChatMessage user(String content) {
        return ChatMessage.builder().role("user").content(content).build();
    }

    public static ChatMessage userWithImages(String content, List<String> images) {
        List<String> cleanImages = (images == null || images.isEmpty()) ? null : List.copyOf(images);
        return ChatMessage.builder().role("user").content(content).images(cleanImages).build();
    }

    public static ChatMessage assistant(String content) {
        return ChatMessage.builder().role("assistant").content(content).build();
    }

    public static ChatMessage assistantWithTools(String content, List<ToolCall> toolCalls) {
        return ChatMessage.builder()
                .role("assistant")
                .content(content == null || content.isBlank() ? null : content)
                .toolCalls(toolCalls)
                .build();
    }

    public static ChatMessage tool(String toolCallId, String name, String content) {
        return ChatMessage.builder()
                .role("tool")
                .toolCallId(toolCallId)
                .name(name)
                .content(content)
                .build();
    }
}
