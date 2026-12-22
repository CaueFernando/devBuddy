package com.devbuddy.agent;

import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.llm.LlmClient;
import com.devbuddy.llm.LlmClientException;
import com.devbuddy.llm.LlmStreamListener;
import com.devbuddy.llm.dto.ChatMessage;
import com.devbuddy.llm.dto.LlmRequest;
import com.devbuddy.llm.dto.LlmResponse;
import com.devbuddy.llm.dto.ModelInfo;
import com.devbuddy.llm.dto.ToolCall;
import com.devbuddy.llm.dto.ToolSpec;
import com.devbuddy.skills.SkillService;
import com.devbuddy.tool.AgentTool;
import com.devbuddy.tool.SubagentRunner;
import com.devbuddy.tool.ToolContext;
import com.devbuddy.tool.ToolRegistry;
import com.devbuddy.tool.ToolResult;
import com.devbuddy.workspace.BackgroundProcessManager;
import com.devbuddy.workspace.WorkspaceContextService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Core agent execution loop supporting streaming SSE output, GPU serialization for single-GPU setups,
 * malformed tool-JSON recovery, circuit breakers, human approval gates, and isolated subagents.
 */
@Slf4j
@Service
public class AgentOrchestrator implements SubagentRunner {

    private final LlmClient llmClient;
    private final ToolRegistry toolRegistry;
    private final EventBusService eventBusService;
    private final ApprovalService approvalService;
    private final ContextCompactor contextCompactor;
    private final TokenEstimator tokenEstimator;
    private final SystemPromptBuilder systemPromptBuilder;
    private final OperationClassifier operationClassifier;
    private final SkillService skillService;
    private final ObjectMapper objectMapper;
    private final DevBuddyProperties properties;
    private final BackgroundProcessManager backgroundProcessManager;
    private final WorkspaceContextService workspaceContextService;

    public AgentOrchestrator(
            LlmClient llmClient,
            ToolRegistry toolRegistry,
            EventBusService eventBusService,
            ApprovalService approvalService,
            ContextCompactor contextCompactor,
            TokenEstimator tokenEstimator,
            SystemPromptBuilder systemPromptBuilder,
            OperationClassifier operationClassifier,
            SkillService skillService,
            ObjectMapper objectMapper,
            DevBuddyProperties properties
    ) {
        this(
                llmClient, toolRegistry, eventBusService, approvalService, compactorOrNull(contextCompactor),
                tokenEstimator, systemPromptBuilder, operationClassifier, skillService,
                objectMapper, properties, new BackgroundProcessManager(), new WorkspaceContextService()
        );
    }

    private static ContextCompactor compactorOrNull(ContextCompactor compactor) {
        return compactor;
    }

    public AgentOrchestrator(
            LlmClient llmClient,
            ToolRegistry toolRegistry,
            EventBusService eventBusService,
            ApprovalService approvalService,
            ContextCompactor contextCompactor,
            TokenEstimator tokenEstimator,
            SystemPromptBuilder systemPromptBuilder,
            OperationClassifier operationClassifier,
            SkillService skillService,
            ObjectMapper objectMapper,
            DevBuddyProperties properties,
            BackgroundProcessManager backgroundProcessManager
    ) {
        this(
                llmClient, toolRegistry, eventBusService, approvalService, contextCompactor,
                tokenEstimator, systemPromptBuilder, operationClassifier, skillService,
                objectMapper, properties, backgroundProcessManager, new WorkspaceContextService()
        );
    }

    @Autowired
    public AgentOrchestrator(
            LlmClient llmClient,
            ToolRegistry toolRegistry,
            EventBusService eventBusService,
            ApprovalService approvalService,
            ContextCompactor contextCompactor,
            TokenEstimator tokenEstimator,
            SystemPromptBuilder systemPromptBuilder,
            OperationClassifier operationClassifier,
            SkillService skillService,
            ObjectMapper objectMapper,
            DevBuddyProperties properties,
            BackgroundProcessManager backgroundProcessManager,
            WorkspaceContextService workspaceContextService
    ) {
        this.llmClient = llmClient;
        this.toolRegistry = toolRegistry;
        this.eventBusService = eventBusService;
        this.approvalService = approvalService;
        this.contextCompactor = contextCompactor;
        this.tokenEstimator = tokenEstimator;
        this.systemPromptBuilder = systemPromptBuilder;
        this.operationClassifier = operationClassifier;
        this.skillService = skillService;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.backgroundProcessManager = backgroundProcessManager != null
                ? backgroundProcessManager
                : new BackgroundProcessManager();
        this.workspaceContextService = workspaceContextService != null
                ? workspaceContextService
                : new WorkspaceContextService();
    }

    public record WorkerOutcome(
            boolean completedCleanly,
            boolean hitCircuitBreaker,
            boolean hitIterationLimit,
            String finalAnswer,
            boolean verifiedCommandPassed,
            boolean imagesStripped
    ) {
        public WorkerOutcome(
                boolean completedCleanly,
                boolean hitCircuitBreaker,
                boolean hitIterationLimit,
                String finalAnswer,
                boolean verifiedCommandPassed
        ) {
            this(completedCleanly, hitCircuitBreaker, hitIterationLimit, finalAnswer, verifiedCommandPassed, false);
        }
    }

    private volatile Semaphore gpuSemaphore;
    private final AtomicInteger subagentCounter = new AtomicInteger(0);

    public void runTurn(AgentSession session, String userPrompt) {
        runTurn(session, userPrompt, List.of());
    }

    public void runTurn(AgentSession session, String userPrompt, List<String> images) {
        CancellationToken cancel = new CancellationToken();
        session.setActiveCancellation(cancel);
        setSessionStatus(session, AgentSession.Status.RUNNING);

        List<String> safeImages = images == null ? List.of() : List.copyOf(images);
        Map<String, Object> userEventData = new LinkedHashMap<>();
        userEventData.put("content", userPrompt);
        if (!safeImages.isEmpty()) {
            userEventData.put("images", safeImages);
        }
        eventBusService.emit(session.getId(), "main", "user_message", userEventData);

        try {
            String model = resolveModel(session);
            Path workspaceRoot = Path.of(session.getWorkspacePath()).toAbsolutePath().normalize();
            String skillsBlock = session.getEnabledSkills() != null
                    ? skillService.buildRelevantSkillsBlock(workspaceRoot, userPrompt, session.getEnabledSkills())
                    : skillService.buildAutonomousSkillsBlock(workspaceRoot, userPrompt);
            String workspaceContextBlock = workspaceContextService.buildWorkspaceContextBlock(workspaceRoot);
            String expectedSystemPrompt = systemPromptBuilder.buildMainPrompt(
                    session.getMode(), session.getWorkspacePath(), skillsBlock, workspaceContextBlock);
            List<ChatMessage> currentHistory = session.snapshotHistory();
            if (currentHistory.isEmpty()) {
                session.addMessage(ChatMessage.system(expectedSystemPrompt));
            } else if ("system".equals(currentHistory.getFirst().getRole())
                    && !expectedSystemPrompt.equals(currentHistory.getFirst().getContent())) {
                currentHistory.set(0, ChatMessage.system(expectedSystemPrompt));
                session.replaceHistory(currentHistory);
            }
            session.addMessage(ChatMessage.userWithImages(userPrompt, safeImages));

            List<ToolSpec> toolSpecs = toolRegistry.getToolSpecs(false, true, session.isWebAccessEnabled());
            Set<String> knownTools = toolRegistry.getToolNames(false, true, session.isWebAccessEnabled());

            WorkerOutcome outcome = executeLoopInternal(
                    session,
                    session.snapshotHistory(),
                    true,
                    "main",
                    0,
                    model,
                    null,
                    toolSpecs,
                    knownTools,
                    properties.getAgent().getMaxIterations(),
                    false,
                    false,
                    cancel
            );

            if (outcome.finalAnswer() != null && !outcome.finalAnswer().isBlank()) {
                eventBusService.emit(session.getId(), "main", "run_summary", Map.of("content", outcome.finalAnswer()));
            }
        } catch (CancellationToken.CancellationException e) {
            eventBusService.emit(session.getId(), "main", "run_cancelled", Map.of("message", e.getMessage()));
        } catch (Exception e) {
            log.error("Error in agent turn for session {}", session.getId(), e);
            setSessionStatus(session, AgentSession.Status.ERROR);
            eventBusService.emit(session.getId(), "main", "run_error", Map.of(
                    "message", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()
            ));
        } finally {
            backgroundProcessManager.stopAllForSession(session.getId());
            approvalService.cancelAllForSession(session.getId());
            session.setActiveCancellation(null);
            if (session.getStatus() != AgentSession.Status.ERROR) {
                setSessionStatus(session, AgentSession.Status.IDLE);
            }
            eventBusService.emit(session.getId(), "main", "run_finished", Map.of(
                    "status", session.getStatus().name()
            ));
        }
    }

    @Override
    public String runSubagent(
            AgentSession parentSession,
            String role,
            String task,
            String extraContext,
            int subagentDepth,
            CancellationToken cancellationToken
    ) {
        String agentName = "subagent-" + role + "-" + subagentCounter.incrementAndGet();
        boolean readOnly = "researcher".equalsIgnoreCase(role);
        boolean allowDelegation = subagentDepth < properties.getAgent().getMaxSubagentDepth();

        eventBusService.emit(parentSession.getId(), agentName, "subagent_started", Map.of(
                "role", role,
                "task", task,
                "depth", subagentDepth
        ));

        List<ChatMessage> subHistory = new ArrayList<>();
        subHistory.add(ChatMessage.system(
                systemPromptBuilder.buildSubagentPrompt(role, parentSession.getWorkspacePath())
        ));
        String userContent = extraContext != null && !extraContext.isBlank()
                ? "Tarefa:\n" + task + "\n\nContexto adicional:\n" + extraContext
                : "Tarefa:\n" + task;
        subHistory.add(ChatMessage.user(userContent));

        String model = resolveModel(parentSession);
        List<ToolSpec> toolSpecs = toolRegistry.getToolSpecs(readOnly, allowDelegation, parentSession.isWebAccessEnabled(), false);
        Set<String> knownTools = toolRegistry.getToolNames(readOnly, allowDelegation, parentSession.isWebAccessEnabled(), false);

        String summary = executeLoopInternal(
                parentSession,
                subHistory,
                false,
                agentName,
                subagentDepth,
                model,
                null,
                toolSpecs,
                knownTools,
                properties.getAgent().getMaxIterations(),
                false,
                false,
                cancellationToken
        ).finalAnswer();

        eventBusService.emit(parentSession.getId(), agentName, "subagent_finished", Map.of(
                "role", role,
                "summary", summary == null ? "" : summary
        ));
        return summary == null || summary.isBlank()
                ? "Subagente concluiu sem retorno textual."
                : summary;
    }

    /**
     * Runs an isolated Architect, Milestone Worker, or Quality Gate Reviewer loop with a
     * fresh context window (ideal for keeping all 32k tokens clean on a single local GPU).
     */
    public WorkerOutcome runIsolatedWorker(
            AgentSession session,
            String agentName,
            String systemPrompt,
            String taskPrompt,
            boolean readOnly,
            int maxIterations,
            boolean forceAutoApprove,
            boolean strictTestsRequired,
            CancellationToken cancel
    ) {
        return runIsolatedWorker(
                session,
                agentName,
                systemPrompt,
                taskPrompt,
                readOnly,
                maxIterations,
                forceAutoApprove,
                strictTestsRequired,
                null,
                null,
                cancel
        );
    }

    /**
     * Runs an isolated Architect, Milestone Worker, or Quality Gate Reviewer loop with a
     * fresh context window and optional model/runtime URL overrides.
     */
    public WorkerOutcome runIsolatedWorker(
            AgentSession session,
            String agentName,
            String systemPrompt,
            String taskPrompt,
            boolean readOnly,
            int maxIterations,
            boolean forceAutoApprove,
            boolean strictTestsRequired,
            String modelOverride,
            String baseUrlOverride,
            CancellationToken cancel
    ) {
        return runIsolatedWorker(
                session,
                agentName,
                systemPrompt,
                taskPrompt,
                readOnly,
                maxIterations,
                forceAutoApprove,
                strictTestsRequired,
                modelOverride,
                baseUrlOverride,
                List.of(),
                cancel
        );
    }

    public WorkerOutcome runIsolatedWorker(
            AgentSession session,
            String agentName,
            String systemPrompt,
            String taskPrompt,
            boolean readOnly,
            int maxIterations,
            boolean forceAutoApprove,
            boolean strictTestsRequired,
            String modelOverride,
            String baseUrlOverride,
            List<String> initialImages,
            CancellationToken cancel
    ) {
        String model = (modelOverride != null && !modelOverride.isBlank())
                ? modelOverride.trim()
                : resolveWorkerModel(session);
        List<ChatMessage> isolatedHistory = new ArrayList<>();
        return runWorkerWithHistory(
                session,
                agentName,
                isolatedHistory,
                systemPrompt,
                taskPrompt,
                readOnly,
                maxIterations,
                forceAutoApprove,
                strictTestsRequired,
                modelOverride,
                baseUrlOverride,
                initialImages,
                cancel
        );
    }

    /**
     * Runs a worker loop appending turns onto {@code sharedHistory} so tasks belonging
     * to the same Requirement share continuous memory without re-reading the same files.
     */
    public WorkerOutcome runWorkerWithHistory(
            AgentSession session,
            String agentName,
            List<ChatMessage> sharedHistory,
            String systemPrompt,
            String taskPrompt,
            boolean readOnly,
            int maxIterations,
            boolean forceAutoApprove,
            boolean strictTestsRequired,
            String modelOverride,
            String baseUrlOverride,
            List<String> initialImages,
            CancellationToken cancel
    ) {
        String model = (modelOverride != null && !modelOverride.isBlank())
                ? modelOverride.trim()
                : resolveWorkerModel(session);
        List<ChatMessage> history = sharedHistory != null ? sharedHistory : new ArrayList<>();
        if (history.isEmpty()) {
            history.add(ChatMessage.system(systemPrompt));
            history.add(ChatMessage.userWithImages(taskPrompt, initialImages));
        } else {
            if (initialImages != null && !initialImages.isEmpty()) {
                history.add(ChatMessage.userWithImages(taskPrompt, initialImages));
            } else {
                history.add(ChatMessage.user(taskPrompt));
            }
        }

        List<ToolSpec> toolSpecs = toolRegistry.getToolSpecs(readOnly, false, session.isWebAccessEnabled(), false);
        Set<String> knownTools = toolRegistry.getToolNames(readOnly, false, session.isWebAccessEnabled(), false);

        return executeLoopInternal(
                session,
                history,
                false,
                agentName,
                1,
                model,
                baseUrlOverride,
                toolSpecs,
                knownTools,
                maxIterations,
                forceAutoApprove,
                strictTestsRequired,
                cancel
        );
    }

    private WorkerOutcome executeLoopInternal(
            AgentSession session,
            List<ChatMessage> workingHistory,
            boolean isMainSession,
            String agentName,
            int subagentDepth,
            String model,
            String baseUrlOverride,
            List<ToolSpec> toolSpecs,
            Set<String> knownTools,
            int maxIterationsOverride,
            boolean forceAutoApprove,
            boolean strictTestsRequired,
            CancellationToken cancel
    ) {
        boolean unlimitedIterations = maxIterationsOverride <= 0;
        int maxIterations = unlimitedIterations ? Integer.MAX_VALUE : maxIterationsOverride;
        int displayMaxIterations = unlimitedIterations ? 0 : maxIterations;
        int maxConsecutiveErrors = Math.max(1, properties.getAgent().getMaxConsecutiveErrors());
        int checkInInterval = properties.getGoal().getOrchestratorCheckInInterval();
        int lastCheckInIteration = 0;
        String agentRole = resolveAgentRole(agentName);
        String safeModel = model == null ? "" : model;
        boolean eligibleForCheckIn = "CODER".equals(agentRole)
                && !isMainSession
                && checkInInterval > 0
                && !agentName.startsWith("subagent-");

        int consecutiveErrors = 0;
        boolean circuitBreakerTriggered = false;
        int stallNudges = 0;
        int verificationNudges = 0;
        boolean lastCommandFailed = false;
        boolean verifiedCommandPassed = false;
        boolean anyImagesStripped = false;
        Set<String> modifiedFilesSinceVerify = new LinkedHashSet<>();
        Map<String, Integer> failedCallCounts = new HashMap<>();
        Map<String, Integer> fileEditCounts = new HashMap<>();
        int serverStartCount = 0;
        String lastSuccessfulToolSignature = "";
        int consecutiveIdenticalSuccessfulTurns = 0;
        String lastAnswer = "";
        String lastEmittedAssistantText = "";

        boolean isReadOnlyWorker = !isMainSession
                && !knownTools.contains("write_file")
                && !knownTools.contains("edit_file")
                && !knownTools.contains("run_command");

        for (int iteration = 1; iteration <= maxIterations; iteration++) {
            cancel.throwIfCancelled();

            if (isMainSession && contextCompactor.shouldCompact(session)) {
                emitOperationStatus(
                        session.getId(),
                        agentName,
                        OperationCategory.COMPACTING,
                        "Compactando histórico para liberar contexto/VRAM...",
                        iteration,
                        displayMaxIterations,
                        model
                );
                contextCompactor.compact(session, model, cancel);
                workingHistory = session.snapshotHistory();
            } else if (!isMainSession && contextCompactor.shouldCompactHistory(workingHistory, session.getLastPromptTokens())) {
                emitOperationStatus(
                        session.getId(),
                        agentName,
                        OperationCategory.COMPACTING,
                        "Compactando histórico do marco para liberar contexto/VRAM...",
                        iteration,
                        displayMaxIterations,
                        model
                );
                List<ChatMessage> compacted = contextCompactor.compactHistory(session, agentName, workingHistory, model, cancel);
                if (compacted != null) {
                    workingHistory.clear();
                    workingHistory.addAll(compacted);
                }
            }

            if (eligibleForCheckIn) {
                int completedSinceCheckIn = (iteration - 1) - lastCheckInIteration;
                boolean periodicDue = completedSinceCheckIn >= checkInInterval;
                boolean stuckErrorDue = consecutiveErrors >= 2
                        && completedSinceCheckIn >= Math.max(4, checkInInterval / 2);
                if (periodicDue || stuckErrorDue) {
                    String guidance = runOrchestratorCheckIn(
                            session, agentName, workingHistory, iteration, displayMaxIterations, stuckErrorDue, cancel);
                    lastCheckInIteration = iteration - 1;
                    if (guidance != null && !guidance.isBlank()) {
                        workingHistory.add(ChatMessage.user(
                                "[CHECK-IN DO ORQUESTRADOR — iteração " + iteration + "]\n"
                                        + guidance.trim()
                                        + "\n\nAplique essa orientação diretamente na próxima ação."
                        ));
                    }
                }
            }

            emitOperationStatus(
                    session.getId(),
                    agentName,
                    OperationCategory.INFERENCE,
                    "Consultando " + model + "...",
                    iteration,
                    displayMaxIterations,
                    model
            );

            boolean forceFinalAnswerTurn = !unlimitedIterations
                    && isReadOnlyWorker
                    && maxIterations > 1
                    && iteration == maxIterations;
            if (forceFinalAnswerTurn) {
                workingHistory.add(ChatMessage.user(
                        "[SISTEMA] Esta é sua ÚLTIMA iteração disponível. NÃO chame mais ferramentas: "
                                + "sintetize imediatamente tudo o que você já leu e entregue sua resposta final completa no formato solicitado."
                ));
            }
            List<ToolSpec> activeToolSpecs = forceFinalAnswerTurn ? List.of() : toolSpecs;
            Set<String> activeKnownTools = forceFinalAnswerTurn ? Set.of() : knownTools;

            double requestTemperature = isDeterministicAgent(agentName, agentRole)
                    ? properties.getLlm().getReviewerTemperature()
                    : properties.getLlm().getTemperature();
            LlmRequest request = LlmRequest.builder()
                    .model(model)
                    .messages(workingHistory)
                    .tools(activeToolSpecs)
                    .temperature(requestTemperature)
                    .topP(properties.getLlm().getTopP())
                    .maxTokens(properties.getLlm().getMaxOutputTokens())
                    .stream(true)
                    .baseUrlOverride(baseUrlOverride)
                    .build();

            LlmResponse response;
            long inferenceStartNanos = System.nanoTime();
            try {
                response = callLlmWithGpuSemaphore(
                        session, agentName, agentRole, request, activeKnownTools, iteration, displayMaxIterations, cancel);
            } catch (LlmClientException ex) {
                if (!isRecoverableToolParseError(ex)) {
                    throw ex;
                }
                long errDurationMs = Math.max(0L, (System.nanoTime() - inferenceStartNanos) / 1_000_000L);
                recordAndEmitInference(
                        session, agentName, agentRole, safeModel, iteration, displayMaxIterations,
                        errDurationMs, 0, 0, "error"
                );
                log.warn("Recoverable LLM tool-call JSON parse error in session {} ({}): {}",
                        session.getId(), agentName, ex.getMessage());
                consecutiveErrors++;
                if (consecutiveErrors >= maxConsecutiveErrors && circuitBreakerTriggered) {
                    String stopMessage = "Execução interrompida pelo circuit breaker após "
                            + consecutiveErrors + " erros consecutivos de JSON inválido em chamadas de ferramenta.";
                    workingHistory.add(ChatMessage.assistant(stopMessage));
                    if (isMainSession) {
                        session.replaceHistory(workingHistory);
                    }
                    eventBusService.emit(session.getId(), agentName, "assistant_done", Map.of(
                            "content", stopMessage,
                            "role", agentRole,
                            "model", safeModel
                    ));
                    return new WorkerOutcome(false, true, false, stopMessage, verifiedCommandPassed, anyImagesStripped);
                }
                if (consecutiveErrors >= maxConsecutiveErrors) {
                    circuitBreakerTriggered = true;
                }
                emitOperationStatus(
                        session.getId(),
                        agentName,
                        OperationCategory.RECOVERY,
                        "Servidor LLM rejeitou JSON inválido de ferramenta; solicitando reenvio...",
                        iteration,
                        displayMaxIterations,
                        model
                );
                eventBusService.emit(session.getId(), agentName, "circuit_breaker", Map.of(
                        "consecutiveErrors", consecutiveErrors,
                        "message", "Servidor LLM rejeitou argumentos JSON inválidos na chamada de ferramenta; solicitando reenvio em JSON estrito."
                ));
                workingHistory.add(ChatMessage.user(
                        "[SISTEMA] Sua última chamada de ferramenta falhou no parser do servidor LLM porque os argumentos não eram JSON válido. "
                                + "Reenvie a ação usando JSON estrito (todas as chaves e strings entre aspas duplas \"...\", sem chaves sem aspas nem vírgulas sobrando) "
                                + "ou responda em texto."
                ));
                if (isMainSession) {
                    session.replaceHistory(workingHistory);
                }
                continue;
            }
            cancel.throwIfCancelled();

            if (response.isImagesStripped()) {
                anyImagesStripped = true;
            }
            long inferenceDurationMs = Math.max(0L, (System.nanoTime() - inferenceStartNanos) / 1_000_000L);
            int[] usedTokens = updateTokenMetrics(session, workingHistory, response, isMainSession);
            recordAndEmitInference(
                    session,
                    agentName,
                    agentRole,
                    safeModel,
                    iteration,
                    displayMaxIterations,
                    inferenceDurationMs,
                    usedTokens[0],
                    usedTokens[1],
                    response.getFinishReason()
            );

            if (response.getReasoning() != null && !response.getReasoning().isBlank()) {
                eventBusService.emit(session.getId(), agentName, "reasoning_done", Map.of(
                        "reasoning", response.getReasoning(),
                        "role", agentRole,
                        "model", safeModel
                ));
            }

            List<ToolCall> toolCalls = response.getToolCalls() == null ? List.of() : response.getToolCalls();
            if (toolCalls.isEmpty()) {
                if ("repetition_loop".equals(response.getFinishReason())) {
                    if (stallNudges < 2 && iteration < maxIterations) {
                        stallNudges++;
                        emitOperationStatus(
                                session.getId(),
                                agentName,
                                OperationCategory.RECOVERY,
                                "Loop de repetição detectado no raciocínio; redirecionando...",
                                iteration,
                                displayMaxIterations,
                                model
                        );
                        eventBusService.emit(session.getId(), agentName, "circuit_breaker", Map.of(
                                "consecutiveErrors", stallNudges,
                                "message", "Loop de repetição detectado e interrompido automaticamente; retomando com foco direto."
                        ));
                        workingHistory.add(ChatMessage.user(
                                "[SISTEMA] Seu raciocínio entrou em loop de repetição e foi interrompido automaticamente. "
                                        + "Não repita verificações anteriores: chame imediatamente a próxima ferramenta necessária ou entregue a resposta final."
                        ));
                        if (isMainSession) {
                            session.replaceHistory(workingHistory);
                        }
                        continue;
                    }
                    String stopMessage = "Execução interrompida pelo circuit breaker após múltiplos loops de repetição no modelo.";
                    workingHistory.add(ChatMessage.assistant(stopMessage));
                    if (isMainSession) {
                        session.replaceHistory(workingHistory);
                    }
                    eventBusService.emit(session.getId(), agentName, "assistant_done", Map.of(
                            "content", stopMessage,
                            "role", agentRole,
                            "model", safeModel
                    ));
                    return new WorkerOutcome(false, true, false, stopMessage, verifiedCommandPassed, anyImagesStripped);
                }
                lastAnswer = response.getContent() == null ? "" : response.getContent();
                if (isStalledHandoff(lastAnswer, lastEmittedAssistantText)
                        && stallNudges < 2
                        && iteration < maxIterations) {
                    stallNudges++;
                    emitOperationStatus(
                            session.getId(),
                            agentName,
                            OperationCategory.RECOVERY,
                            "Continuando execução após resposta sem chamada de ferramenta...",
                            iteration,
                            displayMaxIterations,
                            model
                    );
                    if (!lastAnswer.isBlank()) {
                        workingHistory.add(ChatMessage.assistant(lastAnswer));
                    }
                    workingHistory.add(ChatMessage.user(
                            "[SISTEMA] Você anunciou ou repetiu um passo sem chamar nenhuma ferramenta. "
                                    + "Chame a próxima ferramenta agora em JSON válido, ou forneça o relatório final concluído."
                    ));
                    if (isMainSession) {
                        session.replaceHistory(workingHistory);
                    }
                    continue;
                }

                if (knownTools.contains("run_command")
                        && (!modifiedFilesSinceVerify.isEmpty() || lastCommandFailed)
                        && verificationNudges < 2
                        && iteration < maxIterations) {
                    verificationNudges++;
                    emitOperationStatus(
                            session.getId(),
                            agentName,
                            OperationCategory.RECOVERY,
                            "Verificação obrigatória pendente antes de concluir...",
                            iteration,
                            displayMaxIterations,
                            model
                    );
                    if (!lastAnswer.isBlank()) {
                        workingHistory.add(ChatMessage.assistant(lastAnswer));
                    }
                    String reason = lastCommandFailed
                            ? "o último comando executado falhou e ainda não foi corrigido e revalidado"
                            : "os seguintes arquivos modificados ainda não foram verificados após a última edição: "
                            + String.join(", ", modifiedFilesSinceVerify);
                    workingHistory.add(ChatMessage.user(
                            "[VERIFICAÇÃO OBRIGATÓRIA] Você ainda não pode declarar sucesso: " + reason
                                    + ". Corrija qualquer problema e execute um comando de validação (ex.: `mvn test`) com `run_command` até obter exit code 0 antes de responder ao usuário."
                    ));
                    if (isMainSession) {
                        session.replaceHistory(workingHistory);
                    }
                    continue;
                }

                ChatMessage assistantMsg = ChatMessage.assistant(lastAnswer);
                workingHistory.add(assistantMsg);
                if (isMainSession) {
                    session.replaceHistory(workingHistory);
                }
                eventBusService.emit(session.getId(), agentName, "assistant_done", Map.of(
                        "content", lastAnswer,
                        "role", agentRole,
                        "model", safeModel
                ));
                return new WorkerOutcome(true, false, false, lastAnswer, verifiedCommandPassed, anyImagesStripped);
            }

            stallNudges = 0;
            verificationNudges = 0;
            boolean useTextToolHistory = response.isFallbackToolCalls()
                    || toolCalls.stream().allMatch(tc -> tc.getId() != null && tc.getId().startsWith("call_fallback_"));

            if (useTextToolHistory) {
                workingHistory.add(ChatMessage.assistant(
                        buildFallbackAssistantRecord(response.getContent(), toolCalls)));
            } else {
                workingHistory.add(ChatMessage.assistantWithTools(response.getContent(), toolCalls));
            }
            if (response.getContent() != null && !response.getContent().isBlank()) {
                lastEmittedAssistantText = response.getContent();
                eventBusService.emit(session.getId(), agentName, "assistant_done", Map.of(
                        "content", response.getContent(),
                        "role", agentRole,
                        "model", safeModel
                ));
            }

            boolean anySuccessInTurn = false;
            boolean anyFailureInTurn = false;
            boolean repeatedFailedCallInTurn = false;
            boolean abortRemainingInBatch = false;
            String efficiencyNudgeReason = null;
            StringBuilder fallbackToolResults = useTextToolHistory ? new StringBuilder() : null;

            for (ToolCall tc : toolCalls) {
                cancel.throwIfCancelled();

                String callId = (tc.getId() != null && !tc.getId().isBlank())
                        ? tc.getId()
                        : "call_" + iteration;
                String toolName = tc.getFunction() != null && tc.getFunction().getName() != null
                        ? tc.getFunction().getName().trim()
                        : "";
                String rawArgs = tc.getFunction() != null && tc.getFunction().getArguments() != null
                        ? tc.getFunction().getArguments()
                        : "{}";

                OperationClassifier.OperationInfo opInfo = operationClassifier.classifyTool(toolName, rawArgs);

                if (abortRemainingInBatch) {
                    String skippedMsg = "IGNORADO: o comando anterior falhou. Analise o erro acima e corrija antes de continuar.";
                    if (useTextToolHistory) {
                        fallbackToolResults.append("- ").append(toolName).append(" (IGNORADO): ")
                                .append(skippedMsg).append("\n\n");
                    } else {
                        workingHistory.add(ChatMessage.tool(callId, toolName, skippedMsg));
                    }
                    eventBusService.emit(session.getId(), agentName, "tool_started", Map.of(
                            "toolCallId", callId,
                            "toolName", toolName,
                            "arguments", rawArgs,
                            "category", opInfo.category().name(),
                            "categoryLabel", opInfo.categoryLabel(),
                            "icon", opInfo.icon(),
                            "summary", opInfo.summary(),
                            "role", agentRole,
                            "model", safeModel
                    ));
                    Map<String, Object> skippedData = new LinkedHashMap<>();
                    skippedData.put("toolCallId", callId);
                    skippedData.put("toolName", toolName);
                    skippedData.put("success", false);
                    skippedData.put("output", skippedMsg);
                    skippedData.put("category", opInfo.category().name());
                    skippedData.put("categoryLabel", opInfo.categoryLabel());
                    skippedData.put("icon", opInfo.icon());
                    skippedData.put("summary", opInfo.summary());
                    skippedData.put("durationMs", 0L);
                    skippedData.put("role", agentRole);
                    skippedData.put("model", safeModel);
                    eventBusService.emit(session.getId(), agentName, "tool_finished", skippedData);
                    continue;
                }

                emitOperationStatus(
                        session.getId(),
                        agentName,
                        opInfo.category(),
                        opInfo.summary(),
                        iteration,
                        displayMaxIterations,
                        model
                );

                eventBusService.emit(session.getId(), agentName, "tool_started", Map.of(
                        "toolCallId", callId,
                        "toolName", toolName,
                        "arguments", rawArgs,
                        "category", opInfo.category().name(),
                        "categoryLabel", opInfo.categoryLabel(),
                        "icon", opInfo.icon(),
                        "summary", opInfo.summary(),
                        "role", agentRole,
                        "model", safeModel
                ));

                long startNanos = System.nanoTime();
                ToolResult result = executeSingleToolCall(
                        session,
                        agentName,
                        subagentDepth,
                        toolName,
                        rawArgs,
                        opInfo,
                        iteration,
                        displayMaxIterations,
                        model,
                        knownTools,
                        forceAutoApprove,
                        cancel
                );
                long durationMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);

                boolean zeroTestsViolation = false;
                if (strictTestsRequired && "run_command".equals(toolName) && result.success()
                        && isTestCommand(rawArgs) && hasZeroTestsOutput(result.output())) {
                    zeroTestsViolation = true;
                    result = ToolResult.error(result.output()
                            + "\n\n[FALHA DE QUALIDADE] O comando executou 0 testes (No tests to run / Tests run: 0). "
                            + "Crie testes automatizados reais antes de concluir este marco.");
                }

                String truncatedOutput = truncateToolOutput(result.output());
                String toolMessageContent = result.success()
                        ? truncatedOutput
                        : "ERRO: " + truncatedOutput;
                String llmToolContent = toolMessageContent;
                if (result.success() && "edit_file".equals(toolName)
                        && result.diff() != null && !result.diff().isBlank()) {
                    String diffSnippet = result.diff().length() > 2500
                            ? result.diff().substring(0, 2500) + "\n... (diff truncado)"
                            : result.diff();
                    llmToolContent = toolMessageContent + "\n\nDiff aplicado:\n" + diffSnippet;
                }

                if (useTextToolHistory) {
                    fallbackToolResults.append("- ").append(toolName)
                            .append(result.success() ? " (OK)" : " (ERRO)")
                            .append(":\n").append(llmToolContent).append("\n\n");
                } else {
                    workingHistory.add(ChatMessage.tool(callId, toolName, llmToolContent));
                }

                Map<String, Object> finishedData = new LinkedHashMap<>();
                finishedData.put("toolCallId", callId);
                finishedData.put("toolName", toolName);
                finishedData.put("success", result.success());
                finishedData.put("output", truncatedOutput);
                finishedData.put("category", opInfo.category().name());
                finishedData.put("categoryLabel", opInfo.categoryLabel());
                finishedData.put("icon", opInfo.icon());
                finishedData.put("summary", opInfo.summary());
                finishedData.put("durationMs", durationMs);
                finishedData.put("role", agentRole);
                finishedData.put("model", safeModel);
                if (result.diff() != null && !result.diff().isBlank()) {
                    finishedData.put("diff", result.diff());
                }
                if (result.images() != null && !result.images().isEmpty()) {
                    finishedData.put("images", result.images());
                    session.recordInspectionScreenshots(result.images());
                }
                eventBusService.emit(session.getId(), agentName, "tool_finished", finishedData);

                if (result.success()) {
                    anySuccessInTurn = true;
                    if ("write_file".equals(toolName) || "edit_file".equals(toolName)) {
                        String editedPath = extractPathArg(rawArgs);
                        String pathKey = editedPath.isEmpty() ? toolName : editedPath;
                        modifiedFilesSinceVerify.add(pathKey);
                        if ("CODER".equals(agentRole)) {
                            int edits = fileEditCounts.merge(pathKey, 1, Integer::sum);
                            if (edits >= 5 && edits % 5 == 0) {
                                efficiencyNudgeReason = "Você já editou o arquivo `" + pathKey + "` " + edits + " vezes nesta tarefa.";
                            }
                        }
                    } else if ("run_command".equals(toolName) && !isBackgroundRunCommand(rawArgs, result.output())) {
                        modifiedFilesSinceVerify.clear();
                        lastCommandFailed = false;
                        verifiedCommandPassed = true;
                    } else if ("run_command".equals(toolName) && isBackgroundRunCommand(rawArgs, result.output()) && "CODER".equals(agentRole)) {
                        serverStartCount++;
                        if (serverStartCount >= 3 && serverStartCount % 3 == 0) {
                            efficiencyNudgeReason = "Você já reiniciou o servidor em background " + serverStartCount + " vezes nesta tarefa.";
                        }
                    }
                } else {
                    anyFailureInTurn = true;
                    String signature = toolName + "|" + rawArgs.trim();
                    int failCount = failedCallCounts.merge(signature, 1, Integer::sum);
                    if (failCount >= 2) {
                        repeatedFailedCallInTurn = true;
                    }
                    if ("run_command".equals(toolName)) {
                        if (!zeroTestsViolation) {
                            abortRemainingInBatch = true;
                        }
                        if (result.output() == null || !result.output().startsWith("Execução de 'run_command' não aprovada")) {
                            lastCommandFailed = true;
                        }
                    }
                }
            }

            if (useTextToolHistory) {
                workingHistory.add(ChatMessage.user(
                        "[RESULTADO DAS FERRAMENTAS]\n" + fallbackToolResults.toString().trim()
                                + "\n\nCom base nesses resultados reais, chame a próxima ferramenta necessária agora "
                                + "ou apresente o relatório final se tudo já estiver concluído e verificado."
                ));
            }

            if (efficiencyNudgeReason != null && !anyFailureInTurn) {
                emitOperationStatus(
                        session.getId(),
                        agentName,
                        OperationCategory.RECOVERY,
                        "Sugerindo diagnóstico direto para evitar tentativa-e-erro...",
                        iteration,
                        displayMaxIterations,
                        model
                );
                workingHistory.add(ChatMessage.user(
                        "[AVISO DE EFICIÊNCIA] " + efficiencyNudgeReason
                                + " Pare de editar por tentativa-e-erro ou rodar `mvn clean package` após cada linha: "
                                + "faça um diagnóstico direto com `eval_js` / `console.log` / leitura de logs para confirmar a causa raiz exata e aplique todas as correções necessárias de uma vez."
                ));
            }

            if (anySuccessInTurn && !repeatedFailedCallInTurn) {
                consecutiveErrors = 0;
                circuitBreakerTriggered = false;
            } else if (anyFailureInTurn) {
                consecutiveErrors++;
                if (consecutiveErrors >= maxConsecutiveErrors) {
                    if (!circuitBreakerTriggered) {
                        circuitBreakerTriggered = true;
                        emitOperationStatus(
                                session.getId(),
                                agentName,
                                OperationCategory.RECOVERY,
                                "Reavaliando estratégia após erros consecutivos...",
                                iteration,
                                displayMaxIterations,
                                model
                        );
                        eventBusService.emit(session.getId(), agentName, "circuit_breaker", Map.of(
                                "consecutiveErrors", consecutiveErrors,
                                "message", "Erros consecutivos detectados; solicitando reavaliação de estratégia."
                        ));
                        workingHistory.add(ChatMessage.user(
                                "[CIRCUIT BREAKER] Você acumulou " + consecutiveErrors
                                        + " erros consecutivos em ferramentas. Pare de repetir chamadas inválidas, "
                                        + "diagnostique o motivo real dos erros ou explique o bloqueio ao usuário."
                        ));
                    } else {
                        String stopMessage = "Execução interrompida pelo circuit breaker após "
                                + consecutiveErrors + " erros consecutivos sem recuperação.";
                        workingHistory.add(ChatMessage.assistant(stopMessage));
                        if (isMainSession) {
                            session.replaceHistory(workingHistory);
                        }
                        eventBusService.emit(session.getId(), agentName, "assistant_done", Map.of(
                                "content", stopMessage,
                                "role", agentRole,
                                "model", safeModel
                        ));
                        return new WorkerOutcome(false, true, false, stopMessage, verifiedCommandPassed, anyImagesStripped);
                    }
                }
            }

            if (anyFailureInTurn) {
                lastSuccessfulToolSignature = "";
                consecutiveIdenticalSuccessfulTurns = 0;
            } else if (anySuccessInTurn) {
                if (isTrivialNoOpExitTurn(toolCalls)
                        && response.getContent() != null
                        && !response.getContent().isBlank()
                        && modifiedFilesSinceVerify.isEmpty()
                        && !lastCommandFailed) {
                    if (isMainSession) {
                        session.replaceHistory(workingHistory);
                    }
                    return new WorkerOutcome(true, false, false, response.getContent().trim(), verifiedCommandPassed, anyImagesStripped);
                }

                String turnSig = buildTurnToolSignature(toolCalls);
                if (!turnSig.isEmpty() && turnSig.equals(lastSuccessfulToolSignature)) {
                    consecutiveIdenticalSuccessfulTurns++;
                } else {
                    lastSuccessfulToolSignature = turnSig;
                    consecutiveIdenticalSuccessfulTurns = 1;
                }

                if (consecutiveIdenticalSuccessfulTurns == 2) {
                    emitOperationStatus(
                            session.getId(),
                            agentName,
                            OperationCategory.RECOVERY,
                            "Loop de ferramenta repetida detectado; solicitando conclusão...",
                            iteration,
                            displayMaxIterations,
                            model
                    );
                    workingHistory.add(ChatMessage.user(
                            "[SISTEMA] Você repetiu exatamente a mesma chamada de ferramenta com sucesso. "
                                    + "Se a tarefa já está concluída e verificada, NÃO chame nenhuma ferramenta (nem `exit 0`) — "
                                    + "responda apenas em texto com o resumo final. Caso contrário, execute uma ação diferente."
                    ));
                } else if (consecutiveIdenticalSuccessfulTurns >= 3) {
                    if (verifiedCommandPassed
                            && modifiedFilesSinceVerify.isEmpty()
                            && !lastCommandFailed
                            && response.getContent() != null
                            && !response.getContent().isBlank()) {
                        if (isMainSession) {
                            session.replaceHistory(workingHistory);
                        }
                        return new WorkerOutcome(true, false, false, response.getContent().trim(), verifiedCommandPassed, anyImagesStripped);
                    }
                    String stopMessage = "Execução interrompida pelo circuit breaker após repetir a mesma chamada de ferramenta "
                            + consecutiveIdenticalSuccessfulTurns + " vezes consecutivas sem avanço.";
                    workingHistory.add(ChatMessage.assistant(stopMessage));
                    if (isMainSession) {
                        session.replaceHistory(workingHistory);
                    }
                    eventBusService.emit(session.getId(), agentName, "circuit_breaker", Map.of(
                            "consecutiveErrors", consecutiveIdenticalSuccessfulTurns,
                            "message", stopMessage
                    ));
                    eventBusService.emit(session.getId(), agentName, "assistant_done", Map.of(
                            "content", stopMessage,
                            "role", agentRole,
                            "model", safeModel
                    ));
                    return new WorkerOutcome(false, true, false, stopMessage, verifiedCommandPassed, anyImagesStripped);
                }
            }

            if (isMainSession) {
                session.replaceHistory(workingHistory);
            }
        }

        String limitMessage = "Limite máximo de iterações (" + maxIterations
                + ") atingido nesta rodada. Revise o estado atual e envie uma nova instrução para continuar.";
        workingHistory.add(ChatMessage.assistant(limitMessage));
        if (isMainSession) {
            session.replaceHistory(workingHistory);
        }
        eventBusService.emit(session.getId(), agentName, "assistant_done", Map.of(
                "content", limitMessage,
                "role", agentRole,
                "model", safeModel
        ));
        return new WorkerOutcome(false, false, true, lastAnswer.isBlank() ? limitMessage : lastAnswer, verifiedCommandPassed, anyImagesStripped);
    }

    private String runOrchestratorCheckIn(
            AgentSession session,
            String workerAgentName,
            List<ChatMessage> workingHistory,
            int iteration,
            int displayMaxIterations,
            boolean stuckErrorDue,
            CancellationToken cancel
    ) {
        String plannerModel = resolvePlannerModel(session);
        String plannerBaseUrl = resolvePlannerBaseUrl();
        Path workspaceRoot = Path.of(session.getWorkspacePath()).toAbsolutePath().normalize();
        String taskSummary = (workingHistory.size() > 1 && workingHistory.get(1).getContent() != null)
                ? workingHistory.get(1).getContent()
                : "";
        if (taskSummary.length() > 1200) {
            taskSummary = taskSummary.substring(0, 1200) + "...";
        }
        String skillsBlock = skillService.buildRelevantSkillsBlock(workspaceRoot, taskSummary, session.getEnabledSkills());

        StringBuilder recentTranscript = new StringBuilder();
        int start = Math.max(2, workingHistory.size() - 8);
        for (int i = start; i < workingHistory.size(); i++) {
            ChatMessage m = workingHistory.get(i);
            String role = m.getRole() == null ? "msg" : m.getRole();
            String text = m.getContent() == null ? "" : m.getContent().replaceAll("\\s+", " ").trim();
            if (text.length() > 450) {
                text = text.substring(0, 450) + "...";
            }
            if (m.getName() != null && !m.getName().isBlank()) {
                recentTranscript.append("[").append(role).append(":").append(m.getName()).append("] ");
            } else {
                recentTranscript.append("[").append(role).append("] ");
            }
            recentTranscript.append(text).append("\n");
        }

        String checkInTask = """
                Motivo do check-in: %s (iteração %d de %s do agente `%s`).

                Objetivo do marco:
                %s

                Últimos passos/saídas do Coder:
                %s
                """.formatted(
                stuckErrorDue ? "erros consecutivos no Coder" : "supervisão periódica do Orquestrador",
                iteration,
                displayMaxIterations <= 0 ? "∞" : String.valueOf(displayMaxIterations),
                workerAgentName,
                taskSummary,
                recentTranscript.toString().trim()
        );

        WorkerOutcome checkInOutcome = runIsolatedWorker(
                session,
                "orchestrator-checkin-" + workerAgentName,
                systemPromptBuilder.buildCheckInOrchestratorPrompt(workspaceRoot.toString(), skillsBlock),
                checkInTask,
                true,
                5,
                true,
                false,
                plannerModel,
                plannerBaseUrl,
                cancel
        );
        return checkInOutcome.finalAnswer();
    }

    static boolean isDeterministicAgent(String agentName, String agentRole) {
        if ("REVIEWER".equals(agentRole)) {
            return true;
        }
        if (agentName == null || agentName.isBlank()) {
            return false;
        }
        String lower = agentName.trim().toLowerCase();
        return lower.equals("router")
                || lower.startsWith("router-")
                || lower.equals("tech-lead-planner")
                || lower.startsWith("tech-lead-")
                || lower.equals("architect-retry")
                || lower.equals("orchestrator-course-correction")
                || lower.startsWith("reviewer-req-")
                || lower.equals("reviewer-final")
                || lower.startsWith("reviewer-final-");
    }

    static String resolveAgentRole(String agentName) {
        if (agentName == null || agentName.isBlank()) {
            return "CODER";
        }
        String lower = agentName.trim().toLowerCase();
        if (lower.equals("router")
                || lower.startsWith("router-")
                || lower.equals("product-owner")
                || lower.startsWith("product-owner-")
                || lower.equals("tech-lead-planner")
                || lower.startsWith("tech-lead-")
                || lower.equals("reviewer-final")
                || lower.startsWith("reviewer-final-")
                || lower.startsWith("reviewer-req-")
                || lower.equals("architect")
                || lower.startsWith("architect-")
                || lower.equals("planner")
                || lower.startsWith("planner-")
                || lower.equals("orchestrator")
                || lower.equals("orchestrator-course-correction")
                || lower.startsWith("orchestrator-checkin-")
                || lower.equals("orchestrator-checkin")
                || lower.startsWith("orchestrator-rescue-")) {
            return "ORCHESTRATOR";
        }
        if (lower.equals("reviewer")
                || lower.startsWith("reviewer-")
                || lower.equals("qa")
                || lower.startsWith("qa-")
                || lower.equals("designer")
                || lower.startsWith("designer-")) {
            return "REVIEWER";
        }
        if (lower.startsWith("orchestrator-")) {
            return "ORCHESTRATOR";
        }
        return "CODER";
    }

    static boolean isRecoverableToolParseError(LlmClientException ex) {
        if (ex == null || (ex.getStatusCode() != 500 && ex.getStatusCode() != 400)) {
            return false;
        }
        String msg = ex.getMessage();
        if (msg == null) {
            return false;
        }
        String lower = msg.toLowerCase();
        return lower.contains("invalid arguments in call to tool")
                || lower.contains("repair failed to produce valid json")
                || lower.contains("failed to parse tool call")
                || (lower.contains("tool") && lower.contains("invalid character"))
                || (lower.contains("tool_call") && lower.contains("json"));
    }

    private ToolResult executeSingleToolCall(
            AgentSession session,
            String agentName,
            int subagentDepth,
            String toolName,
            String rawArgs,
            OperationClassifier.OperationInfo opInfo,
            int iteration,
            int maxIterations,
            String model,
            Set<String> allowedTools,
            boolean forceAutoApprove,
            CancellationToken cancel
    ) {
        if (toolName.isBlank() || !allowedTools.contains(toolName)) {
            return ToolResult.error("Ferramenta desconhecida ou não permitida neste contexto: '" + toolName + "'.");
        }

        AgentTool tool = toolRegistry.find(toolName).orElse(null);
        if (tool == null) {
            return ToolResult.error("Ferramenta não registrada: '" + toolName + "'.");
        }

        JsonNode argsNode;
        try {
            String normalizedJson = rawArgs == null || rawArgs.isBlank() ? "{}" : rawArgs;
            argsNode = objectMapper.readTree(normalizedJson);
            if (!argsNode.isObject()) {
                return ToolResult.error("Os argumentos da ferramenta devem ser um objeto JSON válido.");
            }
        } catch (JacksonException e) {
            return ToolResult.error("JSON de argumentos inválido para '" + toolName + "': "
                    + e.getOriginalMessage()
                    + ". Reenvie a chamada com JSON válido (não use concatenação com '+' nem quebras de linha cruas em strings JSON).");
        }

        if (!forceAutoApprove && requiresApproval(session, tool)) {
            setSessionStatus(session, AgentSession.Status.WAITING_APPROVAL);
            emitOperationStatus(
                    session.getId(),
                    agentName,
                    OperationCategory.APPROVAL,
                    "Aguardando aprovação: " + opInfo.summary(),
                    iteration,
                    maxIterations,
                    model
            );
            ApprovalDecision decision;
            try {
                decision = approvalService.requestApproval(
                        session.getId(),
                        agentName,
                        tool.getName(),
                        tool.getDescription(),
                        rawArgs,
                        cancel
                );
            } finally {
                if (!cancel.isCancelled()) {
                    setSessionStatus(session, AgentSession.Status.RUNNING);
                }
            }

            if (!decision.approved()) {
                String reason = decision.reason() != null && !decision.reason().isBlank()
                        ? decision.reason()
                        : "Recusado pelo usuário.";
                return ToolResult.error("Execução de '" + toolName + "' não aprovada pelo usuário: " + reason);
            }
        }

        ToolContext ctx = ToolContext.builder()
                .session(session)
                .workspaceRoot(Path.of(session.getWorkspacePath()).toAbsolutePath().normalize())
                .agentName(agentName)
                .subagentDepth(subagentDepth)
                .cancellationToken(cancel)
                .build();

        try {
            return tool.execute(argsNode, ctx);
        } catch (Exception e) {
            log.warn("Tool {} threw unexpected exception", toolName, e);
            return ToolResult.error("Exceção ao executar '" + toolName + "': " + e.getMessage());
        }
    }

    private boolean requiresApproval(AgentSession session, AgentTool tool) {
        if (tool.isCommandTool()) {
            return properties.getWorkspace().isRequireApprovalForCommands() && !session.isAutoApproveCommands();
        }
        if (tool.isWriteTool()) {
            return properties.getWorkspace().isRequireApprovalForWrites() && !session.isAutoApproveWrites();
        }
        return false;
    }

    private LlmResponse callLlmWithGpuSemaphore(
            AgentSession session,
            String agentName,
            String agentRole,
            LlmRequest request,
            Set<String> knownTools,
            int iteration,
            int maxIterations,
            CancellationToken cancel
    ) {
        Semaphore semaphore = getOrCreateGpuSemaphore();
        boolean acquired = false;
        try {
            while (!acquired) {
                cancel.throwIfCancelled();
                acquired = semaphore.tryAcquire(250, TimeUnit.MILLISECONDS);
            }
            cancel.throwIfCancelled();

            String modelName = request.getModel() == null ? "modelo local" : request.getModel();

            LlmStreamListener listener = new LlmStreamListener() {
                private int totalChars = 0;
                private long lastEmitNanos = 0L;

                @Override
                public void onContentDelta(String delta) {
                    if (delta == null || delta.isEmpty()) {
                        return;
                    }
                    totalChars += delta.length();
                    long now = System.nanoTime();
                    if (lastEmitNanos == 0L || (now - lastEmitNanos) >= 250_000_000L) {
                        lastEmitNanos = now;
                        emitOperationStatus(
                                session.getId(),
                                agentName,
                                OperationCategory.INFERENCE,
                                "Gerando resposta com " + modelName + " (" + totalChars + " caracteres)...",
                                iteration,
                                maxIterations,
                                modelName
                        );
                    }
                }

                @Override
                public void onReasoningDelta(String delta) {
                    eventBusService.emit(session.getId(), agentName, "reasoning_delta", Map.of(
                            "delta", delta,
                            "role", agentRole,
                            "model", modelName
                    ));
                }

                @Override
                public void onToolCallStarted(String id, String name) {
                    eventBusService.emit(session.getId(), agentName, "tool_streaming", Map.of(
                            "toolCallId", id,
                            "toolName", name
                    ));
                }
            };

            return llmClient.streamChat(request, listener, cancel, knownTools);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            cancel.throwIfCancelled();
            throw new IllegalStateException("Thread interrompida aguardando fila da GPU.", e);
        } finally {
            if (acquired) {
                semaphore.release();
            }
        }
    }

    private Semaphore getOrCreateGpuSemaphore() {
        if (gpuSemaphore == null) {
            synchronized (this) {
                if (gpuSemaphore == null) {
                    gpuSemaphore = new Semaphore(Math.max(1, properties.getAgent().getMaxConcurrentGpuCalls()));
                }
            }
        }
        return gpuSemaphore;
    }

    String resolveModel(AgentSession session) {
        return resolveWorkerModel(session);
    }

    String resolveWorkerModel(AgentSession session) {
        if (session.getModel() != null && !session.getModel().isBlank()) {
            return session.getModel().trim();
        }
        String workerModel = properties.getLlm().getWorkerModel();
        if (workerModel != null && !workerModel.isBlank()) {
            session.setModel(workerModel.trim());
            return session.getModel();
        }
        String defaultModel = properties.getLlm().getDefaultModel();
        if (defaultModel != null && !defaultModel.isBlank()) {
            session.setModel(defaultModel.trim());
            return session.getModel();
        }
        List<ModelInfo> models = llmClient.listModels();
        if (models.isEmpty()) {
            throw new IllegalStateException(
                    "Nenhum modelo disponível no Ollama / servidor LLM (" + properties.getLlm().getBaseUrl()
                            + "). Baixe/carregue um modelo ou selecione um modelo na interface."
            );
        }
        String selected = models.stream()
                .map(ModelInfo::getId)
                .filter(id -> id.toLowerCase().contains("devbuddy-coder"))
                .findFirst()
                .or(() -> models.stream()
                        .map(ModelInfo::getId)
                        .filter(id -> {
                            String lower = id.toLowerCase();
                            return lower.contains("qwen3-coder") || lower.contains("qwen2.5-coder");
                        })
                        .findFirst())
                .or(() -> models.stream()
                        .map(ModelInfo::getId)
                        .filter(id -> {
                            String lower = id.toLowerCase();
                            return lower.contains("gemma4:26b") || lower.contains("gemma-4-26b") || lower.contains("26b-a4b");
                        })
                        .findFirst())
                .or(() -> models.stream()
                        .map(ModelInfo::getId)
                        .filter(id -> id.toLowerCase().contains("gemma"))
                        .findFirst())
                .orElse(models.getFirst().getId());
        session.setModel(selected);
        return selected;
    }

    String resolvePlannerModel(AgentSession session) {
        if (session.getPlannerModel() != null && !session.getPlannerModel().isBlank()) {
            return session.getPlannerModel().trim();
        }
        String plannerModel = properties.getLlm().getPlannerModel();
        if (plannerModel != null && !plannerModel.isBlank()) {
            return plannerModel.trim();
        }
        if (session.getModel() == null || session.getModel().isBlank()) {
            try {
                List<ModelInfo> models = llmClient.listModels();
                String preferred = models.stream()
                        .map(ModelInfo::getId)
                        .filter(id -> id.toLowerCase().contains("devbuddy-orchestrator"))
                        .findFirst()
                        .or(() -> models.stream()
                                .map(ModelInfo::getId)
                                .filter(id -> id.toLowerCase().contains("qwen3.5"))
                                .findFirst())
                        .or(() -> models.stream()
                                .map(ModelInfo::getId)
                                .filter(id -> {
                                    String lower = id.toLowerCase();
                                    return lower.contains("gemma4:31b") || lower.contains("gemma-4-31b") || lower.contains("31b");
                                })
                                .findFirst())
                        .or(() -> models.stream()
                                .map(ModelInfo::getId)
                                .filter(id -> {
                                    String lower = id.toLowerCase();
                                    return lower.contains("gemma4:26b") || lower.contains("26b-a4b");
                                })
                                .findFirst())
                        .or(() -> models.stream()
                                .map(ModelInfo::getId)
                                .filter(id -> id.toLowerCase().contains("qwen3:30b"))
                                .findFirst())
                        .orElse(null);
                if (preferred != null) {
                    return preferred;
                }
            } catch (Exception ignored) {
                // Fall back to worker model resolution below.
            }
        }
        return resolveWorkerModel(session);
    }

    String resolvePlannerBaseUrl() {
        String baseUrl = properties.getLlm().getPlannerBaseUrl();
        return (baseUrl != null && !baseUrl.isBlank()) ? baseUrl.trim() : null;
    }

    String resolveReviewerModel(AgentSession session) {
        String configured = resolveRawReviewerSetting(session);
        if (configured.isEmpty() || "__planner__".equalsIgnoreCase(configured)) {
            return resolvePlannerModel(session);
        }
        if ("__worker__".equalsIgnoreCase(configured)) {
            return resolveWorkerModel(session);
        }
        return configured;
    }

    String resolveReviewerBaseUrl(AgentSession session) {
        String configured = resolveRawReviewerSetting(session);
        if (configured.isEmpty() || "__planner__".equalsIgnoreCase(configured)) {
            return resolvePlannerBaseUrl();
        }
        return null;
    }

    String resolveDesignerModel(AgentSession session) {
        return resolveReviewerModel(session);
    }

    String resolveDesignerBaseUrl(AgentSession session) {
        return resolveReviewerBaseUrl(session);
    }

    boolean hasDistinctQaActor(AgentSession session) {
        String configured = resolveRawReviewerSetting(session);
        if (configured.isEmpty() || "__planner__".equalsIgnoreCase(configured)) {
            return false;
        }
        return !resolveReviewerModel(session).equals(resolvePlannerModel(session));
    }

    private String resolveRawReviewerSetting(AgentSession session) {
        if (session.getReviewerModel() != null && !session.getReviewerModel().isBlank()) {
            return session.getReviewerModel().trim();
        }
        String prop = properties.getLlm().getReviewerModel();
        return prop == null ? "" : prop.trim();
    }

    private int[] updateTokenMetrics(
            AgentSession session,
            List<ChatMessage> history,
            LlmResponse response,
            boolean emitEvent
    ) {
        int promptTokens = response.getUsage() != null && response.getUsage().getPromptTokens() > 0
                ? response.getUsage().getPromptTokens()
                : tokenEstimator.estimateTokens(history);

        int completionTokens = response.getUsage() != null && response.getUsage().getCompletionTokens() > 0
                ? response.getUsage().getCompletionTokens()
                : 0;

        session.setLastPromptTokens(promptTokens);
        session.setTotalTokensUsed(session.getTotalTokensUsed() + promptTokens + completionTokens);

        if (emitEvent) {
            eventBusService.emit(session.getId(), "main", "token_usage", Map.of(
                    "promptTokens", promptTokens,
                    "completionTokens", completionTokens,
                    "contextWindowTokens", properties.getLlm().getContextWindowTokens(),
                    "totalTokensUsed", session.getTotalTokensUsed()
            ));
        }
        return new int[]{promptTokens, completionTokens};
    }

    private void recordAndEmitInference(
            AgentSession session,
            String agentName,
            String agentRole,
            String model,
            int iteration,
            int maxIterations,
            long durationMs,
            int promptTokens,
            int completionTokens,
            String finishReason
    ) {
        int totalTokens = Math.max(0, promptTokens) + Math.max(0, completionTokens);
        session.recordInference(agentRole, totalTokens);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("role", agentRole);
        payload.put("model", model == null ? "" : model);
        payload.put("iteration", iteration);
        payload.put("maxIterations", maxIterations);
        payload.put("durationMs", durationMs);
        payload.put("promptTokens", Math.max(0, promptTokens));
        payload.put("completionTokens", Math.max(0, completionTokens));
        payload.put("totalTokens", totalTokens);
        payload.put("status", finishReason == null || finishReason.isBlank() ? "ok" : finishReason);
        payload.put("orchestratorInferences", session.getOrchestratorInferences());
        payload.put("reviewerInferences", session.getReviewerInferences());
        payload.put("coderInferences", session.getCoderInferences());
        payload.put("orchestratorTokens", session.getOrchestratorTokens());
        payload.put("reviewerTokens", session.getReviewerTokens());
        payload.put("coderTokens", session.getCoderTokens());
        eventBusService.emit(session.getId(), agentName, "inference_metrics", payload);
    }

    String truncateToolOutput(String output) {
        if (output == null) {
            return "";
        }
        int limit = Math.max(1000, properties.getWorkspace().getMaxToolOutputChars());
        if (output.length() <= limit) {
            return output;
        }
        int headLen = Math.max(150, (int) (limit * 0.20));
        int tailLen = Math.max(300, (int) (limit * 0.55));
        int middleBudget = Math.max(120, limit - headLen - tailLen - 160);

        String head = output.substring(0, headLen);
        String middle = output.substring(headLen, output.length() - tailLen);
        String tail = output.substring(output.length() - tailLen);

        StringBuilder errorHighlights = new StringBuilder();
        if (middleBudget > 100) {
            for (String line : middle.split("\\R")) {
                if (isHighSignalLogLine(line)) {
                    String candidate = line.length() > 240 ? line.substring(0, 240) + "..." : line;
                    if (errorHighlights.length() + candidate.length() + 1 > middleBudget) {
                        break;
                    }
                    errorHighlights.append(candidate).append("\n");
                }
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append(head).append("\n... (saída intermediária truncada — ")
                .append(middle.length()).append(" caracteres omitidos");
        if (errorHighlights.length() > 0) {
            sb.append("; linhas de erro/resumo preservadas abaixo) ...\n")
                    .append(errorHighlights.toString().trim())
                    .append("\n... (final da saída) ...\n");
        } else {
            sb.append(") ...\n");
        }
        sb.append(tail);
        return sb.toString();
    }

    private boolean isHighSignalLogLine(String line) {
        if (line == null || line.isBlank()) {
            return false;
        }
        return line.contains("[ERROR]")
                || line.contains("FAILURE")
                || line.contains("BUILD FAILURE")
                || line.contains("Exception")
                || line.contains("Caused by:")
                || line.contains("Tests run:")
                || line.contains("AssertionError");
    }

    private boolean isBackgroundRunCommand(String rawArgs, String output) {
        if (rawArgs != null && !rawArgs.isBlank()) {
            try {
                JsonNode node = objectMapper.readTree(rawArgs);
                if (node.path("background").asBoolean(false)) {
                    return true;
                }
            } catch (JacksonException ignored) {
                // Fall back to output marker check.
            }
        }
        return output != null && (output.contains("[AUTO-BACKGROUND]")
                || output.contains("[BACKGROUND]")
                || output.contains("process_id: bg-"));
    }

    void setSessionStatus(AgentSession session, AgentSession.Status status) {
        session.setStatus(status);
        eventBusService.emit(session.getId(), "main", "status_changed", Map.of("status", status.name()));
    }

    private void emitOperationStatus(
            String sessionId,
            String agentName,
            OperationCategory category,
            String detail,
            int iteration,
            int maxIterations,
            String model
    ) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("category", category.name());
        payload.put("categoryLabel", category.getLabel());
        payload.put("icon", category.getIcon());
        payload.put("detail", detail == null ? "" : detail);
        payload.put("iteration", iteration);
        payload.put("maxIterations", maxIterations);
        payload.put("model", model == null ? "" : model);
        payload.put("role", resolveAgentRole(agentName));
        eventBusService.emit(sessionId, agentName, "operation_status", payload);
    }

    private String buildFallbackAssistantRecord(String content, List<ToolCall> toolCalls) {
        StringBuilder sb = new StringBuilder();
        if (content != null && !content.isBlank()) {
            sb.append(content.trim()).append("\n\n");
        }
        for (ToolCall tc : toolCalls) {
            String name = tc.getFunction() != null && tc.getFunction().getName() != null
                    ? tc.getFunction().getName()
                    : "";
            String args = tc.getFunction() != null && tc.getFunction().getArguments() != null
                    ? tc.getFunction().getArguments()
                    : "{}";
            sb.append("<tool_call>{\"name\": \"").append(name)
                    .append("\", \"arguments\": ").append(args).append("}</tool_call>\n");
        }
        return sb.toString().trim();
    }

    private boolean isStalledHandoff(String answer, String previousEmitted) {
        if (answer == null || answer.isBlank()) {
            return true;
        }
        String normAnswer = normalizeForCompare(answer);
        String normPrev = normalizeForCompare(previousEmitted);
        if (!normPrev.isEmpty()) {
            if (normPrev.equals(normAnswer) || (normAnswer.length() >= 25 && normPrev.contains(normAnswer))) {
                return true;
            }
        }
        String lower = normAnswer.toLowerCase();
        return lower.contains("aguardo o resultado")
                || lower.contains("aguardando o resultado")
                || lower.contains("aguardando os resultados")
                || lower.contains("aguardo a saida")
                || lower.contains("aguardo a saída");
    }

    private String buildTurnToolSignature(List<ToolCall> toolCalls) {
        if (toolCalls == null || toolCalls.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (ToolCall tc : toolCalls) {
            if (tc == null) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append(';');
            }
            String name = tc.getFunction() != null && tc.getFunction().getName() != null
                    ? tc.getFunction().getName().trim()
                    : "";
            String args = tc.getFunction() != null && tc.getFunction().getArguments() != null
                    ? normalizeForCompare(tc.getFunction().getArguments())
                    : "{}";
            sb.append(name).append('|').append(args);
        }
        return sb.toString();
    }

    private boolean isTrivialNoOpExitTurn(List<ToolCall> toolCalls) {
        if (toolCalls == null || toolCalls.size() != 1) {
            return false;
        }
        ToolCall tc = toolCalls.getFirst();
        if (tc == null || tc.getFunction() == null) {
            return false;
        }
        if (!"run_command".equals(tc.getFunction().getName() == null ? "" : tc.getFunction().getName().trim())) {
            return false;
        }
        String rawArgs = tc.getFunction().getArguments();
        if (rawArgs == null || rawArgs.isBlank()) {
            return false;
        }
        try {
            JsonNode node = objectMapper.readTree(rawArgs);
            String cmd = node.path("command").asString("").trim().toLowerCase();
            return "exit".equals(cmd) || "exit 0".equals(cmd) || "return 0".equals(cmd) || "true".equals(cmd);
        } catch (JacksonException ignored) {
            return false;
        }
    }

    private String normalizeForCompare(String text) {
        if (text == null) {
            return "";
        }
        return text.replaceAll("\\s+", " ").trim();
    }

    private String extractPathArg(String rawArgs) {
        if (rawArgs == null || rawArgs.isBlank()) {
            return "";
        }
        try {
            JsonNode node = objectMapper.readTree(rawArgs);
            return node.path("path").asString("").trim();
        } catch (JacksonException ignored) {
            return "";
        }
    }

    private boolean isTestCommand(String rawArgs) {
        if (rawArgs == null) {
            return false;
        }
        String lower = rawArgs.toLowerCase();
        return lower.contains("mvn test") || lower.contains("mvn verify") || lower.contains("gradle test");
    }

    private boolean hasZeroTestsOutput(String output) {
        if (output == null) {
            return false;
        }
        return output.contains("No tests to run") || output.contains("Tests run: 0");
    }
}
