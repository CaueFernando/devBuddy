package com.devbuddy.tool.impl;

import com.devbuddy.tool.AgentTool;
import com.devbuddy.tool.ToolContext;
import com.devbuddy.tool.ToolResult;
import com.devbuddy.workspace.BackgroundProcessManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Allows the agent to list, inspect logs of, and stop background processes started in the current session.
 */
@Component
@RequiredArgsConstructor
public class ManageBackgroundProcessTool implements AgentTool {

    private final BackgroundProcessManager backgroundProcessManager;

    @Override
    public String getName() {
        return "manage_background_process";
    }

    @Override
    public String getDescription() {
        return "Gerencia processos em background iniciados nesta sessão (ex.: servidores Spring Boot, Vite, Node): listar ativos, ler últimas linhas do log temporário ou encerrar processos.";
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
    public Map<String, Object> getParametersSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "action", Map.of(
                                "type", "string",
                                "enum", List.of("list", "logs", "stop", "stop_all"),
                                "description", "Ação: 'list' (listar), 'logs' (ler últimas linhas), 'stop' (encerrar um processo) ou 'stop_all' (encerrar todos)."
                        ),
                        "process_id", Map.of(
                                "type", "string",
                                "description", "ID do processo (ex.: 'bg-1'). Obrigatório para 'logs' e 'stop'."
                        ),
                        "tail_lines", Map.of(
                                "type", "integer",
                                "description", "Quantidade de linhas finais do log a retornar (padrão 120, máx. 400)."
                        )
                ),
                "required", List.of("action")
        );
    }

    @Override
    public ToolResult execute(JsonNode arguments, ToolContext context) {
        String action = arguments.path("action").asString("").trim().toLowerCase(Locale.ROOT);
        String processId = arguments.path("process_id").asString("").trim();
        int tailLines = arguments.path("tail_lines").asInt(120);
        String sessionId = context.getSession() != null ? context.getSession().getId() : "default";

        try {
            return switch (action) {
                case "list" -> {
                    List<BackgroundProcessManager.ProcessSnapshot> list =
                            backgroundProcessManager.listProcesses(sessionId);
                    if (list.isEmpty()) {
                        yield ToolResult.ok("Nenhum processo em background registrado nesta sessão.");
                    }
                    StringBuilder sb = new StringBuilder();
                    sb.append("Processos em background (").append(list.size()).append("):\n\n");
                    for (BackgroundProcessManager.ProcessSnapshot snap : list) {
                        sb.append("- ").append(snap.id())
                                .append(" | ").append(snap.running() ? "RUNNING" : "EXITED(" + snap.exitCode() + ")")
                                .append(" | ready=").append(snap.readyDetected())
                                .append(" | uptime=").append(snap.uptimeSeconds()).append("s")
                                .append(" | cmd=").append(snap.command())
                                .append("\n  log: ").append(snap.logFile()).append("\n");
                    }
                    yield ToolResult.ok(sb.toString().trim());
                }
                case "logs" -> ToolResult.ok(
                        backgroundProcessManager.readLogs(sessionId, processId, tailLines).toFormattedText()
                );
                case "stop" -> {
                    BackgroundProcessManager.ProcessSnapshot stopped =
                            backgroundProcessManager.stopProcess(sessionId, processId);
                    yield ToolResult.ok("Processo encerrado.\n" + stopped.toFormattedText());
                }
                case "stop_all" -> {
                    int count = backgroundProcessManager.stopAllForSession(sessionId);
                    yield ToolResult.ok("Processos em background encerrados: " + count);
                }
                default -> ToolResult.error("Ação inválida: '" + action + "'. Use 'list', 'logs', 'stop' ou 'stop_all'.");
            };
        } catch (IllegalArgumentException e) {
            return ToolResult.error(e.getMessage());
        }
    }
}
