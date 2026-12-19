package com.devbuddy.llm;

import com.devbuddy.agent.CancellationToken;
import com.devbuddy.llm.dto.LlmRequest;
import com.devbuddy.llm.dto.LlmResponse;
import com.devbuddy.llm.dto.ModelInfo;

import java.util.List;
import java.util.Set;

/**
 * Abstraction over an OpenAI-compatible inference server (LM Studio, llama-server, Ollama).
 */
public interface LlmClient {

    /**
     * Lists models currently available or loaded on the inference server.
     */
    List<ModelInfo> listModels();

    /**
     * Streams a chat completion and returns the aggregated final response.
     */
    default LlmResponse streamChat(LlmRequest request, LlmStreamListener listener, CancellationToken cancel) {
        return streamChat(request, listener, cancel, Set.of());
    }

    /**
     * Streams a chat completion with optional known tool names for fallback text-based tool-call recovery.
     */
    LlmResponse streamChat(
            LlmRequest request,
            LlmStreamListener listener,
            CancellationToken cancel,
            Set<String> knownToolNames
    );
}
