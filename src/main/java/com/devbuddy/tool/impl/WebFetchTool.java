package com.devbuddy.tool.impl;

import com.devbuddy.tool.AgentTool;
import com.devbuddy.tool.ToolContext;
import com.devbuddy.tool.ToolResult;
import com.devbuddy.workspace.WebResearchService;
import com.devbuddy.workspace.WebResearchService.FetchOutcome;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

/**
 * Fetches a public HTTP/HTTPS page, strips boilerplate HTML/scripts, and returns bounded readable text.
 */
@Component
@RequiredArgsConstructor
public class WebFetchTool implements AgentTool {

    private final WebResearchService webResearchService;

    @Override
    public String getName() {
        return "web_fetch";
    }

    @Override
    public String getDescription() {
        return "Baixa uma URL pública http/https (ex.: documentação oficial ou página de API) e retorna o texto limpo sem HTML/scripts, truncado para caber no contexto.";
    }

    @Override
    public boolean isReadOnly() {
        return true;
    }

    @Override
    public boolean isWebTool() {
        return true;
    }

    @Override
    public Map<String, Object> getParametersSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "url", Map.of(
                                "type", "string",
                                "description", "URL pública completa (http:// ou https://)."
                        ),
                        "max_chars", Map.of(
                                "type", "integer",
                                "description", "Limite opcional de caracteres retornados."
                        )
                ),
                "required", List.of("url")
        );
    }

    @Override
    public ToolResult execute(JsonNode arguments, ToolContext context) {
        if (context.getSession() != null && !context.getSession().isWebAccessEnabled()) {
            return ToolResult.error("Acesso à Web está desativado nesta sessão.");
        }
        String url = arguments.path("url").asString("").trim();
        if (url.isEmpty()) {
            return ToolResult.error("Parâmetro obrigatório 'url' não informado.");
        }
        int maxChars = arguments.path("max_chars").asInt(0);

        try {
            FetchOutcome outcome = webResearchService.fetch(url, maxChars);
            StringBuilder sb = new StringBuilder();
            sb.append("URL: ").append(outcome.finalUrl()).append("\n");
            if (!outcome.title().isBlank()) {
                sb.append("Título: ").append(outcome.title()).append("\n");
            }
            sb.append("Status: ").append(outcome.statusCode()).append("\n\n");
            sb.append(outcome.text());
            if (outcome.truncated()) {
                sb.append("\n\n... (conteúdo truncado para preservar a janela de contexto)");
            }
            return ToolResult.ok(sb.toString().trim());
        } catch (Exception e) {
            return ToolResult.error("Falha ao consultar URL: " + e.getMessage());
        }
    }
}
