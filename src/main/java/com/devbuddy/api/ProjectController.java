package com.devbuddy.api;

import com.devbuddy.agent.AgentSession;
import com.devbuddy.agent.SessionManager;
import com.devbuddy.config.DevBuddySettingsService;
import com.devbuddy.workspace.GitCheckpointService;
import com.devbuddy.workspace.GitCheckpointService.GitPushResult;
import com.devbuddy.workspace.GitHubService;
import com.devbuddy.workspace.ProjectService;
import com.devbuddy.workspace.ProjectService.CreateProjectRequest;
import com.devbuddy.workspace.ProjectService.CreateProjectResult;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * REST endpoints for creating Antigravity-style projects and pushing them to GitHub.
 */
@RestController
@RequestMapping("/api/projects")
@RequiredArgsConstructor
public class ProjectController {

    private final ProjectService projectService;
    private final SessionManager sessionManager;
    private final DevBuddySettingsService settingsService;
    private final GitHubService gitHubService;
    private final GitCheckpointService gitCheckpointService;

    @GetMapping("/defaults")
    public Map<String, Object> defaults() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("projectsRoot", settingsService.getEffectiveProjectsRoot());
        payload.put("github", gitHubService.getStatus());
        payload.put("gitAvailable", gitCheckpointService.isGitAvailable());
        return payload;
    }

    @PostMapping
    public Map<String, Object> createProject(@RequestBody CreateProjectRequest request) {
        CreateProjectResult project = projectService.createProject(request);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("project", project);

        if (request.shouldCreateSession()) {
            AgentSession session = sessionManager.createSession(
                    project.name(),
                    project.workspacePath(),
                    request.getModel(),
                    request.getPlannerModel(),
                    request.getMode(),
                    null,
                    null
            );
            response.put("session", SessionController.toSummary(
                    session,
                    sessionManager.getContextWindowTokens(),
                    gitCheckpointService.getOriginWebUrl(
                            java.nio.file.Path.of(session.getWorkspacePath())).orElse(null)
            ));
        }

        return response;
    }

    @PostMapping("/push")
    public GitPushResult push(@RequestBody PushRequest request) {
        String workspacePath = request == null ? null : request.getWorkspacePath();
        return projectService.pushWorkspace(workspacePath);
    }

    @Data
    public static class PushRequest {
        private String workspacePath;
    }
}
