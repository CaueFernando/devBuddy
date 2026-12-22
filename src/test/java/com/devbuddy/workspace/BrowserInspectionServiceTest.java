package com.devbuddy.workspace;

import com.devbuddy.config.DevBuddyProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BrowserInspectionServiceTest {

    @Test
    void validatesOnlyLoopbackAndWorkspaceFileUrls(@TempDir Path workspace) throws Exception {
        DevBuddyProperties props = new DevBuddyProperties();
        BrowserInspectionService service = new BrowserInspectionService(props, new WorkspaceGuard(), new ObjectMapper());

        assertThat(service.validateTargetUrl("http://localhost:8081/test", workspace).getHost()).isEqualTo("localhost");
        assertThat(service.validateTargetUrl("http://127.0.0.1:3000", workspace).getHost()).isEqualTo("127.0.0.1");

        Path html = workspace.resolve("index.html");
        Files.writeString(html, "<h1>Hi</h1>", StandardCharsets.UTF_8);
        assertThat(service.validateTargetUrl(html.toUri().toString(), workspace).getScheme()).isEqualTo("file");

        assertThatThrownBy(() -> service.validateTargetUrl("https://example.com", workspace))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("apenas URLs locais");
    }

    @Test
    void capturesScreenshotAndDetectsConsoleErrorsBrokenImagesAndOverflow(@TempDir Path workspace) throws Exception {
        DevBuddyProperties props = new DevBuddyProperties();
        BrowserInspectionService service = new BrowserInspectionService(props, new WorkspaceGuard(), new ObjectMapper());
        Assumptions.assumeTrue(service.findBrowserExecutable().isPresent(), "No local Chrome/Edge found");

        String html = """
                <!DOCTYPE html>
                <html>
                <head><meta charset="utf-8"><title>Audit Test</title></head>
                <body style="margin:0;">
                  <h1>Painel de Teste</h1>
                  <div style="width: 2400px; height: 40px; background: #2563eb;">wide</div>
                  <img src="/missing-image.png" alt="broken">
                  <button type="button">Clique</button>
                  <script>
                    console.error("BOOM_CONSOLE_ERROR");
                  </script>
                </body>
                </html>
                """;

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            if (exchange.getRequestURI().getPath().equals("/missing-image.png")) {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
                return;
            }
            byte[] body = html.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        int port = server.getAddress().getPort();

        try {
            BrowserInspectionService.InspectionResult result = service.inspect(
                    new BrowserInspectionService.InspectionRequest(
                            "http://127.0.0.1:" + port + "/",
                            workspace,
                            1024,
                            720,
                            false,
                            800,
                            "h1"
                    )
            );

            assertThat(result.success()).isTrue();
            assertThat(result.consoleErrors()).anyMatch(err -> err.contains("BOOM_CONSOLE_ERROR"));
            assertThat(result.networkErrors()).anyMatch(err -> err.contains("404"));
            assertThat(result.report()).contains("Overflow horizontal detectado");
            assertThat(result.report()).contains("Imagens quebradas");
            assertThat(result.imageDataUrls()).hasSize(1);
            assertThat(result.imageDataUrls().getFirst()).startsWith("data:image/jpeg;base64,");
            assertThat(result.screenshotPaths()).hasSize(1);
            assertThat(Files.exists(result.screenshotPaths().getFirst())).isTrue();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void executesInteractiveActionsUploadClickAssertTextAndCheckCanvas(@TempDir Path workspace) throws Exception {
        DevBuddyProperties props = new DevBuddyProperties();
        BrowserInspectionService service = new BrowserInspectionService(props, new WorkspaceGuard(), new ObjectMapper());
        Assumptions.assumeTrue(service.findBrowserExecutable().isPresent(), "No local Chrome/Edge found");

        Files.writeString(workspace.resolve("sample.sfc"), "SNES_DUMMY", StandardCharsets.UTF_8);

        String html = """
                <!DOCTYPE html>
                <html>
                <head><meta charset="utf-8"><title>Interactive Test</title></head>
                <body style="margin:16px; background:#0b0d12; color:#fff;">
                  <input type="file" id="romFile">
                  <button id="drawBtn" type="button">Renderizar</button>
                  <div id="status">aguardando</div>
                  <canvas id="stage" width="120" height="80"></canvas>
                  <script>
                    document.getElementById('romFile').addEventListener('change', (e) => {
                      const f = e.target.files[0];
                      document.getElementById('status').textContent = f ? ('rom=' + f.name) : 'vazio';
                    });
                    document.getElementById('drawBtn').addEventListener('click', () => {
                      const c = document.getElementById('stage');
                      const ctx = c.getContext('2d');
                      ctx.fillStyle = '#0f172a';
                      ctx.fillRect(0, 0, c.width, c.height);
                      ctx.fillStyle = '#22c55e';
                      ctx.fillRect(20, 20, 60, 40);
                    });
                  </script>
                </body>
                </html>
                """;

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = html.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        int port = server.getAddress().getPort();

        try {
            BrowserInspectionService.InspectionResult result = service.inspect(
                    new BrowserInspectionService.InspectionRequest(
                            "http://127.0.0.1:" + port + "/",
                            workspace,
                            1024,
                            720,
                            false,
                            400,
                            "#romFile",
                            java.util.List.of(
                                    new BrowserInspectionService.BrowserAction("upload_file", "#romFile", "sample.sfc", 200),
                                    new BrowserInspectionService.BrowserAction("click", "#drawBtn", "", 200),
                                    new BrowserInspectionService.BrowserAction("assert_text", "#status", "rom=sample.sfc", 0),
                                    new BrowserInspectionService.BrowserAction("check_canvas", "#stage", "", 0)
                            )
                    )
            );

            assertThat(result.success()).isTrue();
            assertThat(result.report())
                    .contains("Ações Interativas Executadas")
                    .contains("[OK] `upload_file`")
                    .contains("[OK] `click`")
                    .contains("[OK] `assert_text`")
                    .contains("[OK] `check_canvas`")
                    .contains("hasNonUniformPixels=true")
                    .contains("canvases=1");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void capturesConsoleLogsNetworkSummaryEvalJsAndDistinguishesBlankVsRenderedCanvas(@TempDir Path workspace) throws Exception {
        DevBuddyProperties props = new DevBuddyProperties();
        BrowserInspectionService service = new BrowserInspectionService(props, new WorkspaceGuard(), new ObjectMapper());
        Assumptions.assumeTrue(service.findBrowserExecutable().isPresent(), "No local Chrome/Edge found");

        String html = """
                <!DOCTYPE html>
                <html>
                <head><meta charset="utf-8"><title>Emulator Diag Test</title></head>
                <body style="margin:12px; background:#0b0d12; color:#fff;">
                  <canvas id="hidden-canvas" width="200" height="120" style="display:none;"></canvas>
                  <canvas id="blank-canvas" width="100" height="80" style="display:block; background:#000;"></canvas>
                  <canvas id="live-canvas" width="240" height="160" style="display:block;"></canvas>
                  <script src="/mock-engine.js"></script>
                </body>
                </html>
                """;
        String mockJs = """
                window.EJS_STATUS = 'BOOTED_OK';
                console.log('EJS_READY_LOG');
                const lc = document.getElementById('live-canvas');
                const lctx = lc.getContext('2d');
                lctx.fillStyle = '#0f172a';
                lctx.fillRect(0, 0, lc.width, lc.height);
                lctx.fillStyle = '#3b82f6';
                lctx.fillRect(20, 20, 120, 80);
                lctx.fillStyle = '#22c55e';
                lctx.fillRect(100, 50, 80, 70);
                """;

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            if ("/mock-engine.js".equals(exchange.getRequestURI().getPath())) {
                byte[] js = mockJs.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/javascript; charset=utf-8");
                exchange.sendResponseHeaders(200, js.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(js);
                }
                return;
            }
            byte[] body = html.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        int port = server.getAddress().getPort();

        try {
            BrowserInspectionService.InspectionResult result = service.inspect(
                    new BrowserInspectionService.InspectionRequest(
                            "http://127.0.0.1:" + port + "/",
                            workspace,
                            1024,
                            720,
                            false,
                            400,
                            "#live-canvas",
                            java.util.List.of(
                                    new BrowserInspectionService.BrowserAction("eval_js", "", "window.EJS_STATUS", 0),
                                    new BrowserInspectionService.BrowserAction("check_canvas", "#blank-canvas", "", 0),
                                    new BrowserInspectionService.BrowserAction("check_canvas", "canvas", "", 0)
                            )
                    )
            );

            assertThat(result.success()).isTrue();
            assertThat(result.report())
                    .contains("EJS_READY_LOG")
                    .contains("/mock-engine.js")
                    .contains("[OK] `eval_js`")
                    .contains("BOOTED_OK")
                    .contains("[FAIL] `check_canvas` (#blank-canvas)")
                    .contains("hasNonUniformPixels=false")
                    .contains("[OK] `check_canvas` (canvas)")
                    .contains("id=live-canvas")
                    .contains("hasNonUniformPixels=true")
                    .contains("canvases=3 (visible=2)");
        } finally {
            server.stop(0);
        }
    }
}
