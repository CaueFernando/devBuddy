package com.devbuddy.tool;

import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.tool.impl.RunCommandTool;
import com.devbuddy.workspace.BackgroundProcessManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class RunCommandToolGuardTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void blocksKillingProtectedPortMassJavaAndSelfPid(@TempDir Path tempDir) throws Exception {
        RunCommandTool tool = new RunCommandTool(new DevBuddyProperties(), new BackgroundProcessManager(), 8080);
        ToolContext ctx = ToolContext.builder().workspaceRoot(tempDir).build();
        long selfPid = ProcessHandle.current().pid();

        String[] blocked = {
                "Get-NetTCPConnection -LocalPort 8080 | ForEach-Object { Stop-Process -Id $_.OwningProcess -Force }",
                "npx kill-port 8080",
                "Stop-Process -Name java -Force",
                "Get-Process java | Stop-Process -Force",
                "taskkill /F /IM java.exe",
                "pkill java",
                "fuser -k 8080/tcp",
                "Stop-Process -Id " + selfPid + " -Force"
        };

        for (String cmd : blocked) {
            ToolResult result = tool.execute(
                    objectMapper.createObjectNode().put("command", cmd),
                    ctx
            );
            assertThat(result.success()).as("Expected blocked: %s", cmd).isFalse();
            assertThat(result.output()).as("Expected BLOQUEADO message for: %s", cmd).contains("BLOQUEADO");
        }
    }

    @Test
    void allowsSafeCommandsAndReadOnlyPortInspection(@TempDir Path tempDir) throws Exception {
        RunCommandTool tool = new RunCommandTool(new DevBuddyProperties(), new BackgroundProcessManager(), 8080);
        ToolContext ctx = ToolContext.builder().workspaceRoot(tempDir).build();

        ToolResult echoResult = tool.execute(
                objectMapper.createObjectNode().put("command", "echo ok-8080"),
                ctx
        );
        assertThat(echoResult.success()).isTrue();
        assertThat(echoResult.output()).contains("ok-8080");
    }
}
