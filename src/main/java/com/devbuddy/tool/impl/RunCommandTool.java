package com.devbuddy.tool.impl;

import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.tool.AgentTool;
import com.devbuddy.tool.ToolContext;
import com.devbuddy.tool.ToolResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Executes a shell command inside the workspace root with timeout and cancellation cleanup.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RunCommandTool implements AgentTool {

    private final DevBuddyProperties properties;

    @Override
    public String getName() {
        return "run_command";
    }

    @Override
    public String getDescription() {
        return "Executa um comando no terminal dentro do diretório do workspace (PowerShell no Windows, sh no Linux/Mac) para compilar, rodar testes ou inspecionar o projeto.";
    }

    @Override
    public boolean isCommandTool() {
        return true;
    }

    @Override
    public Map<String, Object> getParametersSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "command", Map.of(
                                "type", "string",
                                "description", "Comando completo a executar no shell."
                        ),
                        "timeout_seconds", Map.of(
                                "type", "integer",
                                "description", "Timeout opcional em segundos (padrão configurado)."
                        )
                ),
                "required", List.of("command")
        );
    }

    @Override
    public ToolResult execute(JsonNode arguments, ToolContext context) {
        String command = arguments.path("command").asString("");
        if (command.isBlank()) {
            return ToolResult.error("Parâmetro obrigatório 'command' não informado.");
        }

        Path workDir = context.getWorkspaceRoot().toAbsolutePath().normalize();
        if (!Files.exists(workDir) || !Files.isDirectory(workDir)) {
            return ToolResult.error("Diretório de workspace inválido: " + workDir);
        }

        int defaultTimeout = properties.getWorkspace().getCommandTimeoutSeconds();
        int timeoutSeconds = Math.clamp(
                arguments.path("timeout_seconds").asInt(defaultTimeout),
                5,
                Math.max(defaultTimeout, 600)
        );

        boolean isWindows = System.getProperty("os.name", "").toLowerCase().contains("win");
        String effectiveCommand = isWindows
                ? "[Console]::OutputEncoding = [System.Text.Encoding]::UTF8; $OutputEncoding = [System.Text.Encoding]::UTF8; " + command
                : command;
        ProcessBuilder pb = isWindows
                ? new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", effectiveCommand)
                : new ProcessBuilder("sh", "-c", effectiveCommand);
        pb.directory(workDir.toFile());
        pb.redirectErrorStream(true);

        Process process;
        try {
            process = pb.start();
        } catch (IOException e) {
            return ToolResult.error("Falha ao iniciar processo: " + e.getMessage());
        }

        if (context.getCancellationToken() != null) {
            context.getCancellationToken().onCancel(() -> destroyTree(process));
        }

        CompletableFuture<String> outputFuture = CompletableFuture.supplyAsync(() -> {
            StringBuilder sb = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line).append("\n");
                }
            } catch (IOException ignored) {
                // Stream closed on destroy/cancel.
            }
            return sb.toString();
        });

        try {
            boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                destroyTree(process);
                String partial = outputFuture.getNow("");
                return ToolResult.error("Comando excedeu o timeout de " + timeoutSeconds + "s.\nSaída parcial:\n" + partial);
            }

            if (context.getCancellationToken() != null && context.getCancellationToken().isCancelled()) {
                destroyTree(process);
                return ToolResult.error("Comando cancelado pelo usuário.");
            }

            String output = outputFuture.get(5, TimeUnit.SECONDS).trim();
            int exitCode = process.exitValue();
            String formatted = "Exit code: " + exitCode + "\n" + (output.isEmpty() ? "(sem saída)" : output);
            return exitCode == 0 ? ToolResult.ok(formatted) : ToolResult.error(formatted);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            destroyTree(process);
            return ToolResult.error("Execução interrompida.");
        } catch (Exception e) {
            destroyTree(process);
            return ToolResult.error("Erro ao coletar saída do comando: " + e.getMessage());
        }
    }

    private void destroyTree(Process process) {
        try {
            process.toHandle().descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
        } catch (Exception ignored) {
            // Best-effort cleanup.
        }
    }
}
