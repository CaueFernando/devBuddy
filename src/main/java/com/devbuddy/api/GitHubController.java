package com.devbuddy.api;

import com.devbuddy.workspace.GitHubService;
import com.devbuddy.workspace.GitHubService.DeviceFlowPollResult;
import com.devbuddy.workspace.GitHubService.DeviceFlowStart;
import com.devbuddy.workspace.GitHubService.GitHubAccountStatus;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * REST endpoints for linking and checking the user's GitHub account (OAuth Device Flow or PAT).
 */
@RestController
@RequestMapping("/api/github")
@RequiredArgsConstructor
public class GitHubController {

    private final GitHubService gitHubService;

    @GetMapping("/status")
    public GitHubAccountStatus status() {
        return gitHubService.getStatus();
    }

    @GetMapping("/config")
    public Map<String, Object> config() {
        String clientId = gitHubService.getEffectiveOauthClientId();
        return Map.of(
                "oauthConfigured", !clientId.isBlank(),
                "oauthClientId", clientId
        );
    }

    @PostMapping("/oauth/device/start")
    public DeviceFlowStart startDeviceFlow(@RequestBody(required = false) DeviceStartRequest request) {
        String clientId = request == null ? null : request.getClientId();
        return gitHubService.startDeviceFlow(clientId);
    }

    @PostMapping("/oauth/device/poll")
    public DeviceFlowPollResult pollDeviceFlow(@RequestBody DevicePollRequest request) {
        String deviceCode = request == null ? null : request.getDeviceCode();
        String clientId = request == null ? null : request.getClientId();
        return gitHubService.pollDeviceFlow(deviceCode, clientId);
    }

    @PostMapping("/connect")
    public GitHubAccountStatus connect(@RequestBody ConnectRequest request) {
        String token = request == null ? null : request.getToken();
        return gitHubService.connect(token);
    }

    @DeleteMapping("/disconnect")
    public Map<String, Object> disconnect() {
        gitHubService.disconnect();
        return Map.of("connected", false);
    }

    @Data
    public static class ConnectRequest {
        private String token;
    }

    @Data
    public static class DeviceStartRequest {
        private String clientId;
    }

    @Data
    public static class DevicePollRequest {
        private String deviceCode;
        private String clientId;
    }
}
