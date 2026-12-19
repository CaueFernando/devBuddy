package com.devbuddy.api;

import com.devbuddy.workspace.GitHubService;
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
 * REST endpoints for linking and checking the user's GitHub account.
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
}
