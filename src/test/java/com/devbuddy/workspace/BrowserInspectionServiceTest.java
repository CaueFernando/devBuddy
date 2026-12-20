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
}
