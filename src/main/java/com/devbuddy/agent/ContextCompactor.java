package com.devbuddy.agent;

import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.llm.LlmClient;
import com.devbuddy.llm.LlmStreamListener;
import com.devbuddy.llm.dto.ChatMessage;
import com.devbuddy.llm.dto.LlmRequest;
import com.devbuddy.llm.dto.LlmResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Compacts older conversation turns when the context approaches the RTX 3090 VRAM/KV budget,
 * keeping the system prompt, active plan, and most recent messages intact.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ContextCompactor {

    private static final int KEEP_RECENT_MESSAGES = 4;

    private final LlmClient llmClient;
    private final TokenEstimator tokenEstimator;
    private final EventBusService eventBusService;
    private final DevBuddyProperties properties;

    public boolean shouldCompact(AgentSession session) {
        return shouldCompactHistory(session.snapshotHistory(), session.getLastPromptTokens());
    }

    public boolean shouldCompactHistory(List<ChatMessage> history, int lastPromptTokens) {
        int contextWindow = Math.max(2048, properties.getLlm().getContextWindowTokens());
        double ratio = properties.getAgent().getCompactThresholdRatio();
        int threshold = (int) (contextWindow * ratio);
        int current = Math.max(lastPromptTokens, tokenEstimator.estimateTokens(history));
        return current >= threshold && history.size() > KEEP_RECENT_MESSAGES + 2;
    }

    /**
     * Compacts an isolated worker's history while preserving its system prompt and initial task message.
     * Returns {@code null} when the history is too short to compact safely.
     */
    public List<ChatMessage> compactHistory(
            AgentSession session,
            String agentName,
            List<ChatMessage> history,
            String model,
            CancellationToken cancel
    ) {
        if (history == null || history.size() <= KEEP_RECENT_MESSAGES + 3) {
            return null;
        }

        int beforeTokens = Math.max(session.getLastPromptTokens(), tokenEstimator.estimateTokens(history));
        ChatMessage systemMessage = "system".equals(history.getFirst().getRole()) ? history.getFirst() : null;
        int afterSys = systemMessage != null ? 1 : 0;
        ChatMessage taskMessage = (afterSys < history.size() && "user".equals(history.get(afterSys).getRole()))
                ? history.get(afterSys)
                : null;
        int startIdx = afterSys + (taskMessage != null ? 1 : 0);
        int splitIdx = findSafeSplitIndex(history, startIdx);

        if (splitIdx <= startIdx) {
            return null;
        }

        List<ChatMessage> toSummarize = history.subList(startIdx, splitIdx);
        List<ChatMessage> recentTail = new ArrayList<>(history.subList(splitIdx, history.size()));

        String summaryText = summarizeWithLlmOrFallback(toSummarize, session.getPlan(), model, cancel);

        List<ChatMessage> compacted = new ArrayList<>();
        if (systemMessage != null) {
            compacted.add(systemMessage);
        }
        if (taskMessage != null) {
            compacted.add(taskMessage);
        }
        compacted.add(ChatMessage.user("[RESUMO DO CONTEXTO COMPACTADO]\n" + summaryText));
        compacted.addAll(recentTail);

        int afterTokens = tokenEstimator.estimateTokens(compacted);
        session.setLastPromptTokens(afterTokens);

        eventBusService.emit(session.getId(), agentName == null ? "main" : agentName, "context_compacted", Map.of(
                "beforeTokens", beforeTokens,
                "afterTokens", afterTokens,
                "removedMessages", toSummarize.size()
        ));
        eventBusService.emit(session.getId(), "main", "token_usage", Map.of(
                "promptTokens", afterTokens,
                "contextWindowTokens", properties.getLlm().getContextWindowTokens(),
                "totalTokensUsed", session.getTotalTokensUsed()
        ));
        return compacted;
    }

    /**
     * Compacts older messages in {@code session} into a concise summary message.
     */
    public boolean compact(AgentSession session, String model, CancellationToken cancel) {
        List<ChatMessage> history = session.snapshotHistory();
        if (history.size() <= KEEP_RECENT_MESSAGES + 2) {
            return false;
        }

        int beforeTokens = Math.max(session.getLastPromptTokens(), tokenEstimator.estimateTokens(history));
        ChatMessage systemMessage = "system".equals(history.getFirst().getRole()) ? history.getFirst() : null;
        int startIdx = systemMessage != null ? 1 : 0;
        int splitIdx = findSafeSplitIndex(history, startIdx);

        if (splitIdx <= startIdx) {
            return false;
        }

        List<ChatMessage> toSummarize = history.subList(startIdx, splitIdx);
        List<ChatMessage> recentTail = new ArrayList<>(history.subList(splitIdx, history.size()));

        String summaryText = summarizeWithLlmOrFallback(toSummarize, session.getPlan(), model, cancel);

        List<ChatMessage> compacted = new ArrayList<>();
        if (systemMessage != null) {
            compacted.add(systemMessage);
        }
        compacted.add(ChatMessage.user("[RESUMO DO CONTEXTO COMPACTADO]\n" + summaryText));
        compacted.addAll(recentTail);

        session.replaceHistory(compacted);
        int afterTokens = tokenEstimator.estimateTokens(compacted);
        session.setLastPromptTokens(afterTokens);

        eventBusService.emit(session.getId(), "main", "context_compacted", Map.of(
                "beforeTokens", beforeTokens,
                "afterTokens", afterTokens,
                "removedMessages", toSummarize.size()
        ));
        eventBusService.emit(session.getId(), "main", "token_usage", Map.of(
                "promptTokens", afterTokens,
                "contextWindowTokens", properties.getLlm().getContextWindowTokens(),
                "totalTokensUsed", session.getTotalTokensUsed()
        ));
        return true;
    }

    /**
     * Avoids splitting in the middle of an assistant(tool_calls) -> tool(...) sequence.
     */
    private int findSafeSplitIndex(List<ChatMessage> history, int minStart) {
        int candidate = Math.max(minStart, history.size() - KEEP_RECENT_MESSAGES);
        while (candidate < history.size() && "tool".equals(history.get(candidate).getRole())) {
            candidate++;
        }
        if (candidate >= history.size() - 1) {
            candidate = Math.max(minStart, history.size() - KEEP_RECENT_MESSAGES);
            while (candidate > minStart && "tool".equals(history.get(candidate).getRole())) {
                candidate--;
            }
        }
        return candidate;
    }

    private String summarizeWithLlmOrFallback(
            List<ChatMessage> messages,
            List<PlanStep> plan,
            String model,
            CancellationToken cancel
    ) {
        StringBuilder transcript = new StringBuilder();
        if (plan != null && !plan.isEmpty()) {
            transcript.append("Plano atual:\n");
            for (PlanStep step : plan) {
                transcript.append("- [").append(step.getStatus()).append("] ").append(step.getTitle()).append("\n");
            }
            transcript.append("\n");
        }
        for (ChatMessage msg : messages) {
            String snippet = msg.getContent() == null ? "" : msg.getContent();
            if (snippet.length() > 800) {
                snippet = snippet.substring(0, 800) + "...";
            }
            if (msg.getImages() != null && !msg.getImages().isEmpty()) {
                snippet = (snippet.isBlank() ? "" : snippet + " ")
                        + "[" + msg.getImages().size() + " imagem(ns) anexada(s)]";
            }
            transcript.append(msg.getRole()).append(": ").append(snippet).append("\n");
        }

        if (model != null && !model.isBlank() && (cancel == null || !cancel.isCancelled())) {
            try {
                LlmRequest req = LlmRequest.builder()
                        .model(model)
                        .temperature(0.1)
                        .maxTokens(800)
                        .messages(List.of(
                                ChatMessage.system("Resuma o histórico de desenvolvimento abaixo de forma objetiva em até 12 tópicos, preservando arquivos alterados, decisões técnicas, erros pendentes e o estado do plano."),
                                ChatMessage.user(transcript.toString())
                        ))
                        .build();
                LlmResponse resp = llmClient.streamChat(req, LlmStreamListener.NO_OP, cancel);
                if (resp.getContent() != null && !resp.getContent().isBlank()) {
                    return resp.getContent().trim();
                }
            } catch (Exception e) {
                log.warn("LLM context compaction failed; using deterministic summary: {}", e.getMessage());
            }
        }

        String raw = transcript.toString();
        return raw.length() > 2400 ? raw.substring(0, 2400) + "\n... (truncado)" : raw;
    }
}
