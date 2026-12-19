package com.devbuddy.tool.impl;

import com.devbuddy.tool.AgentTool;
import com.devbuddy.tool.ToolContext;
import com.devbuddy.tool.ToolResult;
import com.devbuddy.workspace.UnifiedDiffGenerator;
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
 * Creates a new file or replaces an existing file's complete contents, returning a unified diff.
 */
@Component
@RequiredArgsConstructor
public class WriteFileTool implements AgentTool {

    private final WorkspaceGuard workspaceGuard;
    private final UnifiedDiffGenerator diffGenerator;

    @Override
    public String getName() {
        return "write_file";
    }

    @Override
    public String getDescription() {
        return "Cria um arquivo novo (criando diretórios pai se necessário) ou sobrescreve o conteúdo completo de um arquivo existente. Para alterações pontuais em arquivos existentes, prefira edit_file.";
    }

    @Override
    public boolean isWriteTool() {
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
                        "content", Map.of(
                                "type", "string",
                                "description", "Conteúdo completo a gravar no arquivo."
                        )
                ),
                "required", List.of("path", "content")
        );
    }

    @Override
    public ToolResult execute(JsonNode arguments, ToolContext context) {
        String pathArg = arguments.path("path").asString("");
        if (pathArg.isBlank()) {
            return ToolResult.error("Parâmetro obrigatório 'path' não informado.");
        }
        if (!arguments.has("content") || arguments.get("content").isNull()) {
            return ToolResult.error("Parâmetro obrigatório 'content' não informado.");
        }
        String newContent = arguments.get("content").asString("");

        try {
            Path file = workspaceGuard.resolveSafe(context.getWorkspaceRoot(), pathArg);
            if (Files.exists(file) && Files.isDirectory(file)) {
                return ToolResult.error("O caminho aponta para um diretório: " + pathArg);
            }

            boolean existed = Files.exists(file);
            String before = existed ? Files.readString(file, StandardCharsets.UTF_8) : "";

            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Files.writeString(file, newContent, StandardCharsets.UTF_8);

            String relPath = workspaceGuard.relativize(context.getWorkspaceRoot(), file);
            String diff = diffGenerator.generate(relPath, before, newContent);
            int lineCount = newContent.isEmpty() ? 0 : newContent.replace("\r\n", "\n").split("\n", -1).length;

            String message = (existed ? "Arquivo sobrescrito: " : "Arquivo criado: ")
                    + relPath + " (" + lineCount + " linhas).";
            return ToolResult.ok(message, diff);
        } catch (SecurityException e) {
            return ToolResult.error(e.getMessage());
        } catch (IOException e) {
            return ToolResult.error("Erro ao gravar arquivo: " + e.getMessage());
        }
    }
}
