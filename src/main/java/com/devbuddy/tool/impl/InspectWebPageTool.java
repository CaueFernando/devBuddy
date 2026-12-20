package com.devbuddy.tool.impl;

import com.devbuddy.tool.AgentTool;
import com.devbuddy.tool.ToolContext;
import com.devbuddy.tool.ToolResult;
import com.devbuddy.workspace.BrowserInspectionService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.Map;

/**
 * Inspects a local web page (localhost or workspace HTML file) in headless Chrome/Edge via CDP,
 * returning console/network errors, DOM/layout metrics, and visual screenshots.
 */
@Component
@RequiredArgsConstructor
public class InspectWebPageTool implements AgentTool {

    private final BrowserInspectionService browserInspectionService;

    @Override
    public String getName() {
        return "inspect_web_page";
    }

    @Override
    public String getDescription() {
        return "Abre uma página local (http://localhost:..., http://127.0.0.1:... ou file:// dentro do workspace) no Chrome/Edge headless, coleta erros de console, exceções JS, respostas HTTP >= 400, métricas de DOM/overflow/imagens quebradas e gera capturas de tela reais (.devbuddy/screenshots/).";
    }

    @Override
    public boolean isReadOnly() {
        return true;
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
                                "description", "URL local (ex.: http://localhost:8081/ ou file:///caminho/do/workspace/index.html)."
                        ),
                        "viewport_width", Map.of(
                                "type", "integer",
                                "description", "Largura da janela desktop em px (padrão 1280)."
                        ),
                        "viewport_height", Map.of(
                                "type", "integer",
                                "description", "Altura da janela desktop em px (padrão 800)."
                        ),
                        "include_mobile", Map.of(
                                "type", "boolean",
                                "description", "Se true, também captura e audita a versão mobile (390x844)."
                        ),
                        "wait_ms", Map.of(
                                "type", "integer",
                                "description", "Tempo de espera após o load em ms (padrão 1200)."
                        ),
                        "wait_selector", Map.of(
                                "type", "string",
                                "description", "Seletor CSS opcional para aguardar antes de auditar e capturar."
                        )
                ),
                "required", java.util.List.of("url")
        );
    }

    @Override
    public ToolResult execute(JsonNode arguments, ToolContext context) {
        String url = arguments.path("url").asString("").trim();
        int width = arguments.path("viewport_width").asInt(1280);
        int height = arguments.path("viewport_height").asInt(800);
        boolean includeMobile = arguments.path("include_mobile").asBoolean(false);
        int waitMs = arguments.path("wait_ms").asInt(1200);
        String waitSelector = arguments.path("wait_selector").asString("");

        try {
            BrowserInspectionService.InspectionResult result = browserInspectionService.inspect(
                    new BrowserInspectionService.InspectionRequest(
                            url,
                            context.getWorkspaceRoot(),
                            width,
                            height,
                            includeMobile,
                            waitMs,
                            waitSelector
                    )
            );
            return ToolResult.okWithImages(result.report(), result.imageDataUrls());
        } catch (Exception e) {
            return ToolResult.error(e.getMessage());
        }
    }
}
