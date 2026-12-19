package com.devbuddy.tool.impl;

import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.tool.AgentTool;
import com.devbuddy.tool.SubagentRunner;
import com.devbuddy.tool.ToolContext;
import com.devbuddy.tool.ToolResult;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

/**
 * Delegates a focused sub-task to an isolated subagent so large investigations
 * or isolated edits do not bloat the main agent's context window.
 */
@Component
@RequiredArgsConstructor
public class DelegateSubagentTool implements AgentTool {

    private final ObjectProvider<SubagentRunner> subagentRunnerProvider;
    private final DevBuddyProperties properties;

    @Override
    public String getName() {
        return "delegate_subagent";
    }

    @Override
    public String getDescription() {
        return "Delega uma subtarefa para um subagente com contexto isolado. Use role='researcher' (somente leitura) para investigar vários arquivos e devolver um resumo curto, ou role='worker' para executar uma tarefa isolada de código.";
    }

    @Override
    public Map<String, Object> getParametersSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "role", Map.of(
                                "type", "string",
                                "enum", List.of("researcher", "worker"),
                                "description", "'researcher' (somente leitura) ou 'worker' (leitura/escrita)."
                        ),
                        "task", Map.of(
                                "type", "string",
                                "description", "Descrição clara do objetivo e do que o subagente deve retornar."
                        ),
                        "context", Map.of(
                                "type", "string",
                                "description", "Contexto adicional relevante para o subagente."
                        )
                ),
                "required", List.of("role", "task")
        );
    }

    @Override
    public ToolResult execute(JsonNode arguments, ToolContext context) {
        int nextDepth = context.getSubagentDepth() + 1;
        int maxDepth = properties.getAgent().getMaxSubagentDepth();
        if (nextDepth > maxDepth) {
            return ToolResult.error("Profundidade máxima de subagentes atingida (" + maxDepth + "). Execute diretamente.");
        }

        String role = arguments.path("role").asString("researcher").trim().toLowerCase();
        if (!"researcher".equals(role) && !"worker".equals(role)) {
            return ToolResult.error("Role inválido: '" + role + "'. Use 'researcher' ou 'worker'.");
        }

        String task = arguments.path("task").asString("").trim();
        if (task.isEmpty()) {
            return ToolResult.error("Parâmetro obrigatório 'task' não informado.");
        }
        String extraContext = arguments.path("context").asString("").trim();

        SubagentRunner runner = subagentRunnerProvider.getIfAvailable();
        if (runner == null) {
            return ToolResult.error("SubagentRunner não disponível.");
        }

        String summary = runner.runSubagent(
                context.getSession(),
                role,
                task,
                extraContext,
                nextDepth,
                context.getCancellationToken()
        );
        return ToolResult.ok(summary);
    }
}
