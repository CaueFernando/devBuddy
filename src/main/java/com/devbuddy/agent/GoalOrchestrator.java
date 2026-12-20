package com.devbuddy.agent;

import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.llm.FallbackToolCallParser;
import com.devbuddy.persistence.SessionPersistenceService;
import com.devbuddy.skills.SkillService;
import com.devbuddy.workspace.BackgroundProcessManager;
import com.devbuddy.workspace.GitCheckpointService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Outer-loop autonomous engine for indefinite local execution on a single GPU.
 * <p>
 * Flow:
 * <ol>
 *     <li><b>Architect phase:</b> decomposes the goal into verifiable milestones.</li>
 *     <li><b>Milestone loop:</b> runs each milestone in a <i>fresh</i> context window (full 32k free),
 *     with automatic Git checkpointing and rollback strictly inside the target project workspace.</li>
 *     <li><b>Quality Gate Reviewer:</b> audits the Git diff against acceptance criteria and active skills,
 *     triggering a focused polish pass if improvements are requested.</li>
 * </ol>
 */
@Slf4j
@Service
public class GoalOrchestrator {

    private static final Pattern FENCED_JSON_BLOCK =
            Pattern.compile("(?s)```(?:json)?\\s*(\\{.*?\\})\\s*```");

    private final AgentOrchestrator orchestrator;
    private final SystemPromptBuilder systemPromptBuilder;
    private final SkillService skillService;
    private final GitCheckpointService gitCheckpointService;
    private final SessionPersistenceService persistenceService;
    private final EventBusService eventBusService;
    private final ApprovalService approvalService;
    private final FallbackToolCallParser fallbackParser;
    private final ObjectMapper objectMapper;
    private final DevBuddyProperties properties;
    private final BackgroundProcessManager backgroundProcessManager;

    public GoalOrchestrator(
            AgentOrchestrator orchestrator,
            SystemPromptBuilder systemPromptBuilder,
            SkillService skillService,
            GitCheckpointService gitCheckpointService,
            SessionPersistenceService persistenceService,
            EventBusService eventBusService,
            ApprovalService approvalService,
            FallbackToolCallParser fallbackParser,
            ObjectMapper objectMapper,
            DevBuddyProperties properties
    ) {
        this(
                orchestrator, systemPromptBuilder, skillService, gitCheckpointService,
                persistenceService, eventBusService, approvalService, fallbackParser,
                objectMapper, properties, new BackgroundProcessManager()
        );
    }

    @Autowired
    public GoalOrchestrator(
            AgentOrchestrator orchestrator,
            SystemPromptBuilder systemPromptBuilder,
            SkillService skillService,
            GitCheckpointService gitCheckpointService,
            SessionPersistenceService persistenceService,
            EventBusService eventBusService,
            ApprovalService approvalService,
            FallbackToolCallParser fallbackParser,
            ObjectMapper objectMapper,
            DevBuddyProperties properties,
            BackgroundProcessManager backgroundProcessManager
    ) {
        this.orchestrator = orchestrator;
        this.systemPromptBuilder = systemPromptBuilder;
        this.skillService = skillService;
        this.gitCheckpointService = gitCheckpointService;
        this.persistenceService = persistenceService;
        this.eventBusService = eventBusService;
        this.approvalService = approvalService;
        this.fallbackParser = fallbackParser;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.backgroundProcessManager = backgroundProcessManager != null
                ? backgroundProcessManager
                : new BackgroundProcessManager();
    }

    public void runGoal(AgentSession session, String userPrompt) {
        runGoal(session, userPrompt, List.of());
    }

    public void runGoal(AgentSession session, String userPrompt, List<String> images) {
        CancellationToken cancel = new CancellationToken();
        session.setActiveCancellation(cancel);
        orchestrator.setSessionStatus(session, AgentSession.Status.RUNNING);
        List<String> safeImages = images == null ? List.of() : List.copyOf(images);
        Map<String, Object> userEventData = new java.util.LinkedHashMap<>();
        userEventData.put("content", userPrompt);
        if (!safeImages.isEmpty()) {
            userEventData.put("images", safeImages);
        }
        eventBusService.emit(session.getId(), "main", "user_message", userEventData);

        try {
            GoalState goal = session.getGoalState();
            if (goal == null || goal.isCompleted() || goal.getMilestones().isEmpty()) {
                goal = GoalState.builder()
                        .goalPrompt(userPrompt)
                        .active(true)
                        .paused(false)
                        .completed(false)
                        .currentMilestoneIndex(0)
                        .startedAt(Instant.now())
                        .updatedAt(Instant.now())
                        .build();
                session.setGoalState(goal);
                executeGoalInternal(session, goal, safeImages, cancel);
            } else {
                // Append refined instruction if user sends a follow-up in an existing goal session.
                goal.setGoalPrompt(goal.getGoalPrompt() + "\n\nInstrução adicional:\n" + userPrompt);
                goal.setActive(true);
                goal.setPaused(false);
                goal.setUpdatedAt(Instant.now());
                executeGoalInternal(session, goal, safeImages, cancel);
            }
        } catch (CancellationToken.CancellationException e) {
            pauseGoal(session);
            eventBusService.emit(session.getId(), "main", "run_cancelled", Map.of("message", e.getMessage()));
        } catch (Exception e) {
            log.error("Error in autonomous goal for session {}", session.getId(), e);
            pauseGoal(session);
            orchestrator.setSessionStatus(session, AgentSession.Status.ERROR);
            eventBusService.emit(session.getId(), "main", "run_error", Map.of(
                    "message", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()
            ));
        } finally {
            backgroundProcessManager.stopAllForSession(session.getId());
            approvalService.cancelAllForSession(session.getId());
            session.setActiveCancellation(null);
            if (session.getStatus() != AgentSession.Status.ERROR) {
                orchestrator.setSessionStatus(session, AgentSession.Status.IDLE);
            }
            persist(session);
            eventBusService.emit(session.getId(), "main", "run_finished", Map.of(
                    "status", session.getStatus().name()
            ));
        }
    }

    public void resumeGoal(AgentSession session) {
        GoalState goal = session.getGoalState();
        if (goal == null || goal.getMilestones().isEmpty()) {
            throw new IllegalStateException("Esta sessão não possui uma meta ativa para retomar.");
        }
        if (goal.isCompleted()) {
            throw new IllegalStateException("Esta meta já foi concluída.");
        }

        CancellationToken cancel = new CancellationToken();
        session.setActiveCancellation(cancel);
        orchestrator.setSessionStatus(session, AgentSession.Status.RUNNING);

        try {
            goal.setActive(true);
            goal.setPaused(false);
            goal.setUpdatedAt(Instant.now());
            executeGoalInternal(session, goal, List.of(), cancel);
        } catch (CancellationToken.CancellationException e) {
            pauseGoal(session);
            eventBusService.emit(session.getId(), "main", "run_cancelled", Map.of("message", e.getMessage()));
        } catch (Exception e) {
            log.error("Error resuming autonomous goal for session {}", session.getId(), e);
            pauseGoal(session);
            orchestrator.setSessionStatus(session, AgentSession.Status.ERROR);
            eventBusService.emit(session.getId(), "main", "run_error", Map.of(
                    "message", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()
            ));
        } finally {
            backgroundProcessManager.stopAllForSession(session.getId());
            approvalService.cancelAllForSession(session.getId());
            session.setActiveCancellation(null);
            if (session.getStatus() != AgentSession.Status.ERROR) {
                orchestrator.setSessionStatus(session, AgentSession.Status.IDLE);
            }
            persist(session);
            eventBusService.emit(session.getId(), "main", "run_finished", Map.of(
                    "status", session.getStatus().name()
            ));
        }
    }

    private void executeGoalInternal(AgentSession session, GoalState goal, List<String> initialImages, CancellationToken cancel) {
        session.clearInspectionScreenshots();
        Path workspaceRoot = Path.of(session.getWorkspacePath()).toAbsolutePath().normalize();
        String skillsBlock = skillService.buildRelevantSkillsBlock(workspaceRoot, goal.getGoalPrompt(), session.getEnabledSkills());
        boolean forceAutoApprove = properties.getGoal().isAutoApproveInGoalMode();
        boolean useGit = properties.getGoal().isAutoGitCheckpoints() && gitCheckpointService.isGitAvailable();

        if (useGit) {
            useGit = gitCheckpointService.ensureRepository(workspaceRoot);
        }

        String plannerModel = orchestrator.resolvePlannerModel(session);
        String plannerBaseUrl = orchestrator.resolvePlannerBaseUrl();
        String reviewerModel = orchestrator.resolveReviewerModel(session);
        String reviewerBaseUrl = orchestrator.resolveReviewerBaseUrl(session);
        String workerModel = orchestrator.resolveWorkerModel(session);

        // Phase 1: Architect decomposition if milestones have not been generated yet.
        if (goal.getMilestones().isEmpty()) {
            emitGoalEvent(session, goal);
            AgentOrchestrator.WorkerOutcome architectOutcome = orchestrator.runIsolatedWorker(
                    session,
                    "architect",
                    systemPromptBuilder.buildArchitectPrompt(workspaceRoot.toString(), skillsBlock),
                    "Objetivo do usuário:\n" + goal.getGoalPrompt()
                            + "\n\nInspecione o workspace (e pesquise na web se precisar escolher bibliotecas/engines reais) e retorne o JSON com os marcos ordenados.",
                    true,
                    14,
                    forceAutoApprove,
                    false,
                    plannerModel,
                    plannerBaseUrl,
                    initialImages,
                    cancel
            );
            cancel.throwIfCancelled();

            List<Milestone> parsedMilestones = parseMilestones(architectOutcome.finalAnswer(), goal.getGoalPrompt());
            goal.setMilestones(new ArrayList<>(parsedMilestones));
            goal.setCurrentMilestoneIndex(0);
            goal.setUpdatedAt(Instant.now());
            syncPlanFromGoal(session, goal);
            writeProgressLog(workspaceRoot, goal, "Plano arquitetural criado com " + parsedMilestones.size() + " marcos.");
            emitGoalEvent(session, goal);
            persist(session);
        }

        int configuredMaxIter = properties.getGoal().getMaxIterationsPerMilestone();
        int maxIterPerMilestone = configuredMaxIter <= 0 ? 0 : Math.max(5, configuredMaxIter);
        int maxAttempts = Math.max(1, properties.getGoal().getMaxAttemptsPerMilestone());
        int maxReviewRounds = Math.max(0, properties.getGoal().getMaxReviewRounds());
        int maxFinalReplanCycles = Math.max(0, properties.getGoal().getMaxFinalReplanCycles());
        boolean reviewOnlyAtEnd = properties.getGoal().isReviewOnlyAtEnd();
        boolean runGlobalFinalReview = maxReviewRounds > 0
                && (reviewOnlyAtEnd || orchestrator.hasDistinctQaActor(session));

        // Phase 2: Outer milestone loop with fresh context per milestone + optional final global replan cycle.
        for (int finalCycle = 0; finalCycle <= maxFinalReplanCycles; finalCycle++) {
            // Always re-read goal.getMilestones() dynamically so QA/Orquestrador can replan pending milestones.
            for (int idx = 0; idx < goal.getMilestones().size(); idx++) {
                cancel.throwIfCancelled();
                Milestone milestone = goal.getMilestones().get(idx);
                if ("done".equals(milestone.getStatus())) {
                    continue;
                }

                goal.setCurrentMilestoneIndex(idx);
                Optional<String> baselineHash = useGit
                        ? gitCheckpointService.getHeadHash(workspaceRoot)
                        : Optional.empty();
                boolean milestoneCompleted = false;
                String lastFailureNote = "";

                for (int attempt = 1; attempt <= maxAttempts; attempt++) {
                    cancel.throwIfCancelled();
                    milestone = goal.getMilestones().get(idx);
                    milestone.setStatus("in_progress");
                    milestone.setAttempts(milestone.getAttempts() + 1);
                    goal.setUpdatedAt(Instant.now());
                    syncPlanFromGoal(session, goal);
                    emitGoalEvent(session, goal);
                    persist(session);

                    String progressContext = readProgressLog(workspaceRoot);
                    String workerPrompt = buildMilestoneTaskPrompt(
                            goal, milestone, idx + 1, goal.getMilestones().size(), progressContext, lastFailureNote);
                    boolean strictTests = milestone.getVerificationCommand() != null
                            && milestone.getVerificationCommand().toLowerCase().contains("test");

                    AgentOrchestrator.WorkerOutcome workerOutcome = orchestrator.runIsolatedWorker(
                            session,
                            "worker-m" + (idx + 1),
                            systemPromptBuilder.buildMilestoneWorkerPrompt(workspaceRoot.toString(), skillsBlock),
                            workerPrompt,
                            false,
                            maxIterPerMilestone,
                            forceAutoApprove,
                            strictTests,
                            workerModel,
                            null,
                            initialImages,
                            cancel
                    );
                    cancel.throwIfCancelled();

                    if (!workerOutcome.completedCleanly()) {
                        String reason = workerOutcome.hitCircuitBreaker()
                                ? "circuit breaker atingido"
                                : "limite de iterações atingido sem conclusão";
                        lastFailureNote = handleFailedAttemptWithRescue(
                                session, goal, idx, attempt, maxAttempts, reason, workerOutcome.finalAnswer(),
                                workspaceRoot, skillsBlock, useGit, baselineHash,
                                forceAutoApprove, !reviewOnlyAtEnd, reviewerModel, reviewerBaseUrl, cancel
                        );
                        continue;
                    }

                    // Quality Gate Reviewer (QA actor) with clean context (supports replanning + polish revalidation).
                    String currentSummary = workerOutcome.finalAnswer();
                    boolean reviewPassed = true;
                    if (!reviewOnlyAtEnd && maxReviewRounds > 0) {
                        for (int reviewRound = 1; reviewRound <= maxReviewRounds; reviewRound++) {
                            cancel.throwIfCancelled();
                            milestone = goal.getMilestones().get(idx);
                            milestone.setStatus("reviewing");
                            goal.setUpdatedAt(Instant.now());
                            syncPlanFromGoal(session, goal);
                            emitGoalEvent(session, goal);

                            String diffSummary = useGit
                                    ? gitCheckpointService.getDiffSummary(workspaceRoot, baselineHash.orElse(null))
                                    : "(sem git — inspecione os arquivos diretamente)";

                            String reviewTask = """
                                    Marco %d/%d: %s
                                    Objetivo: %s
                                    Critérios de aceitação: %s

                                    Próximos marcos pendentes no plano:
                                    %s

                                    Resumo do Worker (rodada de revisão %d/%d):
                                    %s

                                    Diff atual do workspace:
                                    %s
                                    """.formatted(
                                    idx + 1, goal.getMilestones().size(), milestone.getTitle(),
                                    milestone.getObjective(), milestone.getAcceptanceCriteria(),
                                    formatRemainingMilestones(goal, idx),
                                    reviewRound, maxReviewRounds,
                                    currentSummary, diffSummary
                            );

                            String reviewerName = reviewRound == 1
                                    ? "reviewer-m" + (idx + 1)
                                    : "reviewer-m" + (idx + 1) + "-r" + reviewRound;
                            List<String> reviewImages = mergeReviewImages(initialImages, session.snapshotInspectionScreenshots());
                            AgentOrchestrator.WorkerOutcome reviewOutcome = orchestrator.runIsolatedWorker(
                                    session,
                                    reviewerName,
                                    systemPromptBuilder.buildReviewerPrompt(workspaceRoot.toString(), skillsBlock),
                                    reviewTask,
                                    true,
                                    10,
                                    forceAutoApprove,
                                    false,
                                    reviewerModel,
                                    reviewerBaseUrl,
                                    reviewImages,
                                    cancel
                            );
                            cancel.throwIfCancelled();

                            String reviewText = reviewOutcome.finalAnswer() == null ? "" : reviewOutcome.finalAnswer().trim();
                            milestone.setReviewNotes(reviewText);
                            applyRemainingMilestonesReplan(session, goal, idx, reviewText, workspaceRoot);

                            if (!reviewText.toUpperCase().contains("CHANGES_REQUESTED")) {
                                milestone.setSummary(currentSummary);
                                break;
                            }

                            String polishName = reviewRound == 1
                                    ? "polish-m" + (idx + 1)
                                    : "polish-m" + (idx + 1) + "-r" + reviewRound;
                            String polishTask = """
                                    O Revisor de Qualidade (QA) pediu ajustes no Marco %d (%s):

                                    %s

                                    Aplique esses ajustes com foco cirúrgico, valide com `%s` e entregue o resumo final.
                                    """.formatted(
                                    idx + 1, milestone.getTitle(), reviewText,
                                    milestone.getVerificationCommand() == null ? "mvn test" : milestone.getVerificationCommand()
                            );
                            AgentOrchestrator.WorkerOutcome polishOutcome = orchestrator.runIsolatedWorker(
                                    session,
                                    polishName,
                                    systemPromptBuilder.buildMilestoneWorkerPrompt(workspaceRoot.toString(), skillsBlock),
                                    polishTask,
                                    false,
                                    maxIterPerMilestone <= 0 ? 0 : Math.max(10, maxIterPerMilestone / 2),
                                    forceAutoApprove,
                                    strictTests,
                                    workerModel,
                                    null,
                                    cancel
                            );
                            cancel.throwIfCancelled();

                            if (!polishOutcome.completedCleanly()) {
                                String reason = polishOutcome.hitCircuitBreaker()
                                        ? "polimento atingiu o circuit breaker"
                                        : "polimento atingiu o limite de iterações sem conclusão";
                                lastFailureNote = handleFailedAttemptWithRescue(
                                        session, goal, idx, attempt, maxAttempts, reason, polishOutcome.finalAnswer(),
                                        workspaceRoot, skillsBlock, useGit, baselineHash,
                                        forceAutoApprove, !reviewOnlyAtEnd, reviewerModel, reviewerBaseUrl, cancel
                                );
                                reviewPassed = false;
                                break;
                            }
                            currentSummary = polishOutcome.finalAnswer();
                            milestone.setSummary(currentSummary);
                        }
                    } else {
                        milestone.setSummary(currentSummary);
                    }

                    if (!reviewPassed) {
                        continue;
                    }

                    backgroundProcessManager.stopAllForSession(session.getId());
                    milestone = goal.getMilestones().get(idx);
                    // Commit green milestone checkpoint inside the target workspace.
                    if (useGit) {
                        Optional<String> committed = gitCheckpointService.createCheckpoint(
                                workspaceRoot,
                                "devbuddy: milestone " + (idx + 1) + " - " + milestone.getTitle()
                        );
                        committed.ifPresent(milestone::setCheckpointHash);
                    }

                    milestone.setStatus("done");
                    goal.setUpdatedAt(Instant.now());
                    syncPlanFromGoal(session, goal);
                    writeProgressLog(workspaceRoot, goal,
                            "Marco " + (idx + 1) + " concluído (" + milestone.getTitle() + ")"
                                    + (milestone.getCheckpointHash() != null ? " [commit " + milestone.getCheckpointHash() + "]" : "")
                                    + ".");
                    emitGoalEvent(session, goal);
                    persist(session);
                    milestoneCompleted = true;
                    break;
                }

                if (!milestoneCompleted) {
                    milestone = goal.getMilestones().get(idx);
                    milestone.setStatus("failed");
                    goal.setPaused(true);
                    goal.setActive(false);
                    goal.setUpdatedAt(Instant.now());
                    syncPlanFromGoal(session, goal);
                    emitGoalEvent(session, goal);
                    String failReport = "Meta pausada no marco " + (idx + 1) + " (" + milestone.getTitle()
                            + ") após " + maxAttempts + " tentativa(s). Os marcos anteriores permanecem salvos no Git do projeto.\n\n"
                            + lastFailureNote;
                    eventBusService.emit(session.getId(), "main", "assistant_done", Map.of("content", failReport));
                    return;
                }
            }

            if (!runGlobalFinalReview) {
                break;
            }
            boolean openedNewMilestones = runFinalReviewAndPolish(
                    session, goal, workspaceRoot, skillsBlock, useGit,
                    forceAutoApprove, maxIterPerMilestone, plannerModel, plannerBaseUrl, workerModel,
                    initialImages, finalCycle < maxFinalReplanCycles, cancel
            );
            if (!openedNewMilestones) {
                break;
            }
        }

        goal.setCompleted(true);
        goal.setActive(false);
        goal.setPaused(false);
        goal.setUpdatedAt(Instant.now());
        syncPlanFromGoal(session, goal);
        emitGoalEvent(session, goal);

        List<Milestone> finalMilestones = goal.getMilestones();
        StringBuilder summary = new StringBuilder();
        summary.append("## Meta Autônoma Concluída ✅\n\n");
        for (int i = 0; i < finalMilestones.size(); i++) {
            Milestone m = finalMilestones.get(i);
            summary.append(i + 1).append(". **").append(m.getTitle()).append("**");
            if (m.getCheckpointHash() != null && !m.getCheckpointHash().isBlank()) {
                summary.append(" (`").append(m.getCheckpointHash()).append("`)");
            }
            summary.append("\n");
        }
        eventBusService.emit(session.getId(), "main", "assistant_done", Map.of("content", summary.toString().trim()));
    }

    private boolean runFinalReviewAndPolish(
            AgentSession session,
            GoalState goal,
            Path workspaceRoot,
            String skillsBlock,
            boolean useGit,
            boolean forceAutoApprove,
            int maxIterPerMilestone,
            String plannerModel,
            String plannerBaseUrl,
            String workerModel,
            List<String> initialImages,
            boolean allowNewMilestones,
            CancellationToken cancel
    ) {
        StringBuilder completedSummary = new StringBuilder();
        List<Milestone> all = goal.getMilestones();
        for (int i = 0; i < all.size(); i++) {
            Milestone m = all.get(i);
            completedSummary.append(i + 1).append(". ").append(m.getTitle())
                    .append(" — ").append(m.getSummary() == null || m.getSummary().isBlank() ? "(concluído)" : m.getSummary())
                    .append("\n");
        }
        String diffSummary = useGit
                ? gitCheckpointService.getDiffSummary(workspaceRoot, null)
                : "(sem git — inspecione os arquivos diretamente)";
        String finalReviewTask = """
                OBJETIVO GLOBAL DO USUÁRIO:
                %s

                MARCOS CONCLUÍDOS PELO CODER:
                %s

                STATUS/DIFF ATUAL DO WORKSPACE:
                %s

                %s
                """.formatted(
                goal.getGoalPrompt(),
                completedSummary.toString().trim(),
                diffSummary,
                allowNewMilestones
                        ? "Avalie o projeto inteiro (Anti-Stub, arquitetura, UI/prints, testes e integração). Aprove (`VERDICT: APPROVED`), peça polimento rápido (`VERDICT: CHANGES_REQUESTED`) ou abra novos marcos (`VERDICT: NEW_MILESTONES` + JSON `newMilestones`) se faltar algo estrutural."
                        : "Faça a revisão final completa (Anti-Stub, arquitetura, UI/prints, testes e bugs) antes de encerrar a meta (limite de replanejamento atingido; use `VERDICT: APPROVED` ou `VERDICT: CHANGES_REQUESTED`)."
        );

        List<String> reviewImages = mergeReviewImages(initialImages, session.snapshotInspectionScreenshots());
        AgentOrchestrator.WorkerOutcome reviewOutcome = orchestrator.runIsolatedWorker(
                session,
                "reviewer-final",
                systemPromptBuilder.buildFinalOrchestratorReviewPrompt(workspaceRoot.toString(), skillsBlock),
                finalReviewTask,
                true,
                10,
                forceAutoApprove,
                false,
                plannerModel,
                plannerBaseUrl,
                reviewImages,
                cancel
        );
        cancel.throwIfCancelled();

        String reviewText = reviewOutcome.finalAnswer() == null ? "" : reviewOutcome.finalAnswer().trim();
        if (allowNewMilestones && appendNewMilestonesFromFinalReview(session, goal, reviewText, workspaceRoot)) {
            return true;
        }
        if (reviewText.toUpperCase().contains("CHANGES_REQUESTED")) {
            String polishTask = """
                    O Orquestrador pediu ajustes na revisão final do projeto:

                    %s

                    Aplique esses ajustes com foco cirúrgico, valide com testes reais e entregue o resumo final.
                    """.formatted(reviewText);
            orchestrator.runIsolatedWorker(
                    session,
                    "polish-final",
                    systemPromptBuilder.buildMilestoneWorkerPrompt(workspaceRoot.toString(), skillsBlock),
                    polishTask,
                    false,
                    maxIterPerMilestone,
                    forceAutoApprove,
                    true,
                    workerModel,
                    null,
                    cancel
            );
            cancel.throwIfCancelled();
            if (useGit) {
                gitCheckpointService.createCheckpoint(workspaceRoot, "devbuddy: final polish");
            }
            writeProgressLog(workspaceRoot, goal, "Polimento final concluído após revisão do Orquestrador.");
        } else {
            writeProgressLog(workspaceRoot, goal, "Revisão final aprovada pelo Orquestrador.");
        }
        return false;
    }

    private boolean appendNewMilestonesFromFinalReview(
            AgentSession session,
            GoalState goal,
            String reviewText,
            Path workspaceRoot
    ) {
        JsonNode root = parseOptionalPlanJson(reviewText);
        if (root == null) {
            return false;
        }
        JsonNode arr = root.has("newMilestones") ? root.get("newMilestones") : root.get("remainingMilestones");
        if (arr == null || !arr.isArray()) {
            return false;
        }
        int currentSize = goal.getMilestones().size();
        List<Milestone> added = parseMilestoneList(arr, currentSize + 1, 6);
        if (added == null || added.isEmpty()) {
            return false;
        }
        List<Milestone> updated = new ArrayList<>(goal.getMilestones());
        updated.addAll(added);
        goal.setMilestones(updated);
        String reason = root.path("replanReason").asString("Novos marcos abertos pelo Orquestrador após avaliação global.").trim();
        notifyPlanAdjusted(session, goal, Math.max(0, currentSize - 1), reason, false, added.size(), workspaceRoot);
        return true;
    }

    private String handleFailedAttemptWithRescue(
            AgentSession session,
            GoalState goal,
            int idx,
            int attempt,
            int maxAttempts,
            String reason,
            String failureAnswer,
            Path workspaceRoot,
            String skillsBlock,
            boolean useGit,
            Optional<String> baselineHash,
            boolean forceAutoApprove,
            boolean enableRescue,
            String plannerModel,
            String plannerBaseUrl,
            CancellationToken cancel
    ) {
        Milestone milestone = goal.getMilestones().get(idx);
        String baseNote = "Tentativa " + attempt + " falhou (" + reason + "): " + failureAnswer;
        String rescueGuidance = "";

        if (enableRescue && attempt < maxAttempts) {
            // Inspect broken workspace/diff BEFORE rolling back to baselineHash.
            String diffSummary = useGit
                    ? gitCheckpointService.getDiffSummary(workspaceRoot, baselineHash.orElse(null))
                    : "(sem git — inspecione os arquivos diretamente)";
            String rescueTask = """
                    Marco %d/%d: %s
                    Objetivo: %s
                    Critérios de aceitação: %s

                    Falha na tentativa %d/%d (%s):
                    %s

                    Próximos marcos pendentes no plano:
                    %s

                    Diff atual antes do rollback:
                    %s
                    """.formatted(
                    idx + 1, goal.getMilestones().size(), milestone.getTitle(),
                    milestone.getObjective(), milestone.getAcceptanceCriteria(),
                    attempt, maxAttempts, reason, failureAnswer,
                    formatRemainingMilestones(goal, idx),
                    diffSummary
            );

            AgentOrchestrator.WorkerOutcome rescueOutcome = orchestrator.runIsolatedWorker(
                    session,
                    "qa-rescue-m" + (idx + 1),
                    systemPromptBuilder.buildRescueOrchestratorPrompt(workspaceRoot.toString(), skillsBlock),
                    rescueTask,
                    true,
                    8,
                    forceAutoApprove,
                    false,
                    plannerModel,
                    plannerBaseUrl,
                    cancel
            );
            cancel.throwIfCancelled();

            String rescueText = rescueOutcome.finalAnswer() == null ? "" : rescueOutcome.finalAnswer().trim();
            if (!rescueText.isBlank()) {
                applyRescuePlanAdjustments(session, goal, idx, rescueText, workspaceRoot);
                rescueGuidance = "\n\nORIENTAÇÃO DO QA / TECH LEAD (resgate):\n" + rescueText;
            }
        }

        writeProgressLog(workspaceRoot, goal,
                "Marco " + (idx + 1) + " tentativa " + attempt + " falhou (" + reason + ")."
                        + (rescueGuidance.isBlank() ? "" : " Diagnóstico do Orquestrador registrado."));

        backgroundProcessManager.stopAllForSession(session.getId());
        if (useGit && baselineHash.isPresent()) {
            gitCheckpointService.rollbackTo(workspaceRoot, baselineHash.get());
            eventBusService.emit(session.getId(), "main", "goal_rollback", Map.of(
                    "milestoneIndex", idx,
                    "milestoneTitle", goal.getMilestones().get(idx).getTitle(),
                    "commitHash", baselineHash.get(),
                    "reason", reason
            ));
        }

        return baseNote + rescueGuidance;
    }

    private List<String> mergeReviewImages(List<String> initialImages, List<String> screenshots) {
        List<String> merged = new ArrayList<>();
        if (screenshots != null) {
            merged.addAll(screenshots);
        }
        if (initialImages != null) {
            for (String img : initialImages) {
                if (img != null && !img.isBlank() && !merged.contains(img)) {
                    merged.add(img);
                }
            }
        }
        if (merged.size() > 4) {
            return List.copyOf(merged.subList(0, 4));
        }
        return List.copyOf(merged);
    }

    private String formatRemainingMilestones(GoalState goal, int currentIdx) {
        List<Milestone> all = goal.getMilestones();
        if (currentIdx + 1 >= all.size()) {
            return "(nenhum marco restante — este é o último)";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = currentIdx + 1; i < all.size(); i++) {
            Milestone m = all.get(i);
            sb.append(i + 1).append(". ").append(m.getTitle())
                    .append(" — ").append(m.getObjective())
                    .append(" [verificação: ").append(m.getVerificationCommand()).append("]\n");
        }
        return sb.toString().trim();
    }

    private void applyRemainingMilestonesReplan(
            AgentSession session,
            GoalState goal,
            int currentIdx,
            String text,
            Path workspaceRoot
    ) {
        JsonNode root = parseOptionalPlanJson(text);
        if (root == null || !root.has("remainingMilestones")) {
            return;
        }
        List<Milestone> newTail = parseMilestoneList(root.get("remainingMilestones"), currentIdx + 2, 8);
        if (newTail == null) {
            return;
        }
        String replanReason = root.path("replanReason").asString("Ajuste sugerido após revisão do marco " + (currentIdx + 1)).trim();
        replaceRemainingMilestones(goal, currentIdx, newTail);
        notifyPlanAdjusted(session, goal, currentIdx, replanReason, false, newTail.size(), workspaceRoot);
    }

    private void applyRescuePlanAdjustments(
            AgentSession session,
            GoalState goal,
            int currentIdx,
            String text,
            Path workspaceRoot
    ) {
        JsonNode root = parseOptionalPlanJson(text);
        if (root == null) {
            return;
        }
        boolean updatedCurrent = false;
        boolean updatedRemaining = false;
        int remainingCount = Math.max(0, goal.getMilestones().size() - currentIdx - 1);

        if (root.hasNonNull("updatedMilestone") && root.get("updatedMilestone").isObject()) {
            JsonNode um = root.get("updatedMilestone");
            Milestone current = goal.getMilestones().get(currentIdx);
            String title = um.path("title").asString("").trim();
            if (!title.isEmpty()) {
                current.setTitle(title);
                updatedCurrent = true;
            }
            String objective = um.path("objective").asString("").trim();
            if (!objective.isEmpty()) {
                current.setObjective(objective);
                updatedCurrent = true;
            }
            String criteria = um.path("acceptanceCriteria").asString("").trim();
            if (!criteria.isEmpty()) {
                current.setAcceptanceCriteria(criteria);
                updatedCurrent = true;
            }
            String verifyCmd = um.path("verificationCommand").asString("").trim();
            if (!verifyCmd.isEmpty()) {
                current.setVerificationCommand(verifyCmd);
                updatedCurrent = true;
            }
        }

        if (root.has("remainingMilestones")) {
            List<Milestone> newTail = parseMilestoneList(root.get("remainingMilestones"), currentIdx + 2, 8);
            if (newTail != null) {
                replaceRemainingMilestones(goal, currentIdx, newTail);
                updatedRemaining = true;
                remainingCount = newTail.size();
            }
        }

        if (updatedCurrent || updatedRemaining) {
            String replanReason = root.path("replanReason").asString("Plano ajustado após diagnóstico do Orquestrador").trim();
            notifyPlanAdjusted(session, goal, currentIdx, replanReason, updatedCurrent, remainingCount, workspaceRoot);
        }
    }

    private void replaceRemainingMilestones(GoalState goal, int currentIdx, List<Milestone> newTail) {
        List<Milestone> updated = new ArrayList<>();
        List<Milestone> existing = goal.getMilestones();
        for (int i = 0; i <= currentIdx && i < existing.size(); i++) {
            updated.add(existing.get(i));
        }
        updated.addAll(newTail);
        goal.setMilestones(updated);
    }

    private void notifyPlanAdjusted(
            AgentSession session,
            GoalState goal,
            int currentIdx,
            String reason,
            boolean updatedCurrent,
            int remainingCount,
            Path workspaceRoot
    ) {
        goal.setUpdatedAt(Instant.now());
        syncPlanFromGoal(session, goal);
        emitGoalEvent(session, goal);
        List<String> titles = goal.getMilestones().stream().map(Milestone::getTitle).toList();
        eventBusService.emit(session.getId(), "main", "goal_replanned", Map.of(
                "milestoneIndex", currentIdx,
                "reason", reason,
                "updatedCurrent", updatedCurrent,
                "remainingCount", remainingCount,
                "titles", titles
        ));
        writeProgressLog(workspaceRoot, goal, "Plano reajustado pelo Orquestrador: " + reason);
        persist(session);
    }

    private JsonNode parseOptionalPlanJson(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        Matcher matcher = FENCED_JSON_BLOCK.matcher(text);
        String candidate = null;
        while (matcher.find()) {
            candidate = matcher.group(1).trim();
        }
        if (candidate == null) {
            return null;
        }
        for (String attempt : List.of(candidate, fallbackParser.sanitizeLocalLlmJson(candidate))) {
            try {
                JsonNode root = objectMapper.readTree(attempt);
                if (root != null && root.isObject()
                        && (root.has("remainingMilestones") || root.has("updatedMilestone") || root.has("newMilestones"))) {
                    return root;
                }
            } catch (Exception ignored) {
                // Try sanitized JSON or ignore invalid block.
            }
        }
        return null;
    }

    private List<Milestone> parseMilestoneList(JsonNode arr, int startId, int maxCount) {
        if (arr == null || !arr.isArray()) {
            return null;
        }
        List<Milestone> result = new ArrayList<>();
        int id = startId;
        for (JsonNode node : arr) {
            if (result.size() >= maxCount) {
                break;
            }
            String title = node.path("title").asString("").trim();
            if (title.isEmpty()) {
                continue;
            }
            String objective = node.path("objective").asString(title).trim();
            String criteria = node.path("acceptanceCriteria")
                    .asString("Compila sem erros e passa nos testes automatizados.").trim();
            String verifyCmd = node.path("verificationCommand").asString("mvn test").trim();
            result.add(Milestone.builder()
                    .id("m" + id++)
                    .title(title)
                    .objective(objective)
                    .acceptanceCriteria(criteria)
                    .verificationCommand(verifyCmd.isEmpty() ? "mvn test" : verifyCmd)
                    .status("pending")
                    .build());
        }
        return result.isEmpty() ? null : result;
    }

    private List<Milestone> parseMilestones(String architectAnswer, String goalPrompt) {
        if (architectAnswer != null && !architectAnswer.isBlank()) {
            String jsonCandidate = extractJsonObject(architectAnswer);
            if (jsonCandidate != null) {
                for (String attempt : List.of(jsonCandidate, fallbackParser.sanitizeLocalLlmJson(jsonCandidate))) {
                    try {
                        JsonNode root = objectMapper.readTree(attempt);
                        JsonNode arr = root.get("milestones");
                        if (arr != null && arr.isArray() && !arr.isEmpty()) {
                            List<Milestone> result = new ArrayList<>();
                            int id = 1;
                            for (JsonNode node : arr) {
                                String title = node.path("title").asString("").trim();
                                if (title.isEmpty()) {
                                    continue;
                                }
                                String objective = node.path("objective").asString(title).trim();
                                String criteria = node.path("acceptanceCriteria")
                                        .asString("Compila sem erros e passa nos testes automatizados.").trim();
                                String verifyCmd = node.path("verificationCommand").asString("mvn test").trim();
                                result.add(Milestone.builder()
                                        .id("m" + id++)
                                        .title(title)
                                        .objective(objective)
                                        .acceptanceCriteria(criteria)
                                        .verificationCommand(verifyCmd.isEmpty() ? "mvn test" : verifyCmd)
                                        .status("pending")
                                        .build());
                            }
                            if (!result.isEmpty()) {
                                return result;
                            }
                        }
                    } catch (Exception ignored) {
                        // Try sanitized JSON or fallback below.
                    }
                }
            }
        }

        // Deterministic fallback if the architect output wasn't valid JSON.
        return List.of(
                Milestone.builder()
                        .id("m1")
                        .title("Estrutura e configuração do projeto")
                        .objective("Configurar a estrutura base, dependências e configuração compatíveis com o ambiente para: " + goalPrompt)
                        .acceptanceCriteria("Projeto compila corretamente sem erros.")
                        .verificationCommand("mvn test")
                        .status("pending")
                        .build(),
                Milestone.builder()
                        .id("m2")
                        .title("Implementação das funcionalidades principais")
                        .objective("Implementar as camadas de serviço, API/interface e tratamento de erros solicitados.")
                        .acceptanceCriteria("Funcionalidades implementadas com código limpo e validações.")
                        .verificationCommand("mvn test")
                        .status("pending")
                        .build(),
                Milestone.builder()
                        .id("m3")
                        .title("Testes automatizados e polimento final")
                        .objective("Adicionar/reforçar testes unitários e de integração e polir a experiência final.")
                        .acceptanceCriteria("Todos os testes reais passam com exit code 0.")
                        .verificationCommand("mvn test")
                        .status("pending")
                        .build()
        );
    }

    private String extractJsonObject(String text) {
        Matcher matcher = FENCED_JSON_BLOCK.matcher(text);
        if (matcher.find()) {
            return matcher.group(1).trim();
        }
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return text.substring(start, end + 1).trim();
        }
        return null;
    }

    private String buildMilestoneTaskPrompt(
            GoalState goal,
            Milestone milestone,
            int number,
            int total,
            String progressLog,
            String lastFailureNote
    ) {
        StringBuilder sb = new StringBuilder();
        sb.append("OBJETIVO GLOBAL:\n").append(goal.getGoalPrompt()).append("\n\n");
        sb.append("MARCO ATUAL (").append(number).append("/").append(total).append("): ").append(milestone.getTitle()).append("\n");
        sb.append("Objetivo do marco: ").append(milestone.getObjective()).append("\n");
        sb.append("Critérios de aceitação: ").append(milestone.getAcceptanceCriteria()).append("\n");
        sb.append("Comando de verificação sugerido: `").append(milestone.getVerificationCommand()).append("`\n");

        if (!progressLog.isBlank()) {
            sb.append("\nPROGRESSO ANTERIOR (.devbuddy/progress.md):\n").append(progressLog).append("\n");
        }
        if (lastFailureNote != null && !lastFailureNote.isBlank()) {
            sb.append("\nATENÇÃO — A tentativa anterior foi revertida pelo motivo abaixo. Corrija a estratégia:\n")
                    .append(lastFailureNote).append("\n");
        }
        return sb.toString().trim();
    }

    private void syncPlanFromGoal(AgentSession session, GoalState goal) {
        List<PlanStep> planSteps = new ArrayList<>();
        for (Milestone m : goal.getMilestones()) {
            String title = m.getCheckpointHash() != null && !m.getCheckpointHash().isBlank()
                    ? m.getTitle() + " [" + m.getCheckpointHash() + "]"
                    : m.getTitle();
            planSteps.add(PlanStep.builder().title(title).status(m.getStatus()).build());
        }
        session.setPlan(planSteps);
        eventBusService.emit(session.getId(), "main", "plan_updated", Map.of("steps", planSteps));
    }

    private void emitGoalEvent(AgentSession session, GoalState goal) {
        eventBusService.emit(session.getId(), "main", "goal_updated", Map.of("goalState", goal));
    }

    private void pauseGoal(AgentSession session) {
        GoalState goal = session.getGoalState();
        if (goal != null && !goal.isCompleted()) {
            goal.setPaused(true);
            goal.setActive(false);
            goal.setUpdatedAt(Instant.now());
            emitGoalEvent(session, goal);
        }
    }

    private void persist(AgentSession session) {
        persistenceService.save(session, eventBusService.getHistory(session.getId()));
    }

    private void writeProgressLog(Path workspaceRoot, GoalState goal, String note) {
        try {
            Path dir = workspaceRoot.resolve(".devbuddy");
            Files.createDirectories(dir);
            Path logFile = dir.resolve("progress.md");
            String line = "- [" + Instant.now() + "] " + note + "\n";
            if (!Files.exists(logFile)) {
                Files.writeString(logFile, "# DevBuddy Progress\n\n" + line, StandardCharsets.UTF_8);
            } else {
                Files.writeString(logFile, Files.readString(logFile, StandardCharsets.UTF_8) + line, StandardCharsets.UTF_8);
            }
        } catch (IOException ignored) {
            // Non-critical progress log.
        }
    }

    private String readProgressLog(Path workspaceRoot) {
        Path logFile = workspaceRoot.resolve(".devbuddy").resolve("progress.md");
        if (!Files.exists(logFile)) {
            return "";
        }
        try {
            String text = Files.readString(logFile, StandardCharsets.UTF_8).trim();
            return text.length() > 2500 ? text.substring(text.length() - 2500) : text;
        } catch (IOException e) {
            return "";
        }
    }
}
