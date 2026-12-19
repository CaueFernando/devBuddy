package com.devbuddy.tool.impl;

import com.devbuddy.tool.AgentTool;
import com.devbuddy.tool.ToolContext;
import com.devbuddy.tool.ToolResult;
import com.devbuddy.workspace.WorkspaceGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Searches workspace text files for literal text or regular expressions.
 */
@Component
@RequiredArgsConstructor
public class SearchFilesTool implements AgentTool {

    private static final Set<String> IGNORED_DIRS = Set.of(
            ".git", "target", "node_modules", ".idea", "build", ".gradle", "logs", "__pycache__"
    );
    private static final int MAX_MATCHES = 80;
    private static final long MAX_FILE_SIZE_BYTES = 1_500_000L;

    private final WorkspaceGuard workspaceGuard;

    @Override
    public String getName() {
        return "search_files";
    }

    @Override
    public String getDescription() {
        return "Busca texto ou expressão regular nos arquivos do workspace e retorna 'arquivo:linha: conteúdo' (limite de 80 resultados).";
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
                        "query", Map.of(
                                "type", "string",
                                "description", "Texto ou regex a buscar."
                        ),
                        "path", Map.of(
                                "type", "string",
                                "description", "Subdiretório ou arquivo onde buscar. Padrão: '.'."
                        ),
                        "regex", Map.of(
                                "type", "boolean",
                                "description", "Se true, interpreta query como expressão regular. Padrão: false."
                        )
                ),
                "required", List.of("query")
        );
    }

    @Override
    public ToolResult execute(JsonNode arguments, ToolContext context) {
        String query = arguments.path("query").asString("");
        if (query.isBlank()) {
            return ToolResult.error("Parâmetro obrigatório 'query' não informado.");
        }
        String pathArg = arguments.path("path").asString(".");
        boolean useRegex = arguments.path("regex").asBoolean(false);

        Pattern pattern = null;
        if (useRegex) {
            try {
                pattern = Pattern.compile(query);
            } catch (PatternSyntaxException e) {
                return ToolResult.error("Regex inválida: " + e.getMessage());
            }
        }

        try {
            Path root = workspaceGuard.resolveSafe(context.getWorkspaceRoot(), pathArg);
            if (!Files.exists(root)) {
                return ToolResult.error("Caminho não encontrado: " + pathArg);
            }

            List<String> matches = new ArrayList<>();
            Pattern finalPattern = pattern;
            String lowerQuery = query.toLowerCase();

            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (context.getCancellationToken() != null && context.getCancellationToken().isCancelled()) {
                        return FileVisitResult.TERMINATE;
                    }
                    String dirName = dir.getFileName() != null ? dir.getFileName().toString() : "";
                    if (!dir.equals(root) && IGNORED_DIRS.contains(dirName)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (context.getCancellationToken() != null && context.getCancellationToken().isCancelled()) {
                        return FileVisitResult.TERMINATE;
                    }
                    if (attrs.size() > MAX_FILE_SIZE_BYTES || matches.size() >= MAX_MATCHES) {
                        return matches.size() >= MAX_MATCHES ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
                    }
                    searchSingleFile(context.getWorkspaceRoot(), file, query, lowerQuery, finalPattern, matches);
                    return matches.size() >= MAX_MATCHES ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
                }
            });

            if (matches.isEmpty()) {
                return ToolResult.ok("Nenhuma ocorrência encontrada para '" + query + "'.");
            }
            String result = String.join("\n", matches);
            if (matches.size() >= MAX_MATCHES) {
                result += "\n... (limite de " + MAX_MATCHES + " correspondências atingido; refine a busca)";
            }
            return ToolResult.ok(result);
        } catch (SecurityException e) {
            return ToolResult.error(e.getMessage());
        } catch (IOException e) {
            return ToolResult.error("Erro durante busca de arquivos: " + e.getMessage());
        }
    }

    private void searchSingleFile(
            Path workspaceRoot,
            Path file,
            String query,
            String lowerQuery,
            Pattern regex,
            List<String> matches
    ) {
        try {
            byte[] bytes = Files.readAllBytes(file);
            int checkLen = Math.min(bytes.length, 2048);
            for (int i = 0; i < checkLen; i++) {
                if (bytes[i] == 0) {
                    return; // Skip binary file.
                }
            }

            String content = new String(bytes, StandardCharsets.UTF_8)
                    .replace("\r\n", "\n")
                    .replace("\r", "\n");
            String[] lines = content.split("\n", -1);
            String relPath = workspaceGuard.relativize(workspaceRoot, file);

            for (int i = 0; i < lines.length; i++) {
                String line = lines[i];
                boolean matched = regex != null
                        ? regex.matcher(line).find()
                        : line.toLowerCase().contains(lowerQuery);
                if (matched) {
                    String snippet = line.length() > 240 ? line.substring(0, 240) + "..." : line;
                    matches.add(relPath + ":" + (i + 1) + ": " + snippet);
                    if (matches.size() >= MAX_MATCHES) {
                        return;
                    }
                }
            }
        } catch (IOException ignored) {
            // Skip unreadable file.
        }
    }
}
