package com.devbuddy.agent;

import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.persistence.PersistedSessionData;
import com.devbuddy.persistence.SessionPersistenceService;
import com.devbuddy.workspace.BackgroundProcessManager;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * Manages active {@link AgentSession} instances, persists them to disk, and dispatches
 * normal turns or autonomous goal loops onto Virtual Threads.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SessionManager {

    private static final int MAX_IMAGES_PER_MESSAGE = 4;
    private static final int MAX_IMAGE_DATA_URL_CHARS = 6_000_000;
    private static final Pattern VALID_IMAGE_DATA_URL =
            Pattern.compile("^data:image/(png|jpeg|jpg|webp|gif);base64,[A-Za-z0-9+/=]+$");

    private final DevBuddyProperties properties;
    private final AgentOrchestrator orchestrator;
    private final GoalOrchestrator goalOrchestrator;
    private final ContextCompactor contextCompactor;
    private final EventBusService eventBusService;
    private final ApprovalService approvalService;
    private final SessionPersistenceService persistenceService;
    private final BackgroundProcessManager backgroundProcessManager;

    private final Map<String, AgentSession> sessions = new ConcurrentHashMap<>();
    private final ExecutorService virtualExecutor = Executors.newVirtualThreadPerTaskExecutor();

    @PostConstruct
    void loadPersistedSessions() {
        List<PersistedSessionData> persisted = persistenceService.loadAll();
        for (PersistedSessionData data : persisted) {
            AgentSession session = new AgentSession(data.getId(), data.getTitle(), data.getWorkspacePath());
            session.setModel(data.getModel());
            session.setPlannerModel(data.getPlannerModel());
            session.setReviewerModel(data.getReviewerModel());
            session.setMode(normalizeMode(data.getMode()));
            session.setAutoApproveWrites(data.isAutoApproveWrites());
            session.setAutoApproveCommands(data.isAutoApproveCommands());
            session.setWebAccessEnabled(data.getWebAccessEnabled() != null
                    ? data.getWebAccessEnabled()
                    : properties.getWeb().isEnabledByDefault());
            session.setEnabledSkills(data.getEnabledSkills() == null ? null : new java.util.ArrayList<>(data.getEnabledSkills()));
            session.setLastPromptTokens(data.getLastPromptTokens());
            session.setTotalTokensUsed(data.getTotalTokensUsed());
            session.setOrchestratorInferences(data.getOrchestratorInferences() != null ? data.getOrchestratorInferences() : 0);
            session.setReviewerInferences(data.getReviewerInferences() != null ? data.getReviewerInferences() : 0);
            session.setCoderInferences(data.getCoderInferences() != null ? data.getCoderInferences() : 0);
            session.setOrchestratorTokens(data.getOrchestratorTokens() != null ? data.getOrchestratorTokens() : 0L);
            session.setReviewerTokens(data.getReviewerTokens() != null ? data.getReviewerTokens() : 0L);
            session.setCoderTokens(data.getCoderTokens() != null ? data.getCoderTokens() : 0L);
            session.setStatus(AgentSession.Status.IDLE);
            session.setUpdatedAt(data.getUpdatedAt() != null ? data.getUpdatedAt() : Instant.now());
            session.replaceHistory(data.getHistory() != null ? data.getHistory() : List.of());
            session.setPlan(data.getPlan() != null ? data.getPlan() : List.of());
            if (data.getGoalState() != null) {
                GoalState goal = data.getGoalState();
                if (!goal.isCompleted() && goal.isActive()) {
                    goal.setActive(false);
                    goal.setPaused(true);
                }
                session.setGoalState(goal);
            }
            sessions.put(session.getId(), session);
            eventBusService.restoreHistory(session.getId(), data.getEvents());
        }
        if (!persisted.isEmpty()) {
            log.info("Loaded {} persisted DevBuddy session(s) from disk.", persisted.size());
        }
    }

    public AgentSession createSession(
            String title,
            String workspacePath,
            String model,
            AgentMode mode,
            Boolean autoApproveWrites,
            Boolean autoApproveCommands
    ) {
        return createSession(title, workspacePath, model, null, mode, autoApproveWrites, autoApproveCommands);
    }

    public AgentSession createSession(
            String title,
            String workspacePath,
            String model,
            String plannerModel,
            AgentMode mode,
            Boolean autoApproveWrites,
            Boolean autoApproveCommands
    ) {
        String id = UUID.randomUUID().toString().substring(0, 8);
        String resolvedWorkspace = (workspacePath == null || workspacePath.isBlank())
                ? properties.getWorkspace().getDefaultPath()
                : Path.of(workspacePath.trim()).toAbsolutePath().normalize().toString();
        String resolvedTitle = (title == null || title.isBlank()) ? "Sessão " + id : title.trim();

        AgentSession session = new AgentSession(id, resolvedTitle, resolvedWorkspace);
        if (model != null && !model.isBlank()) {
            session.setModel(model.trim());
        } else if (properties.getLlm().getWorkerModel() != null && !properties.getLlm().getWorkerModel().isBlank()) {
            session.setModel(properties.getLlm().getWorkerModel().trim());
        } else if (properties.getLlm().getDefaultModel() != null && !properties.getLlm().getDefaultModel().isBlank()) {
            session.setModel(properties.getLlm().getDefaultModel().trim());
        }
        if (plannerModel != null && !plannerModel.isBlank()) {
            session.setPlannerModel(plannerModel.trim());
        } else if (properties.getLlm().getPlannerModel() != null && !properties.getLlm().getPlannerModel().isBlank()) {
            session.setPlannerModel(properties.getLlm().getPlannerModel().trim());
        }
        if (properties.getLlm().getReviewerModel() != null && !properties.getLlm().getReviewerModel().isBlank()) {
            session.setReviewerModel(properties.getLlm().getReviewerModel().trim());
        }
        session.setMode(normalizeMode(mode));
        session.setAutoApproveWrites(autoApproveWrites != null
                ? autoApproveWrites
                : !properties.getWorkspace().isRequireApprovalForWrites());
        session.setAutoApproveCommands(autoApproveCommands != null
                ? autoApproveCommands
                : !properties.getWorkspace().isRequireApprovalForCommands());
        session.setWebAccessEnabled(properties.getWeb().isEnabledByDefault());

        sessions.put(id, session);
        saveSession(session);
        return session;
    }

    public void saveSession(AgentSession session) {
        persistenceService.save(session, eventBusService.getHistory(session.getId()));
    }

    public List<AgentSession> listSessions() {
        return sessions.values().stream()
                .sorted(Comparator.comparing(AgentSession::getUpdatedAt).reversed())
                .toList();
    }

    public Optional<AgentSession> findSession(String id) {
        return Optional.ofNullable(sessions.get(id));
    }

    public AgentSession getRequiredSession(String id) {
        AgentSession session = sessions.get(id);
        if (session == null) {
            throw new IllegalArgumentException("Sessão não encontrada: " + id);
        }
        return session;
    }

    public void deleteSession(String id) {
        cancelRun(id);
        sessions.remove(id);
        eventBusService.clearSession(id);
        persistenceService.delete(id);
    }

    public void submitMessage(String sessionId, String prompt) {
        submitMessage(sessionId, prompt, List.of());
    }

    public void submitMessage(String sessionId, String prompt, List<String> images) {
        List<String> validImages = validateImages(images);
        boolean hasPrompt = prompt != null && !prompt.isBlank();
        if (!hasPrompt && validImages.isEmpty()) {
            throw new IllegalArgumentException("A mensagem não pode ser vazia.");
        }
        String trimmed = hasPrompt ? prompt.trim() : "Analise a(s) imagem(ns) anexada(s).";

        AgentSession session = getRequiredSession(sessionId);
        synchronized (session) {
            if (session.getStatus() == AgentSession.Status.RUNNING
                    || session.getStatus() == AgentSession.Status.WAITING_APPROVAL) {
                throw new IllegalStateException("Esta sessão já possui uma execução em andamento. Cancele ou aguarde concluir.");
            }
            session.setStatus(AgentSession.Status.RUNNING);
        }
        if (session.getMode() == AgentMode.AUTONOMOUS_GOAL) {
            virtualExecutor.submit(() -> {
                try {
                    goalOrchestrator.runGoal(session, trimmed, validImages);
                } finally {
                    saveSession(session);
                }
            });
        } else {
            virtualExecutor.submit(() -> {
                try {
                    orchestrator.runTurn(session, trimmed, validImages);
                } finally {
                    saveSession(session);
                }
            });
        }
    }

    private List<String> validateImages(List<String> images) {
        if (images == null || images.isEmpty()) {
            return List.of();
        }
        if (images.size() > MAX_IMAGES_PER_MESSAGE) {
            throw new IllegalArgumentException("Máximo de " + MAX_IMAGES_PER_MESSAGE + " imagens por mensagem.");
        }
        java.util.ArrayList<String> clean = new java.util.ArrayList<>();
        for (String img : images) {
            if (img == null || img.isBlank()) {
                continue;
            }
            String trimmed = img.trim();
            if (trimmed.length() > MAX_IMAGE_DATA_URL_CHARS) {
                throw new IllegalArgumentException("Uma das imagens anexadas excede o limite máximo permitido.");
            }
            if (!VALID_IMAGE_DATA_URL.matcher(trimmed).matches()) {
                throw new IllegalArgumentException("Formato de imagem inválido. Use PNG, JPEG, WebP ou GIF em base64.");
            }
            clean.add(trimmed);
        }
        return List.copyOf(clean);
    }

    public void resumeGoal(String sessionId) {
        AgentSession session = getRequiredSession(sessionId);
        synchronized (session) {
            if (session.getStatus() == AgentSession.Status.RUNNING
                    || session.getStatus() == AgentSession.Status.WAITING_APPROVAL) {
                throw new IllegalStateException("Esta sessão já possui uma execução em andamento.");
            }
            if (session.getGoalState() == null || session.getGoalState().isCompleted()) {
                throw new IllegalStateException("Não há meta pendente para retomar nesta sessão.");
            }
            session.setStatus(AgentSession.Status.RUNNING);
        }
        virtualExecutor.submit(() -> {
            try {
                goalOrchestrator.resumeGoal(session);
            } finally {
                saveSession(session);
            }
        });
    }

    public boolean cancelRun(String sessionId) {
        AgentSession session = sessions.get(sessionId);
        if (session == null) {
            return false;
        }
        backgroundProcessManager.stopAllForSession(sessionId);
        CancellationToken token = session.getActiveCancellation();
        if (token != null) {
            token.cancel();
            approvalService.cancelAllForSession(sessionId);
            return true;
        }
        return false;
    }

    public boolean compactSession(String sessionId) {
        AgentSession session = getRequiredSession(sessionId);
        if (session.getStatus() == AgentSession.Status.RUNNING
                || session.getStatus() == AgentSession.Status.WAITING_APPROVAL) {
            throw new IllegalStateException("Não é possível compactar enquanto uma execução está ativa.");
        }
        boolean result = contextCompactor.compact(session, session.getModel(), new CancellationToken());
        saveSession(session);
        return result;
    }

    public static AgentMode normalizeMode(AgentMode mode) {
        return mode == AgentMode.DIRECT ? AgentMode.DIRECT : AgentMode.AUTONOMOUS_GOAL;
    }

    public int getContextWindowTokens() {
        return properties.getLlm().getContextWindowTokens();
    }

    @PreDestroy
    public void shutdown() {
        for (AgentSession session : sessions.values()) {
            if (session.getActiveCancellation() != null) {
                session.getActiveCancellation().cancel();
            }
            saveSession(session);
        }
        virtualExecutor.close();
    }
}
