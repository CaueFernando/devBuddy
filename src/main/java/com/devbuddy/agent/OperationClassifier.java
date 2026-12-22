package com.devbuddy.agent;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Classifies tool calls and agent phases into human-readable Antigravity-style categories and summaries.
 */
@Component
@RequiredArgsConstructor
public class OperationClassifier {

    private final ObjectMapper objectMapper;

    public record OperationInfo(
            OperationCategory category,
            String categoryLabel,
            String icon,
            String summary
    ) {
        public static OperationInfo of(OperationCategory category, String summary) {
            return new OperationInfo(category, category.getLabel(), category.getIcon(), summary);
        }
    }

    public OperationInfo classifyTool(String toolName, String rawArgs) {
        String name = toolName == null ? "" : toolName.trim();
        JsonNode args = parseArgsSafely(rawArgs);

        return switch (name) {
            case "list_dir" -> {
                String path = text(args, "path", ".");
                yield OperationInfo.of(OperationCategory.INSPECTING, "Listando diretório " + path);
            }
            case "read_file" -> {
                String path = text(args, "path", "arquivo");
                String lineRange = formatLineRange(args);
                yield OperationInfo.of(OperationCategory.INSPECTING, "Lendo " + path + lineRange);
            }
            case "read_skill" -> {
                String skillId = text(args, "skill_id", "skill");
                String file = text(args, "file", "");
                String detail = file.isEmpty()
                        ? "Carregando skill " + skillId
                        : "Carregando skill " + skillId + " (" + file + ")";
                yield OperationInfo.of(OperationCategory.INSPECTING, detail);
            }
            case "search_files" -> {
                String query = truncate(text(args, "query", ""), 50);
                String detail = query.isEmpty()
                        ? "Pesquisando no workspace"
                        : "Pesquisando '" + query + "' no workspace";
                yield OperationInfo.of(OperationCategory.INSPECTING, detail);
            }
            case "web_search" -> {
                String query = truncate(text(args, "query", ""), 55);
                String detail = query.isEmpty()
                        ? "Pesquisando na web"
                        : "Pesquisando na web: '" + query + "'";
                yield OperationInfo.of(OperationCategory.INSPECTING, detail);
            }
            case "web_fetch" -> {
                String url = truncate(text(args, "url", ""), 65);
                String detail = url.isEmpty()
                        ? "Consultando página web"
                        : "Consultando URL: " + url;
                yield OperationInfo.of(OperationCategory.INSPECTING, detail);
            }
            case "write_file" -> {
                String path = text(args, "path", "arquivo");
                yield OperationInfo.of(OperationCategory.EDITING, "Gravando " + path);
            }
            case "edit_file" -> {
                String path = text(args, "path", "arquivo");
                yield OperationInfo.of(OperationCategory.EDITING, "Editando " + path);
            }
            case "run_command" -> {
                String cmd = truncate(text(args, "command", ""), 70);
                boolean bg = args != null && args.path("background").asBoolean(false);
                String prefix = bg ? "Executando (background): " : "Executando: ";
                String detail = cmd.isEmpty()
                        ? (bg ? "Iniciando processo em background" : "Executando comando no terminal")
                        : prefix + cmd;
                yield OperationInfo.of(OperationCategory.EXECUTING, detail);
            }
            case "manage_background_process" -> {
                String action = text(args, "action", "list");
                String pid = text(args, "process_id", "");
                String detail = pid.isEmpty()
                        ? "Gerenciando processo em background: " + action
                        : "Gerenciando processo " + pid + ": " + action;
                yield OperationInfo.of(OperationCategory.EXECUTING, detail);
            }
            case "inspect_web_page" -> {
                String url = truncate(text(args, "url", ""), 65);
                String detail = url.isEmpty()
                        ? "Inspecionando página/layout"
                        : "Inspecionando página/layout: " + url;
                yield OperationInfo.of(OperationCategory.INSPECTING, detail);
            }
            case "local_http_request" -> {
                String method = text(args, "method", "GET").toUpperCase();
                String url = truncate(text(args, "url", ""), 60);
                String detail = url.isEmpty()
                        ? "Testando endpoint local (" + method + ")"
                        : "Testando endpoint local: " + method + " " + url;
                yield OperationInfo.of(OperationCategory.INSPECTING, detail);
            }
            case "update_plan" -> {
                int steps = args != null && args.has("steps") && args.get("steps").isArray()
                        ? args.get("steps").size()
                        : 0;
                String detail = steps > 0
                        ? "Atualizando plano (" + steps + " etapa" + (steps == 1 ? "" : "s") + ")"
                        : "Atualizando plano";
                yield OperationInfo.of(OperationCategory.PLANNING, detail);
            }
            case "delegate_subagent" -> {
                String role = text(args, "role", "researcher");
                String task = truncate(text(args, "task", ""), 60);
                String detail = task.isEmpty()
                        ? "Delegando para subagente " + role
                        : "Subagente " + role + ": " + task;
                yield OperationInfo.of(OperationCategory.DELEGATING, detail);
            }
            default -> OperationInfo.of(
                    OperationCategory.EXECUTING,
                    name.isEmpty() ? "Executando ferramenta" : "Executando " + name
            );
        };
    }

    private JsonNode parseArgsSafely(String rawArgs) {
        if (rawArgs == null || rawArgs.isBlank()) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(rawArgs);
            return node.isObject() ? node : null;
        } catch (JacksonException ignored) {
            return null;
        }
    }

    private String text(JsonNode node, String field, String fallback) {
        if (node == null || !node.hasNonNull(field)) {
            return fallback;
        }
        String val = node.get(field).asString("").trim();
        return val.isEmpty() ? fallback : val;
    }

    private String formatLineRange(JsonNode args) {
        if (args == null) {
            return "";
        }
        boolean hasStart = args.hasNonNull("start_line");
        boolean hasEnd = args.hasNonNull("end_line");
        if (hasStart && hasEnd) {
            return " (linhas " + args.get("start_line").asInt() + "-" + args.get("end_line").asInt() + ")";
        }
        if (hasStart) {
            return " (a partir da linha " + args.get("start_line").asInt() + ")";
        }
        return "";
    }

    private String truncate(String text, int maxLen) {
        if (text == null) {
            return "";
        }
        String singleLine = text.replaceAll("\\s+", " ").trim();
        if (singleLine.length() <= maxLen) {
            return singleLine;
        }
        return singleLine.substring(0, maxLen) + "...";
    }
}
