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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Applies a targeted search-and-replace edit to an existing workspace file,
 * falling back to CRLF/trailing-whitespace normalized matching for local LLM resilience.
 */
@Component
@RequiredArgsConstructor
public class EditFileTool implements AgentTool {

    private final WorkspaceGuard workspaceGuard;
    private final UnifiedDiffGenerator diffGenerator;

    @Override
    public String getName() {
        return "edit_file";
    }

    @Override
    public String getDescription() {
        return "Aplica uma alteração cirúrgica substituindo um trecho exato ('target') por 'replacement' em um arquivo existente. Inclua linhas de contexto suficientes para que 'target' seja único no arquivo.";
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
                        "target", Map.of(
                                "type", "string",
                                "description", "Trecho atual do arquivo a ser substituído (deve ocorrer exatamente uma vez)."
                        ),
                        "replacement", Map.of(
                                "type", "string",
                                "description", "Novo conteúdo que substituirá o trecho target."
                        )
                ),
                "required", List.of("path", "target", "replacement")
        );
    }

    @Override
    public ToolResult execute(JsonNode arguments, ToolContext context) {
        String pathArg = arguments.path("path").asString("");
        if (pathArg.isBlank()) {
            return ToolResult.error("Parâmetro obrigatório 'path' não informado.");
        }
        if (!arguments.has("target") || arguments.get("target").isNull()) {
            return ToolResult.error("Parâmetro obrigatório 'target' não informado.");
        }
        if (!arguments.has("replacement") || arguments.get("replacement").isNull()) {
            return ToolResult.error("Parâmetro obrigatório 'replacement' não informado.");
        }

        String target = arguments.get("target").asString("");
        String replacement = arguments.get("replacement").asString("");
        if (target.isEmpty()) {
            return ToolResult.error("O parâmetro 'target' não pode ser vazio.");
        }

        try {
            Path file = workspaceGuard.resolveSafe(context.getWorkspaceRoot(), pathArg);
            if (!Files.exists(file)) {
                return ToolResult.error("Arquivo não encontrado: " + pathArg);
            }
            if (Files.isDirectory(file)) {
                return ToolResult.error("O caminho aponta para um diretório: " + pathArg);
            }

            String original = Files.readString(file, StandardCharsets.UTF_8);
            String lineSep = original.contains("\r\n") ? "\r\n" : "\n";
            String relPath = workspaceGuard.relativize(context.getWorkspaceRoot(), file);

            // 1) Exact string match
            int firstExact = original.indexOf(target);
            if (firstExact >= 0) {
                int secondExact = original.indexOf(target, firstExact + 1);
                if (secondExact >= 0) {
                    return ToolResult.error("O trecho 'target' aparece múltiplas vezes em " + relPath
                            + ". Inclua mais linhas de contexto ao redor para torná-lo único.");
                }
                String updated = original.substring(0, firstExact)
                        + replacement
                        + original.substring(firstExact + target.length());
                Files.writeString(file, updated, StandardCharsets.UTF_8);
                String diff = diffGenerator.generate(relPath, original, updated);
                return ToolResult.ok("Arquivo editado com sucesso: " + relPath, diff);
            }

            // 2) Normalized fallback match (\r\n -> \n and trailing whitespace trimmed per line)
            String[] origLines = splitNormalizedLines(original);
            String[] targetLines = splitNormalizedLines(target);
            List<Integer> matchedStartIndices = findNormalizedMatches(origLines, targetLines);

            if (matchedStartIndices.isEmpty()) {
                return ToolResult.error(buildNotFoundMessage(relPath, origLines, targetLines));
            }
            if (matchedStartIndices.size() > 1) {
                return ToolResult.error("O trecho 'target' corresponde a " + matchedStartIndices.size()
                        + " locais em " + relPath + ". Inclua mais linhas ao redor para torná-lo único.");
            }

            int matchStart = matchedStartIndices.getFirst();
            int matchEnd = matchStart + targetLines.length;

            StringBuilder rebuilt = new StringBuilder();
            for (int i = 0; i < matchStart; i++) {
                rebuilt.append(origLines[i]).append(lineSep);
            }
            String normalizedReplacement = replacement.replace("\r\n", "\n").replace("\r", "\n");
            if (!lineSep.equals("\n")) {
                normalizedReplacement = normalizedReplacement.replace("\n", lineSep);
            }
            rebuilt.append(normalizedReplacement);
            if (matchEnd < origLines.length) {
                rebuilt.append(lineSep);
                for (int i = matchEnd; i < origLines.length; i++) {
                    rebuilt.append(origLines[i]);
                    if (i < origLines.length - 1) {
                        rebuilt.append(lineSep);
                    }
                }
            }

            String updated = rebuilt.toString();
            Files.writeString(file, updated, StandardCharsets.UTF_8);
            String diff = diffGenerator.generate(relPath, original, updated);
            return ToolResult.ok("Arquivo editado (correspondência normalizada): " + relPath, diff);
        } catch (SecurityException e) {
            return ToolResult.error(e.getMessage());
        } catch (IOException e) {
            return ToolResult.error("Erro ao editar arquivo: " + e.getMessage());
        }
    }

    private String[] splitNormalizedLines(String text) {
        return text.replace("\r\n", "\n").replace("\r", "\n").split("\n", -1);
    }

    private String buildNotFoundMessage(String relPath, String[] origLines, String[] targetLines) {
        StringBuilder msg = new StringBuilder();
        msg.append("Trecho 'target' não encontrado em ").append(relPath)
                .append(" (").append(origLines.length).append(" linhas). ")
                .append("Use read_file para conferir o conteúdo exato antes de editar.");
        if (origLines.length <= 250) {
            msg.append(" Para arquivos curtos, você também pode reescrever com write_file se precisar de várias correções.");
        }

        String anchor = "";
        for (String t : targetLines) {
            String trimmed = t.trim();
            if (trimmed.length() >= 4) {
                anchor = trimmed;
                break;
            }
        }
        if (!anchor.isEmpty()) {
            int bestIdx = -1;
            double bestScore = 0.0;
            java.util.Set<String> anchorTokens = tokenize(anchor);
            String anchorLower = anchor.toLowerCase();

            for (int i = 0; i < origLines.length; i++) {
                String candidate = origLines[i].trim();
                if (candidate.isEmpty()) {
                    continue;
                }
                double score = computeLineSimilarity(anchorLower, anchorTokens, candidate.toLowerCase());
                if (score > bestScore) {
                    bestScore = score;
                    bestIdx = i;
                }
            }

            if (bestIdx >= 0 && bestScore >= 0.35) {
                int start = Math.max(0, bestIdx - 3);
                int end = Math.min(origLines.length - 1, bestIdx + 3);
                StringBuilder snippet = new StringBuilder();
                for (int i = start; i <= end; i++) {
                    String lineText = (i + 1) + ": " + origLines[i] + "\n";
                    if (snippet.length() + lineText.length() > 900) {
                        break;
                    }
                    snippet.append(lineText);
                }
                if (!snippet.isEmpty()) {
                    msg.append("\n\nTrecho mais próximo encontrado no arquivo real:\n")
                            .append(snippet.toString().stripTrailing());
                }
            }
        }
        return msg.toString();
    }

    private java.util.Set<String> tokenize(String text) {
        String[] parts = text.toLowerCase().split("[^a-z0-9_]+");
        java.util.Set<String> tokens = new java.util.HashSet<>();
        for (String p : parts) {
            if (p.length() >= 2) {
                tokens.add(p);
            }
        }
        return tokens;
    }

    private double computeLineSimilarity(String anchorLower, java.util.Set<String> anchorTokens, String candidateLower) {
        if (candidateLower.contains(anchorLower) || anchorLower.contains(candidateLower)) {
            int minLen = Math.min(anchorLower.length(), candidateLower.length());
            int maxLen = Math.max(anchorLower.length(), candidateLower.length());
            return maxLen == 0 ? 0.0 : Math.max(0.6, (double) minLen / maxLen);
        }
        if (anchorTokens.isEmpty()) {
            return 0.0;
        }
        java.util.Set<String> candTokens = tokenize(candidateLower);
        if (candTokens.isEmpty()) {
            return 0.0;
        }
        int hits = 0;
        for (String tok : anchorTokens) {
            if (candTokens.contains(tok)) {
                hits++;
            }
        }
        return (double) hits / Math.max(anchorTokens.size(), candTokens.size());
    }

    private List<Integer> findNormalizedMatches(String[] origLines, String[] targetLines) {
        List<Integer> matches = new ArrayList<>();
        if (targetLines.length == 0 || targetLines.length > origLines.length) {
            return matches;
        }
        for (int start = 0; start <= origLines.length - targetLines.length; start++) {
            boolean allEqual = true;
            for (int offset = 0; offset < targetLines.length; offset++) {
                String a = trimTrailing(origLines[start + offset]);
                String b = trimTrailing(targetLines[offset]);
                if (!a.equals(b)) {
                    allEqual = false;
                    break;
                }
            }
            if (allEqual) {
                matches.add(start);
            }
        }
        return matches;
    }

    private String trimTrailing(String line) {
        int end = line.length();
        while (end > 0 && Character.isWhitespace(line.charAt(end - 1))) {
            end--;
        }
        return line.substring(0, end);
    }
}
