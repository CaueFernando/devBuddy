package com.devbuddy.workspace;

import com.devbuddy.config.DevBuddyProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebResearchServiceTest {

    private HttpServer server;
    private int port;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        port = server.getAddress().getPort();
        server.start();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void blocksLocalHostsWhenAllowLocalHostsIsFalse() {
        DevBuddyProperties props = new DevBuddyProperties();
        props.getWeb().setAllowLocalHosts(false);
        WebResearchService service = new WebResearchService(props);

        assertThatThrownBy(() -> service.fetch("http://127.0.0.1:" + port + "/page", 1000))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("bloqueado");

        assertThatThrownBy(() -> service.fetch("http://localhost:" + port + "/page", 1000))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("bloqueado");

        assertThatThrownBy(() -> service.fetch("file:///etc/passwd", 1000))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("http/https");
    }

    @Test
    void fetchesCleansHtmlTruncatesFollowsRedirectsAndRejectsBinary() {
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().set("Location", "/doc");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });

        server.createContext("/doc", exchange -> {
            String html = """
                    <!DOCTYPE html>
                    <html>
                    <head>
                      <title>Spring Boot &amp; Gemma 4</title>
                      <style>body { color: red; }</style>
                      <script>console.log('ignored script');</script>
                    </head>
                    <body>
                      <nav><a href="/">Menu ignorado</a></nav>
                      <main>
                        <h1>Guia R&aacute;pido</h1>
                        <p>Conte&uacute;do principal &mdash; Spring Boot 4.2 &amp; Jackson 3.</p>
                        <p>%s</p>
                      </main>
                      <footer>Rodape ignorado</footer>
                    </body>
                    </html>
                    """.formatted("Linha de texto longa para teste de truncamento. ".repeat(40));
            byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });

        server.createContext("/binary", exchange -> {
            byte[] bytes = new byte[]{1, 2, 3, 4};
            exchange.getResponseHeaders().set("Content-Type", "application/pdf");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });

        DevBuddyProperties props = new DevBuddyProperties();
        props.getWeb().setAllowLocalHosts(true);
        props.getWeb().setMaxFetchChars(600);
        WebResearchService service = new WebResearchService(props);

        WebResearchService.FetchOutcome outcome = service.fetch("http://127.0.0.1:" + port + "/redirect", 600);
        assertThat(outcome.statusCode()).isEqualTo(200);
        assertThat(outcome.finalUrl()).isEqualTo("http://127.0.0.1:" + port + "/doc");
        assertThat(outcome.title()).isEqualTo("Spring Boot & Gemma 4");
        assertThat(outcome.text())
                .contains("Spring Boot 4.2 & Jackson 3.")
                .doesNotContain("ignored script")
                .doesNotContain("color: red")
                .doesNotContain("Menu ignorado")
                .doesNotContain("Rodape ignorado");
        assertThat(outcome.truncated()).isTrue();
        assertThat(outcome.text().length()).isLessThanOrEqualTo(600);

        assertThatThrownBy(() -> service.fetch("http://127.0.0.1:" + port + "/binary", 1000))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("binário");
    }

    @Test
    void parsesDuckDuckGoSearchHtmlAndUnwrapsRedirectUrls() {
        String targetUrl = "https://spring.io/projects/spring-boot";
        String ddgLink = "//duckduckgo.com/l/?uddg=" + URLEncoder.encode(targetUrl, StandardCharsets.UTF_8) + "&rut=abc";

        server.createContext("/search", exchange -> {
            String html = """
                    <html><body>
                      <div class="result">
                        <a class="result__a" href="%s">Spring Boot &amp; Docs</a>
                        <a class="result__snippet" href="%s">Official <b>Spring Boot</b> documentation page.</a>
                      </div>
                      <div class="result">
                        <a class="result__a" href="https://example.com/guide">Example Guide</a>
                        <div class="result__snippet">Simple frontend guide.</div>
                      </div>
                    </body></html>
                    """.formatted(ddgLink, ddgLink);
            byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });

        DevBuddyProperties props = new DevBuddyProperties();
        props.getWeb().setAllowLocalHosts(true);
        props.getWeb().setSearchEndpoint("http://127.0.0.1:" + port + "/search");
        WebResearchService service = new WebResearchService(props);

        List<WebResearchService.SearchHit> hits = service.search("spring boot", 5);
        assertThat(hits).hasSize(2);
        assertThat(hits.get(0).title()).isEqualTo("Spring Boot & Docs");
        assertThat(hits.get(0).url()).isEqualTo(targetUrl);
        assertThat(hits.get(0).snippet()).contains("Official Spring Boot documentation page.");
        assertThat(hits.get(1).url()).isEqualTo("https://example.com/guide");
    }
}
