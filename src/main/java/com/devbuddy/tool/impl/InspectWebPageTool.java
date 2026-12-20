package com.devbuddy.tool.impl;

import com.devbuddy.tool.AgentTool;
import com.devbuddy.tool.ToolContext;
import com.devbuddy.tool.ToolResult;
import com.devbuddy.workspace.BrowserInspectionService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Inspects a local web page (localhost or workspace HTML file) in headless Chrome/Edge via CDP,
 * optionally executing interactive actions before auditing console/network errors, DOM metrics,
 * canvas rendering, and visual screenshots.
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
        return "Abre uma página local (http://localhost:..., http://127.0.0.1:... ou file:// dentro do workspace) no Chrome/Edge headless, executa ações interativas opcionais (click, type, select, upload_file, press_key, wait_ms, wait_selector, assert_text, check_canvas), coleta erros de console, exceções JS, respostas HTTP >= 400, métricas de DOM/canvas/overflow/imagens quebradas e gera capturas de tela reais (.devbuddy/screenshots/).";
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
        Map<String, Object> actionProps = new LinkedHashMap<>();
        actionProps.put("type", Map.of(
                "type", "string",
                "enum", List.of("click", "type", "select", "upload_file", "press_key", "wait_ms", "wait_selector", "assert_text", "check_canvas"),
                "description", "Ação interativa CDP a executar em sequência na viewport desktop antes do print/auditoria."
        ));
        actionProps.put("selector", Map.of(
                "type", "string",
                "description", "Seletor CSS alvo (ex.: '#uploadInput', 'button#start', 'canvas')."
        ));
        actionProps.put("value", Map.of(
                "type", "string",
                "description", "Texto para type/select/assert_text, tecla para press_key ou caminho relativo no workspace para upload_file."
        ));
        actionProps.put("wait_ms", Map.of(
                "type", "integer",
                "description", "Espera opcional após a ação em ms (ou tempo máximo em wait_selector/wait_ms)."
        ));

        Map<String, Object> props = new LinkedHashMap<>();
        props.put("url", Map.of(
                "type", "string",
                "description", "URL local (ex.: http://localhost:8081/ ou file:///caminho/do/workspace/index.html)."
        ));
        props.put("viewport_width", Map.of(
                "type", "integer",
                "description", "Largura da janela desktop em px (padrão 1280)."
        ));
        props.put("viewport_height", Map.of(
                "type", "integer",
                "description", "Altura da janela desktop em px (padrão 800)."
        ));
        props.put("include_mobile", Map.of(
                "type", "boolean",
                "description", "Se true, também captura e audita a versão mobile (390x844)."
        ));
        props.put("wait_ms", Map.of(
                "type", "integer",
                "description", "Tempo de espera após o load em ms (padrão 1200)."
        ));
        props.put("wait_selector", Map.of(
                "type", "string",
                "description", "Seletor CSS opcional para aguardar antes de executar ações e capturar."
        ));
        props.put("actions", Map.of(
                "type", "array",
                "description", "Lista opcional de até 15 ações interativas para testar fluxos reais (ex.: upload_file, click, assert_text, check_canvas).",
                "items", Map.of(
                        "type", "object",
                        "properties", actionProps,
                        "required", List.of("type")
                )
        ));

        return Map.of(
                "type", "object",
                "properties", props,
                "required", List.of("url")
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

        List<BrowserInspectionService.BrowserAction> actions = new ArrayList<>();
        JsonNode actionsNode = arguments.get("actions");
        if (actionsNode != null && actionsNode.isArray()) {
            for (JsonNode a : actionsNode) {
                String actionType = a.path("type").asString("").trim();
                if (!actionType.isEmpty()) {
                    actions.add(new BrowserInspectionService.BrowserAction(
                            actionType,
                            a.path("selector").asString(""),
                            a.path("value").asString(""),
                            a.path("wait_ms").asInt(0)
                    ));
                }
            }
        }

        try {
            BrowserInspectionService.InspectionResult result = browserInspectionService.inspect(
                    new BrowserInspectionService.InspectionRequest(
                            url,
                            context.getWorkspaceRoot(),
                            width,
                            height,
                            includeMobile,
                            waitMs,
                            waitSelector,
                            actions
                    )
            );
            return ToolResult.okWithImages(result.report(), result.imageDataUrls());
        } catch (Exception e) {
            return ToolResult.error(e.getMessage());
        }
    }
}
