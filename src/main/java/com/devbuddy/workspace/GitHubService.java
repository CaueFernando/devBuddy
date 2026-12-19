package com.devbuddy.workspace;

import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.config.DevBuddySettingsService;
import com.devbuddy.config.DevBuddySettingsService.SettingsData;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Integrates DevBuddy with the GitHub REST API using a locally stored Personal Access Token
 * (or the {@code GITHUB_TOKEN} environment variable) so new projects can automatically create
 * and push to a remote repository.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GitHubService {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);
    private static final String API_VERSION = "2022-11-28";

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final DevBuddyProperties properties;
    private final DevBuddySettingsService settingsService;

    public record GitHubAccountStatus(
            boolean connected,
            String username,
            String displayName,
            String profileUrl,
            String avatarUrl,
            String source,
            String maskedToken,
            boolean defaultPrivate
    ) {
    }

    public record CreatedRepo(
            String name,
            String fullName,
            String htmlUrl,
            String cloneUrl,
            boolean isPrivate,
            String defaultBranch
    ) {
    }

    public record DeviceFlowStart(
            String deviceCode,
            String userCode,
            String verificationUri,
            int expiresIn,
            int interval
    ) {
    }

    public record DeviceFlowPollResult(
            String status,
            GitHubAccountStatus account,
            String message
    ) {
    }

    public String getEffectiveOauthClientId() {
        return settingsService.getEffectiveGithubOauthClientId();
    }

    public DeviceFlowStart startDeviceFlow(String optionalClientId) {
        String clientId = resolveAndPersistClientId(optionalClientId);
        if (clientId.isEmpty()) {
            throw new IllegalArgumentException(
                    "Informe o Client ID do seu GitHub OAuth App (com Device Flow ativado)."
            );
        }

        String form = "client_id=" + urlEncode(clientId) + "&scope=" + urlEncode("repo");
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(normalizedOauthBaseUrl() + "/login/device/code"))
                .timeout(REQUEST_TIMEOUT)
                .header("Accept", "application/json")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("User-Agent", "DevBuddy")
                .POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> response = sendRequest(request, "iniciar login OAuth no GitHub");
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            String details = extractGitHubError(response.body());
            throw new IllegalArgumentException(
                    "GitHub retornou HTTP " + response.statusCode() + " ao iniciar Device Flow: " + details
            );
        }

        JsonNode json = objectMapper.readTree(response.body());
        String error = json.path("error").asString("").trim();
        if (!error.isEmpty()) {
            String desc = json.path("error_description").asString(error).trim();
            throw new IllegalArgumentException("Falha ao iniciar Device Flow: " + desc);
        }

        String deviceCode = json.path("device_code").asString("").trim();
        String userCode = json.path("user_code").asString("").trim();
        String verificationUri = json.path("verification_uri").asString("https://github.com/login/device").trim();
        int expiresIn = json.path("expires_in").asInt(900);
        int interval = Math.max(2, json.path("interval").asInt(5));

        if (deviceCode.isEmpty() || userCode.isEmpty()) {
            throw new IllegalArgumentException("Resposta inesperada do GitHub ao iniciar Device Flow.");
        }
        return new DeviceFlowStart(deviceCode, userCode, verificationUri, expiresIn, interval);
    }

    public DeviceFlowPollResult pollDeviceFlow(String deviceCode, String optionalClientId) {
        String code = deviceCode == null ? "" : deviceCode.trim();
        if (code.isEmpty()) {
            throw new IllegalArgumentException("deviceCode não informado.");
        }
        String clientId = resolveAndPersistClientId(optionalClientId);
        if (clientId.isEmpty()) {
            throw new IllegalArgumentException("Client ID do GitHub OAuth App não configurado.");
        }

        String form = "client_id=" + urlEncode(clientId)
                + "&device_code=" + urlEncode(code)
                + "&grant_type=" + urlEncode("urn:ietf:params:oauth:grant-type:device_code");

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(normalizedOauthBaseUrl() + "/login/oauth/access_token"))
                .timeout(REQUEST_TIMEOUT)
                .header("Accept", "application/json")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("User-Agent", "DevBuddy")
                .POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> response = sendRequest(request, "consultar autorização OAuth no GitHub");
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            return new DeviceFlowPollResult("error", null, "GitHub retornou HTTP " + response.statusCode());
        }

        JsonNode json = objectMapper.readTree(response.body());
        String accessToken = json.path("access_token").asString("").trim();
        if (!accessToken.isEmpty()) {
            GitHubAccountStatus account = connect(accessToken);
            return new DeviceFlowPollResult("connected", account, "Conectado com sucesso!");
        }

        String error = json.path("error").asString("").trim();
        String description = json.path("error_description").asString("").trim();
        return switch (error) {
            case "authorization_pending" -> new DeviceFlowPollResult("pending", null, "Aguardando autorização no navegador...");
            case "slow_down" -> new DeviceFlowPollResult("slow_down", null, "Aguardando autorização no navegador...");
            case "expired_token" -> new DeviceFlowPollResult("expired", null, "Código expirado. Clique em Entrar com GitHub novamente.");
            case "access_denied" -> new DeviceFlowPollResult("denied", null, "Autorização cancelada no GitHub.");
            default -> new DeviceFlowPollResult("error", null, description.isEmpty() ? error : description);
        };
    }

    public GitHubAccountStatus getStatus() {
        SettingsData settings = settingsService.load();
        boolean defaultPrivate = settings.getGithubDefaultPrivate() != null
                ? settings.getGithubDefaultPrivate()
                : properties.getGithub().isDefaultPrivateRepos();

        if (hasText(settings.getGithubToken())) {
            return new GitHubAccountStatus(
                    true,
                    blankToNull(settings.getGithubUsername()),
                    blankToNull(settings.getGithubDisplayName()),
                    blankToNull(settings.getGithubProfileUrl()),
                    blankToNull(settings.getGithubAvatarUrl()),
                    "settings",
                    maskToken(settings.getGithubToken()),
                    defaultPrivate
            );
        }

        String envToken = System.getenv("GITHUB_TOKEN");
        if (hasText(envToken)) {
            return new GitHubAccountStatus(
                    true,
                    null,
                    null,
                    null,
                    null,
                    "env",
                    maskToken(envToken.trim()),
                    defaultPrivate
            );
        }

        return new GitHubAccountStatus(false, null, null, null, null, "none", null, defaultPrivate);
    }

    public GitHubAccountStatus connect(String rawToken) {
        String token = rawToken == null ? "" : rawToken.trim();
        if (token.isEmpty()) {
            throw new IllegalArgumentException("Informe um Personal Access Token válido do GitHub.");
        }

        HttpRequest request = baseRequest("/user", token)
                .GET()
                .build();

        HttpResponse<String> response = sendRequest(request, "validar o token do GitHub");
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            String details = extractGitHubError(response.body());
            if (response.statusCode() == 401) {
                throw new IllegalArgumentException("Token do GitHub inválido ou expirado. " + details);
            }
            throw new IllegalArgumentException(
                    "GitHub retornou HTTP " + response.statusCode() + " ao validar o token: " + details
            );
        }

        JsonNode user = objectMapper.readTree(response.body());
        String username = user.path("login").asString("").trim();
        if (username.isEmpty()) {
            throw new IllegalArgumentException("Resposta inesperada da API do GitHub (login ausente).");
        }
        String displayName = user.path("name").asString("").trim();
        String profileUrl = user.path("html_url").asString("").trim();
        String avatarUrl = user.path("avatar_url").asString("").trim();

        settingsService.saveGitHubAccount(
                token,
                username,
                displayName.isEmpty() ? username : displayName,
                profileUrl.isEmpty() ? null : profileUrl,
                avatarUrl.isEmpty() ? null : avatarUrl
        );

        log.info("Connected GitHub account: {}", username);
        return getStatus();
    }

    public void disconnect() {
        settingsService.clearGitHubAccount();
        log.info("Disconnected stored GitHub account.");
    }

    public CreatedRepo createRepository(String name, String description, boolean isPrivate) {
        String token = resolveActiveToken()
                .orElseThrow(() -> new IllegalStateException(
                        "Nenhuma conta do GitHub está conectada. Vincule um Personal Access Token antes de criar o repositório."
                ));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name.trim());
        body.put("description", description == null ? "" : description.trim());
        body.put("private", isPrivate);
        body.put("auto_init", false);

        String payload = objectMapper.writeValueAsString(body);
        HttpRequest request = baseRequest("/user/repos", token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> response = sendRequest(request, "criar repositório no GitHub");
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            String details = extractGitHubError(response.body());
            if (response.statusCode() == 401) {
                throw new IllegalArgumentException("Token do GitHub inválido ou expirado ao criar o repositório. " + details);
            }
            if (response.statusCode() == 403) {
                throw new IllegalArgumentException(
                        "Permissão insuficiente no token do GitHub (habilite escopo 'repo' ou permissão de criação de repositórios). " + details
                );
            }
            if (response.statusCode() == 422) {
                throw new IllegalArgumentException(
                        "Não foi possível criar o repositório '" + name + "' no GitHub (talvez já exista com este nome). " + details
                );
            }
            throw new IllegalArgumentException(
                    "GitHub retornou HTTP " + response.statusCode() + " ao criar repositório: " + details
            );
        }

        JsonNode repo = objectMapper.readTree(response.body());
        String createdName = repo.path("name").asString(name.trim());
        String fullName = repo.path("full_name").asString(createdName);
        String htmlUrl = repo.path("html_url").asString("");
        String cloneUrl = repo.path("clone_url").asString("");
        boolean createdPrivate = repo.path("private").asBoolean(isPrivate);
        String defaultBranch = repo.path("default_branch").asString("main");

        return new CreatedRepo(createdName, fullName, htmlUrl, cloneUrl, createdPrivate, defaultBranch);
    }

    public Optional<String> resolveActiveToken() {
        SettingsData settings = settingsService.load();
        if (hasText(settings.getGithubToken())) {
            return Optional.of(settings.getGithubToken().trim());
        }
        String envToken = System.getenv("GITHUB_TOKEN");
        if (hasText(envToken)) {
            return Optional.of(envToken.trim());
        }
        return Optional.empty();
    }

    private HttpRequest.Builder baseRequest(String path, String token) {
        return HttpRequest.newBuilder()
                .uri(URI.create(normalizedApiBaseUrl() + path))
                .timeout(REQUEST_TIMEOUT)
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", API_VERSION)
                .header("User-Agent", "DevBuddy");
    }

    private HttpResponse<String> sendRequest(HttpRequest request, String action) {
        try {
            return httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Operação interrompida ao " + action + ".", e);
        } catch (IOException e) {
            throw new IllegalStateException("Erro de conexão ao " + action + ": " + e.getMessage(), e);
        }
    }

    private String extractGitHubError(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return "";
        }
        try {
            JsonNode root = objectMapper.readTree(responseBody);
            String message = root.path("message").asString("").trim();
            JsonNode errors = root.get("errors");
            if (errors != null && errors.isArray() && !errors.isEmpty()) {
                JsonNode first = errors.get(0);
                String detail = first.path("message").asString("").trim();
                if (!detail.isEmpty()) {
                    return message.isEmpty() ? detail : message + " (" + detail + ")";
                }
            }
            return message;
        } catch (Exception ignored) {
            return "";
        }
    }

    private String normalizedApiBaseUrl() {
        String base = properties.getGithub().getApiBaseUrl();
        if (base == null || base.isBlank()) {
            return "https://api.github.com";
        }
        return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }

    private String normalizedOauthBaseUrl() {
        String base = properties.getGithub().getOauthBaseUrl();
        if (base == null || base.isBlank()) {
            return "https://github.com";
        }
        return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }

    private String resolveAndPersistClientId(String optionalClientId) {
        if (optionalClientId != null && !optionalClientId.isBlank()) {
            String trimmed = optionalClientId.trim();
            settingsService.updateGithubOauthClientId(trimmed);
            return trimmed;
        }
        return settingsService.getEffectiveGithubOauthClientId();
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    static String maskToken(String token) {
        String trimmed = token == null ? "" : token.trim();
        if (trimmed.length() <= 6) {
            return "****";
        }
        String suffix = trimmed.substring(trimmed.length() - 4);
        int underscoreIdx = trimmed.indexOf('_');
        if (underscoreIdx > 0 && underscoreIdx <= 12) {
            return trimmed.substring(0, underscoreIdx + 1) + "..." + suffix;
        }
        return "****" + suffix;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }
}
