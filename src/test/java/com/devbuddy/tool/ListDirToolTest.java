package com.devbuddy.tool;

import com.devbuddy.agent.CancellationToken;
import com.devbuddy.tool.impl.ListDirTool;
import com.devbuddy.workspace.WorkspaceGuard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class ListDirToolTest {

    private final ListDirTool listDirTool = new ListDirTool(new WorkspaceGuard());
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void compactsSingleChildJavaPackageChains(@TempDir Path tempDir) throws Exception {
        Path pkg = tempDir.resolve("src/main/java/com/example/jcalc");
        Files.createDirectories(pkg);
        Files.writeString(pkg.resolve("App.java"), "class App {}");
        Files.writeString(tempDir.resolve("pom.xml"), "<project/>");

        ToolContext ctx = ToolContext.builder()
                .workspaceRoot(tempDir)
                .agentName("test")
                .subagentDepth(0)
                .cancellationToken(new CancellationToken())
                .build();

        ToolResult result = listDirTool.execute(objectMapper.createObjectNode(), ctx);
        assertThat(result.success()).isTrue();
        assertThat(result.output())
                .contains("src/main/java/com/example/jcalc/")
                .contains("App.java")
                .contains("pom.xml");
    }
}
