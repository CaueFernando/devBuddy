package com.devbuddy.llm;

/**
 * Callback interface invoked incrementally as a local LLM streams a completion.
 */
public interface LlmStreamListener {

    LlmStreamListener NO_OP = new LlmStreamListener() {
        @Override
        public void onContentDelta(String delta) {
        }

        @Override
        public void onReasoningDelta(String delta) {
        }

        @Override
        public void onToolCallStarted(String id, String name) {
        }
    };

    void onContentDelta(String delta);

    void onReasoningDelta(String delta);

    void onToolCallStarted(String id, String name);
}
