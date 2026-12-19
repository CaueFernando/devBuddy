package com.devbuddy.tool;

import com.devbuddy.agent.CancellationToken;
import com.devbuddy.tool.impl.EditFileTool;
import com.devbuddy.workspace.UnifiedDiffGenerator;
import com.devbuddy.workspace.WorkspaceGuard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class EditFileToolTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final EditFileTool editTool = new EditFileTool(new WorkspaceGuard(), new UnifiedDiffGenerator());

    @Test
    void exactEditUpdatesFileAndReturnsDiff(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("Hello.java");
        Files.writeString(file, "public class Hello {\n    int x = 1;\n}\n", StandardCharsets.UTF_8);

        ObjectNode args = objectMapper.createObjectNode();
        args.put("path", "Hello.java");
        args.put("target", "    int x = 1;");
        args.put("replacement", "    int x = 42;");

        ToolResult result = editTool.execute(args, contextFor(tempDir));
        assertThat(result.success()).isTrue();
        assertThat(result.diff()).contains("-    int x = 1;").contains("+    int x = 42;");
        assertThat(Files.readString(file)).contains("int x = 42;");
    }

    @Test
    void normalizedFallbackHandlesCrlfAndTrailingWhitespace(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("Crlf.txt");
        Files.writeString(file, "line1   \r\nline2\t\r\nline3\r\n", StandardCharsets.UTF_8);

        ObjectNode args = objectMapper.createObjectNode();
        args.put("path", "Crlf.txt");
        args.put("target", "line1\nline2");
        args.put("replacement", "line1\nupdated2");

        ToolResult result = editTool.execute(args, contextFor(tempDir));
        assertThat(result.success()).isTrue();
        assertThat(Files.readString(file)).isEqualTo("line1\r\nupdated2\r\nline3\r\n");
    }

    @Test
    void ambiguousTargetIsRejected(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("Dup.txt");
        Files.writeString(file, "return null;\n// mid\nreturn null;\n", StandardCharsets.UTF_8);

        ObjectNode args = objectMapper.createObjectNode();
        args.put("path", "Dup.txt");
        args.put("target", "return null;");
        args.put("replacement", "return 0;");

        ToolResult result = editTool.execute(args, contextFor(tempDir));
        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("múltiplas vezes");
    }

    @Test
    void missingTargetReturnsClosestRealLinesAndHint(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("index.html");
        Files.writeString(file, """
                <!DOCTYPE html>
                <html>
                <body>
                    <main class="container mx-auto p-6">
                        <h1 class="text-slate-100">JSnes</h1>
                    </main>
                </body>
                </html>
                """, StandardCharsets.UTF_8);

        ObjectNode args = objectMapper.createObjectNode();
        args.put("path", "index.html");
        args.put("target", "    <main class.container mx-auto p-6>");
        args.put("replacement", "    <main class=\"max-w-5xl mx-auto p-6\">");

        ToolResult result = editTool.execute(args, contextFor(tempDir));
        assertThat(result.success()).isFalse();
        assertThat(result.output())
                .contains("Trecho mais próximo encontrado no arquivo real")
                .contains("4:     <main class=\"container mx-auto p-6\">")
                .contains("write_file");
    }

    private ToolContext contextFor(Path root) {
        return ToolContext.builder()
                .workspaceRoot(root)
                .agentName("test")
                .subagentDepth(0)
                .cancellationToken(new CancellationToken())
                .build();
    }
}
