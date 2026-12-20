package com.devbuddy.llm;

import com.devbuddy.agent.CancellationToken;
import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.llm.dto.ChatMessage;
import com.devbuddy.llm.dto.LlmRequest;
import com.devbuddy.llm.dto.LlmResponse;
import com.devbuddy.llm.dto.ModelInfo;
import com.devbuddy.llm.dto.TokenUsage;
import com.devbuddy.llm.dto.ToolCall;
import com.devbuddy.llm.dto.ToolSpec;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Streaming OpenAI-compatible HTTP client tuned for LM Studio, {@code llama-server}, and Ollama.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OpenAiCompatibleLlmClient implements LlmClient {

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final DevBuddyProperties properties;
    private final FallbackToolCallParser fallbackParser;

    @Override
    public List<ModelInfo> listModels() {
        String url = normalizedBaseUrl() + "/models";
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(properties.getLlm().getConnectTimeoutSeconds()))
                .GET();
        applyAuthHeader(builder);

        try {
            HttpResponse<String> response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new LlmClientException(
                        "Servidor LLM retornou HTTP " + response.statusCode() + " ao listar modelos: " + response.body(),
                        response.statusCode()
                );
            }

            JsonNode root = objectMapper.readTree(response.body());
            JsonNode data = root.get("data");
            List<ModelInfo> models = new ArrayList<>();
            if (data != null && data.isArray()) {
                for (JsonNode item : data) {
                    String id = item.path("id").asString("");
                    if (!id.isBlank()) {
                        models.add(ModelInfo.builder()
                                .id(id)
                                .ownedBy(item.path("owned_by").asString("local"))
                                .build());
                    }
                }
            }
            return models;
        } catch (ConnectException e) {
            throw new LlmClientException(
                    "Não foi possível conectar ao servidor LLM em " + properties.getLlm().getBaseUrl()
                            + ". Verifique se o Ollama / servidor LLM está ativo.",
                    e
            );
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new LlmClientException("Falha ao consultar modelos no servidor LLM: " + e.getMessage(), e);
        }
    }

    @Override
    public LlmResponse streamChat(
            LlmRequest request,
            LlmStreamListener listener,
            CancellationToken cancel,
            Set<String> knownToolNames
    ) {
        LlmStreamListener effectiveListener = listener != null ? listener : LlmStreamListener.NO_OP;
        CancellationToken effectiveCancel = cancel != null ? cancel : new CancellationToken();

        List<ToolSpec> tools = request.getTools() == null || request.getTools().isEmpty()
                ? null
                : request.getTools();
        String toolChoice = tools == null
                ? null
                : (request.getToolChoice() != null ? request.getToolChoice() : "auto");

        LlmRequest payload = LlmRequest.builder()
                .model(request.getModel())
                .messages(request.getMessages())
                .tools(tools)
                .toolChoice(toolChoice)
                .temperature(request.getTemperature())
                .topP(request.getTopP())
                .maxTokens(request.getMaxTokens())
                .stream(true)
                .streamOptions(request.getStreamOptions() != null
                        ? request.getStreamOptions()
                        : Map.of("include_usage", true))
                .baseUrlOverride(request.getBaseUrlOverride())
                .build();

        try {
            return executeStream(payload, effectiveListener, effectiveCancel, knownToolNames);
        } catch (LlmClientException ex) {
            if ((ex.getStatusCode() == 400 || ex.getStatusCode() == 422)
                    && payload.getStreamOptions() != null
                    && ex.getMessage() != null
                    && ex.getMessage().toLowerCase().contains("stream_options")) {
                log.warn("Server rejected stream_options; retrying without stream_options");
                payload.setStreamOptions(null);
                try {
                    return executeStream(payload, effectiveListener, effectiveCancel, knownToolNames);
                } catch (LlmClientException retryEx) {
                    ex = retryEx;
                }
            }
            if ((ex.getStatusCode() == 400 || ex.getStatusCode() == 422 || ex.getStatusCode() == 500)
                    && hasAnyImages(payload.getMessages())
                    && isUnsupportedImageError(ex)) {
                log.warn("Model rejected image inputs (text-only model); retrying without images.");
                payload.setMessages(stripImagesFromMessages(payload.getMessages()));
                LlmResponse retried = executeStream(payload, effectiveListener, effectiveCancel, knownToolNames);
                retried.setImagesStripped(true);
                return retried;
            }
            throw ex;
        }
    }

    static boolean isUnsupportedImageError(LlmClientException ex) {
        if (ex == null || ex.getMessage() == null) {
            return false;
        }
        String lower = ex.getMessage().toLowerCase();
        boolean mentionsVision = lower.contains("image") || lower.contains("vision") || lower.contains("multimodal");
        boolean mentionsRejection = lower.contains("does not support")
                || lower.contains("not support")
                || lower.contains("unsupported")
                || lower.contains("missing data")
                || lower.contains("cannot")
                || lower.contains("invalid")
                || lower.contains("failed to process")
                || lower.contains("unable to");
        return mentionsVision && mentionsRejection;
    }

    private static boolean hasAnyImages(List<ChatMessage> messages) {
        if (messages == null) {
            return false;
        }
        for (ChatMessage msg : messages) {
            if (msg != null && msg.getImages() != null && !msg.getImages().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static List<ChatMessage> stripImagesFromMessages(List<ChatMessage> messages) {
        String note = "\n\n[Nota: imagens anexadas foram omitidas porque este modelo é somente texto; siga a descrição do Orquestrador/prompt.]";
        List<ChatMessage> stripped = new ArrayList<>(messages.size());
        for (ChatMessage msg : messages) {
            if (msg == null || msg.getImages() == null || msg.getImages().isEmpty()) {
                stripped.add(msg);
                continue;
            }
            String content = msg.getContent() == null ? "" : msg.getContent();
            if (!content.contains("imagens anexadas foram omitidas")) {
                content = content + note;
            }
            stripped.add(ChatMessage.builder()
                    .role(msg.getRole())
                    .content(content)
                    .toolCallId(msg.getToolCallId())
                    .name(msg.getName())
                    .toolCalls(msg.getToolCalls())
                    .build());
        }
        return stripped;
    }

    private LlmResponse executeStream(
            LlmRequest payload,
            LlmStreamListener listener,
            CancellationToken cancel,
            Set<String> knownToolNames
    ) {
        cancel.throwIfCancelled();

        String baseUrl = normalizedBaseUrl(payload.getBaseUrlOverride());
        String url = baseUrl + "/chat/completions";
        String bodyJson = serializeOpenAiPayload(payload);

        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(properties.getLlm().getRequestTimeoutSeconds()))
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(bodyJson, StandardCharsets.UTF_8));
        applyAuthHeader(reqBuilder);

        HttpResponse<InputStream> response;
        try {
            response = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofInputStream());
        } catch (ConnectException e) {
            throw new LlmClientException(
                    "Conexão recusada em " + baseUrl
                            + ". Verifique se o Ollama / servidor LLM está ativo e com o modelo disponível.",
                    e
            );
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            cancel.throwIfCancelled();
            throw new LlmClientException("Erro de comunicação com o servidor LLM: " + e.getMessage(), e);
        }

        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            String errorBody = readAllQuietly(response.body());
            throw new LlmClientException(
                    "Servidor LLM retornou HTTP " + response.statusCode() + ": " + errorBody,
                    response.statusCode()
            );
        }

        StringBuilder contentBuilder = new StringBuilder();
        StringBuilder reasoningBuilder = new StringBuilder();
        Map<Integer, ToolCallAccumulator> toolAccumulators = new TreeMap<>();
        String finishReason = null;
        TokenUsage usage = null;
        int lastReasoningCheckLen = 0;
        int lastContentCheckLen = 0;
        boolean loopDetected = false;

        try (InputStream stream = response.body();
             BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            cancel.onCancel(() -> closeQuietly(stream));

            String line;
            while ((line = reader.readLine()) != null) {
                cancel.throwIfCancelled();
                if (line.isBlank() || line.startsWith(":")) {
                    continue;
                }
                if (!line.startsWith("data:")) {
                    continue;
                }

                String data = line.substring(5).trim();
                if ("[DONE]".equals(data)) {
                    break;
                }

                JsonNode chunk;
                try {
                    chunk = objectMapper.readTree(data);
                } catch (JacksonException parseEx) {
                    log.debug("Ignoring non-JSON SSE chunk: {}", data);
                    continue;
                }

                if (chunk.hasNonNull("usage")) {
                    usage = objectMapper.treeToValue(chunk.get("usage"), TokenUsage.class);
                }

                JsonNode choices = chunk.get("choices");
                if (choices == null || !choices.isArray() || choices.isEmpty()) {
                    continue;
                }

                JsonNode choice = choices.get(0);
                if (choice.hasNonNull("finish_reason")) {
                    String fr = choice.get("finish_reason").asString("");
                    if (!fr.isEmpty()) {
                        finishReason = fr;
                    }
                }

                JsonNode delta = choice.get("delta");
                if (delta == null || delta.isNull()) {
                    continue;
                }

                String reasoningDelta = extractTextField(delta, "reasoning_content");
                if (reasoningDelta == null) {
                    reasoningDelta = extractTextField(delta, "reasoning");
                }
                if (reasoningDelta != null && !reasoningDelta.isEmpty()) {
                    reasoningBuilder.append(reasoningDelta);
                    listener.onReasoningDelta(reasoningDelta);
                    if (reasoningBuilder.length() >= 240
                            && (reasoningDelta.indexOf('\n') >= 0
                            || reasoningBuilder.length() - lastReasoningCheckLen >= 120)) {
                        lastReasoningCheckLen = reasoningBuilder.length();
                        if (hasRepetitionLoop(reasoningBuilder.toString())) {
                            log.warn("Repetition loop detected in reasoning stream; aborting stream early for recovery.");
                            finishReason = "repetition_loop";
                            loopDetected = true;
                            closeQuietly(stream);
                            break;
                        }
                    }
                }

                String contentDelta = extractTextField(delta, "content");
                if (contentDelta != null && !contentDelta.isEmpty()) {
                    contentBuilder.append(contentDelta);
                    listener.onContentDelta(contentDelta);
                    if (contentBuilder.length() >= 240
                            && (contentDelta.indexOf('\n') >= 0
                            || contentBuilder.length() - lastContentCheckLen >= 120)) {
                        lastContentCheckLen = contentBuilder.length();
                        if (hasRepetitionLoop(contentBuilder.toString())) {
                            log.warn("Repetition loop detected in content stream; aborting stream early for recovery.");
                            finishReason = "repetition_loop";
                            loopDetected = true;
                            closeQuietly(stream);
                            break;
                        }
                    }
                }

                JsonNode toolCallsDelta = delta.get("tool_calls");
                if (toolCallsDelta != null && toolCallsDelta.isArray()) {
                    for (JsonNode tcNode : toolCallsDelta) {
                        int index = tcNode.path("index").asInt(0);
                        ToolCallAccumulator acc = toolAccumulators.computeIfAbsent(
                                index, ignored -> new ToolCallAccumulator(index));

                        if (tcNode.hasNonNull("id")) {
                            String id = tcNode.get("id").asString("");
                            if (!id.isEmpty()) {
                                acc.id = id;
                            }
                        }
                        if (tcNode.hasNonNull("type")) {
                            String type = tcNode.get("type").asString("");
                            if (!type.isEmpty()) {
                                acc.type = type;
                            }
                        }
                        JsonNode fnNode = tcNode.get("function");
                        if (fnNode != null && !fnNode.isNull()) {
                            if (fnNode.hasNonNull("name")) {
                                String namePart = fnNode.get("name").asString("");
                                if (!namePart.isEmpty()) {
                                    acc.name.append(namePart);
                                    if (!acc.notifiedStart && !acc.name.isEmpty()) {
                                        acc.notifiedStart = true;
                                        listener.onToolCallStarted(acc.resolvedId(), acc.name.toString());
                                    }
                                }
                            }
                            if (fnNode.hasNonNull("arguments")) {
                                acc.arguments.append(fnNode.get("arguments").asString(""));
                                if (acc.arguments.length() >= 800
                                        && acc.arguments.length() - acc.lastCheckLen >= 200) {
                                    acc.lastCheckLen = acc.arguments.length();
                                    if (hasRepetitionLoop(acc.arguments.toString(), 6, 400)) {
                                        log.warn("Repetition loop detected in tool_call arguments stream; aborting stream early for recovery.");
                                        finishReason = "repetition_loop";
                                        loopDetected = true;
                                        toolAccumulators.clear();
                                        closeQuietly(stream);
                                        break;
                                    }
                                }
                            }
                        }
                    }
                    if (loopDetected) {
                        break;
                    }
                }
            }
        } catch (IOException e) {
            if (!loopDetected) {
                cancel.throwIfCancelled();
                throw new LlmClientException("Interrupção durante streaming do servidor LLM: " + e.getMessage(), e);
            }
        }

        if (loopDetected) {
            return LlmResponse.builder()
                    .content(contentBuilder.toString().trim())
                    .reasoning(reasoningBuilder.toString().trim())
                    .toolCalls(List.of())
                    .fallbackToolCalls(false)
                    .finishReason("repetition_loop")
                    .usage(usage)
                    .build();
        }

        List<ToolCall> nativeToolCalls = new ArrayList<>();
        for (ToolCallAccumulator acc : toolAccumulators.values()) {
            nativeToolCalls.add(acc.toToolCall());
        }

        FallbackToolCallParser.ParsedOutput parsed = fallbackParser.parse(
                contentBuilder.toString(),
                reasoningBuilder.toString(),
                nativeToolCalls,
                knownToolNames
        );

        boolean usedFallback = nativeToolCalls.isEmpty() && !parsed.toolCalls().isEmpty();

        return LlmResponse.builder()
                .content(parsed.content())
                .reasoning(parsed.reasoning())
                .toolCalls(parsed.toolCalls())
                .fallbackToolCalls(usedFallback)
                .finishReason(finishReason)
                .usage(usage)
                .build();
    }

    private String serializeOpenAiPayload(LlmRequest payload) {
        Map<String, Object> wire = new LinkedHashMap<>();
        if (payload.getModel() != null) {
            wire.put("model", payload.getModel());
        }
        List<Map<String, Object>> wireMessages = new ArrayList<>();
        if (payload.getMessages() != null) {
            for (ChatMessage msg : payload.getMessages()) {
                wireMessages.add(toWireMessage(msg));
            }
        }
        wire.put("messages", wireMessages);
        if (payload.getTools() != null) {
            wire.put("tools", payload.getTools());
        }
        if (payload.getToolChoice() != null) {
            wire.put("tool_choice", payload.getToolChoice());
        }
        if (payload.getTemperature() != null) {
            wire.put("temperature", payload.getTemperature());
        }
        if (payload.getTopP() != null) {
            wire.put("top_p", payload.getTopP());
        }
        if (payload.getMaxTokens() != null) {
            wire.put("max_tokens", payload.getMaxTokens());
        }
        wire.put("stream", payload.isStream());
        if (payload.getStreamOptions() != null) {
            wire.put("stream_options", payload.getStreamOptions());
        }
        return objectMapper.writeValueAsString(wire);
    }

    private Map<String, Object> toWireMessage(ChatMessage msg) {
        Map<String, Object> wire = new LinkedHashMap<>();
        wire.put("role", msg.getRole());

        boolean hasImages = msg.getImages() != null && !msg.getImages().isEmpty();
        if (hasImages) {
            List<Map<String, Object>> parts = new ArrayList<>();
            if (msg.getContent() != null && !msg.getContent().isBlank()) {
                parts.add(Map.of("type", "text", "text", msg.getContent()));
            }
            for (String imageDataUrl : msg.getImages()) {
                if (imageDataUrl != null && !imageDataUrl.isBlank()) {
                    parts.add(Map.of(
                            "type", "image_url",
                            "image_url", Map.of("url", imageDataUrl)
                    ));
                }
            }
            wire.put("content", parts);
        } else if (msg.getContent() != null) {
            wire.put("content", msg.getContent());
        }

        if (msg.getToolCallId() != null) {
            wire.put("tool_call_id", msg.getToolCallId());
        }
        if (msg.getName() != null) {
            wire.put("name", msg.getName());
        }
        if (msg.getToolCalls() != null && !msg.getToolCalls().isEmpty()) {
            List<ToolCall> sanitizedCalls = new ArrayList<>(msg.getToolCalls().size());
            for (ToolCall tc : msg.getToolCalls()) {
                if (tc == null) {
                    continue;
                }
                ToolCall.FunctionCall fn = tc.getFunction();
                ToolCall.FunctionCall safeFn = fn == null
                        ? null
                        : ToolCall.FunctionCall.builder()
                                .name(fn.getName())
                                .arguments(sanitizeToolCallArgumentsForWire(fn.getArguments()))
                                .build();
                sanitizedCalls.add(ToolCall.builder()
                        .id(tc.getId())
                        .type(tc.getType())
                        .function(safeFn)
                        .build());
            }
            wire.put("tool_calls", sanitizedCalls);
        }
        return wire;
    }

    private String sanitizeToolCallArgumentsForWire(String rawArgs) {
        if (rawArgs == null || rawArgs.isBlank()) {
            return "{}";
        }
        try {
            JsonNode node = objectMapper.readTree(rawArgs);
            if (node != null && node.isObject()) {
                return rawArgs;
            }
        } catch (JacksonException ignored) {
            // Try local LLM JSON sanitization below.
        }
        String sanitized = fallbackParser.sanitizeLocalLlmJson(rawArgs);
        if (!sanitized.isBlank()) {
            try {
                JsonNode node = objectMapper.readTree(sanitized);
                if (node != null && node.isObject()) {
                    return sanitized;
                }
            } catch (JacksonException ignored) {
                // Fall back to empty JSON object so Ollama template rendering does not fail with HTTP 500.
            }
        }
        return "{}";
    }

    /**
     * Detects severe degenerate repetition loops common in quantized thinking models
     * (e.g. repeating a 1-4 line reasoning block, log banners such as {@code [INFO] ----...},
     * or arbitrary periodic substrings/character spam at the tail of the stream).
     */
    static boolean hasRepetitionLoop(String text) {
        return hasRepetitionLoop(text, 4, 240);
    }

    static boolean hasRepetitionLoop(String text, int minRepeats, int minSpamChars) {
        if (text == null || text.length() < Math.min(minSpamChars, 240)) {
            return false;
        }

        // 1) Check repeating non-blank line cycles (period 1..4 repeated minRepeats times).
        // Test both startIdx=0 (complete trailing line) and startIdx=1 (skip partial trailing line
        // when the stream breaks mid-line, e.g. "\n[INFO] " or "\n[INFO] ----").
        int maxLinesToInspect = minRepeats * 4 + 2;
        String[] rawLines = text.split("\\r?\\n");
        List<String> nonBlank = new ArrayList<>(maxLinesToInspect);
        for (int i = rawLines.length - 1; i >= 0 && nonBlank.size() < maxLinesToInspect; i--) {
            String trimmed = rawLines[i].trim();
            if (!trimmed.isEmpty()) {
                nonBlank.add(trimmed);
            }
        }
        int lineCount = nonBlank.size();
        for (int startIdx = 0; startIdx <= 1; startIdx++) {
            for (int period = 1; period <= 4; period++) {
                int required = startIdx + period * minRepeats;
                if (lineCount < required) {
                    continue;
                }
                int cycleChars = 0;
                for (int offset = 0; offset < period; offset++) {
                    cycleChars += nonBlank.get(startIdx + offset).length();
                }
                if (cycleChars < 18) {
                    continue;
                }
                boolean matches = true;
                for (int rep = 1; rep < minRepeats && matches; rep++) {
                    for (int offset = 0; offset < period; offset++) {
                        if (!nonBlank.get(startIdx + offset).equals(nonBlank.get(startIdx + rep * period + offset))) {
                            matches = false;
                            break;
                        }
                    }
                }
                if (matches) {
                    return true;
                }
            }
        }

        // 2) General trailing periodic substring detector (any period 16..200, phase-invariant).
        int tailStart = Math.max(0, text.length() - 1400);
        String tail = text.substring(tailStart);
        int tailLen = tail.length();
        int maxPeriod = Math.min(200, tailLen / minRepeats);
        for (int period = 16; period <= maxPeriod; period++) {
            if (tail.charAt(tailLen - 1) != tail.charAt(tailLen - 1 - period)) {
                continue;
            }
            boolean matches = true;
            for (int rep = 1; rep < minRepeats; rep++) {
                if (!tail.regionMatches(tailLen - (rep + 1) * period, tail, tailLen - period, period)) {
                    matches = false;
                    break;
                }
            }
            if (matches) {
                String unit = tail.substring(tailLen - period);
                if (!unit.isBlank() && countDistinctNonWhitespace(unit) >= 3) {
                    return true;
                }
            }
        }

        // 3) Long single-char / tiny-pattern spam detector (period 1..15 covering >= minSpamChars consecutive chars).
        if (tailLen >= minSpamChars) {
            int checkStart = tailLen - minSpamChars;
            for (int period = 1; period <= 15; period++) {
                if (tail.charAt(tailLen - 1) != tail.charAt(tailLen - 1 - period)) {
                    continue;
                }
                boolean matches = true;
                boolean hasNonWhitespace = false;
                for (int i = checkStart; i < tailLen - period; i++) {
                    char c = tail.charAt(i);
                    if (c != tail.charAt(i + period)) {
                        matches = false;
                        break;
                    }
                    if (!Character.isWhitespace(c)) {
                        hasNonWhitespace = true;
                    }
                }
                if (matches && hasNonWhitespace) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int countDistinctNonWhitespace(String s) {
        java.util.Set<Character> seen = new java.util.HashSet<>();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isWhitespace(c)) {
                seen.add(c);
                if (seen.size() >= 3) {
                    return seen.size();
                }
            }
        }
        return seen.size();
    }

    private String extractTextField(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        return value.asString(null);
    }

    private void applyAuthHeader(HttpRequest.Builder builder) {
        String apiKey = properties.getLlm().getApiKey();
        if (apiKey != null && !apiKey.isBlank()) {
            builder.header("Authorization", "Bearer " + apiKey.trim());
        }
    }

    private String normalizedBaseUrl() {
        return normalizedBaseUrl(null);
    }

    private String normalizedBaseUrl(String override) {
        String base = (override != null && !override.isBlank())
                ? override.trim()
                : properties.getLlm().getBaseUrl();
        if (base == null || base.isBlank()) {
            return "http://localhost:11434/v1";
        }
        return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }

    private static String readAllQuietly(InputStream is) {
        if (is == null) {
            return "";
        }
        try (is) {
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private static void closeQuietly(InputStream is) {
        if (is != null) {
            try {
                is.close();
            } catch (IOException ignored) {
                // Best-effort close on cancel.
            }
        }
    }

    private static class ToolCallAccumulator {
        private final int index;
        private String id;
        private String type = "function";
        private final StringBuilder name = new StringBuilder();
        private final StringBuilder arguments = new StringBuilder();
        private boolean notifiedStart;
        private int lastCheckLen;

        private ToolCallAccumulator(int index) {
            this.index = index;
        }

        private String resolvedId() {
            return (id != null && !id.isBlank()) ? id : "call_" + index;
        }

        private ToolCall toToolCall() {
            String args = arguments.toString().trim();
            if (args.isEmpty()) {
                args = "{}";
            }
            return ToolCall.builder()
                    .id(resolvedId())
                    .type(type)
                    .function(ToolCall.FunctionCall.builder()
                            .name(name.toString().trim())
                            .arguments(args)
                            .build())
                    .build();
        }
    }
}
