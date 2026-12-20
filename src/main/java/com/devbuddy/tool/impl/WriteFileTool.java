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
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Creates a new file or replaces an existing file's complete contents, returning a unified diff.
 */
@Component
@RequiredArgsConstructor
public class WriteFileTool implements AgentTool {

    private static final Pattern HTML_CANVAS_PATTERN = Pattern.compile("(?i)<canvas\\b");
    private static final Pattern LOCAL_SCRIPT_SRC_PATTERN = Pattern.compile(
            "(?i)<script\\b[^>]*\\bsrc\\s*=\\s*[\"'](?!https?://|//)[^\"']+[\"']"
    );

    private final WorkspaceGuard workspaceGuard;
    private final UnifiedDiffGenerator diffGenerator;

    @Override
    public String getName() {
        return "write_file";
    }

    @Override
    public String getDescription() {
        return "Cria um arquivo novo (criando diretórios pai se necessário) ou substitui o conteúdo completo de um arquivo existente. Para alterações pontuais em arquivos existentes, use SEMPRE edit_file — sobrescritas destrutivas que reduzem drasticamente arquivos existentes ou removem <canvas>/scripts locais em HTML são bloqueadas por segurança.";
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
                        ),
                        "allow_destructive_overwrite", Map.of(
                                "type", "boolean",
                                "description", "Use true somente se quiser intencionalmente reduzir drasticamente ou reescrever do zero um arquivo existente grande."
                        )
                ),
                "required", List.of("path", "content")
        );
    }

    static Optional<String> detectDestructiveOverwrite(
            String relPath,
            String before,
            String after,
            boolean allowDestructiveOverwrite
    ) {
        if (allowDestructiveOverwrite || before == null || before.isEmpty()) {
            return Optional.empty();
        }
        int beforeLines = countLines(before);
        int afterLines = countLines(after == null ? "" : after);
        String safeAfter = after == null ? "" : after;

        if (beforeLines >= 40 && afterLines < (int) Math.floor(beforeLines * 0.65)) {
            return Optional.of("BLOQUEADO (proteção anti-regressão): `write_file` tentou reduzir `"
                    + relPath + "` de " + beforeLines + " para " + afterLines
                    + " linhas (>35% de perda). Use `edit_file` para modificar apenas o trecho necessário "
                    + "(ou passe `allow_destructive_overwrite=true` apenas se a reescrita completa for intencional).");
        }

        String lowerPath = relPath == null ? "" : relPath.toLowerCase(Locale.ROOT);
        if ((lowerPath.endsWith(".html") || lowerPath.endsWith(".htm")) && beforeLines >= 30) {
            if (HTML_CANVAS_PATTERN.matcher(before).find() && !HTML_CANVAS_PATTERN.matcher(safeAfter).find()) {
                return Optional.of("BLOQUEADO (proteção anti-regressão): `write_file` tentou sobrescrever `"
                        + relPath + "` removendo `<canvas>` existente. Use `edit_file` para preservar o emulador/UI principal "
                        + "(ou passe `allow_destructive_overwrite=true` se realmente quiser remover).");
            }
            if (LOCAL_SCRIPT_SRC_PATTERN.matcher(before).find() && !LOCAL_SCRIPT_SRC_PATTERN.matcher(safeAfter).find()) {
                return Optional.of("BLOQUEADO (proteção anti-regressão): `write_file` tentou sobrescrever `"
                        + relPath + "` removendo todos os `<script src=\"...\">` locais existentes. Use `edit_file` para adicionar/ajustar elementos "
                        + "sem desconectar o JavaScript principal (ou passe `allow_destructive_overwrite=true` se realmente quiser remover).");
            }
        }
        return Optional.empty();
    }

    private static int countLines(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return text.replace("\r\n", "\n").split("\n", -1).length;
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
            String relPath = workspaceGuard.relativize(context.getWorkspaceRoot(), file);

            if (existed) {
                boolean allowDestructive = arguments.path("allow_destructive_overwrite").asBoolean(false);
                Optional<String> guardError = detectDestructiveOverwrite(relPath, before, newContent, allowDestructive);
                if (guardError.isPresent()) {
                    return ToolResult.error(guardError.get());
                }
            }

            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Files.writeString(file, newContent, StandardCharsets.UTF_8);

            String diff = diffGenerator.generate(relPath, before, newContent);
            int lineCount = countLines(newContent);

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
