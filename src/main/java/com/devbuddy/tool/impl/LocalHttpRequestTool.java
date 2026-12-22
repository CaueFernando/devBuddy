package com.devbuddy.tool.impl;

import com.devbuddy.tool.AgentTool;
import com.devbuddy.tool.ToolContext;
import com.devbuddy.tool.ToolResult;
import com.devbuddy.workspace.BrowserInspectionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Controlled smoke-testing HTTP client strictly restricted to loopback addresses
 * ({@code localhost}, {@code 127.0.0.1}, {@code ::1}).
 */
@Component
public class LocalHttpRequestTool implements AgentTool {

    private static final int MAX_BODY_CHARS = 6000;
    private static final Set<String> ALLOWED_METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE");

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    private final int protectedPort;

    public LocalHttpRequestTool() {
        this(8080);
    }

    @Autowired
    public LocalHttpRequestTool(@Value("${server.port:8080}") int serverPort) {
        this.protectedPort = serverPort > 0 ? serverPort : 8080;
    }

    @Override
    public String getName() {
        return "local_http_request";
    }

    @Override
    public String getDescription() {
        return "Executa uma requisição HTTP (GET, POST, PUT, PATCH, DELETE) exclusivamente contra servidores locais (localhost / 127.0.0.1 / ::1) para smoke tests de APIs REST, retornando status, latência, content-type e corpo.";
    }

    @Override
    public boolean isReadOnly() {
        return false;
    }

    @Override
    public boolean isCommandTool() {
        return false;
    }

    @Override
    public boolean isWebTool() {
        return false;
    }

    @Override
    public Map<String, Object> getParametersSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "url", Map.of(
                                "type", "string",
                                "description", "URL local alvo (ex.: http://localhost:8081/api/health)."
                        ),
                        "method", Map.of(
                                "type", "string",
                                "enum", List.of("GET", "POST", "PUT", "PATCH", "DELETE"),
                                "description", "Método HTTP (padrão GET)."
                        ),
                        "headers", Map.of(
                                "type", "object",
                                "description", "Headers HTTP opcionais em formato chave-valor."
                        ),
                        "body", Map.of(
                                "type", "string",
                                "description", "Corpo opcional da requisição (ex.: JSON)."
                        ),
                        "timeout_seconds", Map.of(
                                "type", "integer",
                                "description", "Timeout opcional em segundos (padrão 10, máx. 30)."
                        )
                ),
                "required", List.of("url")
        );
    }

    @Override
    public ToolResult execute(JsonNode arguments, ToolContext context) {
        String rawUrl = arguments.path("url").asString("").trim();
        if (rawUrl.isBlank()) {
            return ToolResult.error("Parâmetro obrigatório 'url' não informado.");
        }

        URI uri;
        try {
            uri = URI.create(rawUrl);
        } catch (Exception e) {
            return ToolResult.error("URL inválida: " + rawUrl);
        }

        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return ToolResult.error("Esquema inválido em local_http_request: '" + scheme + "'. Use http ou https.");
        }
        if (!BrowserInspectionService.isLoopbackHost(uri.getHost())) {
            return ToolResult.error("local_http_request permite apenas hosts locais (localhost / 127.0.0.1 / ::1). Host rejeitado: " + uri.getHost());
        }
        int port = uri.getPort() > 0 ? uri.getPort() : ("https".equals(scheme) ? 443 : 80);
        if (port == protectedPort) {
            return ToolResult.error(
                    "BLOQUEADO: a porta " + protectedPort
                            + " pertence ao próprio DevBuddy. Execute requisições HTTP contra a porta da aplicação alvo "
                            + "(ex.: http://localhost:" + (protectedPort + 1) + "/)."
            );
        }

        String method = arguments.path("method").asString("GET").trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_METHODS.contains(method)) {
            return ToolResult.error("Método HTTP não suportado: '" + method + "'. Use GET, POST, PUT, PATCH ou DELETE.");
        }

        int timeoutSeconds = Math.clamp(arguments.path("timeout_seconds").asInt(10), 1, 30);
        String body = arguments.hasNonNull("body") ? arguments.get("body").asString("") : "";

        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(Duration.ofSeconds(timeoutSeconds));

        boolean hasContentType = false;
        JsonNode headersNode = arguments.get("headers");
        if (headersNode != null && headersNode.isObject()) {
            for (var entry : headersNode.properties()) {
                String key = entry.getKey();
                if (key == null || key.isBlank()) {
                    continue;
                }
                if ("content-type".equalsIgnoreCase(key)) {
                    hasContentType = true;
                }
                reqBuilder.header(key, entry.getValue().asString(""));
            }
        }

        if ("GET".equals(method) || "DELETE".equals(method)) {
            reqBuilder.method(method, body.isEmpty()
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        } else {
            if (!hasContentType && body.trim().startsWith("{") || (!hasContentType && body.trim().startsWith("["))) {
                reqBuilder.header("Content-Type", "application/json");
            }
            reqBuilder.method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        }

        long startNanos = System.nanoTime();
        try {
            HttpResponse<String> response = httpClient.send(
                    reqBuilder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
            );
            long latencyMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
            String contentType = response.headers().firstValue("content-type").orElse("(não informado)");
            String respBody = response.body() == null ? "" : response.body();
            if (respBody.length() > MAX_BODY_CHARS) {
                respBody = respBody.substring(0, MAX_BODY_CHARS) + "\n... (corpo truncado em " + MAX_BODY_CHARS + " caracteres)";
            }

            String formatted = """
                    %s %s -> HTTP %d (%d ms)
                    Content-Type: %s
                    --- body ---
                    %s
                    """.formatted(
                    method,
                    uri,
                    response.statusCode(),
                    latencyMs,
                    contentType,
                    respBody.isBlank() ? "(corpo vazio)" : respBody
            ).trim();
            return response.statusCode() >= 400 ? ToolResult.error(formatted) : ToolResult.ok(formatted);
        } catch (Exception e) {
            return ToolResult.error("Falha na requisição local " + method + " " + uri + ": " + e.getMessage());
        }
    }
}
