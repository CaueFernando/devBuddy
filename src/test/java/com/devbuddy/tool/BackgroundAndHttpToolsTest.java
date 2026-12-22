package com.devbuddy.tool;

import com.devbuddy.agent.AgentSession;
import com.devbuddy.agent.CancellationToken;
import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.tool.impl.LocalHttpRequestTool;
import com.devbuddy.tool.impl.ManageBackgroundProcessTool;
import com.devbuddy.tool.impl.RunCommandTool;
import com.devbuddy.workspace.BackgroundProcessManager;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class BackgroundAndHttpToolsTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void runCommandBackgroundAndManageToolLifecycle(@TempDir Path workspace) throws Exception {
        DevBuddyProperties props = new DevBuddyProperties();
        BackgroundProcessManager manager = new BackgroundProcessManager();
        RunCommandTool runTool = new RunCommandTool(props, manager);
        ManageBackgroundProcessTool manageTool = new ManageBackgroundProcessTool(manager);

        AgentSession session = new AgentSession("s-tools", "Tools", workspace.toString());
        ToolContext ctx = ToolContext.builder()
                .session(session)
                .workspaceRoot(workspace)
                .agentName("main")
                .cancellationToken(new CancellationToken())
                .build();

        boolean isWindows = System.getProperty("os.name", "").toLowerCase().contains("win");
        String cmd = isWindows
                ? "Write-Output 'BOOT_OK_123'; Start-Sleep -Seconds 30"
                : "echo 'BOOT_OK_123'; sleep 30";

        try {
            ToolResult startRes = runTool.execute(
                    objectMapper.readTree("{\"command\":\"" + cmd + "\",\"background\":true,\"startup_wait_seconds\":6,\"ready_pattern\":\"BOOT_OK_123\"}"),
                    ctx
            );
            assertThat(startRes.success()).isTrue();
            assertThat(startRes.output()).contains("[BACKGROUND]").contains("BOOT_OK_123").contains("process_id: bg-");

            ToolResult listRes = manageTool.execute(objectMapper.readTree("{\"action\":\"list\"}"), ctx);
            assertThat(listRes.success()).isTrue();
            assertThat(listRes.output()).contains("RUNNING").contains("bg-");

            String pid = extractProcessId(startRes.output());
            ToolResult logsRes = manageTool.execute(
                    objectMapper.readTree("{\"action\":\"logs\",\"process_id\":\"" + pid + "\",\"tail_lines\":50}"),
                    ctx
            );
            assertThat(logsRes.success()).isTrue();
            assertThat(logsRes.output()).contains("BOOT_OK_123");

            ToolResult stopRes = manageTool.execute(
                    objectMapper.readTree("{\"action\":\"stop\",\"process_id\":\"" + pid + "\"}"),
                    ctx
            );
            assertThat(stopRes.success()).isTrue();
            assertThat(stopRes.output()).contains("Processo encerrado");
        } finally {
            manager.stopAllForSession("s-tools");
        }
    }

    @Test
    void localHttpRequestSupportsLoopbackGetPostAndBlocksExternalHosts(@TempDir Path workspace) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/hello", exchange -> {
            byte[] resp = "{\"message\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, resp.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(resp);
            }
        });
        server.createContext("/api/echo", exchange -> {
            byte[] req = exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(201, req.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(req);
            }
        });
        server.start();
        int port = server.getAddress().getPort();

        try {
            LocalHttpRequestTool tool = new LocalHttpRequestTool();
            ToolContext ctx = ToolContext.builder()
                    .workspaceRoot(workspace)
                    .agentName("main")
                    .cancellationToken(new CancellationToken())
                    .build();

            ToolResult getRes = tool.execute(
                    objectMapper.readTree("{\"url\":\"http://127.0.0.1:" + port + "/api/hello\"}"),
                    ctx
            );
            assertThat(getRes.success()).isTrue();
            assertThat(getRes.output()).contains("HTTP 200").contains("{\"message\":\"ok\"}");

            ToolResult postRes = tool.execute(
                    objectMapper.readTree("{\"url\":\"http://127.0.0.1:" + port + "/api/echo\",\"method\":\"POST\",\"body\":\"{\\\"x\\\":42}\"}"),
                    ctx
            );
            assertThat(postRes.success()).isTrue();
            assertThat(postRes.output()).contains("HTTP 201").contains("{\"x\":42}");

            ToolResult blocked = tool.execute(
                    objectMapper.readTree("{\"url\":\"https://example.com/\"}"),
                    ctx
            );
            assertThat(blocked.success()).isFalse();
            assertThat(blocked.output()).contains("permite apenas hosts locais");

            ToolResult blockedProtectedPort = tool.execute(
                    objectMapper.readTree("{\"url\":\"http://127.0.0.1:8080/api/system/status\"}"),
                    ctx
            );
            assertThat(blockedProtectedPort.success()).isFalse();
            assertThat(blockedProtectedPort.output()).contains("BLOQUEADO").contains("8080");
        } finally {
            server.stop(0);
        }
    }

    private String extractProcessId(String output) {
        for (String line : output.split("\\R")) {
            if (line.startsWith("process_id:")) {
                return line.substring("process_id:".length()).trim();
            }
        }
        throw new AssertionError("process_id not found in: " + output);
    }
}
