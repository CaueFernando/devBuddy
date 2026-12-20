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
    private final UserInteractionService userInteractionService;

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
                objectMapper, properties, new BackgroundProcessManager(), new UserInteractionService(eventBusService)
        );
    }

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
        this(
                orchestrator, systemPromptBuilder, skillService, gitCheckpointService,
                persistenceService, eventBusService, approvalService, fallbackParser,
                objectMapper, properties, backgroundProcessManager, new UserInteractionService(eventBusService)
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
            BackgroundProcessManager backgroundProcessManager,
            UserInteractionService userInteractionService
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
        this.userInteractionService = userInteractionService != null
                ? userInteractionService
                : new UserInteractionService(eventBusService);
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
                String previousUiSpec = (goal != null && goal.getUiSpec() != null && !goal.getUiSpec().isBlank())
                        ? goal.getUiSpec()
                        : null;
                String previousContract = (goal != null && goal.getArchitectureContract() != null && !goal.getArchitectureContract().isBlank())
                        ? goal.getArchitectureContract()
                        : null;
                goal = GoalState.builder()
                        .goalPrompt(userPrompt)
                        .uiSpec(previousUiSpec)
                        .architectureContract(previousContract)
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
            userInteractionService.cancelAllForSession(session.getId());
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
            userInteractionService.cancelAllForSession(session.getId());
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
            if (useGit && (goal.getBaselineCommitHash() == null || goal.getBaselineCommitHash().isBlank())) {
                gitCheckpointService.getHeadHash(workspaceRoot).ifPresent(goal::setBaselineCommitHash);
            }
        }

        String plannerModel = orchestrator.resolvePlannerModel(session);
        String plannerBaseUrl = orchestrator.resolvePlannerBaseUrl();
        String reviewerModel = orchestrator.resolveReviewerModel(session);
        String reviewerBaseUrl = orchestrator.resolveReviewerBaseUrl(session);
        String workerModel = orchestrator.resolveWorkerModel(session);

        // Phase 1: Architect decomposition (with optional pre-plan Human-in-the-Loop clarification + uiSpec).
        if (goal.getMilestones().isEmpty()) {
            emitGoalEvent(session, goal);
            int interactionTimeout = properties.getGoal().getUserInteractionTimeoutSeconds();
            boolean allowClarification = properties.getGoal().isEnablePrePlanClarification() && interactionTimeout >= 0;
            boolean existingProject = hasExistingProjectFiles(workspaceRoot);
            StringBuilder architectTask = new StringBuilder();
            if (existingProject) {
                architectTask.append("CONTEXTO: Este workspace JÁ POSSUI um PROJETO EXISTENTE. ")
                        .append("Se o pedido do usuário for uma correção, melhoria ou adição pontual, crie APENAS 1 a 3 marcos cirúrgicos modificando os arquivos existentes (usando `edit_file`) — ")
                        .append("NÃO recrie o projeto do zero nem crie páginas HTML paralelas/duplicadas.\n\n");
            }
            if (goal.getUiSpec() != null && !goal.getUiSpec().isBlank()) {
                architectTask.append("DIREÇÃO VISUAL EXISTENTE (`uiSpec`):\n")
                        .append(goal.getUiSpec())
                        .append("\n\n");
            }
            if (goal.getArchitectureContract() != null && !goal.getArchitectureContract().isBlank()) {
                architectTask.append("CONTRATO ARQUITETURAL EXISTENTE (`architectureContract`):\n")
                        .append(goal.getArchitectureContract())
                        .append("\n\n");
            }
            architectTask.append("Objetivo do usuário:\n").append(goal.getGoalPrompt())
                    .append("\n\nInspecione o workspace (e pesquise na web se precisar escolher bibliotecas/engines reais) e retorne o JSON com os marcos ordenados.");
            AgentOrchestrator.WorkerOutcome architectOutcome = orchestrator.runIsolatedWorker(
                    session,
                    "architect",
                    systemPromptBuilder.buildArchitectPrompt(workspaceRoot.toString(), skillsBlock, allowClarification),
                    architectTask.toString(),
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

            if (allowClarification) {
                UserInteractionService.InteractionRequest clarification = parseClarificationRequest(
                        architectOutcome.finalAnswer(), interactionTimeout);
                if (clarification != null) {
                    UserInteractionService.InteractionResponse answer = awaitInteraction(
                            session, "architect", clarification, cancel);
                    cancel.throwIfCancelled();
                    if (answer.cancelled()) {
                        throw new CancellationToken.CancellationException("Execução cancelada pelo usuário.");
                    }
                    String decisionText = formatDecisionText(answer);
                    recordUserDecision(goal, workspaceRoot, "clarification", clarification.question(), answer);
                    emitGoalEvent(session, goal);
                    persist(session);

                    architectOutcome = orchestrator.runIsolatedWorker(
                            session,
                            "architect",
                            systemPromptBuilder.buildArchitectPrompt(workspaceRoot.toString(), skillsBlock, false),
                            "Objetivo do usuário:\n" + goal.getGoalPrompt()
                                    + "\n\nDECISÃO DO USUÁRIO (esclarecimento pré-plano):\n" + decisionText
                                    + "\n\nAgora retorne o JSON com `uiSpec` (se houver UI) e os marcos ordenados.",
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
                }
            }

            String uiSpec = extractJsonStringField(architectOutcome.finalAnswer(), "uiSpec");
            if (!uiSpec.isEmpty()) {
                goal.setUiSpec(uiSpec);
            }
            String architectureContract = extractJsonStringField(architectOutcome.finalAnswer(), "architectureContract");
            if (!architectureContract.isEmpty()) {
                goal.setArchitectureContract(architectureContract);
            }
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
                if ("done".equals(milestone.getStatus()) || "skipped".equals(milestone.getStatus())) {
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
                        String rescueAgentName = reviewOnlyAtEnd
                                ? "orchestrator-rescue-m" + (idx + 1)
                                : "qa-rescue-m" + (idx + 1);
                        String rescueModel = reviewOnlyAtEnd ? plannerModel : reviewerModel;
                        String rescueBaseUrl = reviewOnlyAtEnd ? plannerBaseUrl : reviewerBaseUrl;
                        lastFailureNote = handleFailedAttemptWithRescue(
                                session, goal, idx, attempt, maxAttempts, reason, workerOutcome.finalAnswer(),
                                workspaceRoot, skillsBlock, useGit, baselineHash,
                                forceAutoApprove, true, rescueAgentName, rescueModel, rescueBaseUrl, cancel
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
                                        forceAutoApprove, true, "qa-rescue-m" + (idx + 1), reviewerModel, reviewerBaseUrl, cancel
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
                    String summaryExcerpt = compactProgressSummary(milestone.getSummary(), 450);
                    writeProgressLog(workspaceRoot, goal,
                            "Marco " + (idx + 1) + " concluído (" + milestone.getTitle() + ")"
                                    + (milestone.getCheckpointHash() != null ? " [commit " + milestone.getCheckpointHash() + "]" : "")
                                    + (summaryExcerpt.isEmpty() ? "." : " — Resumo: " + summaryExcerpt));
                    emitGoalEvent(session, goal);
                    persist(session);
                    milestoneCompleted = true;
                    break;
                }

                if (!milestoneCompleted) {
                    milestone = goal.getMilestones().get(idx);
                    int interactionTimeout = properties.getGoal().getUserInteractionTimeoutSeconds();
                    if (interactionTimeout >= 0) {
                        UserInteractionService.InteractionRequest escalationReq = new UserInteractionService.InteractionRequest(
                                "escalation",
                                "Bloqueio no marco " + (idx + 1) + ": " + milestone.getTitle(),
                                "O Dev atingiu o limite de " + maxAttempts + " tentativa(s). " + compactProgressSummary(lastFailureNote, 360),
                                "Como deseja prosseguir?",
                                List.of(
                                        new UserInteractionService.InteractionOption("pause", "Pausar meta (Recomendada)", "Preserva checkpoints Git para você revisar", true),
                                        new UserInteractionService.InteractionOption("retry", "Tentar mais 1 vez", "Executa nova tentativa com as orientações atuais", false),
                                        new UserInteractionService.InteractionOption("skip", "Pular este marco", "Avança para o próximo marco do plano", false)
                                ),
                                "Pausar evita gastar tentativas em loop quando o erro pode precisar de ajuste manual.",
                                List.of(),
                                "pause",
                                interactionTimeout
                        );
                        UserInteractionService.InteractionResponse escResp = awaitInteraction(session, "main", escalationReq, cancel);
                        cancel.throwIfCancelled();
                        if (escResp.cancelled()) {
                            throw new CancellationToken.CancellationException("Execução cancelada pelo usuário.");
                        }
                        recordUserDecision(goal, workspaceRoot, "escalation", escalationReq.question(), escResp);
                        emitGoalEvent(session, goal);
                        persist(session);

                        if ("skip".equals(escResp.selectedOptionId())) {
                            milestone.setStatus("skipped");
                            goal.setUpdatedAt(Instant.now());
                            syncPlanFromGoal(session, goal);
                            writeProgressLog(workspaceRoot, goal, "Marco " + (idx + 1) + " pulado por decisão do usuário (" + milestone.getTitle() + ").");
                            emitGoalEvent(session, goal);
                            persist(session);
                            continue;
                        }
                        if ("retry".equals(escResp.selectedOptionId())
                                || (escResp.customText() != null && !escResp.customText().isBlank())) {
                            milestone.setStatus("in_progress");
                            milestone.setAttempts(milestone.getAttempts() + 1);
                            syncPlanFromGoal(session, goal);
                            emitGoalEvent(session, goal);
                            String extraNote = lastFailureNote + "\n\nINSTRUÇÃO DO USUÁRIO:\n" + formatDecisionText(escResp);
                            String retryPrompt = buildMilestoneTaskPrompt(
                                    goal, milestone, idx + 1, goal.getMilestones().size(), readProgressLog(workspaceRoot), extraNote);
                            boolean strictTests = milestone.getVerificationCommand() != null
                                    && milestone.getVerificationCommand().toLowerCase().contains("test");
                            AgentOrchestrator.WorkerOutcome retryOutcome = orchestrator.runIsolatedWorker(
                                    session,
                                    "worker-m" + (idx + 1),
                                    systemPromptBuilder.buildMilestoneWorkerPrompt(workspaceRoot.toString(), skillsBlock),
                                    retryPrompt,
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
                            if (retryOutcome.completedCleanly()) {
                                backgroundProcessManager.stopAllForSession(session.getId());
                                if (useGit) {
                                    gitCheckpointService.createCheckpoint(workspaceRoot,
                                            "devbuddy: milestone " + (idx + 1) + " - " + milestone.getTitle())
                                            .ifPresent(milestone::setCheckpointHash);
                                }
                                milestone.setSummary(retryOutcome.finalAnswer());
                                milestone.setStatus("done");
                                goal.setUpdatedAt(Instant.now());
                                syncPlanFromGoal(session, goal);
                                writeProgressLog(workspaceRoot, goal,
                                        "Marco " + (idx + 1) + " concluído após intervenção do usuário (" + milestone.getTitle() + ").");
                                emitGoalEvent(session, goal);
                                persist(session);
                                continue;
                            }
                            lastFailureNote = extraNote + "\n\nTentativa extra falhou: " + retryOutcome.finalAnswer();
                        }
                    }

                    milestone.setStatus("failed");
                    goal.setPaused(true);
                    goal.setActive(false);
                    goal.setUpdatedAt(Instant.now());
                    syncPlanFromGoal(session, goal);
                    emitGoalEvent(session, goal);
                    String failReport = "Meta pausada no marco " + (idx + 1) + " (" + milestone.getTitle()
                            + ") após " + milestone.getAttempts() + " tentativa(s). Os marcos anteriores permanecem salvos no Git do projeto.\n\n"
                            + lastFailureNote;
                    eventBusService.emit(session.getId(), "main", "assistant_done", Map.of("content", failReport));
                    return;
                }
            }

            if (runGlobalFinalReview) {
                boolean openedNewMilestones = runFinalReviewAndPolish(
                        session, goal, workspaceRoot, skillsBlock, useGit,
                        forceAutoApprove, maxIterPerMilestone, maxReviewRounds, plannerModel, plannerBaseUrl, workerModel,
                        initialImages, finalCycle < maxFinalReplanCycles, cancel
                );
                if (openedNewMilestones) {
                    continue;
                }
            }

            // Phase 4: Conditional Designer/UX visual audit (only when UI screenshots exist).
            boolean openedVisualMilestones = runDesignerUxReviewIfEligible(
                    session, goal, workspaceRoot, skillsBlock, forceAutoApprove,
                    plannerModel, plannerBaseUrl, finalCycle < maxFinalReplanCycles, cancel
            );
            if (openedVisualMilestones) {
                continue;
            }
            break;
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
            int maxReviewRounds,
            String plannerModel,
            String plannerBaseUrl,
            String workerModel,
            List<String> initialImages,
            boolean allowNewMilestones,
            CancellationToken cancel
    ) {
        int rounds = Math.max(1, maxReviewRounds);
        for (int reviewRound = 1; reviewRound <= rounds; reviewRound++) {
            cancel.throwIfCancelled();
            StringBuilder completedSummary = new StringBuilder();
            List<Milestone> all = goal.getMilestones();
            for (int i = 0; i < all.size(); i++) {
                Milestone m = all.get(i);
                completedSummary.append(i + 1).append(". ").append(m.getTitle())
                        .append(" — ").append(m.getSummary() == null || m.getSummary().isBlank() ? "(concluído)" : m.getSummary())
                        .append("\n");
            }
            String diffSummary = useGit
                    ? gitCheckpointService.getDiffSummary(workspaceRoot, goal.getBaselineCommitHash())
                    : "(sem git — inspecione os arquivos diretamente)";
            String contractBlock = (goal.getArchitectureContract() == null || goal.getArchitectureContract().isBlank())
                    ? ""
                    : "\n\nCONTRATO ARQUITETURAL FIXO:\n" + goal.getArchitectureContract();
            String finalReviewTask = """
                    OBJETIVO GLOBAL DO USUÁRIO:
                    %s%s

                    MARCOS CONCLUÍDOS PELO CODER (rodada de revisão final %d/%d):
                    %s

                    STATUS/DIFF CONSOLIDADO DO WORKSPACE (desde o início da meta):
                    %s

                    %s
                    """.formatted(
                    goal.getGoalPrompt(),
                    contractBlock,
                    reviewRound, rounds,
                    completedSummary.toString().trim(),
                    diffSummary,
                    allowNewMilestones
                            ? "Avalie o projeto inteiro (Anti-Stub, arquitetura, UI/prints, testes e integração). Aprove (`VERDICT: APPROVED`), peça polimento rápido (`VERDICT: CHANGES_REQUESTED`) ou abra novos marcos (`VERDICT: NEW_MILESTONES` + JSON `newMilestones`) se faltar algo estrutural."
                            : "Faça a revisão final completa (Anti-Stub, arquitetura, UI/prints, testes e bugs) antes de encerrar a meta (limite de replanejamento atingido; use `VERDICT: APPROVED` ou `VERDICT: CHANGES_REQUESTED`)."
            );

            String reviewerName = reviewRound == 1 ? "reviewer-final" : "reviewer-final-r" + reviewRound;
            List<String> reviewImages = mergeReviewImages(initialImages, session.snapshotInspectionScreenshots());
            AgentOrchestrator.WorkerOutcome reviewOutcome = orchestrator.runIsolatedWorker(
                    session,
                    reviewerName,
                    systemPromptBuilder.buildFinalOrchestratorReviewPrompt(workspaceRoot.toString(), skillsBlock),
                    finalReviewTask,
                    true,
                    18,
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
                String polishName = reviewRound == 1 ? "polish-final" : "polish-final-r" + reviewRound;
                String polishTask = """
                        O Orquestrador pediu ajustes na revisão final do projeto (rodada %d/%d):

                        %s

                        Aplique esses ajustes com foco cirúrgico, valide com testes reais e entregue o resumo final.
                        """.formatted(reviewRound, rounds, reviewText);
                AgentOrchestrator.WorkerOutcome polishOutcome = orchestrator.runIsolatedWorker(
                        session,
                        polishName,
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
                if (useGit && polishOutcome.completedCleanly()) {
                    gitCheckpointService.createCheckpoint(workspaceRoot, "devbuddy: final polish");
                }
                writeProgressLog(workspaceRoot, goal, "Polimento final (rodada " + reviewRound + ") concluído após revisão do Orquestrador.");
                continue;
            }
            writeProgressLog(workspaceRoot, goal, "Revisão final aprovada pelo Orquestrador.");
            break;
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
        List<Milestone> added = parseMilestoneList(arr, currentSize + 1, 10);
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
            String rescueAgentName,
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
                    rescueAgentName,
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
        List<Milestone> newTail = parseMilestoneList(root.get("remainingMilestones"), currentIdx + 2, 12);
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
            List<Milestone> newTail = parseMilestoneList(root.get("remainingMilestones"), currentIdx + 2, 12);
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

        if (goal.getArchitectureContract() != null && !goal.getArchitectureContract().isBlank()) {
            sb.append("\nCONTRATO ARQUITETURAL (siga exatamente arquivos, rotas e contratos):\n")
                    .append(goal.getArchitectureContract()).append("\n");
        }
        if (goal.getUiSpec() != null && !goal.getUiSpec().isBlank()) {
            sb.append("\nDIREÇÃO VISUAL (uiSpec):\n").append(goal.getUiSpec()).append("\n");
        }
        String decisionsSummary = formatUserDecisionsSummary(goal);
        if (!decisionsSummary.isBlank()) {
            sb.append("\nDECISÕES DO USUÁRIO:\n").append(decisionsSummary).append("\n");
        }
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
            return text.length() > 6000 ? text.substring(text.length() - 6000) : text;
        } catch (IOException e) {
            return "";
        }
    }

    private boolean hasExistingProjectFiles(Path workspaceRoot) {
        if (workspaceRoot == null || !Files.isDirectory(workspaceRoot)) {
            return false;
        }
        return Files.exists(workspaceRoot.resolve("pom.xml"))
                || Files.exists(workspaceRoot.resolve("package.json"))
                || Files.exists(workspaceRoot.resolve("build.gradle"))
                || Files.exists(workspaceRoot.resolve("build.gradle.kts"))
                || Files.isDirectory(workspaceRoot.resolve("src/main"))
                || Files.exists(workspaceRoot.resolve("index.html"));
    }

    private String compactProgressSummary(String summary, int maxChars) {
        if (summary == null || summary.isBlank()) {
            return "";
        }
        String normalized = summary.replaceAll("\\s+", " ").trim();
        return normalized.length() > maxChars
                ? normalized.substring(0, maxChars - 3) + "..."
                : normalized;
    }

    private boolean runDesignerUxReviewIfEligible(
            AgentSession session,
            GoalState goal,
            Path workspaceRoot,
            String skillsBlock,
            boolean forceAutoApprove,
            String plannerModel,
            String plannerBaseUrl,
            boolean allowVisualReplan,
            CancellationToken cancel
    ) {
        if (!properties.getGoal().isEnableDesignerReview() || goal.isVisualReviewCompleted()) {
            return false;
        }
        List<String> screenshots = session.snapshotInspectionScreenshots();
        if (screenshots.isEmpty()) {
            return false;
        }
        List<String> boundedScreenshots = screenshots.size() > 4
                ? List.copyOf(screenshots.subList(0, 4))
                : List.copyOf(screenshots);

        String designerModel = orchestrator.resolveDesignerModel(session);
        String designerBaseUrl = orchestrator.resolveDesignerBaseUrl(session);
        String designerTask = """
                OBJETIVO DO USUÁRIO:
                %s

                DIREÇÃO VISUAL (uiSpec):
                %s

                Avalie esteticamente as capturas de tela anexadas e entregue seu veredito (`VERDICT: VISUAL_APPROVED`, `VERDICT: IMPROVEMENTS_PROPOSED` ou `VERDICT: VISUAL_CRITICAL`), até 6 melhorias/problemas objetivos e uma pergunta curta opcional iniciando com `QUESTION: `.
                """.formatted(
                goal.getGoalPrompt(),
                (goal.getUiSpec() == null || goal.getUiSpec().isBlank()) ? "(não especificada)" : goal.getUiSpec()
        );

        AgentOrchestrator.WorkerOutcome designerOutcome = orchestrator.runIsolatedWorker(
                session,
                "designer-ux",
                systemPromptBuilder.buildDesignerUxPrompt(workspaceRoot.toString(), skillsBlock),
                designerTask,
                true,
                4,
                forceAutoApprove,
                false,
                designerModel,
                designerBaseUrl,
                boundedScreenshots,
                cancel
        );
        cancel.throwIfCancelled();

        String critique = designerOutcome.finalAnswer() == null ? "" : designerOutcome.finalAnswer().trim();
        String upper = critique.toUpperCase();
        boolean critical = upper.contains("VISUAL_CRITICAL");
        boolean imagesStripped = designerOutcome.imagesStripped();

        String extractedQuestion = extractQuestionLine(critique);
        String question = extractedQuestion.isEmpty()
                ? "O resultado visual está de acordo com sua expectativa? Deseja aplicar as melhorias do Designer?"
                : extractedQuestion;

        String contextNote = imagesStripped
                ? "⚠️ O modelo selecionado para Designer/UX (" + designerModel + ") não suporta imagens; avalie os screenshots abaixo diretamente.\n\n" + critique
                : critique;

        boolean recommendApply = critical && !imagesStripped && allowVisualReplan;
        List<UserInteractionService.InteractionOption> options = allowVisualReplan
                ? (recommendApply
                ? List.of(
                        new UserInteractionService.InteractionOption("apply", "Aplicar correções visuais (Recomendada)", "Orquestrador gera novos marcos visuais para o Dev", true),
                        new UserInteractionService.InteractionOption("approve", "Aprovar visual atual e concluir", "Encerra a meta mantendo a UI atual", false))
                : List.of(
                        new UserInteractionService.InteractionOption("approve", "Aprovar visual atual e concluir (Recomendada)", "Encerra a meta mantendo a UI atual", true),
                        new UserInteractionService.InteractionOption("apply", "Aplicar melhorias do Designer", "Orquestrador gera novos marcos visuais para o Dev", false)))
                : List.of(
                        new UserInteractionService.InteractionOption("approve", "Concluir meta (Recomendada)", "Limite de ciclos de replanejamento atingido", true));

        String reason = imagesStripped
                ? "Modelo sem visão: validação visual mantida com você antes de alterar o projeto."
                : recommendApply
                        ? "O Designer identificou problemas visuais críticos que prejudicam uso ou leitura."
                        : "Melhorias opcionais não alteram escopo automaticamente sem sua aprovação.";

        int interactionTimeout = properties.getGoal().getUserInteractionTimeoutSeconds();
        UserInteractionService.InteractionResponse answer;
        if (interactionTimeout >= 0) {
            UserInteractionService.InteractionRequest req = new UserInteractionService.InteractionRequest(
                    "visual_review",
                    "Avaliação Visual (Designer/UX)",
                    contextNote,
                    question,
                    options,
                    reason,
                    boundedScreenshots,
                    recommendApply ? "apply" : "approve",
                    interactionTimeout
            );
            answer = awaitInteraction(session, "designer-ux", req, cancel);
            cancel.throwIfCancelled();
            if (answer.cancelled()) {
                throw new CancellationToken.CancellationException("Execução cancelada pelo usuário.");
            }
            recordUserDecision(goal, workspaceRoot, "visual_review", question, answer);
            emitGoalEvent(session, goal);
            persist(session);
        } else {
            answer = new UserInteractionService.InteractionResponse(
                    "auto-disabled", recommendApply ? "apply" : "approve", "", "", true, false);
        }

        goal.setVisualReviewCompleted(true);
        boolean wantsChanges = allowVisualReplan
                && ("apply".equals(answer.selectedOptionId())
                || (answer.customText() != null && !answer.customText().isBlank()));
        if (!wantsChanges) {
            writeProgressLog(workspaceRoot, goal, "Avaliação visual (Designer/UX) aprovada/encerrada.");
            return false;
        }

        String visualReplanTask = """
                OBJETIVO GLOBAL:
                %s

                AVALIAÇÃO DO DESIGNER/UX:
                %s

                FEEDBACK / DECISÃO DO USUÁRIO:
                %s

                Gere de 1 a 4 marcos atômicos para aplicar os ajustes visuais/UX solicitados e revalidar com testes e `inspect_web_page`.
                """.formatted(goal.getGoalPrompt(), critique, formatDecisionText(answer));

        AgentOrchestrator.WorkerOutcome visualPlanOutcome = orchestrator.runIsolatedWorker(
                session,
                "architect-visual",
                systemPromptBuilder.buildVisualReplanArchitectPrompt(workspaceRoot.toString(), skillsBlock),
                visualReplanTask,
                true,
                8,
                forceAutoApprove,
                false,
                plannerModel,
                plannerBaseUrl,
                cancel
        );
        cancel.throwIfCancelled();

        boolean added = appendNewMilestonesFromFinalReview(
                session, goal, visualPlanOutcome.finalAnswer(), workspaceRoot);
        if (added) {
            session.clearInspectionScreenshots();
            writeProgressLog(workspaceRoot, goal, "Novos marcos visuais criados pelo Orquestrador após Designer/UX + usuário.");
            return true;
        }
        return false;
    }

    private UserInteractionService.InteractionResponse awaitInteraction(
            AgentSession session,
            String agentName,
            UserInteractionService.InteractionRequest request,
            CancellationToken cancel
    ) {
        orchestrator.setSessionStatus(session, AgentSession.Status.WAITING_APPROVAL);
        try {
            return userInteractionService.requestInteraction(session.getId(), agentName, request, cancel);
        } finally {
            if (!cancel.isCancelled()) {
                orchestrator.setSessionStatus(session, AgentSession.Status.RUNNING);
            }
        }
    }

    private UserInteractionService.InteractionRequest parseClarificationRequest(String text, int timeoutSeconds) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String candidate = extractJsonObject(text);
        if (candidate == null) {
            return null;
        }
        for (String attempt : List.of(candidate, fallbackParser.sanitizeLocalLlmJson(candidate))) {
            try {
                JsonNode root = objectMapper.readTree(attempt);
                if (root == null || !root.isObject() || !root.path("needsClarification").asBoolean(false)) {
                    continue;
                }
                String question = root.path("question").asString("").trim();
                if (question.isEmpty()) {
                    continue;
                }
                String context = root.path("context").asString("").trim();
                String reason = root.path("recommendationReason").asString("").trim();
                List<UserInteractionService.InteractionOption> options = new ArrayList<>();
                JsonNode optsArr = root.get("options");
                if (optsArr != null && optsArr.isArray()) {
                    int idx = 1;
                    for (JsonNode optNode : optsArr) {
                        String label = optNode.path("label").asString("").trim();
                        if (label.isEmpty()) {
                            continue;
                        }
                        String id = optNode.path("id").asString("opt" + idx).trim();
                        String impact = optNode.path("impact").asString("").trim();
                        boolean recommended = optNode.path("recommended").asBoolean(false);
                        options.add(new UserInteractionService.InteractionOption(id, label, impact, recommended));
                        idx++;
                    }
                }
                if (options.isEmpty()) {
                    options.add(new UserInteractionService.InteractionOption("proceed", "Seguir abordagem recomendada", "", true));
                }
                return new UserInteractionService.InteractionRequest(
                        "clarification",
                        "Esclarecimento do Orquestrador",
                        context,
                        question,
                        options,
                        reason,
                        List.of(),
                        null,
                        timeoutSeconds
                );
            } catch (Exception ignored) {
                // Try sanitized JSON or skip.
            }
        }
        return null;
    }

    private String extractJsonStringField(String architectAnswer, String fieldName) {
        if (architectAnswer == null || architectAnswer.isBlank()) {
            return "";
        }
        String candidate = extractJsonObject(architectAnswer);
        if (candidate == null) {
            return "";
        }
        for (String attempt : List.of(candidate, fallbackParser.sanitizeLocalLlmJson(candidate))) {
            try {
                JsonNode root = objectMapper.readTree(attempt);
                if (root != null && root.isObject()) {
                    JsonNode val = root.path(fieldName);
                    if (val.isMissingNode() || val.isNull()) {
                        return "";
                    }
                    return val.isString() ? val.asString("").trim() : objectMapper.writeValueAsString(val);
                }
            } catch (Exception ignored) {
                // Try sanitized JSON.
            }
        }
        return "";
    }

    private String extractQuestionLine(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        for (String line : text.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.toUpperCase().startsWith("QUESTION:")) {
                return trimmed.substring("QUESTION:".length()).trim();
            }
        }
        return "";
    }

    private void recordUserDecision(
            GoalState goal,
            Path workspaceRoot,
            String stage,
            String question,
            UserInteractionService.InteractionResponse response
    ) {
        UserDecision decision = UserDecision.builder()
                .id(response.interactionId())
                .stage(stage)
                .question(question)
                .selectedOptionId(response.selectedOptionId())
                .selectedLabel(response.selectedLabel())
                .customResponse(response.customText())
                .timedOut(response.timedOut())
                .decidedAt(Instant.now())
                .build();
        if (goal.getUserDecisions() == null) {
            goal.setUserDecisions(new ArrayList<>());
        }
        goal.getUserDecisions().add(decision);
        writeDecisionsLog(workspaceRoot, decision);
    }

    private String formatDecisionText(UserInteractionService.InteractionResponse answer) {
        StringBuilder sb = new StringBuilder();
        if (answer.selectedLabel() != null && !answer.selectedLabel().isBlank()) {
            sb.append("Opção: ").append(answer.selectedLabel());
            if (answer.timedOut()) {
                sb.append(" (aplicada automaticamente por timeout)");
            }
        }
        if (answer.customText() != null && !answer.customText().isBlank()) {
            if (!sb.isEmpty()) {
                sb.append("\n");
            }
            sb.append("Instrução personalizada: ").append(answer.customText().trim());
        }
        return sb.toString().trim();
    }

    private String formatUserDecisionsSummary(GoalState goal) {
        if (goal.getUserDecisions() == null || goal.getUserDecisions().isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (UserDecision d : goal.getUserDecisions()) {
            sb.append("- [").append(d.getStage()).append("] ")
                    .append(d.getSelectedLabel() == null ? "" : d.getSelectedLabel());
            if (d.isTimedOut()) {
                sb.append(" (auto-timeout)");
            }
            if (d.getCustomResponse() != null && !d.getCustomResponse().isBlank()) {
                sb.append(" — ").append(d.getCustomResponse());
            }
            sb.append("\n");
        }
        return sb.toString().trim();
    }

    private void writeDecisionsLog(Path workspaceRoot, UserDecision d) {
        try {
            Path dir = workspaceRoot.resolve(".devbuddy");
            Files.createDirectories(dir);
            Path logFile = dir.resolve("decisions.md");
            String line = "- [" + d.getDecidedAt() + "] (" + d.getStage()
                    + (d.isTimedOut() ? ", auto-timeout" : ", usuário") + ") "
                    + (d.getQuestion() == null ? "" : d.getQuestion())
                    + " → **" + (d.getSelectedLabel() == null ? d.getSelectedOptionId() : d.getSelectedLabel()) + "**"
                    + (d.getCustomResponse() != null && !d.getCustomResponse().isBlank() ? " | " + d.getCustomResponse() : "")
                    + "\n";
            if (!Files.exists(logFile)) {
                Files.writeString(logFile, "# DevBuddy User Decisions\n\n" + line, StandardCharsets.UTF_8);
            } else {
                Files.writeString(logFile, Files.readString(logFile, StandardCharsets.UTF_8) + line, StandardCharsets.UTF_8);
            }
        } catch (IOException ignored) {
            // Non-critical decision log.
        }
    }
}
