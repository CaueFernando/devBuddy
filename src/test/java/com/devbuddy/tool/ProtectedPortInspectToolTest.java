package com.devbuddy.tool;

import com.devbuddy.agent.CancellationToken;
import com.devbuddy.tool.impl.InspectWebPageTool;
import com.devbuddy.workspace.BrowserInspectionService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class ProtectedPortInspectToolTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void blocksInspectingDevBuddyProtectedPortWithoutLaunchingBrowser(@TempDir Path workspace) throws Exception {
        BrowserInspectionService failingBrowser = new BrowserInspectionService(null, null, null) {
            @Override
            public InspectionResult inspect(InspectionRequest request) {
                throw new AssertionError("Browser should never be launched for protected port!");
            }
        };

        InspectWebPageTool tool = new InspectWebPageTool(failingBrowser, 8080);
        ToolContext ctx = ToolContext.builder()
                .workspaceRoot(workspace)
                .agentName("worker-t-01.1")
                .cancellationToken(new CancellationToken())
                .build();

        ToolResult localhostBlocked = tool.execute(
                objectMapper.readTree("{\"url\":\"http://localhost:8080/\"}"),
                ctx
        );
        assertThat(localhostBlocked.success()).isFalse();
        assertThat(localhostBlocked.output()).contains("BLOQUEADO").contains("8080").contains("8081");

        ToolResult ipv4Blocked = tool.execute(
                objectMapper.readTree("{\"url\":\"http://127.0.0.1:8080/index.html\"}"),
                ctx
        );
        assertThat(ipv4Blocked.success()).isFalse();
        assertThat(ipv4Blocked.output()).contains("BLOQUEADO").contains("8080");
    }
}
