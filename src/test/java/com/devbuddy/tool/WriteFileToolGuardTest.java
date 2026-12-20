package com.devbuddy.tool;

import com.devbuddy.tool.impl.WriteFileTool;
import com.devbuddy.workspace.UnifiedDiffGenerator;
import com.devbuddy.workspace.WorkspaceGuard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class WriteFileToolGuardTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void blocksDestructiveShrinkAndPreservesOriginalFile(@TempDir Path tempDir) throws Exception {
        WriteFileTool tool = new WriteFileTool(new WorkspaceGuard(), new UnifiedDiffGenerator());
        ToolContext ctx = ToolContext.builder().workspaceRoot(tempDir).build();

        Path target = tempDir.resolve("app.js");
        String original = "line\n".repeat(60);
        Files.writeString(target, original);

        ToolResult result = tool.execute(
                objectMapper.createObjectNode()
                        .put("path", "app.js")
                        .put("content", "short\n".repeat(10)),
                ctx
        );

        assertThat(result.success()).isFalse();
        assertThat(result.output()).contains("BLOQUEADO").contains("edit_file");
        assertThat(Files.readString(target)).isEqualTo(original);
    }

    @Test
    void blocksHtmlOverwriteDroppingCanvasOrLocalScript(@TempDir Path tempDir) throws Exception {
        WriteFileTool tool = new WriteFileTool(new WorkspaceGuard(), new UnifiedDiffGenerator());
        ToolContext ctx = ToolContext.builder().workspaceRoot(tempDir).build();

        Path indexHtml = tempDir.resolve("index.html");
        String originalHtml = """
                <!DOCTYPE html>
                <html>
                <head><title>App</title></head>
                <body>
                <canvas id="screen" width="256" height="224"></canvas>
                """ + "<div>filler</div>\n".repeat(30) + """
                <script src="/js/app.js"></script>
                </body>
                </html>
                """;
        Files.writeString(indexHtml, originalHtml);

        String strippedHtml = """
                <!DOCTYPE html>
                <html>
                <head><title>App</title></head>
                <body>
                <button>Upload ROM</button>
                """ + "<div>other</div>\n".repeat(30) + """
                <script>console.log('inline only');</script>
                </body>
                </html>
                """;

        ToolResult blockedCanvas = tool.execute(
                objectMapper.createObjectNode()
                        .put("path", "index.html")
                        .put("content", strippedHtml),
                ctx
        );
        assertThat(blockedCanvas.success()).isFalse();
        assertThat(blockedCanvas.output()).contains("BLOQUEADO").contains("<canvas>");
        assertThat(Files.readString(indexHtml)).isEqualTo(originalHtml);

        String noLocalScript = originalHtml.replace("<script src=\"/js/app.js\"></script>", "<script>console.log('inline');</script>");
        ToolResult blockedScript = tool.execute(
                objectMapper.createObjectNode()
                        .put("path", "index.html")
                        .put("content", noLocalScript),
                ctx
        );
        assertThat(blockedScript.success()).isFalse();
        assertThat(blockedScript.output()).contains("BLOQUEADO").contains("script");
        assertThat(Files.readString(indexHtml)).isEqualTo(originalHtml);
    }

    @Test
    void allowsExplicitOverrideNewFilesAndSmallOverwrites(@TempDir Path tempDir) throws Exception {
        WriteFileTool tool = new WriteFileTool(new WorkspaceGuard(), new UnifiedDiffGenerator());
        ToolContext ctx = ToolContext.builder().workspaceRoot(tempDir).build();

        // New file
        ToolResult created = tool.execute(
                objectMapper.createObjectNode()
                        .put("path", "new.txt")
                        .put("content", "hello"),
                ctx
        );
        assertThat(created.success()).isTrue();

        // Small file overwrite (<30 lines)
        ToolResult smallOverwrite = tool.execute(
                objectMapper.createObjectNode()
                        .put("path", "new.txt")
                        .put("content", "updated"),
                ctx
        );
        assertThat(smallOverwrite.success()).isTrue();

        // Explicit allow_destructive_overwrite=true on large file
        Path bigFile = tempDir.resolve("big.js");
        Files.writeString(bigFile, "line\n".repeat(60));
        ToolResult override = tool.execute(
                objectMapper.createObjectNode()
                        .put("path", "big.js")
                        .put("content", "rewritten")
                        .put("allow_destructive_overwrite", true),
                ctx
        );
        assertThat(override.success()).isTrue();
        assertThat(Files.readString(bigFile)).isEqualTo("rewritten");
    }
}
