package com.devbuddy.llm;

import com.devbuddy.agent.CancellationToken;
import com.devbuddy.config.DevBuddyProperties;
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
                            + ". Verifique se o Local Server do LM Studio está ativo.",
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
                return executeStream(payload, effectiveListener, effectiveCancel, knownToolNames);
            }
            throw ex;
        }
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
        String bodyJson = objectMapper.writeValueAsString(payload);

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
                            + ". Inicie o Local Server no LM Studio e carregue um modelo.",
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
                }

                String contentDelta = extractTextField(delta, "content");
                if (contentDelta != null && !contentDelta.isEmpty()) {
                    contentBuilder.append(contentDelta);
                    listener.onContentDelta(contentDelta);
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
                            }
                        }
                    }
                }
            }
        } catch (IOException e) {
            cancel.throwIfCancelled();
            throw new LlmClientException("Interrupção durante streaming do servidor LLM: " + e.getMessage(), e);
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
            return "http://localhost:1234/v1";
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
