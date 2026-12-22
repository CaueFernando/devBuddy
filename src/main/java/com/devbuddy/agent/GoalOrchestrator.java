package com.devbuddy.agent;

import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.llm.FallbackToolCallParser;
import com.devbuddy.llm.dto.ChatMessage;
import com.devbuddy.persistence.SessionPersistenceService;
import com.devbuddy.skills.SkillRegistryService;
import com.devbuddy.skills.SkillService;
import com.devbuddy.workspace.BackgroundProcessManager;
import com.devbuddy.workspace.GitCheckpointService;
import com.devbuddy.workspace.WorkspaceContextService;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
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
    private final WorkspaceContextService workspaceContextService;
    private final SkillRegistryService skillRegistryService;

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
                objectMapper, properties, new BackgroundProcessManager(),
                new UserInteractionService(eventBusService),
                new WorkspaceContextService(gitCheckpointService, objectMapper)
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
                objectMapper, properties, backgroundProcessManager,
                new UserInteractionService(eventBusService),
                new WorkspaceContextService(gitCheckpointService, objectMapper)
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
            BackgroundProcessManager backgroundProcessManager,
            UserInteractionService userInteractionService
    ) {
        this(
                orchestrator, systemPromptBuilder, skillService, gitCheckpointService,
                persistenceService, eventBusService, approvalService, fallbackParser,
                objectMapper, properties, backgroundProcessManager, userInteractionService,
                new WorkspaceContextService(gitCheckpointService, objectMapper)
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
            BackgroundProcessManager backgroundProcessManager,
            UserInteractionService userInteractionService,
            WorkspaceContextService workspaceContextService
    ) {
        this(
                orchestrator, systemPromptBuilder, skillService, gitCheckpointService,
                persistenceService, eventBusService, approvalService, fallbackParser,
                objectMapper, properties, backgroundProcessManager, userInteractionService,
                workspaceContextService, new SkillRegistryService()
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
            UserInteractionService userInteractionService,
            WorkspaceContextService workspaceContextService,
            SkillRegistryService skillRegistryService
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
        this.workspaceContextService = workspaceContextService != null
                ? workspaceContextService
                : new WorkspaceContextService(gitCheckpointService, objectMapper);
        this.skillRegistryService = skillRegistryService != null
                ? skillRegistryService
                : new SkillRegistryService();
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
            GoalState existingGoal = session.getGoalState();
            boolean hasActiveGoal = existingGoal != null
                    && !existingGoal.isCompleted()
                    && !existingGoal.getMilestones().isEmpty();
            Path workspaceRoot = Path.of(session.getWorkspacePath()).toAbsolutePath().normalize();
            String plannerModel = orchestrator.resolvePlannerModel(session);
            String plannerBaseUrl = orchestrator.resolvePlannerBaseUrl();
            String skillsBlock = session.getEnabledSkills() != null
                    ? skillService.buildRelevantSkillsBlock(workspaceRoot, userPrompt, session.getEnabledSkills())
                    : skillService.buildAutonomousSkillsBlock(workspaceRoot, userPrompt);
            boolean forceAutoApprove = properties.getGoal().isAutoApproveInGoalMode();

            String routeIntent = "PROJECT_OR_FEATURE";
            String correctionGuidance = "";

            if (properties.getGoal().isEnableIntentRouting()) {
                IntentDecision decision = runIntentRouter(
                        session, existingGoal, hasActiveGoal, userPrompt, workspaceRoot,
                        plannerModel, plannerBaseUrl, forceAutoApprove, safeImages, cancel
                );
                cancel.throwIfCancelled();
                routeIntent = decision.intent();

                Map<String, Object> routePayload = new LinkedHashMap<>();
                routePayload.put("intent", routeIntent);
                routePayload.put("reason", decision.reason());
                routePayload.put("hasActiveGoal", hasActiveGoal);
                eventBusService.emit(session.getId(), "main", "intent_routed", routePayload);

                if ("QUESTION".equals(routeIntent)) {
                    String answer = decision.directAnswer();
                    if (answer == null || answer.isBlank()) {
                        String qaWorkspaceContext = workspaceContextService.buildWorkspaceContextBlock(workspaceRoot);
                        String qaTask = qaWorkspaceContext.isBlank()
                                ? userPrompt
                                : qaWorkspaceContext + "\n\nPergunta do usuário:\n" + userPrompt;
                        AgentOrchestrator.WorkerOutcome qaOutcome = orchestrator.runIsolatedWorker(
                                session,
                                "router",
                                "Você é o assistente técnico do DevBuddy (somente leitura) no workspace: " + workspaceRoot
                                        + ". Responda claramente à pergunta do usuário em português sem modificar arquivos.",
                                qaTask,
                                true,
                                4,
                                forceAutoApprove,
                                false,
                                plannerModel,
                                plannerBaseUrl,
                                safeImages,
                                cancel
                        );
                        cancel.throwIfCancelled();
                        answer = qaOutcome.finalAnswer() == null ? "" : qaOutcome.finalAnswer().trim();
                    }
                    eventBusService.emit(session.getId(), "router", "assistant_done", Map.of(
                            "content", answer,
                            "role", "ORCHESTRATOR",
                            "model", plannerModel == null ? "" : plannerModel
                    ));
                    return;
                }

                if ("CORRECTION".equals(routeIntent) && hasActiveGoal) {
                    existingGoal.setGoalPrompt(existingGoal.getGoalPrompt() + "\n\nCorreção do usuário:\n" + userPrompt);
                    existingGoal.setRouteIntent("CORRECTION");
                    existingGoal.setActive(true);
                    existingGoal.setPaused(false);
                    existingGoal.setUpdatedAt(Instant.now());
                    correctionGuidance = applyCourseCorrection(
                            session, existingGoal, userPrompt, workspaceRoot, skillsBlock,
                            plannerModel, plannerBaseUrl, forceAutoApprove, cancel
                    );
                    cancel.throwIfCancelled();
                    executeGoalInternal(session, existingGoal, safeImages, correctionGuidance, cancel);
                    return;
                }

                if (properties.getGoal().isEnableAutoSkillDiscovery()
                        && session.isWebAccessEnabled()
                        && !"QUICK_TASK".equalsIgnoreCase(routeIntent)
                        && !decision.missingSkillQueries().isEmpty()
                        && skillRegistryService.isNpxAvailable()) {
                    runSkillDiscoveryStep(session, decision.missingSkillQueries(), cancel);
                    cancel.throwIfCancelled();
                }
            }

            if (!hasActiveGoal) {
                String previousUiSpec = (existingGoal != null && existingGoal.getUiSpec() != null && !existingGoal.getUiSpec().isBlank())
                        ? existingGoal.getUiSpec()
                        : null;
                String previousContract = (existingGoal != null && existingGoal.getArchitectureContract() != null && !existingGoal.getArchitectureContract().isBlank())
                        ? existingGoal.getArchitectureContract()
                        : null;
                Integer previousPort = (existingGoal != null && isValidTargetPort(existingGoal.getTargetPort()))
                        ? existingGoal.getTargetPort()
                        : null;
                GoalState goal = GoalState.builder()
                        .goalPrompt(userPrompt)
                        .uiSpec(previousUiSpec)
                        .architectureContract(previousContract)
                        .routeIntent(routeIntent)
                        .targetPort(previousPort)
                        .active(true)
                        .paused(false)
                        .completed(false)
                        .currentMilestoneIndex(0)
                        .startedAt(Instant.now())
                        .updatedAt(Instant.now())
                        .build();
                session.setGoalState(goal);
                executeGoalInternal(session, goal, safeImages, "", cancel);
            } else {
                // Append refined instruction if user sends a follow-up in an existing goal session.
                existingGoal.setGoalPrompt(existingGoal.getGoalPrompt() + "\n\nInstrução adicional:\n" + userPrompt);
                existingGoal.setActive(true);
                existingGoal.setPaused(false);
                existingGoal.setUpdatedAt(Instant.now());
                executeGoalInternal(session, existingGoal, safeImages, userPrompt, cancel);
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
        executeGoalInternal(session, goal, initialImages, "", cancel);
    }

    private void executeGoalInternal(
            AgentSession session,
            GoalState goal,
            List<String> initialImages,
            String pendingCorrectionGuidance,
            CancellationToken cancel
    ) {
        session.clearInspectionScreenshots();
        Path workspaceRoot = Path.of(session.getWorkspacePath()).toAbsolutePath().normalize();
        String skillsBlock = session.getEnabledSkills() != null
                ? skillService.buildRelevantSkillsBlock(workspaceRoot, goal.getGoalPrompt(), session.getEnabledSkills())
                : skillService.buildAutonomousSkillsBlock(workspaceRoot, goal.getGoalPrompt());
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
        int protectedPort = systemPromptBuilder.getServerPort();
        boolean quickTaskMode = "QUICK_TASK".equalsIgnoreCase(goal.getRouteIntent());
        String nextCorrectionGuidance = pendingCorrectionGuidance == null ? "" : pendingCorrectionGuidance.trim();
        String workspaceContext = workspaceContextService.buildWorkspaceContextBlock(workspaceRoot);

        // Phase 1: Architect decomposition (with optional pre-plan clarification + spec artifacts + Plan Gate).
        if (goal.getMilestones().isEmpty()) {
            emitGoalEvent(session, goal);
            int interactionTimeout = properties.getGoal().getUserInteractionTimeoutSeconds();
            boolean allowClarification = !quickTaskMode
                    && properties.getGoal().isEnablePrePlanClarification()
                    && interactionTimeout >= 0;
            boolean existingProject = hasExistingProjectFiles(workspaceRoot);
            StringBuilder architectTask = new StringBuilder();
            if (!workspaceContext.isBlank()) {
                architectTask.append(workspaceContext).append("\n\n");
            }
            if (existingProject) {
                architectTask.append("CONTEXTO: Este workspace JÁ POSSUI um PROJETO EXISTENTE. ")
                        .append("Se o pedido do usuário for uma correção, melhoria ou adição pontual, crie requisitos e atividades cirúrgicas modificando os arquivos existentes (usando `edit_file`) — ")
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
            if (isValidTargetPort(goal.getTargetPort())) {
                architectTask.append("PORTA ALVO DEFINIDA: ").append(goal.getTargetPort())
                        .append(" (NÃO use a porta ").append(protectedPort).append(" do DevBuddy).\n\n");
            }
            String recentChatContext = buildRecentConversationContext(session, goal.getGoalPrompt());
            if (!recentChatContext.isEmpty()) {
                architectTask.append("HISTÓRICO RECENTE DA CONVERSA:\n")
                        .append(recentChatContext)
                        .append("\n\n");
            }
            architectTask.append("Objetivo do usuário:\n").append(goal.getGoalPrompt())
                    .append("\n\nInspecione o workspace (e pesquise na web se precisar escolher bibliotecas/engines reais) e retorne o JSON com a especificação e os requisitos/atividades ordenados.");

            ParsedArchitecturePlan parsed = null;
            String rawArchitectFallbackAnswer = "";
            if (properties.getGoal().isEnableMultiStageSpec() && !quickTaskMode) {
                parsed = runMultiStageSpecPlanning(
                        session, goal, workspaceRoot, skillsBlock, workspaceContext, existingProject,
                        allowClarification, interactionTimeout, plannerModel, plannerBaseUrl,
                        forceAutoApprove, initialImages, protectedPort, cancel
                );
            } else {
                AgentOrchestrator.WorkerOutcome architectOutcome = orchestrator.runIsolatedWorker(
                        session,
                        "architect",
                        systemPromptBuilder.buildArchitectPrompt(workspaceRoot.toString(), skillsBlock, allowClarification, quickTaskMode),
                        architectTask.toString(),
                        true,
                        quickTaskMode ? 8 : 14,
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
                                systemPromptBuilder.buildArchitectPrompt(workspaceRoot.toString(), skillsBlock, false, quickTaskMode),
                                "Objetivo do usuário:\n" + goal.getGoalPrompt()
                                        + "\n\nDECISÃO DO USUÁRIO (esclarecimento pré-plano):\n" + decisionText
                                        + "\n\nAgora retorne APENAS o JSON completo com `targetPort`, `architectureDoc`, `wireframeDoc` (se houver UI), `architectureContract` e `requirements` com suas `tasks`.",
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
                rawArchitectFallbackAnswer = architectOutcome.finalAnswer();
                parsed = parseArchitecturePlan(rawArchitectFallbackAnswer, protectedPort);
            }

            if (parsed == null && properties.getGoal().isStrictArchitectJson()) {
                // Retry once demanding strict JSON instead of silently falling back to a generic plan.
                boolean multiStage = properties.getGoal().isEnableMultiStageSpec() && !quickTaskMode;
                String retrySystemPrompt = multiStage
                        ? systemPromptBuilder.buildTechLeadPlannerPrompt(workspaceRoot.toString(), skillsBlock)
                        : systemPromptBuilder.buildArchitectPrompt(workspaceRoot.toString(), skillsBlock, false, quickTaskMode);
                String retryPrompt = "Sua resposta anterior NÃO pôde ser interpretada como uma especificação JSON válida com `requirements[].tasks[]` ou `milestones[]`.\n\n"
                        + "Objetivo do usuário:\n" + goal.getGoalPrompt()
                        + (multiStage && goal.getArchitectureDoc() != null && !goal.getArchitectureDoc().isBlank()
                                ? "\n\nARQUITETURA (.devbuddy/spec/architecture.md):\n" + trimForPrompt(goal.getArchitectureDoc(), 5000)
                                : "")
                        + "\n\nRetorne EXCLUSIVAMENTE um objeto JSON válido (RFC 8259), sem texto fora do JSON, seguindo exatamente o formato especificado no prompt do sistema.";
                AgentOrchestrator.WorkerOutcome retryOutcome = orchestrator.runIsolatedWorker(
                        session,
                        "architect-retry",
                        retrySystemPrompt,
                        retryPrompt,
                        true,
                        4,
                        forceAutoApprove,
                        false,
                        plannerModel,
                        plannerBaseUrl,
                        initialImages,
                        cancel
                );
                cancel.throwIfCancelled();
                parsed = parseArchitecturePlan(retryOutcome.finalAnswer(), protectedPort);
                if (parsed == null) {
                    goal.setPaused(true);
                    goal.setActive(false);
                    goal.setUpdatedAt(Instant.now());
                    emitGoalEvent(session, goal);
                    persist(session);
                    String errMsg = "O Arquiteto não retornou uma especificação JSON válida após 2 tentativas. "
                            + "A execução foi pausada para evitar criar um plano genérico incorreto. Tente reformular o pedido ou verificar o modelo do Orquestrador.";
                    eventBusService.emit(session.getId(), "main", "run_error", Map.of("message", errMsg));
                    return;
                }
            }

            if (parsed != null) {
                applyParsedPlanToGoal(goal, parsed);
            } else {
                // Legacy fallback only when strictArchitectJson is disabled.
                String uiSpec = extractJsonStringField(rawArchitectFallbackAnswer, "uiSpec");
                if (!uiSpec.isEmpty()) {
                    goal.setUiSpec(uiSpec);
                }
                String architectureContract = extractJsonStringField(rawArchitectFallbackAnswer, "architectureContract");
                if (!architectureContract.isEmpty()) {
                    goal.setArchitectureContract(architectureContract);
                }
                List<Milestone> parsedMilestones = parseMilestones(rawArchitectFallbackAnswer, goal.getGoalPrompt());
                goal.setMilestones(new ArrayList<>(parsedMilestones));
            }

            goal.setCurrentMilestoneIndex(0);
            goal.setUpdatedAt(Instant.now());
            writeSpecArtifacts(workspaceRoot, goal);
            syncPlanFromGoal(session, goal);
            writeProgressLog(workspaceRoot, goal, buildSpecCreatedProgressNote(goal));
            emitSpecUpdatedEvent(session, goal);
            emitGoalEvent(session, goal);
            persist(session);

            // Plan Gate (Human-in-the-Loop approval with recommended option + timeout) before touching code.
            if (properties.getGoal().isEnableSpecApprovalGate()
                    && !quickTaskMode
                    && interactionTimeout >= 0
                    && !goal.isSpecApproved()) {
                boolean approved = runSpecApprovalGate(
                        session, goal, workspaceRoot, skillsBlock, interactionTimeout,
                        plannerModel, plannerBaseUrl, forceAutoApprove, initialImages, protectedPort, cancel
                );
                if (!approved) {
                    return;
                }
            }
        }

        int configuredMaxIter = properties.getGoal().getMaxIterationsPerMilestone();
        int maxIterPerMilestone = configuredMaxIter <= 0 ? 0 : Math.max(5, configuredMaxIter);
        int maxAttempts = Math.max(1, properties.getGoal().getMaxAttemptsPerMilestone());
        int maxReviewRounds = Math.max(0, properties.getGoal().getMaxReviewRounds());
        int maxFinalReplanCycles = Math.max(0, properties.getGoal().getMaxFinalReplanCycles());
        boolean reviewOnlyAtEnd = properties.getGoal().isReviewOnlyAtEnd();
        boolean specDrivenRequirements = goal.getRequirements() != null && !goal.getRequirements().isEmpty();
        boolean runGlobalFinalReview = maxReviewRounds > 0
                && ((specDrivenRequirements && properties.getGoal().isEnableGlobalFinalReview())
                    || (!specDrivenRequirements && (reviewOnlyAtEnd || orchestrator.hasDistinctQaActor(session))));

        // Phase 2: Outer task loop with continuous context per Requirement + requirement-batched QA.
        Map<String, List<ChatMessage>> requirementHistories = new java.util.HashMap<>();
        for (int finalCycle = 0; finalCycle <= maxFinalReplanCycles; finalCycle++) {
            // Always re-read goal.getMilestones() dynamically so QA/Orquestrador can replan pending items.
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
                RequirementSpec parentReq = findRequirement(goal, milestone.getRequirementId());
                if (parentReq != null) {
                    if (useGit && (parentReq.getBaselineCommitHash() == null || parentReq.getBaselineCommitHash().isBlank())) {
                        baselineHash.ifPresent(parentReq::setBaselineCommitHash);
                    }
                    if (!"done".equals(parentReq.getStatus())) {
                        parentReq.setStatus("in_progress");
                    }
                }
                boolean milestoneCompleted = false;
                String lastFailureNote = "";
                int taskMaxIterations = resolveTaskMaxIterations(milestone, maxIterPerMilestone);
                String workerAgentName = buildWorkerAgentName(milestone, idx);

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
                    String activeGuidance = nextCorrectionGuidance;
                    nextCorrectionGuidance = "";
                    boolean strictTests = milestone.getVerificationCommand() != null
                            && milestone.getVerificationCommand().toLowerCase().contains("test");

                    AgentOrchestrator.WorkerOutcome workerOutcome;
                    if (parentReq != null) {
                        List<ChatMessage> reqHistory = requirementHistories.computeIfAbsent(
                                parentReq.getId(), k -> new ArrayList<>());
                        boolean continuingReq = !reqHistory.isEmpty();
                        String workerPrompt = continuingReq
                                ? buildRequirementContinuationPrompt(
                                        goal, parentReq, milestone, idx + 1, goal.getMilestones().size(),
                                        lastFailureNote, activeGuidance, protectedPort)
                                : buildMilestoneTaskPrompt(
                                        goal, parentReq, milestone, idx + 1, goal.getMilestones().size(),
                                        progressContext, lastFailureNote, activeGuidance, protectedPort, workspaceContext);
                        workerOutcome = orchestrator.runWorkerWithHistory(
                                session,
                                workerAgentName,
                                reqHistory,
                                systemPromptBuilder.buildMilestoneWorkerPrompt(workspaceRoot.toString(), skillsBlock),
                                workerPrompt,
                                false,
                                taskMaxIterations,
                                forceAutoApprove,
                                strictTests,
                                workerModel,
                                null,
                                continuingReq ? List.of() : initialImages,
                                cancel
                        );
                    } else {
                        String workerPrompt = buildMilestoneTaskPrompt(
                                goal, null, milestone, idx + 1, goal.getMilestones().size(),
                                progressContext, lastFailureNote, activeGuidance, protectedPort, workspaceContext);
                        workerOutcome = orchestrator.runIsolatedWorker(
                                session,
                                workerAgentName,
                                systemPromptBuilder.buildMilestoneWorkerPrompt(workspaceRoot.toString(), skillsBlock),
                                workerPrompt,
                                false,
                                taskMaxIterations,
                                forceAutoApprove,
                                strictTests,
                                workerModel,
                                null,
                                initialImages,
                                cancel
                        );
                    }
                    cancel.throwIfCancelled();

                    if (!workerOutcome.completedCleanly()) {
                        String reason = workerOutcome.hitCircuitBreaker()
                                ? "circuit breaker atingido"
                                : "limite de iterações atingido sem conclusão";
                        String rescueAgentName = (reviewOnlyAtEnd || specDrivenRequirements)
                                ? "orchestrator-rescue-m" + (idx + 1)
                                : "qa-rescue-m" + (idx + 1);
                        String rescueModel = (reviewOnlyAtEnd || specDrivenRequirements) ? plannerModel : reviewerModel;
                        String rescueBaseUrl = (reviewOnlyAtEnd || specDrivenRequirements) ? plannerBaseUrl : reviewerBaseUrl;
                        lastFailureNote = handleFailedAttemptWithRescue(
                                session, goal, idx, attempt, maxAttempts, reason, workerOutcome.finalAnswer(),
                                workspaceRoot, skillsBlock, useGit, baselineHash,
                                forceAutoApprove, true, rescueAgentName, rescueModel, rescueBaseUrl, cancel
                        );
                        continue;
                    }

                    // Quality Gate Reviewer (QA actor) with clean context.
                    // In Spec-Driven mode, batch QA once per Requirement to minimize GPU model swaps.
                    String currentSummary = workerOutcome.finalAnswer();
                    boolean reviewPassed = true;
                    if (!specDrivenRequirements && !reviewOnlyAtEnd && maxReviewRounds > 0) {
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

                    // Phase 3 (Spec-Driven): run Requirement QA only once the last task of REQ-XX finishes.
                    if (specDrivenRequirements && parentReq != null && maxReviewRounds > 0
                            && isLastPendingTaskOfRequirement(goal, parentReq.getId())) {
                        runRequirementQaGate(
                                session, goal, parentReq, workspaceRoot, skillsBlock,
                                useGit, maxReviewRounds, taskMaxIterations,
                                plannerModel, plannerBaseUrl, workerModel,
                                forceAutoApprove, initialImages, protectedPort, cancel
                        );
                        requirementHistories.remove(parentReq.getId());
                    } else if (specDrivenRequirements && parentReq != null
                            && isLastPendingTaskOfRequirement(goal, parentReq.getId())) {
                        parentReq.setStatus("done");
                        requirementHistories.remove(parentReq.getId());
                    }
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
        if (goal.getRequirements() != null && !goal.getRequirements().isEmpty()) {
            writeSpecArtifacts(workspaceRoot, goal);
            emitSpecUpdatedEvent(session, goal);
        } else {
            workspaceContextService.upsertAutoProjectContext(workspaceRoot, goal);
        }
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
            String requirementsBlock = "";
            if (goal.getRequirements() != null && !goal.getRequirements().isEmpty()) {
                StringBuilder reqSb = new StringBuilder("\n\nREQUISITOS E PORTA ALVO:\n");
                if (goal.getTargetPort() != null) {
                    reqSb.append("Porta alvo: http://localhost:").append(goal.getTargetPort()).append("/\n");
                }
                for (RequirementSpec req : goal.getRequirements()) {
                    reqSb.append("- ").append(req.getId()).append(": ").append(req.getTitle())
                            .append(" [").append(req.getStatus()).append("]");
                    if (req.getReviewNotes() != null && !req.getReviewNotes().isBlank()) {
                        reqSb.append(" — QA: ").append(compactProgressSummary(req.getReviewNotes(), 180));
                    }
                    reqSb.append("\n");
                }
                requirementsBlock = reqSb.toString().trim();
            }
            String finalReviewTask = """
                    OBJETIVO GLOBAL DO USUÁRIO:
                    %s%s%s

                    MARCOS / ATIVIDADES CONCLUÍDAS PELO CODER (rodada de revisão final %d/%d):
                    %s

                    STATUS/DIFF CONSOLIDADO DO WORKSPACE (desde o início da meta):
                    %s

                    %s
                    """.formatted(
                    goal.getGoalPrompt(),
                    contractBlock,
                    requirementsBlock,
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
        String reason = root.path("replanReason").asString("Novos marcos abertos pelo Orquestrador após avaliação global.").trim();
        if (goal.getRequirements() != null && !goal.getRequirements().isEmpty()) {
            int fixIndex = 1;
            for (RequirementSpec existing : goal.getRequirements()) {
                if (existing.getId() != null && existing.getId().startsWith("REQ-FIX-")) {
                    fixIndex++;
                }
            }
            String fixReqId = "REQ-FIX-" + fixIndex;
            String fixReqTitle = "Correções de Integração Final";
            List<String> taskIds = new ArrayList<>();
            int taskNum = 1;
            for (Milestone m : added) {
                String taskId = "T-FIX-" + fixIndex + "." + taskNum++;
                m.setId(taskId);
                m.setRequirementId(fixReqId);
                m.setRequirementTitle(fixReqTitle);
                taskIds.add(taskId);
            }
            List<RequirementSpec> reqs = new ArrayList<>(goal.getRequirements());
            reqs.add(RequirementSpec.builder()
                    .id(fixReqId)
                    .title(fixReqTitle)
                    .description(reason)
                    .acceptanceCriteria("Integração ponta a ponta validada sem erros ou regressões.")
                    .status("pending")
                    .taskIds(taskIds)
                    .build());
            goal.setRequirements(reqs);
        }
        List<Milestone> updated = new ArrayList<>(goal.getMilestones());
        updated.addAll(added);
        goal.setMilestones(updated);
        if (goal.getRequirements() != null && !goal.getRequirements().isEmpty()) {
            writeSpecArtifacts(workspaceRoot, goal);
            emitSpecUpdatedEvent(session, goal);
        }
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
                        + (properties.getGoal().isAutoRollbackOnFailure() ? "" : " Alterações parciais preservadas no workspace.")
                        + (rescueGuidance.isBlank() ? "" : " Diagnóstico do Orquestrador registrado."));

        backgroundProcessManager.stopAllForSession(session.getId());
        if (useGit && baselineHash.isPresent() && properties.getGoal().isAutoRollbackOnFailure()) {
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
        String currentReqId = (currentIdx >= 0 && currentIdx < existing.size())
                ? existing.get(currentIdx).getRequirementId()
                : null;
        if (goal.getRequirements() != null && !goal.getRequirements().isEmpty()) {
            RequirementSpec targetReq = resolveTargetRequirementForReplan(goal, currentReqId);
            for (Milestone m : newTail) {
                if (m.getRequirementId() == null || m.getRequirementId().isBlank()) {
                    m.setRequirementId(targetReq.getId());
                    m.setRequirementTitle(targetReq.getTitle());
                }
            }
        }
        updated.addAll(newTail);
        goal.setMilestones(updated);
        if (goal.getRequirements() != null && !goal.getRequirements().isEmpty()) {
            syncRequirementsTree(goal);
        }
    }

    private RequirementSpec resolveTargetRequirementForReplan(GoalState goal, String currentReqId) {
        List<RequirementSpec> reqs = goal.getRequirements();
        boolean passedCurrent = currentReqId == null || currentReqId.isBlank();
        for (RequirementSpec req : reqs) {
            if (!passedCurrent) {
                if (currentReqId.equals(req.getId())) {
                    passedCurrent = true;
                }
                continue;
            }
            if ("pending".equals(req.getStatus()) || "in_progress".equals(req.getStatus())) {
                return req;
            }
        }
        RequirementSpec currentReq = findRequirement(goal, currentReqId);
        if (currentReq != null && !"done".equals(currentReq.getStatus())) {
            return currentReq;
        }
        int replanNum = 1;
        for (RequirementSpec req : reqs) {
            if (req.getId() != null && req.getId().startsWith("REQ-REPLAN-")) {
                replanNum++;
            }
        }
        RequirementSpec created = RequirementSpec.builder()
                .id("REQ-REPLAN-" + replanNum)
                .title("Ajustes do Plano")
                .description("Atividades replanejadas durante a execução.")
                .acceptanceCriteria("Atividades concluídas e validadas.")
                .status("pending")
                .taskIds(new ArrayList<>())
                .build();
        List<RequirementSpec> mutable = new ArrayList<>(reqs);
        mutable.add(created);
        goal.setRequirements(mutable);
        return created;
    }

    private void syncRequirementsTree(GoalState goal) {
        List<RequirementSpec> nextReqs = new ArrayList<>();
        for (RequirementSpec req : goal.getRequirements()) {
            List<String> taskIds = new ArrayList<>();
            for (Milestone m : goal.getMilestones()) {
                if (req.getId() != null && req.getId().equals(m.getRequirementId())) {
                    taskIds.add(m.getId());
                }
            }
            if (taskIds.isEmpty() && "pending".equals(req.getStatus())) {
                continue;
            }
            req.setTaskIds(taskIds);
            nextReqs.add(req);
        }
        goal.setRequirements(nextReqs);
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
        if (goal.getRequirements() != null && !goal.getRequirements().isEmpty()) {
            writeSpecArtifacts(workspaceRoot, goal);
            emitSpecUpdatedEvent(session, goal);
        }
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

    private String buildRequirementContinuationPrompt(
            GoalState goal,
            RequirementSpec parentReq,
            Milestone milestone,
            int number,
            int total,
            String lastFailureNote,
            String correctionGuidance,
            int protectedPort
    ) {
        StringBuilder sb = new StringBuilder();
        if (correctionGuidance != null && !correctionGuidance.isBlank()) {
            sb.append("[CORREÇÃO PRIORITÁRIA DO USUÁRIO / TECH LEAD]\n")
                    .append(correctionGuidance.trim())
                    .append("\n\n");
        }
        int effectiveTargetPort = isValidTargetPort(goal.getTargetPort())
                ? goal.getTargetPort()
                : protectedPort + 1;
        sb.append("[CONTINUAÇÃO DO REQUISITO ").append(parentReq.getId()).append(" — ")
                .append(parentReq.getTitle()).append("]\n");
        sb.append("Você já está no mesmo contexto deste requisito: aproveite o que já leu/implementou e NÃO releia arquivos inalterados.\n");
        sb.append("PORTA ALVO: http://localhost:").append(effectiveTargetPort).append("/ (proibida porta ").append(protectedPort).append(")\n\n");
        sb.append("PRÓXIMA ATIVIDADE (").append(milestone.getId()).append(" · item ").append(number).append("/").append(total)
                .append("): ").append(milestone.getTitle()).append("\n");
        sb.append("Objetivo: ").append(milestone.getObjective()).append("\n");
        if (milestone.getTechnicalSpec() != null && !milestone.getTechnicalSpec().isBlank()) {
            sb.append("Especificação técnica: ").append(milestone.getTechnicalSpec()).append("\n");
        }
        if (milestone.getTargetFiles() != null && !milestone.getTargetFiles().isEmpty()) {
            sb.append("ARQUIVOS ALVO: ").append(String.join(", ", milestone.getTargetFiles())).append("\n");
        }
        sb.append("Critérios de aceitação: ").append(milestone.getAcceptanceCriteria()).append("\n");
        sb.append("Comando de verificação sugerido: `").append(milestone.getVerificationCommand()).append("`\n");
        if (lastFailureNote != null && !lastFailureNote.isBlank()) {
            String header = properties.getGoal().isAutoRollbackOnFailure()
                    ? "\nATENÇÃO — A tentativa anterior foi revertida pelo motivo abaixo:\n"
                    : "\nATENÇÃO — A tentativa anterior foi interrompida (alterações parciais PRESERVADAS no workspace — continue daqui):\n";
            sb.append(header).append(lastFailureNote).append("\n");
        }
        return sb.toString().trim();
    }

    private String buildMilestoneTaskPrompt(
            GoalState goal,
            Milestone milestone,
            int number,
            int total,
            String progressLog,
            String lastFailureNote
    ) {
        return buildMilestoneTaskPrompt(
                goal,
                findRequirement(goal, milestone.getRequirementId()),
                milestone,
                number,
                total,
                progressLog,
                lastFailureNote,
                "",
                systemPromptBuilder.getServerPort()
        );
    }

    private String buildMilestoneTaskPrompt(
            GoalState goal,
            RequirementSpec parentReq,
            Milestone milestone,
            int number,
            int total,
            String progressLog,
            String lastFailureNote,
            String correctionGuidance,
            int protectedPort
    ) {
        return buildMilestoneTaskPrompt(
                goal, parentReq, milestone, number, total, progressLog, lastFailureNote, correctionGuidance, protectedPort, ""
        );
    }

    private String buildMilestoneTaskPrompt(
            GoalState goal,
            RequirementSpec parentReq,
            Milestone milestone,
            int number,
            int total,
            String progressLog,
            String lastFailureNote,
            String correctionGuidance,
            int protectedPort,
            String workspaceContext
    ) {
        StringBuilder sb = new StringBuilder();
        if (correctionGuidance != null && !correctionGuidance.isBlank()) {
            sb.append("[CORREÇÃO PRIORITÁRIA DO USUÁRIO / TECH LEAD]\n")
                    .append(correctionGuidance.trim())
                    .append("\n\n");
        }
        if (workspaceContext != null && !workspaceContext.isBlank()) {
            sb.append(trimForPrompt(workspaceContext, 1200)).append("\n\n");
        }
        int effectiveTargetPort = isValidTargetPort(goal.getTargetPort())
                ? goal.getTargetPort()
                : protectedPort + 1;
        sb.append("PORTA ALVO OBRIGATÓRIA: http://localhost:").append(effectiveTargetPort)
                .append("/ (PROIBIDO acessar ou encerrar a porta ").append(protectedPort)
                .append(" do próprio DevBuddy)\n\n");

        if (parentReq != null) {
            sb.append("REQUISITO PAI (").append(parentReq.getId()).append("): ").append(parentReq.getTitle()).append("\n");
            if (parentReq.getDescription() != null && !parentReq.getDescription().isBlank()) {
                sb.append("Contexto do requisito: ").append(parentReq.getDescription()).append("\n");
            }
            if (parentReq.getAcceptanceCriteria() != null && !parentReq.getAcceptanceCriteria().isBlank()) {
                sb.append("Critério do requisito: ").append(parentReq.getAcceptanceCriteria()).append("\n");
            }
            sb.append("\nATIVIDADE ATUAL (").append(milestone.getId()).append(" · item ").append(number).append("/").append(total)
                    .append("): ").append(milestone.getTitle()).append("\n");
            sb.append("Objetivo: ").append(milestone.getObjective()).append("\n");
            if (milestone.getTechnicalSpec() != null && !milestone.getTechnicalSpec().isBlank()) {
                sb.append("Especificação técnica: ").append(milestone.getTechnicalSpec()).append("\n");
            }
            if (milestone.getTargetFiles() != null && !milestone.getTargetFiles().isEmpty()) {
                sb.append("ARQUIVOS ALVO: ").append(String.join(", ", milestone.getTargetFiles())).append("\n");
            }
            sb.append("Critérios de aceitação: ").append(milestone.getAcceptanceCriteria()).append("\n");
            sb.append("Comando de verificação sugerido: `").append(milestone.getVerificationCommand()).append("`\n");
        } else {
            sb.append("OBJETIVO GLOBAL:\n").append(goal.getGoalPrompt()).append("\n\n");
            sb.append("MARCO ATUAL (").append(number).append("/").append(total).append("): ").append(milestone.getTitle()).append("\n");
            sb.append("Objetivo do marco: ").append(milestone.getObjective()).append("\n");
            sb.append("Critérios de aceitação: ").append(milestone.getAcceptanceCriteria()).append("\n");
            sb.append("Comando de verificação sugerido: `").append(milestone.getVerificationCommand()).append("`\n");
        }

        if (goal.getArchitectureContract() != null && !goal.getArchitectureContract().isBlank()) {
            sb.append("\nCONTRATO ARQUITETURAL (siga exatamente arquivos, rotas e contratos):\n")
                    .append(goal.getArchitectureContract()).append("\n");
        }
        if (goal.getUiSpec() != null && !goal.getUiSpec().isBlank()) {
            sb.append("\nDIREÇÃO VISUAL (uiSpec):\n").append(goal.getUiSpec()).append("\n");
        }
        if (parentReq != null && isUiRelatedTask(milestone) && goal.getWireframeDoc() != null && !goal.getWireframeDoc().isBlank()) {
            String wf = goal.getWireframeDoc().trim();
            if (wf.length() > 2500) {
                wf = wf.substring(0, 2500) + "\n... (ver .devbuddy/spec/wireframe.md)";
            }
            sb.append("\nWIREFRAME DE REFERÊNCIA:\n").append(wf).append("\n");
        }
        String decisionsSummary = formatUserDecisionsSummary(goal);
        if (!decisionsSummary.isBlank()) {
            sb.append("\nDECISÕES DO USUÁRIO:\n").append(decisionsSummary).append("\n");
        }
        if (!progressLog.isBlank()) {
            String trimmedProgress = parentReq != null && progressLog.length() > 2500
                    ? progressLog.substring(progressLog.length() - 2500)
                    : progressLog;
            sb.append("\nPROGRESSO ANTERIOR (.devbuddy/progress.md):\n").append(trimmedProgress).append("\n");
        }
        if (lastFailureNote != null && !lastFailureNote.isBlank()) {
            String header = properties.getGoal().isAutoRollbackOnFailure()
                    ? "\nATENÇÃO — A tentativa anterior foi revertida pelo motivo abaixo. Corrija a estratégia:\n"
                    : "\nATENÇÃO — A tentativa anterior foi interrompida pelo motivo abaixo (as alterações parciais foram PRESERVADAS no workspace — continue e corrija a partir do estado atual, sem recomeçar do zero):\n";
            sb.append(header).append(lastFailureNote).append("\n");
        }
        return sb.toString().trim();
    }

    private void syncPlanFromGoal(AgentSession session, GoalState goal) {
        List<PlanStep> planSteps = new ArrayList<>();
        for (Milestone m : goal.getMilestones()) {
            String title = m.getCheckpointHash() != null && !m.getCheckpointHash().isBlank()
                    ? m.getTitle() + " [" + m.getCheckpointHash() + "]"
                    : m.getTitle();
            planSteps.add(PlanStep.builder()
                    .id(m.getId())
                    .requirementId(m.getRequirementId())
                    .requirementTitle(m.getRequirementTitle())
                    .targetFiles(m.getTargetFiles() == null ? List.of() : new ArrayList<>(m.getTargetFiles()))
                    .title(title)
                    .status(m.getStatus())
                    .build());
        }
        session.setPlan(planSteps);
        eventBusService.emit(session.getId(), "main", "plan_updated", Map.of("steps", planSteps));
    }

    private void emitSpecUpdatedEvent(AgentSession session, GoalState goal) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("routeIntent", goal.getRouteIntent() == null ? "" : goal.getRouteIntent());
        payload.put("targetPort", goal.getTargetPort());
        payload.put("specApproved", goal.isSpecApproved());
        payload.put("architectureContract", goal.getArchitectureContract() == null ? "" : goal.getArchitectureContract());
        payload.put("uiSpec", goal.getUiSpec() == null ? "" : goal.getUiSpec());
        payload.put("productDoc", goal.getProductDoc() == null ? "" : goal.getProductDoc());
        payload.put("architectureDoc", goal.getArchitectureDoc() == null ? "" : goal.getArchitectureDoc());
        payload.put("wireframeDoc", goal.getWireframeDoc() == null ? "" : goal.getWireframeDoc());
        payload.put("requirementsDoc", goal.getRequirementsDoc() == null ? "" : goal.getRequirementsDoc());
        payload.put("requirements", goal.getRequirements() == null ? List.of() : goal.getRequirements());
        payload.put("milestones", goal.getMilestones() == null ? List.of() : goal.getMilestones());
        eventBusService.emit(session.getId(), "main", "spec_updated", payload);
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

    /* ---------- Spec-Driven 2-Brain Helpers (Router, Correction, Artifacts, Plan Gate, Req QA) ---------- */

    private record IntentDecision(
            String intent,
            String reason,
            String directAnswer,
            List<String> missingSkillQueries
    ) {
    }

    private record ParsedArchitecturePlan(
            Integer targetPort,
            String uiSpec,
            String architectureContract,
            String architectureDoc,
            String wireframeDoc,
            List<RequirementSpec> requirements,
            List<Milestone> milestones
    ) {
    }

    private IntentDecision runIntentRouter(
            AgentSession session,
            GoalState existingGoal,
            boolean hasActiveGoal,
            String userPrompt,
            Path workspaceRoot,
            String plannerModel,
            String plannerBaseUrl,
            boolean forceAutoApprove,
            List<String> images,
            CancellationToken cancel
    ) {
        String activeSummary = hasActiveGoal ? summarizeActiveGoal(existingGoal) : "";
        String workspaceContext = workspaceContextService.buildWorkspaceContextBlock(workspaceRoot);
        String recentChat = buildRecentConversationContext(session, userPrompt);
        StringBuilder routerPromptBuilder = new StringBuilder();
        if (!workspaceContext.isBlank()) {
            routerPromptBuilder.append(workspaceContext).append("\n\n");
        }
        if (!recentChat.isEmpty()) {
            routerPromptBuilder.append("HISTÓRICO RECENTE DA CONVERSA:\n")
                    .append(recentChat).append("\n\n")
                    .append("Mensagem atual do usuário:\n").append(userPrompt);
        } else {
            routerPromptBuilder.append("Mensagem do usuário:\n").append(userPrompt);
        }
        String routerPrompt = routerPromptBuilder.toString();
        String installedIdsLine = skillService.buildCompactInstalledIdsLine();
        AgentOrchestrator.WorkerOutcome routerOutcome = orchestrator.runIsolatedWorker(
                session,
                "router",
                systemPromptBuilder.buildIntentRouterPrompt(workspaceRoot.toString(), hasActiveGoal, activeSummary, installedIdsLine),
                routerPrompt,
                true,
                5,
                forceAutoApprove,
                false,
                plannerModel,
                plannerBaseUrl,
                images,
                cancel
        );
        String raw = routerOutcome.finalAnswer() == null ? "" : routerOutcome.finalAnswer().trim();
        String jsonCandidate = extractJsonObject(raw);
        if (jsonCandidate != null) {
            for (String attempt : List.of(jsonCandidate, fallbackParser.sanitizeLocalLlmJson(jsonCandidate))) {
                try {
                    JsonNode root = objectMapper.readTree(attempt);
                    if (root != null && root.isObject()) {
                        String rawIntent = root.path("intent").asString("").trim().toUpperCase(Locale.ROOT);
                        String normalized = normalizeIntent(rawIntent, hasActiveGoal);
                        String reason = root.path("reason").asString("").trim();
                        String directAnswer = root.path("directAnswer").asString("").trim();
                        List<String> missingQueries = parseMissingSkillQueries(root.path("missingSkillQueries"));
                        return new IntentDecision(normalized, reason, directAnswer, missingQueries);
                    }
                } catch (Exception ignored) {
                    // Try sanitized JSON or fallback below.
                }
            }
        }
        String fallbackIntent = hasActiveGoal ? "CORRECTION" : "PROJECT_OR_FEATURE";
        return new IntentDecision(fallbackIntent, "Classificação padrão (saída do roteador não era JSON válido).", "", List.of());
    }

    private List<String> parseMissingSkillQueries(JsonNode node) {
        if (node == null || !node.isArray() || node.isEmpty()) {
            return List.of();
        }
        List<String> queries = new ArrayList<>();
        for (JsonNode item : node) {
            String q = item.asString("").trim();
            if (!q.isEmpty() && !queries.contains(q)) {
                queries.add(q);
                if (queries.size() >= 3) {
                    break;
                }
            }
        }
        return List.copyOf(queries);
    }

    private void runSkillDiscoveryStep(
            AgentSession session,
            List<String> queries,
            CancellationToken cancel
    ) {
        String joinedQueries = String.join(", ", queries);
        eventBusService.emit(session.getId(), "router", "operation_status", Map.of(
                "category", "WEB",
                "categoryLabel", "Skills",
                "icon", "🧩",
                "detail", "Buscando skills em skills.sh para: " + joinedQueries
        ));

        List<SkillRegistryService.SkillCandidate> candidates = skillRegistryService.searchSkills(
                queries,
                skillService.listInstalledSkillIdsLower(),
                6
        );
        cancel.throwIfCancelled();
        if (candidates.isEmpty()) {
            return;
        }

        List<Map<String, Object>> wireCandidates = new ArrayList<>(candidates.size());
        Map<String, SkillRegistryService.SkillCandidate> bySource = new LinkedHashMap<>();
        List<String> defaultRecommended = new ArrayList<>();
        for (int i = 0; i < candidates.size(); i++) {
            SkillRegistryService.SkillCandidate c = candidates.get(i);
            boolean rec = i < 2;
            bySource.put(c.source(), c);
            if (rec) {
                defaultRecommended.add(c.source());
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("source", c.source());
            m.put("repo", c.repo());
            m.put("skillName", c.skillName());
            m.put("installsLabel", c.installsLabel());
            m.put("url", c.url());
            m.put("recommended", rec);
            wireCandidates.add(m);
        }

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("queries", List.copyOf(queries));
        metadata.put("candidates", wireCandidates);

        UserInteractionService.InteractionRequest request = new UserInteractionService.InteractionRequest(
                "skill_discovery",
                "Novas skills encontradas no skills.sh",
                "Consultas: " + joinedQueries,
                "Deseja incluir alguma dessas skills no catálogo do DevBuddy antes de iniciar o plano de ação?",
                List.of(
                        new UserInteractionService.InteractionOption(
                                "install",
                                "Instalar selecionadas e continuar",
                                "Baixa via npx skills add -g em ~/.agents/skills",
                                true
                        ),
                        new UserInteractionService.InteractionOption(
                                "skip",
                                "Pular e continuar",
                                "Segue apenas com as skills atuais",
                                false
                        )
                ),
                "As skills pré-marcadas são as mais instaladas para as tecnologias detectadas.",
                List.of(),
                "install",
                properties.getGoal().getUserInteractionTimeoutSeconds(),
                metadata
        );

        UserInteractionService.InteractionResponse answer = awaitInteraction(session, "router", request, cancel);
        cancel.throwIfCancelled();
        if (answer.cancelled()) {
            throw new CancellationToken.CancellationException("Execução cancelada pelo usuário.");
        }
        if ("skip".equalsIgnoreCase(answer.selectedOptionId())) {
            return;
        }

        List<String> selectedSources = parseSelectedSkillSources(answer.customText(), bySource, defaultRecommended);
        if (selectedSources.isEmpty()) {
            return;
        }

        eventBusService.emit(session.getId(), "router", "operation_status", Map.of(
                "category", "WEB",
                "categoryLabel", "Skills",
                "icon", "🧩",
                "detail", "Instalando " + selectedSources.size() + " skill(s) de skills.sh..."
        ));

        List<SkillRegistryService.InstallOutcome> outcomes = skillRegistryService.installSkills(selectedSources);
        cancel.throwIfCancelled();

        List<String> installed = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        for (SkillRegistryService.InstallOutcome outcome : outcomes) {
            if (outcome.success()) {
                installed.add(outcome.skillName());
            } else {
                failed.add(outcome.skillName() + " (" + outcome.message() + ")");
            }
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("installed", installed);
        payload.put("failed", failed);
        payload.put("totalSkills", skillService.listSkills().size());
        eventBusService.emit(session.getId(), "router", "skills_updated", payload);
    }

    private List<String> parseSelectedSkillSources(
            String customText,
            Map<String, SkillRegistryService.SkillCandidate> allowedBySource,
            List<String> defaultRecommended
    ) {
        String trimmed = customText == null ? "" : customText.trim();
        if (trimmed.isEmpty()) {
            return List.copyOf(defaultRecommended);
        }

        List<String> raw = new ArrayList<>();
        if (trimmed.startsWith("[")) {
            try {
                JsonNode arr = objectMapper.readTree(trimmed);
                if (arr != null && arr.isArray()) {
                    for (JsonNode item : arr) {
                        String val = item.asString("").trim();
                        if (!val.isEmpty()) {
                            raw.add(val);
                        }
                    }
                }
            } catch (Exception e) {
                log.debug("Failed parsing selected skills JSON '{}': {}", trimmed, e.getMessage());
            }
        } else {
            for (String part : trimmed.split(",")) {
                String val = part.trim();
                if (!val.isEmpty()) {
                    raw.add(val);
                }
            }
        }

        List<String> filtered = new ArrayList<>();
        for (String src : raw) {
            if (allowedBySource.containsKey(src) && !filtered.contains(src)) {
                filtered.add(src);
            }
        }
        return List.copyOf(filtered);
    }

    private String normalizeIntent(String rawIntent, boolean hasActiveGoal) {
        return switch (rawIntent) {
            case "QUESTION" -> "QUESTION";
            case "CORRECTION" -> hasActiveGoal ? "CORRECTION" : "FEATURE_OR_BUGFIX";
            case "QUICK_TASK" -> "QUICK_TASK";
            case "NEW_PROJECT" -> "NEW_PROJECT";
            case "FEATURE_OR_BUGFIX", "BUGFIX", "MAINTENANCE" -> "FEATURE_OR_BUGFIX";
            case "PROJECT_OR_FEATURE", "PROJECT", "FEATURE" -> "PROJECT_OR_FEATURE";
            default -> hasActiveGoal ? "CORRECTION" : "PROJECT_OR_FEATURE";
        };
    }

    private ParsedArchitecturePlan runMultiStageSpecPlanning(
            AgentSession session,
            GoalState goal,
            Path workspaceRoot,
            String skillsBlock,
            String workspaceContext,
            boolean existingProject,
            boolean allowClarification,
            int interactionTimeout,
            String plannerModel,
            String plannerBaseUrl,
            boolean forceAutoApprove,
            List<String> initialImages,
            int protectedPort,
            CancellationToken cancel
    ) {
        String intent = goal.getRouteIntent() == null ? "" : goal.getRouteIntent();
        boolean shouldRunPo = "NEW_PROJECT".equalsIgnoreCase(intent)
                || (!existingProject && "PROJECT_OR_FEATURE".equalsIgnoreCase(intent));
        boolean userClarifiedAlready = false;
        String recentChat = buildRecentConversationContext(session, goal.getGoalPrompt());
        String wsContextPrefix = (workspaceContext == null || workspaceContext.isBlank())
                ? ""
                : workspaceContext.trim() + "\n\n";

        // Stage 1A: Product Owner / Idealization (only for new projects, pure Markdown).
        if (shouldRunPo) {
            String poTask = wsContextPrefix
                    + (recentChat.isEmpty() ? "" : "HISTÓRICO RECENTE DA CONVERSA:\n" + recentChat + "\n\n")
                    + "Objetivo do usuário:\n" + goal.getGoalPrompt()
                    + "\n\nElabore a visão de produto, fluxos principais, funcionalidades essenciais, diferenciais de UX e casos de borda em Markdown puro.";
            AgentOrchestrator.WorkerOutcome poOutcome = orchestrator.runIsolatedWorker(
                    session,
                    "product-owner",
                    systemPromptBuilder.buildProductOwnerPrompt(workspaceRoot.toString(), skillsBlock, allowClarification),
                    poTask,
                    true,
                    6,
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
                        poOutcome.finalAnswer(), interactionTimeout);
                if (clarification != null) {
                    userClarifiedAlready = true;
                    UserInteractionService.InteractionResponse answer = awaitInteraction(
                            session, "product-owner", clarification, cancel);
                    cancel.throwIfCancelled();
                    if (answer.cancelled()) {
                        throw new CancellationToken.CancellationException("Execução cancelada pelo usuário.");
                    }
                    recordUserDecision(goal, workspaceRoot, "clarification", clarification.question(), answer);
                    emitGoalEvent(session, goal);
                    persist(session);

                    poOutcome = orchestrator.runIsolatedWorker(
                            session,
                            "product-owner",
                            systemPromptBuilder.buildProductOwnerPrompt(workspaceRoot.toString(), skillsBlock, false),
                            poTask
                                    + "\n\nDECISÃO DO USUÁRIO:\n" + formatDecisionText(answer)
                                    + "\n\nAgora entregue o documento `# Visão de Produto` em Markdown puro (sem JSON).",
                            true,
                            6,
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
            String productDoc = poOutcome.finalAnswer() == null ? "" : poOutcome.finalAnswer().trim();
            if (poOutcome.completedCleanly() && !productDoc.isEmpty()) {
                goal.setProductDoc(productDoc);
            } else if (!poOutcome.completedCleanly()) {
                log.warn("Product Owner did not complete cleanly for session {}; skipping productDoc save.", session.getId());
            }
        }

        // Stage 1B: Architect + Wireframe (clean independent context, pure Markdown).
        boolean archAllowClarification = allowClarification && !userClarifiedAlready && !shouldRunPo;
        StringBuilder archTask = new StringBuilder();
        if (!wsContextPrefix.isEmpty()) {
            archTask.append(wsContextPrefix);
        }
        if (existingProject) {
            archTask.append("CONTEXTO: Este workspace JÁ POSSUI um PROJETO EXISTENTE. ")
                    .append("Preserve a estrutura existente e planeje alterações cirúrgicas usando os arquivos canônicos.\n\n");
        }
        if (goal.getTargetPort() != null && isValidTargetPort(goal.getTargetPort())) {
            archTask.append("PORTA ALVO DEFINIDA: ").append(goal.getTargetPort())
                    .append(" (porta ").append(protectedPort).append(" é o DevBuddy — PROIBIDA).\n\n");
        }
        if (!recentChat.isEmpty()) {
            archTask.append("HISTÓRICO RECENTE DA CONVERSA:\n")
                    .append(recentChat).append("\n\n");
        }
        archTask.append("Objetivo do usuário:\n").append(goal.getGoalPrompt()).append("\n\n");
        if (goal.getProductDoc() != null && !goal.getProductDoc().isBlank()) {
            archTask.append("VISÃO DE PRODUTO (.devbuddy/spec/product.md):\n")
                    .append(trimForPrompt(goal.getProductDoc(), 4500)).append("\n\n");
        }
        if (goal.getArchitectureContract() != null && !goal.getArchitectureContract().isBlank()) {
            archTask.append("CONTRATO ARQUITETURAL EXISTENTE:\n")
                    .append(goal.getArchitectureContract()).append("\n\n");
        }
        archTask.append("Inspecione o workspace e escreva `# Arquitetura` (com diagrama mermaid) e, se houver UI, `===WIREFRAME===` seguido de `# Wireframe & Direção Visual` em Markdown puro.");

        AgentOrchestrator.WorkerOutcome archOutcome = orchestrator.runIsolatedWorker(
                session,
                "architect-design",
                systemPromptBuilder.buildArchitectureDocPrompt(workspaceRoot.toString(), skillsBlock, archAllowClarification),
                archTask.toString(),
                true,
                16,
                forceAutoApprove,
                false,
                plannerModel,
                plannerBaseUrl,
                initialImages,
                cancel
        );
        cancel.throwIfCancelled();

        if (archAllowClarification) {
            UserInteractionService.InteractionRequest clarification = parseClarificationRequest(
                    archOutcome.finalAnswer(), interactionTimeout);
            if (clarification != null) {
                UserInteractionService.InteractionResponse answer = awaitInteraction(
                        session, "architect-design", clarification, cancel);
                cancel.throwIfCancelled();
                if (answer.cancelled()) {
                    throw new CancellationToken.CancellationException("Execução cancelada pelo usuário.");
                }
                recordUserDecision(goal, workspaceRoot, "clarification", clarification.question(), answer);
                emitGoalEvent(session, goal);
                persist(session);

                archOutcome = orchestrator.runIsolatedWorker(
                        session,
                        "architect-design",
                        systemPromptBuilder.buildArchitectureDocPrompt(workspaceRoot.toString(), skillsBlock, false),
                        archTask.toString() + "\n\nDECISÃO DO USUÁRIO:\n" + formatDecisionText(answer)
                                + "\n\nEntregue agora `# Arquitetura` (e `===WIREFRAME===` + wireframe se houver UI) em Markdown puro.",
                        true,
                        16,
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

        String archRaw = archOutcome.finalAnswer() == null ? "" : archOutcome.finalAnswer().trim();
        if (archOutcome.completedCleanly() && !archRaw.isEmpty()) {
            int wfMarkerIdx = archRaw.toUpperCase(Locale.ROOT).indexOf("===WIREFRAME===");
            if (wfMarkerIdx >= 0) {
                String archPart = archRaw.substring(0, wfMarkerIdx).trim();
                String wfPart = archRaw.substring(wfMarkerIdx + "===WIREFRAME===".length()).trim();
                if (!archPart.isEmpty()) {
                    goal.setArchitectureDoc(archPart);
                }
                if (!wfPart.isEmpty()) {
                    goal.setWireframeDoc(wfPart);
                }
            } else {
                goal.setArchitectureDoc(archRaw);
            }
        } else if (!archOutcome.completedCleanly()) {
            log.warn("Architect-design did not complete cleanly for session {}; ignoring error text instead of saving as architectureDoc.", session.getId());
        }

        // Stage 1C: Tech Lead Planner (deterministic low temperature, lean JSON only).
        StringBuilder tlTask = new StringBuilder();
        if (!recentChat.isEmpty()) {
            tlTask.append("HISTÓRICO RECENTE DA CONVERSA:\n").append(recentChat).append("\n\n");
        }
        tlTask.append("OBJETIVO DO USUÁRIO:\n").append(goal.getGoalPrompt()).append("\n\n");
        if (goal.getProductDoc() != null && !goal.getProductDoc().isBlank()) {
            tlTask.append("PRODUTO (.devbuddy/spec/product.md):\n")
                    .append(trimForPrompt(goal.getProductDoc(), 4000)).append("\n\n");
        }
        if (goal.getArchitectureDoc() != null && !goal.getArchitectureDoc().isBlank()) {
            tlTask.append("ARQUITETURA (.devbuddy/spec/architecture.md):\n")
                    .append(trimForPrompt(goal.getArchitectureDoc(), 6000)).append("\n\n");
        }
        if (goal.getWireframeDoc() != null && !goal.getWireframeDoc().isBlank()) {
            tlTask.append("WIREFRAME (.devbuddy/spec/wireframe.md):\n")
                    .append(trimForPrompt(goal.getWireframeDoc(), 3000)).append("\n\n");
        }
        tlTask.append("Transforme essa especificação em JSON enxuto contendo `targetPort`, `uiSpec`, `architectureContract` e `requirements[].tasks[]` cirúrgicas.");

        AgentOrchestrator.WorkerOutcome tlOutcome = orchestrator.runIsolatedWorker(
                session,
                "tech-lead-planner",
                systemPromptBuilder.buildTechLeadPlannerPrompt(workspaceRoot.toString(), skillsBlock),
                tlTask.toString(),
                true,
                6,
                forceAutoApprove,
                false,
                plannerModel,
                plannerBaseUrl,
                List.of(),
                cancel
        );
        cancel.throwIfCancelled();
        return parseArchitecturePlan(tlOutcome.finalAnswer(), protectedPort);
    }

    private String trimForPrompt(String text, int maxChars) {
        if (text == null) {
            return "";
        }
        String clean = text.trim();
        return clean.length() > maxChars ? clean.substring(0, maxChars) + "\n... (truncado)" : clean;
    }

    private String buildRecentConversationContext(AgentSession session, String currentPrompt) {
        List<AgentEvent> events = eventBusService.getHistory(session.getId());
        if (events == null || events.isEmpty()) {
            return "";
        }
        int lastIdx = events.size();
        // Skip the very latest user_message event (which matches the current prompt being processed).
        for (int i = events.size() - 1; i >= 0; i--) {
            AgentEvent ev = events.get(i);
            if ("user_message".equals(ev.getType())) {
                String text = ev.getData() == null ? "" : String.valueOf(ev.getData().getOrDefault("content", "")).trim();
                if (currentPrompt != null && !currentPrompt.isBlank() && text.equals(currentPrompt.trim())) {
                    lastIdx = i;
                }
                break;
            }
        }
        List<String> lines = new ArrayList<>();
        for (int i = lastIdx - 1; i >= 0 && lines.size() < 6; i--) {
            AgentEvent ev = events.get(i);
            if (ev.getData() == null) {
                continue;
            }
            if ("user_message".equals(ev.getType())) {
                String content = String.valueOf(ev.getData().getOrDefault("content", "")).trim();
                if (!content.isEmpty()) {
                    lines.add("Usuário: " + trimForPrompt(content, 800));
                }
            } else if ("assistant_done".equals(ev.getType())) {
                String agent = ev.getAgentName() == null ? "" : ev.getAgentName();
                if ("router".equals(agent) || "main".equals(agent)
                        || "product-owner".equals(agent) || "architect".equals(agent)) {
                    String content = String.valueOf(ev.getData().getOrDefault("content", "")).trim();
                    if (!content.isEmpty() && !content.startsWith("Limite máximo de iterações")) {
                        lines.add("DevBuddy: " + trimForPrompt(content, 800));
                    }
                }
            }
        }
        if (lines.isEmpty()) {
            return "";
        }
        java.util.Collections.reverse(lines);
        String joined = String.join("\n\n", lines);
        return joined.length() > 3200 ? joined.substring(joined.length() - 3200) : joined;
    }

    private String summarizeActiveGoal(GoalState goal) {
        if (goal == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        if (goal.getTargetPort() != null) {
            sb.append("Porta alvo atual: ").append(goal.getTargetPort()).append("\n");
        }
        if (goal.getArchitectureContract() != null && !goal.getArchitectureContract().isBlank()) {
            sb.append("Contrato: ").append(compactProgressSummary(goal.getArchitectureContract(), 300)).append("\n");
        }
        int idx = Math.clamp(goal.getCurrentMilestoneIndex(), 0, Math.max(0, goal.getMilestones().size() - 1));
        if (!goal.getMilestones().isEmpty()) {
            Milestone current = goal.getMilestones().get(idx);
            sb.append("Atividade atual (").append(idx + 1).append("/").append(goal.getMilestones().size()).append("): ")
                    .append(current.getId() == null ? "" : current.getId() + " - ")
                    .append(current.getTitle())
                    .append(" [").append(current.getStatus()).append("]\n");
        }
        return sb.toString().trim();
    }

    private String applyCourseCorrection(
            AgentSession session,
            GoalState goal,
            String userPrompt,
            Path workspaceRoot,
            String skillsBlock,
            String plannerModel,
            String plannerBaseUrl,
            boolean forceAutoApprove,
            CancellationToken cancel
    ) {
        int protectedPort = systemPromptBuilder.getServerPort();
        int idx = Math.clamp(goal.getCurrentMilestoneIndex(), 0, Math.max(0, goal.getMilestones().size() - 1));
        Milestone current = goal.getMilestones().isEmpty() ? null : goal.getMilestones().get(idx);

        String correctionTask = """
                CORREÇÃO DO USUÁRIO:
                %s

                ESTADO ATUAL:
                - Porta alvo atual: %s (porta %d é o próprio DevBuddy — PROIBIDA)
                - Atividade atual: %s
                - Contrato arquitetural atual: %s
                - Próximos itens pendentes:
                %s
                """.formatted(
                userPrompt,
                goal.getTargetPort() == null ? "(não definida)" : String.valueOf(goal.getTargetPort()),
                protectedPort,
                current == null ? "(nenhuma)" : (current.getId() + " - " + current.getTitle() + " [" + current.getStatus() + "]"),
                (goal.getArchitectureContract() == null || goal.getArchitectureContract().isBlank()) ? "(vazio)" : goal.getArchitectureContract(),
                formatRemainingMilestones(goal, idx)
        );

        AgentOrchestrator.WorkerOutcome outcome = orchestrator.runIsolatedWorker(
                session,
                "orchestrator-course-correction",
                systemPromptBuilder.buildCourseCorrectionPrompt(workspaceRoot.toString(), skillsBlock),
                correctionTask,
                true,
                6,
                forceAutoApprove,
                false,
                plannerModel,
                plannerBaseUrl,
                cancel
        );
        cancel.throwIfCancelled();

        String raw = outcome.finalAnswer() == null ? "" : outcome.finalAnswer().trim();
        String guidance = userPrompt;
        String jsonCandidate = extractJsonObject(raw);
        if (jsonCandidate != null) {
            for (String attempt : List.of(jsonCandidate, fallbackParser.sanitizeLocalLlmJson(jsonCandidate))) {
                try {
                    JsonNode root = objectMapper.readTree(attempt);
                    if (root == null || !root.isObject()) {
                        continue;
                    }
                    String reason = root.path("replanReason").asString("Correção de rota aplicada pelo Tech Lead.").trim();
                    String parsedGuidance = root.path("guidance").asString("").trim();
                    if (!parsedGuidance.isEmpty()) {
                        guidance = "Correção do usuário: " + userPrompt + "\nOrientação do Tech Lead: " + parsedGuidance;
                    }
                    int candidatePort = root.path("targetPort").asInt(0);
                    if (candidatePort > 1024 && candidatePort <= 65535 && candidatePort != protectedPort) {
                        goal.setTargetPort(candidatePort);
                    }
                    String archUpdate = root.path("architectureUpdate").asString("").trim();
                    if (!archUpdate.isEmpty()) {
                        String existingContract = goal.getArchitectureContract() == null ? "" : goal.getArchitectureContract().trim();
                        goal.setArchitectureContract(existingContract.isEmpty() ? archUpdate : existingContract + "\n" + archUpdate);
                        String existingDoc = goal.getArchitectureDoc() == null ? "# Arquitetura" : goal.getArchitectureDoc().trim();
                        goal.setArchitectureDoc(existingDoc + "\n\n## Correção de Rota (" + Instant.now() + ")\n" + archUpdate);
                    }
                    boolean updatedCurrent = false;
                    if (current != null && root.hasNonNull("updatedMilestone") && root.get("updatedMilestone").isObject()) {
                        JsonNode um = root.get("updatedMilestone");
                        String t = um.path("title").asString("").trim();
                        if (!t.isEmpty()) {
                            current.setTitle(t);
                            updatedCurrent = true;
                        }
                        String o = um.path("objective").asString("").trim();
                        if (!o.isEmpty()) {
                            current.setObjective(o);
                            updatedCurrent = true;
                        }
                        String ts = um.path("technicalSpec").asString("").trim();
                        if (!ts.isEmpty()) {
                            current.setTechnicalSpec(ts);
                            updatedCurrent = true;
                        }
                        String ac = um.path("acceptanceCriteria").asString("").trim();
                        if (!ac.isEmpty()) {
                            current.setAcceptanceCriteria(ac);
                            updatedCurrent = true;
                        }
                        String vc = um.path("verificationCommand").asString("").trim();
                        if (!vc.isEmpty()) {
                            current.setVerificationCommand(vc);
                            updatedCurrent = true;
                        }
                        List<String> files = readStringList(um.get("targetFiles"));
                        if (!files.isEmpty()) {
                            current.setTargetFiles(new ArrayList<>(files));
                            updatedCurrent = true;
                        }
                    }
                    if (root.has("remainingMilestones") && !goal.getMilestones().isEmpty()) {
                        List<Milestone> newTail = parseMilestoneList(root.get("remainingMilestones"), idx + 2, 12);
                        if (newTail != null) {
                            replaceRemainingMilestones(goal, idx, newTail);
                        }
                    }
                    writeSpecArtifacts(workspaceRoot, goal);
                    emitSpecUpdatedEvent(session, goal);
                    notifyPlanAdjusted(session, goal, idx, reason, updatedCurrent,
                            Math.max(0, goal.getMilestones().size() - idx - 1), workspaceRoot);
                    return guidance;
                } catch (Exception ignored) {
                    // Try sanitized JSON or continue with fallback guidance.
                }
            }
        }
        writeProgressLog(workspaceRoot, goal, "Correção de rota do usuário registrada: " + compactProgressSummary(userPrompt, 300));
        return guidance;
    }

    private ParsedArchitecturePlan parseArchitecturePlan(String architectAnswer, int protectedPort) {
        if (architectAnswer == null || architectAnswer.isBlank()) {
            return null;
        }
        String jsonCandidate = extractJsonObject(architectAnswer);
        if (jsonCandidate == null) {
            return null;
        }
        int fallbackPort = protectedPort + 1;
        for (String attempt : List.of(jsonCandidate, fallbackParser.sanitizeLocalLlmJson(jsonCandidate))) {
            try {
                JsonNode root = objectMapper.readTree(attempt);
                if (root == null || !root.isObject()) {
                    continue;
                }
                int rawPort = root.path("targetPort").asInt(0);
                int targetPort = (rawPort > 1024 && rawPort <= 65535 && rawPort != protectedPort)
                        ? rawPort
                        : fallbackPort;
                String uiSpec = jsonFieldAsString(root, "uiSpec");
                String architectureContract = jsonFieldAsString(root, "architectureContract");
                String architectureDoc = jsonFieldAsString(root, "architectureDoc");
                String wireframeDoc = jsonFieldAsString(root, "wireframeDoc");

                List<RequirementSpec> requirements = new ArrayList<>();
                List<Milestone> flattenedTasks = new ArrayList<>();
                JsonNode reqArr = root.get("requirements");
                if (reqArr != null && reqArr.isArray() && !reqArr.isEmpty()) {
                    int reqCounter = 1;
                    for (JsonNode reqNode : reqArr) {
                        String reqTitle = reqNode.path("title").asString("").trim();
                        if (reqTitle.isEmpty()) {
                            continue;
                        }
                        String reqId = reqNode.path("id").asString("REQ-" + String.format("%02d", reqCounter)).trim();
                        String reqDesc = reqNode.path("description").asString(reqTitle).trim();
                        String reqCriteria = reqNode.path("acceptanceCriteria")
                                .asString("Todos os critérios técnicos e testes reais passam.").trim();

                        List<String> taskIds = new ArrayList<>();
                        JsonNode tasksArr = reqNode.get("tasks");
                        int taskCounter = 1;
                        if (tasksArr != null && tasksArr.isArray()) {
                            for (JsonNode tNode : tasksArr) {
                                String tTitle = tNode.path("title").asString("").trim();
                                if (tTitle.isEmpty()) {
                                    continue;
                                }
                                String tId = tNode.path("id")
                                        .asString("T-" + String.format("%02d", reqCounter) + "." + taskCounter)
                                        .trim();
                                String tObj = tNode.path("objective").asString(tTitle).trim();
                                String tSpec = tNode.path("technicalSpec").asString("").trim();
                                List<String> targetFiles = readStringList(tNode.get("targetFiles"));
                                String tCriteria = tNode.path("acceptanceCriteria").asString(reqCriteria).trim();
                                String tVerify = tNode.path("verificationCommand").asString("mvn test").trim();
                                int rawMaxIter = tNode.path("maxIterations").asInt(0);
                                Integer maxIter = rawMaxIter > 0 ? rawMaxIter : null;

                                Milestone task = Milestone.builder()
                                        .id(tId)
                                        .requirementId(reqId)
                                        .requirementTitle(reqTitle)
                                        .title(tTitle)
                                        .objective(tObj)
                                        .technicalSpec(tSpec)
                                        .targetFiles(new ArrayList<>(targetFiles))
                                        .acceptanceCriteria(tCriteria)
                                        .verificationCommand(tVerify.isEmpty() ? "mvn test" : tVerify)
                                        .maxIterations(maxIter)
                                        .status("pending")
                                        .build();
                                flattenedTasks.add(task);
                                taskIds.add(tId);
                                taskCounter++;
                            }
                        }
                        if (taskIds.isEmpty()) {
                            String autoTaskId = "T-" + String.format("%02d", reqCounter) + ".1";
                            flattenedTasks.add(Milestone.builder()
                                    .id(autoTaskId)
                                    .requirementId(reqId)
                                    .requirementTitle(reqTitle)
                                    .title(reqTitle)
                                    .objective(reqDesc)
                                    .acceptanceCriteria(reqCriteria)
                                    .verificationCommand("mvn test")
                                    .status("pending")
                                    .build());
                            taskIds.add(autoTaskId);
                        }
                        requirements.add(RequirementSpec.builder()
                                .id(reqId)
                                .title(reqTitle)
                                .description(reqDesc)
                                .acceptanceCriteria(reqCriteria)
                                .status("pending")
                                .taskIds(taskIds)
                                .build());
                        reqCounter++;
                    }
                    if (!flattenedTasks.isEmpty()) {
                        return new ParsedArchitecturePlan(
                                targetPort, uiSpec, architectureContract, architectureDoc, wireframeDoc,
                                requirements, flattenedTasks
                        );
                    }
                }

                JsonNode msArr = root.get("milestones");
                if (msArr != null && msArr.isArray() && !msArr.isEmpty()) {
                    List<Milestone> legacyList = parseMilestoneList(msArr, 1, 20);
                    if (legacyList != null && !legacyList.isEmpty()) {
                        return new ParsedArchitecturePlan(
                                targetPort, uiSpec, architectureContract, architectureDoc, wireframeDoc,
                                List.of(), legacyList
                        );
                    }
                }
            } catch (Exception ignored) {
                // Try sanitized JSON.
            }
        }
        return null;
    }

    private void applyParsedPlanToGoal(GoalState goal, ParsedArchitecturePlan parsed) {
        if (parsed.targetPort() != null && parsed.targetPort() > 1024) {
            goal.setTargetPort(parsed.targetPort());
        }
        if (parsed.uiSpec() != null && !parsed.uiSpec().isBlank()) {
            goal.setUiSpec(parsed.uiSpec());
        }
        if (parsed.architectureContract() != null && !parsed.architectureContract().isBlank()) {
            goal.setArchitectureContract(parsed.architectureContract());
        }
        if (parsed.architectureDoc() != null && !parsed.architectureDoc().isBlank()) {
            goal.setArchitectureDoc(parsed.architectureDoc());
        }
        if (parsed.wireframeDoc() != null && !parsed.wireframeDoc().isBlank()) {
            goal.setWireframeDoc(parsed.wireframeDoc());
        }
        goal.setRequirements(new ArrayList<>(parsed.requirements()));
        goal.setMilestones(new ArrayList<>(parsed.milestones()));
    }

    private String buildRequirementsMarkdown(GoalState goal) {
        StringBuilder sb = new StringBuilder();
        sb.append("# Requisitos & Atividades\n\n");
        if (goal.getTargetPort() != null) {
            sb.append("- **Porta alvo:** `http://localhost:").append(goal.getTargetPort()).append("/`\n");
        }
        if (goal.getRouteIntent() != null && !goal.getRouteIntent().isBlank()) {
            sb.append("- **Rota da triagem:** `").append(goal.getRouteIntent()).append("`\n");
        }
        sb.append("\n");
        if (goal.getRequirements() != null && !goal.getRequirements().isEmpty()) {
            for (RequirementSpec req : goal.getRequirements()) {
                sb.append("## ").append(req.getId()).append(" — ").append(req.getTitle()).append("\n");
                if (req.getDescription() != null && !req.getDescription().isBlank()) {
                    sb.append(req.getDescription()).append("\n\n");
                }
                if (req.getAcceptanceCriteria() != null && !req.getAcceptanceCriteria().isBlank()) {
                    sb.append("**Critérios de aceite:** ").append(req.getAcceptanceCriteria()).append("\n\n");
                }
                for (Milestone m : goal.getMilestones()) {
                    if (!req.getId().equals(m.getRequirementId())) {
                        continue;
                    }
                    sb.append("- **").append(m.getId()).append(" — ").append(m.getTitle()).append("**\n");
                    if (m.getObjective() != null && !m.getObjective().isBlank()) {
                        sb.append("  - Objetivo: ").append(m.getObjective()).append("\n");
                    }
                    if (m.getTargetFiles() != null && !m.getTargetFiles().isEmpty()) {
                        sb.append("  - Arquivos alvo: `").append(String.join("`, `", m.getTargetFiles())).append("`\n");
                    }
                    if (m.getVerificationCommand() != null && !m.getVerificationCommand().isBlank()) {
                        sb.append("  - Verificação: `").append(m.getVerificationCommand()).append("`\n");
                    }
                }
                sb.append("\n");
            }
        } else {
            int i = 1;
            for (Milestone m : goal.getMilestones()) {
                sb.append("## M").append(i++).append(" — ").append(m.getTitle()).append("\n");
                sb.append(m.getObjective()).append("\n\n");
            }
        }
        return sb.toString().trim() + "\n";
    }

    private void writeSpecArtifacts(Path workspaceRoot, GoalState goal) {
        try {
            Path specDir = workspaceRoot.resolve(".devbuddy").resolve("spec");
            Files.createDirectories(specDir);

            String archContent = (goal.getArchitectureDoc() != null && !goal.getArchitectureDoc().isBlank())
                    ? goal.getArchitectureDoc().trim()
                    : "# Arquitetura\n\n" + (goal.getArchitectureContract() == null ? goal.getGoalPrompt() : goal.getArchitectureContract());
            Path archPath = specDir.resolve("architecture.md");
            Files.writeString(archPath, archContent + "\n", StandardCharsets.UTF_8);
            goal.setArchitectureDoc(archContent);
            goal.setArchitectureDocPath(".devbuddy/spec/architecture.md");

            if (goal.getProductDoc() != null && !goal.getProductDoc().isBlank()) {
                String productContent = goal.getProductDoc().trim();
                Files.writeString(specDir.resolve("product.md"), productContent + "\n", StandardCharsets.UTF_8);
                goal.setProductDoc(productContent);
                goal.setProductDocPath(".devbuddy/spec/product.md");
            }

            String wfContent = (goal.getWireframeDoc() != null && !goal.getWireframeDoc().isBlank())
                    ? goal.getWireframeDoc().trim()
                    : (goal.getUiSpec() != null && !goal.getUiSpec().isBlank() ? "# Direção Visual\n\n" + goal.getUiSpec().trim() : "");
            if (!wfContent.isEmpty()) {
                Path wfPath = specDir.resolve("wireframe.md");
                Files.writeString(wfPath, wfContent + "\n", StandardCharsets.UTF_8);
                goal.setWireframeDoc(wfContent);
                goal.setWireframeDocPath(".devbuddy/spec/wireframe.md");
            }

            String reqMd = buildRequirementsMarkdown(goal);
            Path reqPath = specDir.resolve("requirements.md");
            Files.writeString(reqPath, reqMd, StandardCharsets.UTF_8);
            goal.setRequirementsDoc(reqMd.trim());
            goal.setRequirementsDocPath(".devbuddy/spec/requirements.md");

            Map<String, Object> specJson = new LinkedHashMap<>();
            specJson.put("routeIntent", goal.getRouteIntent());
            specJson.put("targetPort", goal.getTargetPort());
            specJson.put("specApproved", goal.isSpecApproved());
            specJson.put("uiSpec", goal.getUiSpec());
            specJson.put("architectureContract", goal.getArchitectureContract());
            specJson.put("requirements", goal.getRequirements());
            specJson.put("milestones", goal.getMilestones());
            Files.writeString(specDir.resolve("spec.json"), objectMapper.writeValueAsString(specJson), StandardCharsets.UTF_8);
            workspaceContextService.upsertAutoProjectContext(workspaceRoot, goal);
        } catch (IOException e) {
            log.warn("Failed to write spec artifacts to workspace {}: {}", workspaceRoot, e.getMessage());
        }
    }

    private boolean runSpecApprovalGate(
            AgentSession session,
            GoalState goal,
            Path workspaceRoot,
            String skillsBlock,
            int interactionTimeout,
            String plannerModel,
            String plannerBaseUrl,
            boolean forceAutoApprove,
            List<String> initialImages,
            int protectedPort,
            CancellationToken cancel
    ) {
        int maxRevisions = 2;
        for (int round = 0; round <= maxRevisions; round++) {
            StringBuilder summary = new StringBuilder();
            if (goal.getTargetPort() != null) {
                summary.append("Porta alvo: http://localhost:").append(goal.getTargetPort()).append("/\n");
            }
            if (goal.getRequirements() != null && !goal.getRequirements().isEmpty()) {
                summary.append("Requisitos gerados (").append(goal.getRequirements().size()).append("):\n");
                for (RequirementSpec req : goal.getRequirements()) {
                    int taskCount = req.getTaskIds() == null ? 0 : req.getTaskIds().size();
                    summary.append("- ").append(req.getId()).append(": ").append(req.getTitle())
                            .append(" (").append(taskCount).append(" atividade(s))\n");
                }
            } else {
                summary.append("Atividades geradas: ").append(goal.getMilestones().size()).append("\n");
            }
            summary.append("Docs salvos em .devbuddy/spec/ (clique em \"Abrir Docs & Wireframe\" para revisar).");

            List<UserInteractionService.InteractionOption> options = List.of(
                    new UserInteractionService.InteractionOption(
                            "approve",
                            "Aprovar especificação e iniciar Dev (Recomendada)",
                            "Inicia a execução cirúrgica das atividades",
                            true
                    ),
                    new UserInteractionService.InteractionOption(
                            "revise",
                            "Ajustar especificação antes de codar",
                            "Digite o ajuste desejado no campo abaixo",
                            false
                    ),
                    new UserInteractionService.InteractionOption(
                            "cancel",
                            "Cancelar sem modificar código",
                            "Mantém apenas os documentos gerados",
                            false
                    )
            );

            UserInteractionService.InteractionRequest req = new UserInteractionService.InteractionRequest(
                    "spec_approval",
                    "Revisão da Especificação (Plan Gate)",
                    summary.toString().trim(),
                    "A especificação técnica, documentação e lista de requisitos estão de acordo para iniciar o desenvolvimento?",
                    options,
                    "Aprovar antes de codar evita retrabalho do Dev em arquitetura, rotas ou porta errada.",
                    List.of(),
                    "approve",
                    interactionTimeout
            );
            UserInteractionService.InteractionResponse answer = awaitInteraction(session, "architect", req, cancel);
            cancel.throwIfCancelled();
            if (answer.cancelled()) {
                throw new CancellationToken.CancellationException("Execução cancelada pelo usuário.");
            }
            recordUserDecision(goal, workspaceRoot, "spec_approval", req.question(), answer);
            emitGoalEvent(session, goal);
            persist(session);

            if ("cancel".equals(answer.selectedOptionId())) {
                goal.setPaused(true);
                goal.setActive(false);
                emitGoalEvent(session, goal);
                persist(session);
                eventBusService.emit(session.getId(), "main", "assistant_done", Map.of(
                        "content", "Especificação salva em `.devbuddy/spec/`, mas a execução foi cancelada a seu pedido antes de alterar o código."
                ));
                return false;
            }

            boolean wantsRevision = "revise".equals(answer.selectedOptionId())
                    || (answer.customText() != null && !answer.customText().isBlank());
            if (!wantsRevision || round >= maxRevisions) {
                goal.setSpecApproved(true);
                goal.setUpdatedAt(Instant.now());
                writeSpecArtifacts(workspaceRoot, goal);
                emitSpecUpdatedEvent(session, goal);
                emitGoalEvent(session, goal);
                persist(session);
                return true;
            }

            String feedback = formatDecisionText(answer);
            String reviseTask = """
                    OBJETIVO ORIGINAL DO USUÁRIO:
                    %s

                    ESPECIFICAÇÃO ATUAL:
                    - Porta alvo: %s
                    - Contrato: %s
                    - Requisitos: %s

                    FEEDBACK DO USUÁRIO PARA AJUSTAR A ESPECIFICAÇÃO:
                    %s

                    Retorne o JSON COMPLETO atualizado (`targetPort`, `uiSpec`, `architectureContract`, `architectureDoc`, `wireframeDoc`, `requirements[].tasks[]`).
                    """.formatted(
                    goal.getGoalPrompt(),
                    goal.getTargetPort(),
                    goal.getArchitectureContract() == null ? "" : goal.getArchitectureContract(),
                    goal.getRequirementsDoc() == null ? "" : goal.getRequirementsDoc(),
                    feedback
            );
            AgentOrchestrator.WorkerOutcome reviseOutcome = orchestrator.runIsolatedWorker(
                    session,
                    "architect-revise",
                    systemPromptBuilder.buildArchitectPrompt(workspaceRoot.toString(), skillsBlock, false, false),
                    reviseTask,
                    true,
                    10,
                    forceAutoApprove,
                    false,
                    plannerModel,
                    plannerBaseUrl,
                    initialImages,
                    cancel
            );
            cancel.throwIfCancelled();

            ParsedArchitecturePlan revised = parseArchitecturePlan(reviseOutcome.finalAnswer(), protectedPort);
            if (revised != null) {
                applyParsedPlanToGoal(goal, revised);
                goal.setCurrentMilestoneIndex(0);
                goal.setUpdatedAt(Instant.now());
                writeSpecArtifacts(workspaceRoot, goal);
                syncPlanFromGoal(session, goal);
                emitSpecUpdatedEvent(session, goal);
                emitGoalEvent(session, goal);
                persist(session);
            }
        }
        goal.setSpecApproved(true);
        return true;
    }

    private void runRequirementQaGate(
            AgentSession session,
            GoalState goal,
            RequirementSpec req,
            Path workspaceRoot,
            String skillsBlock,
            boolean useGit,
            int maxReviewRounds,
            int taskMaxIterations,
            String plannerModel,
            String plannerBaseUrl,
            String workerModel,
            boolean forceAutoApprove,
            List<String> initialImages,
            int protectedPort,
            CancellationToken cancel
    ) {
        int rounds = Math.max(1, maxReviewRounds);
        for (int round = 1; round <= rounds; round++) {
            cancel.throwIfCancelled();
            req.setStatus("reviewing");
            goal.setUpdatedAt(Instant.now());
            emitGoalEvent(session, goal);

            StringBuilder tasksSummary = new StringBuilder();
            for (Milestone m : goal.getMilestones()) {
                if (!req.getId().equals(m.getRequirementId())) {
                    continue;
                }
                tasksSummary.append("- ").append(m.getId()).append(": ").append(m.getTitle())
                        .append(" — ").append(compactProgressSummary(m.getSummary(), 350)).append("\n");
            }

            String diffSummary = useGit
                    ? gitCheckpointService.getDiffSummary(workspaceRoot, req.getBaselineCommitHash())
                    : "(sem git — inspecione os arquivos diretamente)";
            int effectivePort = isValidTargetPort(goal.getTargetPort()) ? goal.getTargetPort() : protectedPort + 1;
            String qaTask = """
                    REQUISITO %s: %s
                    Descrição: %s
                    Critérios de aceitação: %s
                    Porta alvo: http://localhost:%d/ (porta %d é o DevBuddy — PROIBIDA)

                    Atividades concluídas deste requisito (rodada %d/%d):
                    %s

                    Diff Git consolidado desde o início do requisito:
                    %s
                    """.formatted(
                    req.getId(), req.getTitle(),
                    req.getDescription() == null ? "" : req.getDescription(),
                    req.getAcceptanceCriteria() == null ? "" : req.getAcceptanceCriteria(),
                    effectivePort, protectedPort,
                    round, rounds,
                    tasksSummary.toString().trim(),
                    diffSummary
            );

            String qaName = round == 1
                    ? "reviewer-req-" + req.getId().toLowerCase(Locale.ROOT)
                    : "reviewer-req-" + req.getId().toLowerCase(Locale.ROOT) + "-r" + round;
            List<String> reviewImages = mergeReviewImages(initialImages, session.snapshotInspectionScreenshots());
            AgentOrchestrator.WorkerOutcome qaOutcome = orchestrator.runIsolatedWorker(
                    session,
                    qaName,
                    systemPromptBuilder.buildRequirementQaPrompt(workspaceRoot.toString(), skillsBlock),
                    qaTask,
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

            String reviewText = qaOutcome.finalAnswer() == null ? "" : qaOutcome.finalAnswer().trim();
            req.setReviewNotes(reviewText);
            if (!reviewText.toUpperCase(Locale.ROOT).contains("CHANGES_REQUESTED")) {
                req.setStatus("done");
                writeProgressLog(workspaceRoot, goal, "Requisito " + req.getId() + " aprovado pelo QA (" + req.getTitle() + ").");
                emitSpecUpdatedEvent(session, goal);
                emitGoalEvent(session, goal);
                persist(session);
                return;
            }

            if (round < rounds) {
                String polishName = "polish-req-" + req.getId().toLowerCase(Locale.ROOT)
                        + (round == 1 ? "" : "-r" + round);
                String polishTask = """
                        O QA reprovou temporariamente o Requisito %s (%s) com os seguintes ajustes cirúrgicos:

                        %s

                        Porta alvo obrigatória: http://localhost:%d/ (nunca %d).
                        Aplique apenas os ajustes solicitados, valide com testes reais e resuma o resultado.
                        """.formatted(req.getId(), req.getTitle(), reviewText, effectivePort, protectedPort);
                AgentOrchestrator.WorkerOutcome polishOutcome = orchestrator.runIsolatedWorker(
                        session,
                        polishName,
                        systemPromptBuilder.buildMilestoneWorkerPrompt(workspaceRoot.toString(), skillsBlock),
                        polishTask,
                        false,
                        Math.max(10, taskMaxIterations),
                        forceAutoApprove,
                        true,
                        workerModel,
                        null,
                        cancel
                );
                cancel.throwIfCancelled();
                if (useGit && polishOutcome.completedCleanly()) {
                    gitCheckpointService.createCheckpoint(workspaceRoot, "devbuddy: qa polish " + req.getId());
                }
            }
        }
        req.setStatus("done");
        writeProgressLog(workspaceRoot, goal, "Requisito " + req.getId() + " encerrado após rodadas de QA.");
        emitSpecUpdatedEvent(session, goal);
        emitGoalEvent(session, goal);
        persist(session);
    }

    private RequirementSpec findRequirement(GoalState goal, String requirementId) {
        if (goal == null || requirementId == null || requirementId.isBlank() || goal.getRequirements() == null) {
            return null;
        }
        for (RequirementSpec req : goal.getRequirements()) {
            if (requirementId.equals(req.getId())) {
                return req;
            }
        }
        return null;
    }

    private boolean isLastPendingTaskOfRequirement(GoalState goal, String requirementId) {
        if (goal == null || requirementId == null || requirementId.isBlank()) {
            return false;
        }
        for (Milestone m : goal.getMilestones()) {
            if (requirementId.equals(m.getRequirementId())
                    && !"done".equals(m.getStatus())
                    && !"skipped".equals(m.getStatus())) {
                return false;
            }
        }
        return true;
    }

    private int resolveTaskMaxIterations(Milestone milestone, int configuredMaxIter) {
        if (milestone.getMaxIterations() != null && milestone.getMaxIterations() > 0) {
            return Math.max(5, milestone.getMaxIterations());
        }
        if (configuredMaxIter > 0) {
            return Math.max(5, configuredMaxIter);
        }
        return 0;
    }

    private String buildWorkerAgentName(Milestone milestone, int idx) {
        if (milestone.getRequirementId() != null && !milestone.getRequirementId().isBlank()
                && milestone.getId() != null && !milestone.getId().isBlank()) {
            return "worker-" + milestone.getId().trim().toLowerCase(Locale.ROOT);
        }
        return "worker-m" + (idx + 1);
    }

    private boolean isValidTargetPort(Integer port) {
        return port != null && port > 1024 && port <= 65535 && port != systemPromptBuilder.getServerPort();
    }

    private boolean isUiRelatedTask(Milestone milestone) {
        StringBuilder sb = new StringBuilder();
        if (milestone.getTitle() != null) sb.append(milestone.getTitle()).append(' ');
        if (milestone.getObjective() != null) sb.append(milestone.getObjective()).append(' ');
        if (milestone.getTargetFiles() != null) sb.append(String.join(" ", milestone.getTargetFiles()));
        String lower = sb.toString().toLowerCase(Locale.ROOT);
        return lower.contains(".html") || lower.contains(".css") || lower.contains(".js")
                || lower.contains("ui") || lower.contains("layout") || lower.contains("tela")
                || lower.contains("canvas") || lower.contains("wireframe") || lower.contains("frontend");
    }

    private List<String> readStringList(JsonNode node) {
        if (node == null || !node.isArray()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (JsonNode item : node) {
            String val = item.asString("").trim();
            if (!val.isEmpty()) {
                out.add(val);
            }
        }
        return out;
    }

    private String jsonFieldAsString(JsonNode root, String field) {
        JsonNode val = root.path(field);
        if (val.isMissingNode() || val.isNull()) {
            return "";
        }
        return val.isString() ? val.asString("").trim() : objectMapper.writeValueAsString(val);
    }

    private String buildSpecCreatedProgressNote(GoalState goal) {
        if (goal.getRequirements() != null && !goal.getRequirements().isEmpty()) {
            return "Especificação criada: " + goal.getRequirements().size() + " requisito(s), "
                    + goal.getMilestones().size() + " atividade(s)"
                    + (goal.getTargetPort() != null ? ", porta alvo " + goal.getTargetPort() : "")
                    + " (docs em .devbuddy/spec/).";
        }
        return "Plano arquitetural criado com " + goal.getMilestones().size() + " marcos.";
    }
}
