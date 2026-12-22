package com.devbuddy.api;

import com.devbuddy.agent.AgentEvent;
import com.devbuddy.agent.AgentMode;
import com.devbuddy.agent.AgentSession;
import com.devbuddy.agent.ApprovalService;
import com.devbuddy.agent.EventBusService;
import com.devbuddy.agent.GoalState;
import com.devbuddy.agent.PlanStep;
import com.devbuddy.agent.SessionManager;
import com.devbuddy.agent.UserInteractionService;
import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.skills.SkillService;
import com.devbuddy.workspace.GitCheckpointService;
import com.devbuddy.workspace.WorkspaceContextService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * REST and SSE endpoints for managing DevBuddy sessions, agent turns, approvals, and context compaction.
 */
@RestController
@RequestMapping("/api/sessions")
public class SessionController {

    private final SessionManager sessionManager;
    private final EventBusService eventBusService;
    private final ApprovalService approvalService;
    private final DevBuddyProperties properties;
    private final GitCheckpointService gitCheckpointService;
    private final SkillService skillService;
    private final UserInteractionService userInteractionService;
    private final WorkspaceContextService workspaceContextService;

    public SessionController(
            SessionManager sessionManager,
            EventBusService eventBusService,
            ApprovalService approvalService,
            DevBuddyProperties properties,
            GitCheckpointService gitCheckpointService
    ) {
        this(sessionManager, eventBusService, approvalService, properties, gitCheckpointService, null, null, null);
    }

    public SessionController(
            SessionManager sessionManager,
            EventBusService eventBusService,
            ApprovalService approvalService,
            DevBuddyProperties properties,
            GitCheckpointService gitCheckpointService,
            SkillService skillService
    ) {
        this(sessionManager, eventBusService, approvalService, properties, gitCheckpointService, skillService, null, null);
    }

    public SessionController(
            SessionManager sessionManager,
            EventBusService eventBusService,
            ApprovalService approvalService,
            DevBuddyProperties properties,
            GitCheckpointService gitCheckpointService,
            SkillService skillService,
            UserInteractionService userInteractionService
    ) {
        this(sessionManager, eventBusService, approvalService, properties, gitCheckpointService, skillService, userInteractionService, null);
    }

    @Autowired
    public SessionController(
            SessionManager sessionManager,
            EventBusService eventBusService,
            ApprovalService approvalService,
            DevBuddyProperties properties,
            GitCheckpointService gitCheckpointService,
            SkillService skillService,
            UserInteractionService userInteractionService,
            WorkspaceContextService workspaceContextService
    ) {
        this.sessionManager = sessionManager;
        this.eventBusService = eventBusService;
        this.approvalService = approvalService;
        this.properties = properties;
        this.gitCheckpointService = gitCheckpointService;
        this.skillService = skillService;
        this.userInteractionService = userInteractionService != null
                ? userInteractionService
                : new UserInteractionService(eventBusService);
        this.workspaceContextService = workspaceContextService != null
                ? workspaceContextService
                : new WorkspaceContextService(gitCheckpointService, new ObjectMapper());
    }

    @GetMapping
    public List<SessionSummary> listSessions() {
        return sessionManager.listSessions().stream()
                .map(this::toSummary)
                .toList();
    }

    @PostMapping
    public SessionSummary createSession(@RequestBody(required = false) CreateSessionRequest request) {
        CreateSessionRequest req = request == null ? new CreateSessionRequest() : request;
        AgentSession session = sessionManager.createSession(
                req.getTitle(),
                req.getWorkspacePath(),
                req.getModel(),
                req.getPlannerModel(),
                req.getMode(),
                req.getAutoApproveWrites(),
                req.getAutoApproveCommands()
        );
        if (req.getReviewerModel() != null && !req.getReviewerModel().isBlank()) {
            session.setReviewerModel(req.getReviewerModel().trim());
        }
        if (req.getWebAccessEnabled() != null) {
            session.setWebAccessEnabled(req.getWebAccessEnabled());
        }
        if (req.getEnabledSkills() != null) {
            session.setEnabledSkills(new java.util.ArrayList<>(req.getEnabledSkills()));
        }
        sessionManager.saveSession(session);
        return toSummary(session);
    }

    @GetMapping("/{id}")
    public Map<String, Object> getSession(@PathVariable String id) {
        AgentSession session = sessionManager.getRequiredSession(id);
        List<AgentEvent> events = eventBusService.getHistory(id);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("session", toSummary(session));
        payload.put("plan", session.getPlan());
        payload.put("goalState", session.getGoalState());
        payload.put("events", events);
        return payload;
    }

    @PatchMapping("/{id}")
    public SessionSummary updateSession(@PathVariable String id, @RequestBody UpdateSessionRequest request) {
        AgentSession session = sessionManager.getRequiredSession(id);
        if (request.getTitle() != null && !request.getTitle().isBlank()) {
            session.setTitle(request.getTitle().trim());
        }
        if (request.getModel() != null) {
            session.setModel(request.getModel().trim());
        }
        if (request.getPlannerModel() != null) {
            session.setPlannerModel(request.getPlannerModel().trim());
        }
        if (request.getReviewerModel() != null) {
            session.setReviewerModel(request.getReviewerModel().trim());
        }
        if (request.getWorkspacePath() != null && !request.getWorkspacePath().isBlank()) {
            session.setWorkspacePath(Path.of(request.getWorkspacePath().trim()).toAbsolutePath().normalize().toString());
        }
        if (request.getMode() != null) {
            session.setMode(SessionManager.normalizeMode(request.getMode()));
        }
        if (request.getAutoApproveWrites() != null) {
            session.setAutoApproveWrites(request.getAutoApproveWrites());
        }
        if (request.getAutoApproveCommands() != null) {
            session.setAutoApproveCommands(request.getAutoApproveCommands());
        }
        if (request.getWebAccessEnabled() != null) {
            session.setWebAccessEnabled(request.getWebAccessEnabled());
        }
        if (Boolean.TRUE.equals(request.getResetSkillsAuto())) {
            session.setEnabledSkills(null);
        } else if (request.getEnabledSkills() != null) {
            session.setEnabledSkills(new java.util.ArrayList<>(request.getEnabledSkills()));
        }
        session.setUpdatedAt(Instant.now());
        sessionManager.saveSession(session);
        return toSummary(session);
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> deleteSession(@PathVariable String id) {
        sessionManager.deleteSession(id);
        return Map.of("deleted", true, "id", id);
    }

    @PostMapping("/{id}/messages")
    public Map<String, Object> submitMessage(@PathVariable String id, @RequestBody SubmitMessageRequest request) {
        String prompt = request == null ? null : request.getMessage();
        List<String> images = request == null || request.getImages() == null ? List.of() : request.getImages();
        AgentSession session = sessionManager.getRequiredSession(id);
        if (session.getTitle().startsWith("Sessão ")) {
            if (prompt != null && !prompt.isBlank()) {
                String trimmed = prompt.trim().replaceAll("\\s+", " ");
                session.setTitle(trimmed.length() > 48 ? trimmed.substring(0, 48) + "..." : trimmed);
            } else if (!images.isEmpty()) {
                session.setTitle("Imagem anexada");
            }
        }
        sessionManager.submitMessage(id, prompt, images);
        return Map.of("accepted", true, "sessionId", id);
    }

    @PostMapping("/{id}/cancel")
    public Map<String, Object> cancelRun(@PathVariable String id) {
        boolean cancelled = sessionManager.cancelRun(id);
        return Map.of("cancelled", cancelled, "sessionId", id);
    }

    @PostMapping("/{id}/compact")
    public Map<String, Object> compactSession(@PathVariable String id) {
        boolean compacted = sessionManager.compactSession(id);
        AgentSession session = sessionManager.getRequiredSession(id);
        return Map.of(
                "compacted", compacted,
                "promptTokens", session.getLastPromptTokens(),
                "contextWindowTokens", properties.getLlm().getContextWindowTokens()
        );
    }

    @PostMapping("/{id}/approvals/{approvalId}")
    public Map<String, Object> resolveApproval(
            @PathVariable String id,
            @PathVariable String approvalId,
            @RequestBody ApprovalRequest request
    ) {
        boolean resolved = approvalService.resolve(
                id,
                approvalId,
                request != null && request.isApproved(),
                request == null ? null : request.getReason()
        );
        if (!resolved) {
            throw new IllegalArgumentException("Solicitação de aprovação não encontrada ou já resolvida: " + approvalId);
        }
        return Map.of("resolved", true, "approvalId", approvalId);
    }

    @PostMapping("/{id}/interactions/{interactionId}")
    public Map<String, Object> resolveInteraction(
            @PathVariable String id,
            @PathVariable String interactionId,
            @RequestBody(required = false) InteractionResolveRequest request
    ) {
        boolean resolved = userInteractionService.resolve(
                id,
                interactionId,
                request == null ? null : request.getSelectedOptionId(),
                request == null ? null : request.getCustomText()
        );
        if (!resolved) {
            throw new IllegalArgumentException("Interação não encontrada ou já resolvida: " + interactionId);
        }
        return Map.of("resolved", true, "interactionId", interactionId);
    }

    @PostMapping("/{id}/interactions/{interactionId}/pause")
    public Map<String, Object> pauseInteractionTimer(
            @PathVariable String id,
            @PathVariable String interactionId
    ) {
        boolean paused = userInteractionService.pauseTimer(id, interactionId);
        if (!paused) {
            throw new IllegalArgumentException("Interação não encontrada ou já resolvida: " + interactionId);
        }
        return Map.of("paused", true, "interactionId", interactionId);
    }

    @PostMapping("/{id}/goal/resume")
    public Map<String, Object> resumeGoal(@PathVariable String id) {
        sessionManager.resumeGoal(id);
        return Map.of("resumed", true, "sessionId", id);
    }

    @GetMapping("/{id}/spec")
    public Map<String, Object> getSessionSpec(@PathVariable String id) {
        AgentSession session = sessionManager.getRequiredSession(id);
        GoalState goal = session.getGoalState();
        Path workspacePath = session.getWorkspacePath() != null && !session.getWorkspacePath().isBlank()
                ? Path.of(session.getWorkspacePath()).toAbsolutePath().normalize()
                : null;

        String productDoc = goal != null && goal.getProductDoc() != null && !goal.getProductDoc().isBlank()
                ? goal.getProductDoc()
                : readSpecFileIfPresent(workspacePath, "product.md");
        String architectureDoc = goal != null && goal.getArchitectureDoc() != null && !goal.getArchitectureDoc().isBlank()
                ? goal.getArchitectureDoc()
                : readSpecFileIfPresent(workspacePath, "architecture.md");
        String wireframeDoc = goal != null && goal.getWireframeDoc() != null && !goal.getWireframeDoc().isBlank()
                ? goal.getWireframeDoc()
                : readSpecFileIfPresent(workspacePath, "wireframe.md");
        String requirementsDoc = goal != null && goal.getRequirementsDoc() != null && !goal.getRequirementsDoc().isBlank()
                ? goal.getRequirementsDoc()
                : readSpecFileIfPresent(workspacePath, "requirements.md");

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("routeIntent", goal == null ? "" : (goal.getRouteIntent() == null ? "" : goal.getRouteIntent()));
        payload.put("targetPort", goal == null ? null : goal.getTargetPort());
        payload.put("specApproved", goal != null && goal.isSpecApproved());
        payload.put("architectureContract", goal == null ? "" : (goal.getArchitectureContract() == null ? "" : goal.getArchitectureContract()));
        payload.put("uiSpec", goal == null ? "" : (goal.getUiSpec() == null ? "" : goal.getUiSpec()));
        payload.put("productDoc", productDoc);
        payload.put("architectureDoc", architectureDoc);
        payload.put("wireframeDoc", wireframeDoc);
        payload.put("requirementsDoc", requirementsDoc);
        payload.put("requirements", goal == null || goal.getRequirements() == null ? List.of() : goal.getRequirements());
        payload.put("milestones", goal == null || goal.getMilestones() == null ? List.of() : goal.getMilestones());
        payload.put("projectDoc", workspaceContextService.readProjectContextFile(workspacePath));
        payload.put("workspaceSnapshot", workspaceContextService.buildWorkspaceContextBlock(workspacePath));
        return payload;
    }

    @GetMapping("/{id}/project-context")
    public Map<String, Object> getProjectContext(@PathVariable String id) {
        AgentSession session = sessionManager.getRequiredSession(id);
        Path workspacePath = session.getWorkspacePath() != null && !session.getWorkspacePath().isBlank()
                ? Path.of(session.getWorkspacePath()).toAbsolutePath().normalize()
                : null;
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("workspacePath", workspacePath == null ? "" : workspacePath.toString());
        payload.put("filePath", WorkspaceContextService.PROJECT_CONTEXT_RELATIVE_PATH);
        payload.put("projectDoc", workspaceContextService.readProjectContextFile(workspacePath));
        payload.put("workspaceSnapshot", workspaceContextService.buildWorkspaceContextBlock(workspacePath));
        return payload;
    }

    @PutMapping("/{id}/project-context")
    public Map<String, Object> updateProjectContext(
            @PathVariable String id,
            @RequestBody(required = false) UpdateProjectContextRequest request
    ) {
        AgentSession session = sessionManager.getRequiredSession(id);
        if (session.getWorkspacePath() == null || session.getWorkspacePath().isBlank()) {
            throw new IllegalArgumentException("Esta sessão não possui workspace configurado.");
        }
        Path workspacePath = Path.of(session.getWorkspacePath()).toAbsolutePath().normalize();
        String content = request == null || request.getContent() == null ? "" : request.getContent();
        workspaceContextService.saveProjectContextFile(workspacePath, content);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("saved", true);
        payload.put("filePath", WorkspaceContextService.PROJECT_CONTEXT_RELATIVE_PATH);
        payload.put("projectDoc", workspaceContextService.readProjectContextFile(workspacePath));
        payload.put("workspaceSnapshot", workspaceContextService.buildWorkspaceContextBlock(workspacePath));
        return payload;
    }

    private String readSpecFileIfPresent(Path workspacePath, String fileName) {
        if (workspacePath == null) {
            return "";
        }
        try {
            Path file = workspacePath.resolve(".devbuddy").resolve("spec").resolve(fileName);
            if (java.nio.file.Files.isRegularFile(file)) {
                return java.nio.file.Files.readString(file, java.nio.charset.StandardCharsets.UTF_8);
            }
        } catch (Exception ignored) {
            // Non-critical spec fallback read.
        }
        return "";
    }

    @GetMapping(path = "/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> streamEvents(@PathVariable String id) {
        if (sessionManager.findSession(id).isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(eventBusService.subscribe(id));
    }

    private SessionSummary toSummary(AgentSession session) {
        String gitRemoteUrl = null;
        List<String> autoSkillIds = List.of();
        if (session.getWorkspacePath() != null && !session.getWorkspacePath().isBlank()) {
            Path workspacePath = Path.of(session.getWorkspacePath());
            try {
                gitRemoteUrl = gitCheckpointService.getOriginWebUrl(workspacePath).orElse(null);
            } catch (Exception ignored) {
                // Non-critical metadata lookup.
            }
            if (skillService != null) {
                try {
                    autoSkillIds = skillService.detectAutoSkillIds(workspacePath);
                } catch (Exception ignored) {
                    // Non-critical metadata lookup.
                }
            }
        }
        SessionSummary summary = toSummary(session, properties.getLlm().getContextWindowTokens(), gitRemoteUrl);
        summary.setAutoSkillIds(autoSkillIds);
        return summary;
    }

    static SessionSummary toSummary(AgentSession session, int contextWindowTokens, String gitRemoteUrl) {
        SessionSummary summary = new SessionSummary();
        summary.setId(session.getId());
        summary.setTitle(session.getTitle());
        summary.setWorkspacePath(session.getWorkspacePath());
        summary.setGitRemoteUrl(gitRemoteUrl);
        summary.setModel(session.getModel());
        summary.setPlannerModel(session.getPlannerModel());
        summary.setReviewerModel(session.getReviewerModel());
        summary.setMode(session.getMode());
        summary.setAutoApproveWrites(session.isAutoApproveWrites());
        summary.setAutoApproveCommands(session.isAutoApproveCommands());
        summary.setWebAccessEnabled(session.isWebAccessEnabled());
        summary.setEnabledSkills(session.getEnabledSkills() == null ? null : new java.util.ArrayList<>(session.getEnabledSkills()));
        summary.setLastPromptTokens(session.getLastPromptTokens());
        summary.setTotalTokensUsed(session.getTotalTokensUsed());
        summary.setOrchestratorInferences(session.getOrchestratorInferences());
        summary.setReviewerInferences(session.getReviewerInferences());
        summary.setCoderInferences(session.getCoderInferences());
        summary.setOrchestratorTokens(session.getOrchestratorTokens());
        summary.setReviewerTokens(session.getReviewerTokens());
        summary.setCoderTokens(session.getCoderTokens());
        summary.setContextWindowTokens(contextWindowTokens);
        summary.setStatus(session.getStatus().name());
        summary.setPlan(session.getPlan());
        summary.setGoalState(session.getGoalState());
        summary.setUpdatedAt(session.getUpdatedAt());
        return summary;
    }

    @Data
    public static class CreateSessionRequest {
        private String title;
        private String workspacePath;
        private String model;
        private String plannerModel;
        private String reviewerModel;
        private AgentMode mode;
        private Boolean autoApproveWrites;
        private Boolean autoApproveCommands;
        private Boolean webAccessEnabled;
        private List<String> enabledSkills;
    }

    @Data
    public static class UpdateSessionRequest {
        private String title;
        private String workspacePath;
        private String model;
        private String plannerModel;
        private String reviewerModel;
        private AgentMode mode;
        private Boolean autoApproveWrites;
        private Boolean autoApproveCommands;
        private Boolean webAccessEnabled;
        private List<String> enabledSkills;
        private Boolean resetSkillsAuto;
    }

    @Data
    public static class SubmitMessageRequest {
        private String message;
        private List<String> images;
    }

    @Data
    public static class ApprovalRequest {
        private boolean approved;
        private String reason;
    }

    @Data
    public static class InteractionResolveRequest {
        private String selectedOptionId;
        private String customText;
    }

    @Data
    public static class UpdateProjectContextRequest {
        private String content;
    }

    @Data
    public static class SessionSummary {
        private String id;
        private String title;
        private String workspacePath;
        private String gitRemoteUrl;
        private String model;
        private String plannerModel;
        private String reviewerModel;
        private AgentMode mode;
        private boolean autoApproveWrites;
        private boolean autoApproveCommands;
        private boolean webAccessEnabled;
        private List<String> enabledSkills;
        private List<String> autoSkillIds;
        private int lastPromptTokens;
        private long totalTokensUsed;
        private int orchestratorInferences;
        private int reviewerInferences;
        private int coderInferences;
        private long orchestratorTokens;
        private long reviewerTokens;
        private long coderTokens;
        private int contextWindowTokens;
        private String status;
        private List<PlanStep> plan;
        private GoalState goalState;
        private Instant updatedAt;
    }
}
