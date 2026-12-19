package com.devbuddy.llm;

import com.devbuddy.llm.dto.ToolCall;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Post-processes streamed local LLM output to handle quirks common in quantized local models:
 * <ul>
 *     <li>Inline {@code <think>...</think>} blocks emitted instead of {@code reasoning_content}.</li>
 *     <li>Fallback {@code <tool_call>{...}</tool_call>}, fenced JSON, or embedded JSON tool blocks
 *     emitted when native OpenAI {@code tool_calls} deltas were not produced.</li>
 *     <li>Non-standard JSON produced by coding models (e.g. {@code "...\n" + "..."} string
 *     concatenation, unescaped newlines inside string literals, and trailing commas).</li>
 * </ul>
 */
@Component
@RequiredArgsConstructor
public class FallbackToolCallParser {

    private static final Pattern THINK_PATTERN =
            Pattern.compile("(?s)<think>(.*?)</think>");

    private static final Pattern TOOL_CALL_TAG_PATTERN =
            Pattern.compile("(?s)<tool_call>\\s*(\\{.*?\\})\\s*</tool_call>");

    private static final Pattern QWEN_XML_TOOL_CALL_PATTERN =
            Pattern.compile("(?s)(?:<tool_call>\\s*)?<function=([a-zA-Z0-9_-]+)>(.*?)</function>(?:\\s*</tool_call>)?");

    private static final Pattern QWEN_XML_PARAM_PATTERN =
            Pattern.compile("(?s)<parameter=([a-zA-Z0-9_-]+)>(.*?)</parameter>");

    private static final Set<String> INT_PARAM_NAMES = Set.of(
            "start_line", "end_line", "timeout_seconds", "max_results", "max_chars"
    );

    private static final Set<String> BOOL_PARAM_NAMES = Set.of(
            "case_sensitive", "recursive"
    );

    private static final Pattern FENCED_JSON_PATTERN =
            Pattern.compile("(?s)```(?:json)?\\s*(\\{.*?\\})\\s*```");

    private static final Pattern TOOL_NAME_HINT_PATTERN =
            Pattern.compile("\"name\"\\s*:\\s*\"([^\"]+)\"");

    private final ObjectMapper objectMapper;
    private final AtomicLong fallbackSequence = new AtomicLong(0);

    public record ParsedOutput(String content, String reasoning, List<ToolCall> toolCalls) {
    }

    /**
     * Normalizes content, reasoning, and tool calls after streaming completes.
     */
    public ParsedOutput parse(
            String rawContent,
            String rawReasoning,
            List<ToolCall> nativeToolCalls,
            Set<String> knownToolNames
    ) {
        String content = rawContent == null ? "" : rawContent;
        StringBuilder reasoningBuilder = new StringBuilder(rawReasoning == null ? "" : rawReasoning);

        // Extract inline <think>...</think> tags into reasoning.
        Matcher thinkMatcher = THINK_PATTERN.matcher(content);
        StringBuilder cleanedContent = new StringBuilder();
        while (thinkMatcher.find()) {
            String thought = thinkMatcher.group(1).trim();
            if (!thought.isEmpty()) {
                if (!reasoningBuilder.isEmpty()) {
                    reasoningBuilder.append("\n\n");
                }
                reasoningBuilder.append(thought);
            }
            thinkMatcher.appendReplacement(cleanedContent, "");
        }
        thinkMatcher.appendTail(cleanedContent);
        content = cleanedContent.toString().trim();

        List<ToolCall> resolvedTools = nativeToolCalls == null
                ? new ArrayList<>()
                : new ArrayList<>(nativeToolCalls);

        if (resolvedTools.isEmpty() && !content.isEmpty()) {
            content = extractFallbackToolCalls(content, resolvedTools, knownToolNames);
        }

        return new ParsedOutput(content, reasoningBuilder.toString().trim(), resolvedTools);
    }

    private String extractFallbackToolCalls(
            String content,
            List<ToolCall> outToolCalls,
            Set<String> knownToolNames
    ) {
        String remaining = content;

        // 1) Explicit <tool_call>{...}</tool_call> tags
        Matcher tagMatcher = TOOL_CALL_TAG_PATTERN.matcher(remaining);
        StringBuilder afterTags = new StringBuilder();
        while (tagMatcher.find()) {
            ToolCall parsed = tryParseToolJson(tagMatcher.group(1), knownToolNames, false, true);
            if (parsed != null) {
                outToolCalls.add(parsed);
                tagMatcher.appendReplacement(afterTags, "");
            } else {
                tagMatcher.appendReplacement(afterTags, Matcher.quoteReplacement(tagMatcher.group(0)));
            }
        }
        tagMatcher.appendTail(afterTags);
        remaining = afterTags.toString();

        // 1b) Qwen3-Coder XML <function=name><parameter=key>value</parameter></function> blocks
        Matcher xmlMatcher = QWEN_XML_TOOL_CALL_PATTERN.matcher(remaining);
        StringBuilder afterXml = new StringBuilder();
        while (xmlMatcher.find()) {
            ToolCall parsed = tryParseQwenXmlToolCall(xmlMatcher.group(1), xmlMatcher.group(2), knownToolNames);
            if (parsed != null) {
                outToolCalls.add(parsed);
                xmlMatcher.appendReplacement(afterXml, "");
            } else {
                xmlMatcher.appendReplacement(afterXml, Matcher.quoteReplacement(xmlMatcher.group(0)));
            }
        }
        xmlMatcher.appendTail(afterXml);
        remaining = afterXml.toString();

        // 2) Fenced JSON blocks containing {"name": "...", "arguments": {...}}
        Matcher fencedMatcher = FENCED_JSON_PATTERN.matcher(remaining);
        StringBuilder afterFenced = new StringBuilder();
        while (fencedMatcher.find()) {
            ToolCall parsed = tryParseToolJson(fencedMatcher.group(1), knownToolNames, true, true);
            if (parsed != null) {
                outToolCalls.add(parsed);
                fencedMatcher.appendReplacement(afterFenced, "");
            } else {
                fencedMatcher.appendReplacement(afterFenced, Matcher.quoteReplacement(fencedMatcher.group(0)));
            }
        }
        fencedMatcher.appendTail(afterFenced);
        remaining = afterFenced.toString();

        // 3) Bare JSON object if the remaining response is a single tool call JSON
        String trimmed = remaining.trim();
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            ToolCall parsed = tryParseToolJson(trimmed, knownToolNames, false, true);
            if (parsed != null) {
                outToolCalls.add(parsed);
                return "";
            }
        }

        // 4) Embedded bare JSON tool call(s) surrounded by prose
        remaining = extractEmbeddedJsonToolCalls(remaining, outToolCalls, knownToolNames);
        return remaining.replaceAll("\\n{3,}", "\n\n").trim();
    }

    private String extractEmbeddedJsonToolCalls(
            String content,
            List<ToolCall> outToolCalls,
            Set<String> knownToolNames
    ) {
        StringBuilder cleaned = new StringBuilder();
        int cursor = 0;

        while (cursor < content.length()) {
            int openIdx = content.indexOf('{', cursor);
            if (openIdx < 0) {
                cleaned.append(content, cursor, content.length());
                break;
            }
            cleaned.append(content, cursor, openIdx);

            int closeIdx = findMatchingClosingBrace(content, openIdx);
            if (closeIdx < 0) {
                cleaned.append(content, openIdx, content.length());
                break;
            }

            String candidate = content.substring(openIdx, closeIdx + 1);
            ToolCall parsed = tryParseToolJson(candidate, knownToolNames, true, true);
            if (parsed != null) {
                outToolCalls.add(parsed);
                cursor = closeIdx + 1;
            } else {
                cleaned.append('{');
                cursor = openIdx + 1;
            }
        }

        return cleaned.toString();
    }

    private int findMatchingClosingBrace(String text, int openIndex) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;

        for (int i = openIndex; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
            } else {
                if (c == '"') {
                    inString = true;
                } else if (c == '{') {
                    depth++;
                } else if (c == '}') {
                    depth--;
                    if (depth == 0) {
                        return i;
                    }
                }
            }
        }
        return -1;
    }

    private ToolCall tryParseQwenXmlToolCall(
            String rawToolName,
            String body,
            Set<String> knownToolNames
    ) {
        String toolName = rawToolName == null ? "" : rawToolName.trim();
        if (toolName.isEmpty()) {
            return null;
        }
        if (knownToolNames != null && !knownToolNames.isEmpty() && !knownToolNames.contains(toolName)) {
            return null;
        }

        java.util.Map<String, Object> argsMap = new java.util.LinkedHashMap<>();
        Matcher paramMatcher = QWEN_XML_PARAM_PATTERN.matcher(body == null ? "" : body);
        while (paramMatcher.find()) {
            String key = paramMatcher.group(1).trim();
            String value = paramMatcher.group(2);
            // Strip only a single leading and trailing newline emitted by Qwen3-Coder's XML template.
            if (value.startsWith("\r\n")) {
                value = value.substring(2);
            } else if (value.startsWith("\n")) {
                value = value.substring(1);
            }
            if (value.endsWith("\r\n")) {
                value = value.substring(0, value.length() - 2);
            } else if (value.endsWith("\n")) {
                value = value.substring(0, value.length() - 1);
            }

            if (INT_PARAM_NAMES.contains(key)) {
                try {
                    argsMap.put(key, Integer.parseInt(value.trim()));
                    continue;
                } catch (NumberFormatException ignored) {
                    // Keep raw string if not a valid integer.
                }
            } else if (BOOL_PARAM_NAMES.contains(key)) {
                String trimmedBool = value.trim().toLowerCase();
                if ("true".equals(trimmedBool) || "false".equals(trimmedBool)) {
                    argsMap.put(key, Boolean.parseBoolean(trimmedBool));
                    continue;
                }
            }
            argsMap.put(key, value);
        }

        String argsJson = objectMapper.writeValueAsString(argsMap);
        return ToolCall.builder()
                .id("call_fallback_" + fallbackSequence.incrementAndGet())
                .type("function")
                .function(ToolCall.FunctionCall.builder()
                        .name(toolName)
                        .arguments(argsJson)
                        .build())
                .build();
    }

    private ToolCall tryParseToolJson(
            String jsonText,
            Set<String> knownToolNames,
            boolean requireArgsField,
            boolean emitKnownToolOnInvalidJson
    ) {
        JsonNode root = parseJsonLenient(jsonText);
        if (root != null) {
            if (!root.isObject() || !root.hasNonNull("name")) {
                return null;
            }
            if (requireArgsField && !root.has("arguments") && !root.has("parameters")) {
                return null;
            }
            String toolName = root.get("name").asString("").trim();
            if (toolName.isEmpty()) {
                return null;
            }
            if (knownToolNames != null && !knownToolNames.isEmpty() && !knownToolNames.contains(toolName)) {
                return null;
            }

            JsonNode argsNode = root.has("arguments") ? root.get("arguments") : root.get("parameters");
            String argsJson;
            if (argsNode == null || argsNode.isNull()) {
                argsJson = "{}";
            } else if (argsNode.isString()) {
                argsJson = argsNode.asString();
            } else {
                argsJson = objectMapper.writeValueAsString(argsNode);
            }

            return ToolCall.builder()
                    .id("call_fallback_" + fallbackSequence.incrementAndGet())
                    .type("function")
                    .function(ToolCall.FunctionCall.builder()
                            .name(toolName)
                            .arguments(argsJson)
                            .build())
                    .build();
        }

        if (emitKnownToolOnInvalidJson && knownToolNames != null && !knownToolNames.isEmpty()) {
            Matcher nameMatcher = TOOL_NAME_HINT_PATTERN.matcher(jsonText);
            if (nameMatcher.find()) {
                String hintedName = nameMatcher.group(1).trim();
                boolean hasArgs = jsonText.contains("\"arguments\"") || jsonText.contains("\"parameters\"");
                if (knownToolNames.contains(hintedName) && (!requireArgsField || hasArgs)) {
                    return ToolCall.builder()
                            .id("call_fallback_" + fallbackSequence.incrementAndGet())
                            .type("function")
                            .function(ToolCall.FunctionCall.builder()
                                    .name(hintedName)
                                    .arguments(jsonText)
                                    .build())
                            .build();
                }
            }
        }
        return null;
    }

    private JsonNode parseJsonLenient(String jsonText) {
        try {
            return objectMapper.readTree(jsonText);
        } catch (JacksonException ignored) {
            String sanitized = sanitizeLocalLlmJson(jsonText);
            if (sanitized.equals(jsonText)) {
                return null;
            }
            try {
                return objectMapper.readTree(sanitized);
            } catch (JacksonException ignoredAgain) {
                return null;
            }
        }
    }

    /**
     * Repairs common non-RFC8259 JSON quirks produced by local coding LLMs:
     * string concatenation ({@code "a" + "b"}), raw unescaped newlines/tabs inside strings,
     * and trailing commas before {@code }} or {@code ]}.
     */
    public String sanitizeLocalLlmJson(String rawJson) {
        if (rawJson == null || rawJson.isEmpty()) {
            return "";
        }

        StringBuilder merged = new StringBuilder(rawJson.length());
        boolean inString = false;
        boolean escaped = false;
        int len = rawJson.length();

        for (int i = 0; i < len; i++) {
            char c = rawJson.charAt(i);
            if (inString) {
                if (escaped) {
                    merged.append(c);
                    escaped = false;
                } else if (c == '\\') {
                    merged.append(c);
                    escaped = true;
                } else if (c == '\r') {
                    if (i + 1 < len && rawJson.charAt(i + 1) == '\n') {
                        i++;
                    }
                    merged.append("\\n");
                } else if (c == '\n') {
                    merged.append("\\n");
                } else if (c == '\t') {
                    merged.append("\\t");
                } else if (c == '"') {
                    int nextStringOpen = findConcatenatedStringStart(rawJson, i + 1);
                    if (nextStringOpen >= 0) {
                        i = nextStringOpen; // Stay inString and merge seamlessly.
                    } else {
                        merged.append('"');
                        inString = false;
                    }
                } else {
                    merged.append(c);
                }
            } else {
                merged.append(c);
                if (c == '"') {
                    inString = true;
                }
            }
        }

        return stripTrailingCommas(merged.toString());
    }

    private int findConcatenatedStringStart(String text, int fromIndex) {
        int idx = skipWhitespace(text, fromIndex);
        if (idx >= text.length() || text.charAt(idx) != '+') {
            return -1;
        }
        idx = skipWhitespace(text, idx + 1);
        if (idx < text.length() && text.charAt(idx) == '"') {
            return idx;
        }
        return -1;
    }

    private String stripTrailingCommas(String json) {
        StringBuilder out = new StringBuilder(json.length());
        boolean inString = false;
        boolean escaped = false;

        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (inString) {
                out.append(c);
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
            } else {
                if (c == '"') {
                    inString = true;
                    out.append(c);
                } else if (c == ',') {
                    int next = skipWhitespace(json, i + 1);
                    if (next < json.length() && (json.charAt(next) == '}' || json.charAt(next) == ']')) {
                        continue; // Drop trailing comma.
                    }
                    out.append(c);
                } else {
                    out.append(c);
                }
            }
        }
        return out.toString();
    }

    private int skipWhitespace(String text, int start) {
        int idx = start;
        while (idx < text.length() && Character.isWhitespace(text.charAt(idx))) {
            idx++;
        }
        return idx;
    }
}
