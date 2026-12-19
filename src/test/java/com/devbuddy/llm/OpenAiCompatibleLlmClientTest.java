package com.devbuddy.llm;

import com.devbuddy.agent.CancellationToken;
import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.llm.dto.ChatMessage;
import com.devbuddy.llm.dto.LlmRequest;
import com.devbuddy.llm.dto.LlmResponse;
import com.devbuddy.llm.dto.ToolCall;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class OpenAiCompatibleLlmClientTest {

    private HttpServer server;
    private int port;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        port = server.getAddress().getPort();
        server.start();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void serializesImagesAsOpenAiVisionContentArrayWithoutImagesField() {
        AtomicReference<String> capturedBody = new AtomicReference<>();
        server.createContext("/v1/chat/completions", exchange -> {
            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String sse = """
                    data: {"choices":[{"delta":{"content":"OK"},"finish_reason":null}]}

                    data: {"choices":[{"delta":{},"finish_reason":"stop"}]}

                    data: [DONE]

                    """;
            byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });

        DevBuddyProperties props = new DevBuddyProperties();
        props.getLlm().setBaseUrl("http://127.0.0.1:" + port + "/v1");
        ObjectMapper mapper = new ObjectMapper();
        OpenAiCompatibleLlmClient client = new OpenAiCompatibleLlmClient(
                HttpClient.newHttpClient(),
                mapper,
                props,
                new FallbackToolCallParser(mapper)
        );

        LlmRequest req = LlmRequest.builder()
                .model("gemma-4-26b-a4b-it")
                .temperature(0.85)
                .topP(0.95)
                .messages(List.of(
                        ChatMessage.system("Sys"),
                        ChatMessage.userWithImages("Analise o layout", List.of("data:image/png;base64,iVBORw0KGgo="))
                ))
                .stream(true)
                .build();

        LlmResponse resp = client.streamChat(req, LlmStreamListener.NO_OP, new CancellationToken(), Set.of());
        assertThat(resp.getContent()).isEqualTo("OK");

        JsonNode sent = mapper.readTree(capturedBody.get());
        assertThat(sent.path("temperature").asDouble()).isEqualTo(0.85);
        assertThat(sent.path("top_p").asDouble()).isEqualTo(0.95);
        JsonNode sysMsg = sent.get("messages").get(0);
        assertThat(sysMsg.get("content").isString()).isTrue();
        assertThat(sysMsg.has("images")).isFalse();

        JsonNode userMsg = sent.get("messages").get(1);
        assertThat(userMsg.has("images")).isFalse();
        assertThat(userMsg.get("content").isArray()).isTrue();
        assertThat(userMsg.get("content")).hasSize(2);
        assertThat(userMsg.get("content").get(0).path("type").asString()).isEqualTo("text");
        assertThat(userMsg.get("content").get(0).path("text").asString()).isEqualTo("Analise o layout");
        assertThat(userMsg.get("content").get(1).path("type").asString()).isEqualTo("image_url");
        assertThat(userMsg.get("content").get(1).path("image_url").path("url").asString())
                .isEqualTo("data:image/png;base64,iVBORw0KGgo=");
    }

    @Test
    void detectsDegenerateAlternatingRepetitionLoopAndIgnoresNormalCode() {
        String gemmaLoop = """
                Let's do the fix.
                *Wait, I'll check the `RomService.java`.* It looks okay.
                Let's do the fix.
                *Wait, I'll check the `RomController.java`.* It's fine.
                """.repeat(5);
        assertThat(OpenAiCompatibleLlmClient.hasRepetitionLoop(gemmaLoop)).isTrue();

        String normalJavaCode = """
                package com.example.demo;

                import org.springframework.web.bind.annotation.GetMapping;
                import org.springframework.web.bind.annotation.RestController;
                import java.util.List;

                @RestController
                public class DemoController {
                    @GetMapping("/items")
                    public List<String> items() {
                        return List.of("alpha", "beta", "gamma", "delta");
                    }
                    @GetMapping("/health")
                    public String health() {
                        return "ok";
                    }
                    @GetMapping("/version")
                    public String version() {
                        return "1.0.0";
                    }
                }
                """;
        assertThat(OpenAiCompatibleLlmClient.hasRepetitionLoop(normalJavaCode)).isFalse();
    }

    @Test
    void abortsSseStreamWithRepetitionLoopFinishReason() {
        server.createContext("/v1/chat/completions", exchange -> {
            StringBuilder sse = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                sse.append("data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"Let's do the fix.\\n*Wait, I'll check the RomService.java.* It looks okay.\\n\"}}]}\n\n");
            }
            sse.append("data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n");
            sse.append("data: [DONE]\n\n");
            byte[] bytes = sse.toString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });

        DevBuddyProperties props = new DevBuddyProperties();
        props.getLlm().setBaseUrl("http://127.0.0.1:" + port + "/v1");
        ObjectMapper mapper = new ObjectMapper();
        OpenAiCompatibleLlmClient client = new OpenAiCompatibleLlmClient(
                HttpClient.newHttpClient(),
                mapper,
                props,
                new FallbackToolCallParser(mapper)
        );

        LlmRequest req = LlmRequest.builder()
                .model("devbuddy-coder-128k:latest")
                .messages(List.of(ChatMessage.user("Fix it")))
                .stream(true)
                .build();

        LlmResponse resp = client.streamChat(req, LlmStreamListener.NO_OP, new CancellationToken(), Set.of());
        assertThat(resp.getFinishReason()).isEqualTo("repetition_loop");
    }

    @Test
    void sanitizesMalformedToolCallArgumentsInHistoryBeforeSending() {
        AtomicReference<String> capturedBody = new AtomicReference<>();
        server.createContext("/v1/chat/completions", exchange -> {
            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String sse = """
                    data: {"choices":[{"delta":{"content":"OK"},"finish_reason":null}]}

                    data: {"choices":[{"delta":{},"finish_reason":"stop"}]}

                    data: [DONE]

                    """;
            byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });

        DevBuddyProperties props = new DevBuddyProperties();
        props.getLlm().setBaseUrl("http://127.0.0.1:" + port + "/v1");
        ObjectMapper mapper = new ObjectMapper();
        OpenAiCompatibleLlmClient client = new OpenAiCompatibleLlmClient(
                HttpClient.newHttpClient(),
                mapper,
                props,
                new FallbackToolCallParser(mapper)
        );

        ToolCall repairableCall = ToolCall.builder()
                .id("call_1")
                .type("function")
                .function(ToolCall.FunctionCall.builder()
                        .name("read_file")
                        .arguments("{\"path\":\"a.txt\",}")
                        .build())
                .build();
        ToolCall brokenCall = ToolCall.builder()
                .id("call_2")
                .type("function")
                .function(ToolCall.FunctionCall.builder()
                        .name("edit_file")
                        .arguments("{invalid-json")
                        .build())
                .build();

        LlmRequest req = LlmRequest.builder()
                .model("devbuddy-coder-128k:latest")
                .messages(List.of(
                        ChatMessage.user("Leia a.txt"),
                        ChatMessage.assistantWithTools("", List.of(repairableCall, brokenCall)),
                        ChatMessage.tool("call_1", "read_file", "conteudo"),
                        ChatMessage.tool("call_2", "edit_file", "ERRO: JSON inválido")
                ))
                .stream(true)
                .build();

        client.streamChat(req, LlmStreamListener.NO_OP, new CancellationToken(), Set.of("read_file", "edit_file"));

        JsonNode sent = mapper.readTree(capturedBody.get());
        JsonNode sentToolCalls = sent.get("messages").get(1).get("tool_calls");
        assertThat(sentToolCalls).hasSize(2);
        assertThat(sentToolCalls.get(0).path("function").path("arguments").asString())
                .isEqualTo("{\"path\":\"a.txt\"}");
        assertThat(sentToolCalls.get(1).path("function").path("arguments").asString())
                .isEqualTo("{}");

        // Original in-memory ToolCall objects must not be mutated.
        assertThat(repairableCall.getFunction().getArguments()).isEqualTo("{\"path\":\"a.txt\",}");
        assertThat(brokenCall.getFunction().getArguments()).isEqualTo("{invalid-json");
    }

    @Test
    void detectsMavenInfoDashLoopWithPartialTrailingLineAndAllowsNormalHorizontalRule() {
        String bannerLine = "[INFO] ------------------------------------------------------------------------\n";
        assertThat(OpenAiCompatibleLlmClient.hasRepetitionLoop(
                bannerLine.repeat(4) + "[INFO] --------------------------------"
        )).isTrue();
        assertThat(OpenAiCompatibleLlmClient.hasRepetitionLoop(
                bannerLine.repeat(4) + "[INFO]"
        )).isTrue();
        assertThat(OpenAiCompatibleLlmClient.hasRepetitionLoop("-".repeat(260))).isTrue();

        String normalDivider = "// " + "-".repeat(80) + "\npublic class Foo {\n    public void bar() {}\n}\n";
        assertThat(OpenAiCompatibleLlmClient.hasRepetitionLoop(normalDivider)).isFalse();
        assertThat(OpenAiCompatibleLlmClient.hasRepetitionLoop(" ".repeat(260))).isFalse();
    }

    @Test
    void abortsSseStreamWhenMavenBannerRepeatsWithPartialNewlineTokens() {
        server.createContext("/v1/chat/completions", exchange -> {
            StringBuilder sse = new StringBuilder();
            for (int i = 0; i < 12; i++) {
                sse.append("data: {\"choices\":[{\"delta\":{\"content\":\"\\n[INFO] \"}}]}\n\n");
                sse.append("data: {\"choices\":[{\"delta\":{\"content\":\"------------------------------------------------------------------------\"}}]}\n\n");
            }
            sse.append("data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n");
            sse.append("data: [DONE]\n\n");
            byte[] bytes = sse.toString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });

        DevBuddyProperties props = new DevBuddyProperties();
        props.getLlm().setBaseUrl("http://127.0.0.1:" + port + "/v1");
        ObjectMapper mapper = new ObjectMapper();
        OpenAiCompatibleLlmClient client = new OpenAiCompatibleLlmClient(
                HttpClient.newHttpClient(),
                mapper,
                props,
                new FallbackToolCallParser(mapper)
        );

        LlmRequest req = LlmRequest.builder()
                .model("devbuddy-coder-128k:latest")
                .messages(List.of(ChatMessage.user("Run maven")))
                .stream(true)
                .build();

        LlmResponse resp = client.streamChat(req, LlmStreamListener.NO_OP, new CancellationToken(), Set.of());
        assertThat(resp.getFinishReason()).isEqualTo("repetition_loop");
        assertThat(resp.getToolCalls()).isEmpty();
    }

    @Test
    void retriesWithoutImagesWhenTextOnlyModelRejectsVisionInput() {
        java.util.List<String> capturedBodies = new java.util.ArrayList<>();
        server.createContext("/v1/chat/completions", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            capturedBodies.add(body);
            if (capturedBodies.size() == 1) {
                byte[] err = "{\"error\":{\"message\":\"model does not support images\"}}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(400, err.length);
                exchange.getResponseBody().write(err);
                exchange.close();
                return;
            }
            String sse = """
                    data: {"choices":[{"delta":{"content":"OK"},"finish_reason":null}]}

                    data: {"choices":[{"delta":{},"finish_reason":"stop"}]}

                    data: [DONE]

                    """;
            byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });

        DevBuddyProperties props = new DevBuddyProperties();
        props.getLlm().setBaseUrl("http://127.0.0.1:" + port + "/v1");
        ObjectMapper mapper = new ObjectMapper();
        OpenAiCompatibleLlmClient client = new OpenAiCompatibleLlmClient(
                HttpClient.newHttpClient(),
                mapper,
                props,
                new FallbackToolCallParser(mapper)
        );

        ChatMessage originalUserMsg = ChatMessage.userWithImages(
                "Implemente a tela",
                List.of("data:image/png;base64,iVBORw0KGgo=")
        );
        LlmRequest req = LlmRequest.builder()
                .model("qwen3-coder:30b")
                .messages(List.of(originalUserMsg))
                .stream(true)
                .build();

        LlmResponse resp = client.streamChat(req, LlmStreamListener.NO_OP, new CancellationToken(), Set.of());
        assertThat(resp.getContent()).isEqualTo("OK");
        assertThat(capturedBodies).hasSize(2);

        JsonNode secondPayload = mapper.readTree(capturedBodies.get(1));
        JsonNode secondUserContent = secondPayload.get("messages").get(0).get("content");
        assertThat(secondUserContent.isString()).isTrue();
        assertThat(secondUserContent.asString()).contains("Implemente a tela")
                .contains("imagens anexadas foram omitidas");
        assertThat(capturedBodies.get(1)).doesNotContain("image_url");

        // Original ChatMessage must not be mutated.
        assertThat(originalUserMsg.getImages()).hasSize(1);
    }
}
