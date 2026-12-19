package com.devbuddy.tool.impl;

import com.devbuddy.tool.AgentTool;
import com.devbuddy.tool.ToolContext;
import com.devbuddy.tool.ToolResult;
import com.devbuddy.workspace.WebResearchService;
import com.devbuddy.workspace.WebResearchService.SearchHit;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

/**
 * Performs a lightweight web search and returns concise titled results for grounding local models.
 */
@Component
@RequiredArgsConstructor
public class WebSearchTool implements AgentTool {

    private final WebResearchService webResearchService;

    @Override
    public String getName() {
        return "web_search";
    }

    @Override
    public String getDescription() {
        return "Pesquisa na web (documentação oficial, versões de bibliotecas, erros, exemplos de APIs front-end/back-end). Retorna uma lista enxuta de títulos, URLs e resumos.";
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
                        "query", Map.of(
                                "type", "string",
                                "description", "Consulta objetiva de pesquisa (ex.: 'tailwind css cdn v4 setup')."
                        ),
                        "max_results", Map.of(
                                "type", "integer",
                                "description", "Número máximo de resultados (1 a 10)."
                        )
                ),
                "required", List.of("query")
        );
    }

    @Override
    public ToolResult execute(JsonNode arguments, ToolContext context) {
        if (context.getSession() != null && !context.getSession().isWebAccessEnabled()) {
            return ToolResult.error("Acesso à Web está desativado nesta sessão.");
        }
        String query = arguments.path("query").asString("").trim();
        if (query.isEmpty()) {
            return ToolResult.error("Parâmetro obrigatório 'query' não informado.");
        }
        int maxResults = arguments.path("max_results").asInt(0);

        try {
            List<SearchHit> hits = webResearchService.search(query, maxResults);
            if (hits.isEmpty()) {
                return ToolResult.ok("Nenhum resultado encontrado para: '" + query + "'.");
            }
            StringBuilder sb = new StringBuilder();
            sb.append("Resultados da busca para \"").append(query).append("\":\n\n");
            for (int i = 0; i < hits.size(); i++) {
                SearchHit hit = hits.get(i);
                sb.append(i + 1).append(". **").append(hit.title()).append("**\n");
                sb.append("   URL: ").append(hit.url()).append("\n");
                if (!hit.snippet().isBlank()) {
                    sb.append("   Resumo: ").append(hit.snippet()).append("\n");
                }
                sb.append("\n");
            }
            return ToolResult.ok(sb.toString().trim());
        } catch (Exception e) {
            return ToolResult.error("Falha na busca web: " + e.getMessage());
        }
    }
}
