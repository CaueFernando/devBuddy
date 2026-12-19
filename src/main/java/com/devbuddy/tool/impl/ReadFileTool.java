package com.devbuddy.tool.impl;

import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.tool.AgentTool;
import com.devbuddy.tool.ToolContext;
import com.devbuddy.tool.ToolResult;
import com.devbuddy.workspace.WorkspaceGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Reads line ranges of a workspace file with 1-based line numbers.
 */
@Component
@RequiredArgsConstructor
public class ReadFileTool implements AgentTool {

    private final WorkspaceGuard workspaceGuard;
    private final DevBuddyProperties properties;

    @Override
    public String getName() {
        return "read_file";
    }

    @Override
    public String getDescription() {
        return "Lê o conteúdo de um arquivo com números de linha (1-based). Use start_line e end_line para ler apenas os trechos necessários.";
    }

    @Override
    public boolean isReadOnly() {
        return true;
    }

    @Override
    public Map<String, Object> getParametersSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "path", Map.of(
                                "type", "string",
                                "description", "Caminho do arquivo dentro do workspace."
                        ),
                        "start_line", Map.of(
                                "type", "integer",
                                "description", "Linha inicial (1-based). Padrão: 1."
                        ),
                        "end_line", Map.of(
                                "type", "integer",
                                "description", "Linha final inclusiva (1-based). Se omitida, lê até o limite configurado."
                        )
                ),
                "required", List.of("path")
        );
    }

    @Override
    public ToolResult execute(JsonNode arguments, ToolContext context) {
        String pathArg = arguments.path("path").asString("");
        if (pathArg.isBlank()) {
            return ToolResult.error("Parâmetro obrigatório 'path' não informado.");
        }

        try {
            Path file = workspaceGuard.resolveSafe(context.getWorkspaceRoot(), pathArg);
            if (!Files.exists(file)) {
                return ToolResult.error("Arquivo não encontrado: " + pathArg);
            }
            if (Files.isDirectory(file)) {
                return ToolResult.error("O caminho é um diretório, use list_dir: " + pathArg);
            }

            byte[] rawBytes = Files.readAllBytes(file);
            if (looksBinary(rawBytes)) {
                return ToolResult.error("Arquivo parece ser binário e não pode ser lido como texto: " + pathArg);
            }

            String text = new String(rawBytes, StandardCharsets.UTF_8)
                    .replace("\r\n", "\n")
                    .replace("\r", "\n");
            String[] allLines = text.isEmpty() ? new String[0] : text.split("\n", -1);
            int totalLines = allLines.length;
            if (totalLines == 0) {
                return ToolResult.ok("Arquivo vazio (0 linhas): " + workspaceGuard.relativize(context.getWorkspaceRoot(), file));
            }

            int maxWindow = Math.max(50, properties.getWorkspace().getMaxFileReadLines());
            int start = Math.max(1, arguments.path("start_line").asInt(1));
            if (start > totalLines) {
                return ToolResult.error("start_line (" + start + ") é maior que o total de linhas (" + totalLines + ").");
            }

            int requestedEnd = arguments.has("end_line") && !arguments.get("end_line").isNull()
                    ? arguments.get("end_line").asInt(totalLines)
                    : start + maxWindow - 1;
            int end = Math.min(totalLines, Math.min(requestedEnd, start + maxWindow - 1));
            if (end < start) {
                return ToolResult.error("end_line (" + end + ") deve ser maior ou igual a start_line (" + start + ").");
            }

            String relPath = workspaceGuard.relativize(context.getWorkspaceRoot(), file);
            StringBuilder sb = new StringBuilder();
            sb.append("Arquivo: ").append(relPath)
                    .append(" (linhas ").append(start).append("-").append(end)
                    .append(" de ").append(totalLines).append(")\n");

            for (int lineNum = start; lineNum <= end; lineNum++) {
                sb.append(lineNum).append(": ").append(allLines[lineNum - 1]).append("\n");
            }
            if (end < totalLines && (!arguments.has("end_line") || requestedEnd > end)) {
                sb.append("... (restante truncado; chame read_file com start_line=")
                        .append(end + 1).append(" para continuar)");
            }

            return ToolResult.ok(sb.toString().trim());
        } catch (SecurityException e) {
            return ToolResult.error(e.getMessage());
        } catch (IOException e) {
            return ToolResult.error("Erro ao ler arquivo: " + e.getMessage());
        }
    }

    private boolean looksBinary(byte[] bytes) {
        int checkLen = Math.min(bytes.length, 4096);
        for (int i = 0; i < checkLen; i++) {
            if (bytes[i] == 0) {
                return true;
            }
        }
        return false;
    }
}
