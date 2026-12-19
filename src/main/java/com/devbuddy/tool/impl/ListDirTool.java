package com.devbuddy.tool.impl;

import com.devbuddy.tool.AgentTool;
import com.devbuddy.tool.ToolContext;
import com.devbuddy.tool.ToolResult;
import com.devbuddy.workspace.WorkspaceGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Lists files and directories inside the workspace up to a configurable depth.
 */
@Component
@RequiredArgsConstructor
public class ListDirTool implements AgentTool {

    private static final Set<String> IGNORED_DIRS = Set.of(
            ".git", "target", "node_modules", ".idea", "build", ".gradle", "logs", "__pycache__"
    );
    private static final int MAX_ENTRIES = 200;

    private final WorkspaceGuard workspaceGuard;

    @Override
    public String getName() {
        return "list_dir";
    }

    @Override
    public String getDescription() {
        return "Lista arquivos e diretórios dentro do workspace até uma profundidade (padrão 4), compactando pastas com único subdiretório (ex.: com/example/jcalc/) e ignorando pastas de build e .git.";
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
                                "description", "Caminho relativo ou absoluto dentro do workspace. Use '.' para a raiz."
                        ),
                        "depth", Map.of(
                                "type", "integer",
                                "description", "Profundidade máxima de listagem (1 a 6). Padrão: 4."
                        )
                ),
                "required", List.of()
        );
    }

    @Override
    public ToolResult execute(JsonNode arguments, ToolContext context) {
        String requestedPath = arguments.path("path").asString(".");
        int maxDepth = Math.clamp(arguments.path("depth").asInt(4), 1, 6);

        try {
            Path targetDir = workspaceGuard.resolveSafe(context.getWorkspaceRoot(), requestedPath);
            if (!Files.exists(targetDir)) {
                return ToolResult.error("Caminho não encontrado: " + requestedPath);
            }
            if (!Files.isDirectory(targetDir)) {
                return ToolResult.error("O caminho especificado não é um diretório: " + requestedPath);
            }

            List<String> lines = new ArrayList<>();
            boolean[] truncated = {false};
            walkDir(targetDir, 0, maxDepth, "", lines, truncated);

            if (lines.isEmpty()) {
                return ToolResult.ok("(diretório vazio)");
            }
            String header = "Conteúdo de " + workspaceGuard.relativize(context.getWorkspaceRoot(), targetDir) + ":\n";
            String body = String.join("\n", lines);
            if (truncated[0]) {
                body += "\n... (listagem limitada a " + MAX_ENTRIES + " entradas; especifique um subdiretório)";
            }
            return ToolResult.ok(header + body);
        } catch (SecurityException e) {
            return ToolResult.error(e.getMessage());
        } catch (IOException e) {
            return ToolResult.error("Erro ao listar diretório: " + e.getMessage());
        }
    }

    private void walkDir(
            Path dir,
            int currentDepth,
            int maxDepth,
            String indent,
            List<String> out,
            boolean[] truncated
    ) throws IOException {
        if (currentDepth >= maxDepth || truncated[0]) {
            return;
        }
        List<Path> children;
        try (Stream<Path> stream = Files.list(dir)) {
            children = stream
                    .sorted(Comparator
                            .comparing((Path p) -> !Files.isDirectory(p))
                            .thenComparing(p -> p.getFileName().toString().toLowerCase()))
                    .toList();
        }

        for (Path child : children) {
            if (out.size() >= MAX_ENTRIES) {
                truncated[0] = true;
                return;
            }
            String name = child.getFileName().toString();
            boolean isDir = Files.isDirectory(child);
            if (isDir && IGNORED_DIRS.contains(name)) {
                continue;
            }
            if (isDir) {
                Path target = child;
                StringBuilder label = new StringBuilder(name);
                while (true) {
                    List<Path> nextChildren;
                    try (Stream<Path> subStream = Files.list(target)) {
                        nextChildren = subStream
                                .filter(p -> !(Files.isDirectory(p) && IGNORED_DIRS.contains(p.getFileName().toString())))
                                .toList();
                    }
                    if (nextChildren.size() == 1 && Files.isDirectory(nextChildren.getFirst())) {
                        target = nextChildren.getFirst();
                        label.append("/").append(target.getFileName().toString());
                    } else {
                        break;
                    }
                }
                out.add(indent + label + "/");
                walkDir(target, currentDepth + 1, maxDepth, indent + "  ", out, truncated);
            } else {
                long size = Files.size(child);
                out.add(indent + name + " (" + size + " B)");
            }
        }
    }
}
