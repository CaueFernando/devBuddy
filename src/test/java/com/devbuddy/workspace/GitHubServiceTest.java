package com.devbuddy.workspace;

import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.config.DevBuddySettingsService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GitHubServiceTest {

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
    void connectsValidatesMasksCreatesRepoAndDisconnects(@TempDir Path tempDir) {
        AtomicReference<String> authHeader = new AtomicReference<>();
        AtomicInteger userStatus = new AtomicInteger(200);
        AtomicInteger repoStatus = new AtomicInteger(201);

        server.createContext("/user", exchange -> {
            authHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            if (userStatus.get() == 200) {
                writeJson(exchange, 200, """
                        {
                          "login": "devuser",
                          "name": "Dev User",
                          "html_url": "https://github.com/devuser",
                          "avatar_url": "https://avatars.githubusercontent.com/u/1"
                        }
                        """);
            } else {
                writeJson(exchange, 401, "{\"message\":\"Bad credentials\"}");
            }
        });

        server.createContext("/user/repos", exchange -> {
            if (repoStatus.get() == 201) {
                writeJson(exchange, 201, """
                        {
                          "name": "meu-app",
                          "full_name": "devuser/meu-app",
                          "html_url": "https://github.com/devuser/meu-app",
                          "clone_url": "https://github.com/devuser/meu-app.git",
                          "private": true,
                          "default_branch": "main"
                        }
                        """);
            } else {
                writeJson(exchange, 422, "{\"message\":\"Repository creation failed.\",\"errors\":[{\"message\":\"name already exists\"}]}");
            }
        });

        DevBuddyProperties props = new DevBuddyProperties();
        props.getGithub().setApiBaseUrl("http://127.0.0.1:" + port);
        props.getStorage().setSettingsFile(tempDir.resolve("settings.json").toString());

        ObjectMapper mapper = new ObjectMapper();
        DevBuddySettingsService settings = new DevBuddySettingsService(props, mapper);
        GitHubService service = new GitHubService(HttpClient.newHttpClient(), mapper, props, settings);

        // Invalid token -> 401
        userStatus.set(401);
        assertThatThrownBy(() -> service.connect("ghp_badtoken1234"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("inválido");

        // Valid token -> 200
        userStatus.set(200);
        GitHubService.GitHubAccountStatus status = service.connect("ghp_secretToken9876");
        assertThat(authHeader.get()).isEqualTo("Bearer ghp_secretToken9876");
        assertThat(status.connected()).isTrue();
        assertThat(status.username()).isEqualTo("devuser");
        assertThat(status.displayName()).isEqualTo("Dev User");
        assertThat(status.maskedToken()).isEqualTo("ghp_...9876");
        assertThat(status.maskedToken()).doesNotContain("secretToken");

        // Create repo -> 201
        GitHubService.CreatedRepo repo = service.createRepository("meu-app", "Teste", true);
        assertThat(repo.fullName()).isEqualTo("devuser/meu-app");
        assertThat(repo.cloneUrl()).isEqualTo("https://github.com/devuser/meu-app.git");
        assertThat(repo.isPrivate()).isTrue();

        // Duplicate repo -> 422
        repoStatus.set(422);
        assertThatThrownBy(() -> service.createRepository("meu-app", "Teste", true))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("name already exists");

        // Disconnect
        service.disconnect();
        assertThat(service.resolveActiveToken()).isEmpty();
    }

    private static void writeJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
