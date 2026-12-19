package com.devbuddy.agent;

import com.devbuddy.llm.dto.ChatMessage;
import com.devbuddy.llm.dto.ToolCall;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Fast heuristic token estimator used when an inference backend does not report usage
 * or before sending the next request, tuned for mixed code and Portuguese/English text.
 */
@Component
public class TokenEstimator {

    public int estimateTokens(List<ChatMessage> messages) {
        if (messages == null || messages.isEmpty()) {
            return 0;
        }
        int totalChars = 0;
        int overhead = 0;
        for (ChatMessage msg : messages) {
            overhead += 6;
            if (msg.getRole() != null) {
                totalChars += msg.getRole().length();
            }
            if (msg.getContent() != null) {
                totalChars += msg.getContent().length();
            }
            if (msg.getImages() != null && !msg.getImages().isEmpty()) {
                overhead += msg.getImages().size() * 256;
            }
            if (msg.getToolCalls() != null) {
                for (ToolCall tc : msg.getToolCalls()) {
                    overhead += 10;
                    if (tc.getFunction() != null) {
                        if (tc.getFunction().getName() != null) {
                            totalChars += tc.getFunction().getName().length();
                        }
                        if (tc.getFunction().getArguments() != null) {
                            totalChars += tc.getFunction().getArguments().length();
                        }
                    }
                }
            }
        }
        return (int) Math.ceil(totalChars / 3.8) + overhead;
    }
}
