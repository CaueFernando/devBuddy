package com.devbuddy.agent;

import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.llm.LlmClient;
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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
@RequiredArgsConstructor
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

    public record WorkerOutcome(
            boolean completedCleanly,
            boolean hitCircuitBreaker,
            boolean hitIterationLimit,
            String finalAnswer,
            boolean verifiedCommandPassed
    ) {
    }

    private volatile Semaphore gpuSemaphore;
    private final AtomicInteger subagentCounter = new AtomicInteger(0);

    public void runTurn(AgentSession session, String userPrompt) {
        CancellationToken cancel = new CancellationToken();
        session.setActiveCancellation(cancel);
        setSessionStatus(session, AgentSession.Status.RUNNING);

        eventBusService.emit(session.getId(), "main", "user_message", Map.of("content", userPrompt));

        try {
            String model = resolveModel(session);
            String skillsBlock = skillService.buildRelevantSkillsBlock(
                    Path.of(session.getWorkspacePath()).toAbsolutePath().normalize(),
                    userPrompt
            );
            String expectedSystemPrompt = systemPromptBuilder.buildMainPrompt(
                    session.getMode(), session.getWorkspacePath(), skillsBlock);
            List<ChatMessage> currentHistory = session.snapshotHistory();
            if (currentHistory.isEmpty()) {
                session.addMessage(ChatMessage.system(expectedSystemPrompt));
            } else if ("system".equals(currentHistory.getFirst().getRole())
                    && !expectedSystemPrompt.equals(currentHistory.getFirst().getContent())) {
                currentHistory.set(0, ChatMessage.system(expectedSystemPrompt));
                session.replaceHistory(currentHistory);
            }
            session.addMessage(ChatMessage.user(userPrompt));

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
        List<ToolSpec> toolSpecs = toolRegistry.getToolSpecs(readOnly, allowDelegation, parentSession.isWebAccessEnabled());
        Set<String> knownTools = toolRegistry.getToolNames(readOnly, allowDelegation, parentSession.isWebAccessEnabled());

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
        String model = (modelOverride != null && !modelOverride.isBlank())
                ? modelOverride.trim()
                : resolveWorkerModel(session);
        List<ChatMessage> isolatedHistory = new ArrayList<>();
        isolatedHistory.add(ChatMessage.system(systemPrompt));
        isolatedHistory.add(ChatMessage.user(taskPrompt));

        List<ToolSpec> toolSpecs = toolRegistry.getToolSpecs(readOnly, false, session.isWebAccessEnabled());
        Set<String> knownTools = toolRegistry.getToolNames(readOnly, false, session.isWebAccessEnabled());

        return executeLoopInternal(
                session,
                isolatedHistory,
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
        int maxIterations = Math.max(1, maxIterationsOverride);
        int maxConsecutiveErrors = Math.max(1, properties.getAgent().getMaxConsecutiveErrors());

        int consecutiveErrors = 0;
        boolean circuitBreakerTriggered = false;
        int stallNudges = 0;
        int verificationNudges = 0;
        boolean lastCommandFailed = false;
        boolean verifiedCommandPassed = false;
        Set<String> modifiedFilesSinceVerify = new LinkedHashSet<>();
        Map<String, Integer> failedCallCounts = new HashMap<>();
        String lastAnswer = "";
        String lastEmittedAssistantText = "";

        for (int iteration = 1; iteration <= maxIterations; iteration++) {
            cancel.throwIfCancelled();

            if (isMainSession && contextCompactor.shouldCompact(session)) {
                emitOperationStatus(
                        session.getId(),
                        agentName,
                        OperationCategory.COMPACTING,
                        "Compactando histórico para liberar contexto/VRAM...",
                        iteration,
                        maxIterations,
                        model
                );
                contextCompactor.compact(session, model, cancel);
                workingHistory = session.snapshotHistory();
            }

            emitOperationStatus(
                    session.getId(),
                    agentName,
                    OperationCategory.INFERENCE,
                    "Consultando " + model + "...",
                    iteration,
                    maxIterations,
                    model
            );

            LlmRequest request = LlmRequest.builder()
                    .model(model)
                    .messages(workingHistory)
                    .tools(toolSpecs)
                    .temperature(properties.getLlm().getTemperature())
                    .maxTokens(properties.getLlm().getMaxOutputTokens())
                    .stream(true)
                    .baseUrlOverride(baseUrlOverride)
                    .build();

            LlmResponse response = callLlmWithGpuSemaphore(
                    session, agentName, request, knownTools, iteration, maxIterations, cancel);
            cancel.throwIfCancelled();

            updateTokenMetrics(session, workingHistory, response, isMainSession);

            if (response.getReasoning() != null && !response.getReasoning().isBlank()) {
                eventBusService.emit(session.getId(), agentName, "reasoning_done", Map.of(
                        "reasoning", response.getReasoning()
                ));
            }

            List<ToolCall> toolCalls = response.getToolCalls() == null ? List.of() : response.getToolCalls();
            if (toolCalls.isEmpty()) {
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
                            maxIterations,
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
                            maxIterations,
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
                        "content", lastAnswer
                ));
                return new WorkerOutcome(true, false, false, lastAnswer, verifiedCommandPassed);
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
                        "content", response.getContent()
                ));
            }

            boolean anySuccessInTurn = false;
            boolean anyFailureInTurn = false;
            boolean repeatedFailedCallInTurn = false;
            boolean abortRemainingInBatch = false;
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
                            "summary", opInfo.summary()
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
                    eventBusService.emit(session.getId(), agentName, "tool_finished", skippedData);
                    continue;
                }

                emitOperationStatus(
                        session.getId(),
                        agentName,
                        opInfo.category(),
                        opInfo.summary(),
                        iteration,
                        maxIterations,
                        model
                );

                eventBusService.emit(session.getId(), agentName, "tool_started", Map.of(
                        "toolCallId", callId,
                        "toolName", toolName,
                        "arguments", rawArgs,
                        "category", opInfo.category().name(),
                        "categoryLabel", opInfo.categoryLabel(),
                        "icon", opInfo.icon(),
                        "summary", opInfo.summary()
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
                        maxIterations,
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
                if (result.diff() != null && !result.diff().isBlank()) {
                    finishedData.put("diff", result.diff());
                }
                eventBusService.emit(session.getId(), agentName, "tool_finished", finishedData);

                if (result.success()) {
                    anySuccessInTurn = true;
                    if ("write_file".equals(toolName) || "edit_file".equals(toolName)) {
                        String editedPath = extractPathArg(rawArgs);
                        modifiedFilesSinceVerify.add(editedPath.isEmpty() ? toolName : editedPath);
                    } else if ("run_command".equals(toolName)) {
                        modifiedFilesSinceVerify.clear();
                        lastCommandFailed = false;
                        verifiedCommandPassed = true;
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
                                maxIterations,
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
                                "content", stopMessage
                        ));
                        return new WorkerOutcome(false, true, false, stopMessage, verifiedCommandPassed);
                    }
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
                "content", limitMessage
        ));
        return new WorkerOutcome(false, false, true, lastAnswer.isBlank() ? limitMessage : lastAnswer, verifiedCommandPassed);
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
                    eventBusService.emit(session.getId(), agentName, "reasoning_delta", Map.of("delta", delta));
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
                    "Nenhum modelo carregado no servidor LLM (" + properties.getLlm().getBaseUrl()
                            + "). Carregue um modelo no LM Studio ou selecione um modelo na interface."
            );
        }
        String selected = models.stream()
                .map(ModelInfo::getId)
                .filter(id -> {
                    String lower = id.toLowerCase();
                    return lower.contains("gemma-4-26b") || lower.contains("26b-a4b");
                })
                .findFirst()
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
                        .filter(id -> {
                            String lower = id.toLowerCase();
                            return lower.contains("gemma-4-31b") || lower.contains("31b");
                        })
                        .findFirst()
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

    private void updateTokenMetrics(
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
    }

    private String truncateToolOutput(String output) {
        if (output == null) {
            return "";
        }
        int limit = Math.max(1000, properties.getWorkspace().getMaxToolOutputChars());
        if (output.length() <= limit) {
            return output;
        }
        return output.substring(0, limit) + "\n... (saída truncada em " + limit + " caracteres)";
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
