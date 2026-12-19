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

    @Test
    void completesOauthDeviceFlowAndConnectsAccount(@TempDir Path tempDir) {
        AtomicInteger pollCount = new AtomicInteger(0);

        server.createContext("/login/device/code", exchange -> writeJson(exchange, 200, """
                {
                  "device_code": "dev-code-123",
                  "user_code": "ABCD-1234",
                  "verification_uri": "https://github.com/login/device",
                  "expires_in": 900,
                  "interval": 2
                }
                """));

        server.createContext("/login/oauth/access_token", exchange -> {
            if (pollCount.incrementAndGet() == 1) {
                writeJson(exchange, 200, "{\"error\":\"authorization_pending\"}");
            } else {
                writeJson(exchange, 200, "{\"access_token\":\"gho_oauthToken5555\",\"token_type\":\"bearer\",\"scope\":\"repo\"}");
            }
        });

        server.createContext("/user", exchange -> writeJson(exchange, 200, """
                {
                  "login": "oauthuser",
                  "name": "OAuth User",
                  "html_url": "https://github.com/oauthuser"
                }
                """));

        DevBuddyProperties props = new DevBuddyProperties();
        props.getGithub().setApiBaseUrl("http://127.0.0.1:" + port);
        props.getGithub().setOauthBaseUrl("http://127.0.0.1:" + port);
        props.getStorage().setSettingsFile(tempDir.resolve("settings.json").toString());

        ObjectMapper mapper = new ObjectMapper();
        DevBuddySettingsService settings = new DevBuddySettingsService(props, mapper);
        GitHubService service = new GitHubService(HttpClient.newHttpClient(), mapper, props, settings);

        GitHubService.DeviceFlowStart start = service.startDeviceFlow("Ov23liTestClientId");
        assertThat(start.userCode()).isEqualTo("ABCD-1234");
        assertThat(start.deviceCode()).isEqualTo("dev-code-123");
        assertThat(service.getEffectiveOauthClientId()).isEqualTo("Ov23liTestClientId");

        GitHubService.DeviceFlowPollResult pending = service.pollDeviceFlow(start.deviceCode(), null);
        assertThat(pending.status()).isEqualTo("pending");
        assertThat(pending.account()).isNull();

        GitHubService.DeviceFlowPollResult connected = service.pollDeviceFlow(start.deviceCode(), null);
        assertThat(connected.status()).isEqualTo("connected");
        assertThat(connected.account()).isNotNull();
        assertThat(connected.account().username()).isEqualTo("oauthuser");
        assertThat(connected.account().maskedToken()).isEqualTo("gho_...5555");
    }

    private static void writeJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
