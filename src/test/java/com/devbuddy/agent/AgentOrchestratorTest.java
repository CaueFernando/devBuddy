package com.devbuddy.agent;

import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.llm.LlmClient;
import com.devbuddy.llm.LlmClientException;
import com.devbuddy.llm.LlmStreamListener;
import com.devbuddy.llm.dto.LlmRequest;
import com.devbuddy.llm.dto.LlmResponse;
import com.devbuddy.llm.dto.ModelInfo;
import com.devbuddy.llm.dto.TokenUsage;
import com.devbuddy.llm.dto.ToolCall;
import com.devbuddy.tool.ToolRegistry;
import com.devbuddy.tool.impl.DelegateSubagentTool;
import com.devbuddy.tool.impl.EditFileTool;
import com.devbuddy.tool.impl.ListDirTool;
import com.devbuddy.tool.impl.ReadFileTool;
import com.devbuddy.tool.impl.RunCommandTool;
import com.devbuddy.tool.impl.SearchFilesTool;
import com.devbuddy.tool.impl.UpdatePlanTool;
import com.devbuddy.tool.impl.WriteFileTool;
import com.devbuddy.workspace.UnifiedDiffGenerator;
import com.devbuddy.workspace.WorkspaceGuard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;

class AgentOrchestratorTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void multiStepLoopWritesReadsAndCompletes(@TempDir Path workspace) throws Exception {
        StubLlmClient stubLlm = new StubLlmClient(List.of(
                toolResponse("call_1", "write_file", "{\"path\":\"notes.txt\",\"content\":\"hello devbuddy\"}"),
                toolResponse("call_2", "read_file", "{\"path\":\"notes.txt\"}"),
                toolResponse("call_3", "run_command", "{\"command\":\"echo ok\"}"),
                textResponse("Arquivo notes.txt criado e verificado.")
        ));

        TestHarness harness = createHarness(stubLlm);
        AgentSession session = new AgentSession("s1", "Test", workspace.toString());
        session.setModel("local-test-model");
        session.setAutoApproveCommands(true);

        harness.orchestrator.runTurn(session, "Crie notes.txt e confira");

        assertThat(Files.readString(workspace.resolve("notes.txt"))).isEqualTo("hello devbuddy");
        assertThat(session.getStatus()).isEqualTo(AgentSession.Status.IDLE);
        assertThat(harness.eventBus.getHistory("s1"))
                .extracting(AgentEvent::getType)
                .contains("tool_started", "tool_finished", "assistant_done", "run_finished");
        assertThat(harness.eventBus.getHistory("s1"))
                .filteredOn(ev -> "tool_started".equals(ev.getType()))
                .first()
                .satisfies(ev -> {
                    assertThat(ev.getData().get("category")).isEqualTo("EDITING");
                    assertThat(ev.getData().get("summary")).isEqualTo("Gravando notes.txt");
                });
        assertThat(harness.eventBus.getHistory("s1"))
                .filteredOn(ev -> "tool_finished".equals(ev.getType()))
                .first()
                .satisfies(ev -> {
                    assertThat(ev.getData().get("category")).isEqualTo("EDITING");
                    assertThat(ev.getData().get("durationMs")).isNotNull();
                });
    }

    @Test
    void malformedJsonTriggersAutoRecoveryWithoutCrashing(@TempDir Path workspace) {
        StubLlmClient stubLlm = new StubLlmClient(List.of(
                toolResponse("call_bad", "read_file", "{invalid-json"),
                textResponse("Recuperei do JSON inválido.")
        ));

        TestHarness harness = createHarness(stubLlm);
        AgentSession session = new AgentSession("s2", "Malformed", workspace.toString());
        session.setModel("local-test-model");

        harness.orchestrator.runTurn(session, "Leia algo");

        assertThat(stubLlm.capturedRequests).hasSize(2);
        assertThat(stubLlm.capturedRequests.get(1).getMessages())
                .anySatisfy(msg -> {
                    assertThat(msg.getRole()).isEqualTo("tool");
                    assertThat(msg.getContent()).contains("JSON de argumentos inválido");
                });
    }

    @Test
    void circuitBreakerStopsRepeatedToolFailures(@TempDir Path workspace) {
        StubLlmClient stubLlm = new StubLlmClient(List.of(
                toolResponse("c1", "read_file", "{\"path\":\"missing.txt\"}"),
                toolResponse("c2", "read_file", "{\"path\":\"missing.txt\"}"),
                toolResponse("c3", "read_file", "{\"path\":\"missing.txt\"}"),
                toolResponse("c4", "read_file", "{\"path\":\"missing.txt\"}")
        ));

        TestHarness harness = createHarness(stubLlm);
        harness.properties.getAgent().setMaxConsecutiveErrors(2);
        AgentSession session = new AgentSession("s3", "Circuit", workspace.toString());
        session.setModel("local-test-model");

        harness.orchestrator.runTurn(session, "Leia missing.txt");

        assertThat(harness.eventBus.getHistory("s3"))
                .extracting(AgentEvent::getType)
                .contains("circuit_breaker");
        assertThat(session.getHistory().getLast().getContent()).contains("circuit breaker");
    }

    @Test
    void recoversFromOllamaToolParseHttp500WithoutCrashing(@TempDir Path workspace) {
        LlmClientException ollamaParseError = new LlmClientException(
                "Servidor LLM retornou HTTP 500: {\"error\":{\"message\":\"invalid arguments in call to tool \\\"edit_file\\\": invalid character 't' looking for beginning of object key string\\nrepair failed to produce valid JSON arguments\"}}",
                500
        );
        StubLlmClient stubLlm = StubLlmClient.withActions(List.of(
                ollamaParseError,
                textResponse("Recuperei após erro de JSON no servidor LLM.")
        ));

        TestHarness harness = createHarness(stubLlm);
        AgentSession session = new AgentSession("s_http500", "RecoverHttp500", workspace.toString());
        session.setModel("local-test-model");

        AgentOrchestrator.WorkerOutcome outcome = harness.orchestrator.runIsolatedWorker(
                session,
                "worker-1",
                "Sys",
                "Execute a tarefa",
                false,
                4,
                true,
                false,
                new CancellationToken()
        );

        assertThat(outcome.completedCleanly()).isTrue();
        assertThat(outcome.hitCircuitBreaker()).isFalse();
        assertThat(outcome.finalAnswer()).contains("Recuperei após erro de JSON");
        assertThat(stubLlm.capturedRequests).hasSize(2);
        assertThat(stubLlm.capturedRequests.get(1).getMessages())
                .anySatisfy(msg -> {
                    assertThat(msg.getRole()).isEqualTo("user");
                    assertThat(msg.getContent()).contains("[SISTEMA]").contains("JSON estrito");
                });
        assertThat(harness.eventBus.getHistory("s_http500"))
                .extracting(AgentEvent::getType)
                .contains("circuit_breaker");
    }

    @Test
    void smartTruncationPreservesHeadErrorsAndTail(@TempDir Path workspace) {
        TestHarness harness = createHarness(new StubLlmClient(List.of()));
        harness.properties.getWorkspace().setMaxToolOutputChars(1200);
        String filler = "INFO build step padding line 0123456789\n".repeat(40);
        String raw = "HEAD_MARKER\n" + filler + "[ERROR] CRITICAL_CAUSE_IN_MIDDLE\n" + filler + "TAIL_SUMMARY_OK\n";

        String truncated = harness.orchestrator.truncateToolOutput(raw);

        assertThat(truncated).contains("HEAD_MARKER");
        assertThat(truncated).contains("[ERROR] CRITICAL_CAUSE_IN_MIDDLE");
        assertThat(truncated).contains("TAIL_SUMMARY_OK");
        assertThat(truncated.length()).isLessThan(raw.length());
    }

    @Test
    void emitsToolImagesAndRecordsInspectionScreenshots(@TempDir Path workspace) {
        String fakeImg = "data:image/jpeg;base64,/9j/4AAQSkZJRgABAQAAAQABAAD/";
        com.devbuddy.tool.AgentTool fakeInspect = new com.devbuddy.tool.AgentTool() {
            @Override
            public String getName() {
                return "inspect_web_page";
            }

            @Override
            public String getDescription() {
                return "fake";
            }

            @Override
            public java.util.Map<String, Object> getParametersSchema() {
                return java.util.Map.of("type", "object");
            }

            @Override
            public boolean isReadOnly() {
                return true;
            }

            @Override
            public com.devbuddy.tool.ToolResult execute(tools.jackson.databind.JsonNode arguments, com.devbuddy.tool.ToolContext context) {
                return com.devbuddy.tool.ToolResult.okWithImages("report ok", List.of(fakeImg));
            }
        };

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                toolResponse("img_1", "inspect_web_page", "{}"),
                textResponse("Inspeção concluída.")
        ));
        DevBuddyProperties props = new DevBuddyProperties();
        EventBusService eventBus = new EventBusService();
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        ToolRegistry registry = new ToolRegistry(List.of(fakeInspect));
        AgentOrchestrator orchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                new SystemPromptBuilder(), new OperationClassifier(objectMapper),
                new com.devbuddy.skills.SkillService(props), objectMapper, props
        );

        AgentSession session = new AgentSession("s_img", "Img", workspace.toString());
        session.setModel("local-test-model");
        orchestrator.runTurn(session, "Inspecione a tela");

        assertThat(session.snapshotInspectionScreenshots()).containsExactly(fakeImg);
        assertThat(eventBus.getHistory("s_img"))
                .filteredOn(ev -> "tool_finished".equals(ev.getType()))
                .first()
                .satisfies(ev -> assertThat(ev.getData().get("images")).isEqualTo(List.of(fakeImg)));
    }

    @Test
    void isolatedWorkerExcludesUpdatePlanTool(@TempDir Path workspace) {
        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse("Concluído sem update_plan.")
        ));

        TestHarness harness = createHarness(stubLlm);
        AgentSession session = new AgentSession("s_no_plan", "NoPlan", workspace.toString());
        session.setModel("local-test-model");

        harness.orchestrator.runIsolatedWorker(
                session,
                "worker-1",
                "Sys",
                "Implemente a tarefa",
                false,
                2,
                true,
                false,
                new CancellationToken()
        );

        assertThat(stubLlm.capturedRequests).hasSize(1);
        List<String> toolNames = stubLlm.capturedRequests.getFirst().getTools().stream()
                .map(spec -> spec.getFunction().getName())
                .toList();
        assertThat(toolNames).doesNotContain("update_plan");
        assertThat(toolNames).contains("write_file", "read_file");
    }

    @Test
    void repetitionLoopExhaustingNudgesTriggersCircuitBreaker(@TempDir Path workspace) {
        LlmResponse loopResponse = LlmResponse.builder()
                .content("[INFO] ------------------------------------------------------------------------\n".repeat(5))
                .finishReason("repetition_loop")
                .build();
        StubLlmClient stubLlm = new StubLlmClient(List.of(
                loopResponse,
                loopResponse,
                loopResponse
        ));

        TestHarness harness = createHarness(stubLlm);
        AgentSession session = new AgentSession("s_rep_cb", "RepCircuit", workspace.toString());
        session.setModel("local-test-model");

        AgentOrchestrator.WorkerOutcome outcome = harness.orchestrator.runIsolatedWorker(
                session,
                "worker-1",
                "Sys",
                "Execute a tarefa",
                false,
                6,
                true,
                false,
                new CancellationToken()
        );

        assertThat(outcome.hitCircuitBreaker()).isTrue();
        assertThat(outcome.completedCleanly()).isFalse();
        assertThat(outcome.finalAnswer()).contains("circuit breaker");
        assertThat(stubLlm.capturedRequests).hasSize(3);
    }

    @Test
    void tracksOrchestratorAndCoderInferencesAndTagsEvents(@TempDir Path workspace) {
        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse("Plano arquitetural pronto."),
                textResponse("Marco 1 implementado.")
        ));

        TestHarness harness = createHarness(stubLlm);
        AgentSession session = new AgentSession("s_metrics", "Metrics", workspace.toString());
        session.setModel("devbuddy-coder-128k:latest");
        session.setPlannerModel("devbuddy-orchestrator-128k:latest");

        harness.orchestrator.runIsolatedWorker(
                session,
                "architect",
                "Sys",
                "Planeje",
                true,
                3,
                true,
                false,
                "devbuddy-orchestrator-128k:latest",
                null,
                new CancellationToken()
        );
        harness.orchestrator.runIsolatedWorker(
                session,
                "worker-m1",
                "Sys",
                "Implemente",
                false,
                3,
                true,
                false,
                "devbuddy-coder-128k:latest",
                null,
                new CancellationToken()
        );

        assertThat(session.getOrchestratorInferences()).isEqualTo(1);
        assertThat(session.getCoderInferences()).isEqualTo(1);
        assertThat(session.getOrchestratorTokens()).isGreaterThan(0);
        assertThat(session.getCoderTokens()).isGreaterThan(0);

        List<AgentEvent> metricsEvents = harness.eventBus.getHistory("s_metrics").stream()
                .filter(ev -> "inference_metrics".equals(ev.getType()))
                .toList();
        assertThat(metricsEvents).hasSize(2);
        assertThat(metricsEvents.get(0).getData().get("role")).isEqualTo("ORCHESTRATOR");
        assertThat(metricsEvents.get(0).getData().get("model")).isEqualTo("devbuddy-orchestrator-128k:latest");
        assertThat(metricsEvents.get(1).getData().get("role")).isEqualTo("CODER");
        assertThat(metricsEvents.get(1).getData().get("model")).isEqualTo("devbuddy-coder-128k:latest");

        List<AgentEvent> assistantEvents = harness.eventBus.getHistory("s_metrics").stream()
                .filter(ev -> "assistant_done".equals(ev.getType()))
                .toList();
        assertThat(assistantEvents).hasSize(2);
        assertThat(assistantEvents.get(0).getData().get("role")).isEqualTo("ORCHESTRATOR");
        assertThat(assistantEvents.get(0).getData().get("model")).isEqualTo("devbuddy-orchestrator-128k:latest");
        assertThat(assistantEvents.get(1).getData().get("role")).isEqualTo("CODER");
        assertThat(assistantEvents.get(1).getData().get("model")).isEqualTo("devbuddy-coder-128k:latest");
    }

    @Test
    void supportsUnlimitedIterationsAndPeriodicOrchestratorCheckIn(@TempDir Path workspace) throws Exception {
        Files.writeString(workspace.resolve("a.txt"), "hello");
        StubLlmClient stubLlm = new StubLlmClient(List.of(
                // 0) Coder iter 1
                toolResponse("c1", "read_file", "{\"path\":\"a.txt\"}"),
                // 1) Coder iter 2
                toolResponse("c2", "read_file", "{\"path\":\"a.txt\"}"),
                // 2) Orchestrator check-in triggered before Coder iter 3 (interval = 2)
                textResponse("- Bom progresso. Agora entregue o resumo final."),
                // 3) Coder iter 3 (receives check-in guidance and finishes)
                textResponse("Marco finalizado após check-in do Orquestrador.")
        ));

        TestHarness harness = createHarness(stubLlm);
        harness.properties.getGoal().setOrchestratorCheckInInterval(2);
        AgentSession session = new AgentSession("s_checkin", "CheckIn", workspace.toString());
        session.setModel("coder-model");
        session.setPlannerModel("planner-model");

        AgentOrchestrator.WorkerOutcome outcome = harness.orchestrator.runIsolatedWorker(
                session,
                "worker-m1",
                "Sys",
                "Leia a.txt e conclua",
                false,
                0, // unlimited iterations
                true,
                false,
                "coder-model",
                null,
                new CancellationToken()
        );

        assertThat(outcome.completedCleanly()).isTrue();
        assertThat(session.getOrchestratorInferences()).isEqualTo(1);
        assertThat(session.getCoderInferences()).isEqualTo(3);
        assertThat(stubLlm.capturedRequests).hasSize(4);
        assertThat(stubLlm.capturedRequests.get(2).getModel()).isEqualTo("planner-model");
        assertThat(stubLlm.capturedRequests.get(3).getMessages())
                .anySatisfy(msg -> {
                    assertThat(msg.getRole()).isEqualTo("user");
                    assertThat(msg.getContent()).contains("[CHECK-IN DO ORQUESTRADOR");
                });
        assertThat(harness.eventBus.getHistory("s_checkin"))
                .filteredOn(ev -> "inference_metrics".equals(ev.getType()) && "worker-m1".equals(ev.getAgentName()))
                .allSatisfy(ev -> assertThat(ev.getData().get("maxIterations")).isEqualTo(0));
    }

    @Test
    void approvalRejectionPreventsCommandExecution(@TempDir Path workspace) {
        StubLlmClient stubLlm = new StubLlmClient(List.of(
                toolResponse("cmd_1", "run_command", "{\"command\":\"echo SHOULD_NOT_RUN\"}"),
                textResponse("Entendido, comando não executado.")
        ));

        TestHarness harness = createHarness(stubLlm);
        AgentSession session = new AgentSession("s4", "Approval", workspace.toString());
        session.setModel("local-test-model");
        session.setAutoApproveCommands(false);

        CompletableFuture<Void> runFuture = CompletableFuture.runAsync(
                () -> harness.orchestrator.runTurn(session, "Rode um comando"));

        // Wait briefly for approval_required event, then reject it.
        String approvalId = waitForApprovalId(harness.eventBus, "s4");
        assertThat(approvalId).isNotNull();
        harness.approvalService.resolve("s4", approvalId, false, "Comando bloqueado no teste");

        runFuture.join();

        assertThat(stubLlm.capturedRequests.get(1).getMessages())
                .anySatisfy(msg -> {
                    assertThat(msg.getRole()).isEqualTo("tool");
                    assertThat(msg.getContent()).contains("não aprovada").contains("Comando bloqueado no teste");
                });
    }

    @Test
    void subagentDelegationRunsWithIsolatedContext(@TempDir Path workspace) throws Exception {
        Files.writeString(workspace.resolve("info.txt"), "segredo=42");

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                // Parent delegates to researcher subagent
                toolResponse("sub_1", "delegate_subagent", "{\"role\":\"researcher\",\"task\":\"Descubra o segredo em info.txt\"}"),
                // Subagent reads info.txt
                toolResponse("sub_read", "read_file", "{\"path\":\"info.txt\"}"),
                // Subagent returns concise summary
                textResponse("O arquivo info.txt contém segredo=42."),
                // Parent receives summary and answers user
                textResponse("O segredo encontrado pelo pesquisador foi 42.")
        ));

        TestHarness harness = createHarness(stubLlm);
        AgentSession session = new AgentSession("s5", "Subagent", workspace.toString());
        session.setModel("local-test-model");

        harness.orchestrator.runTurn(session, "Qual é o segredo?");

        assertThat(harness.eventBus.getHistory("s5"))
                .extracting(AgentEvent::getType)
                .contains("subagent_started", "subagent_finished");
        assertThat(session.getHistory().getLast().getContent()).contains("42");
    }

    @Test
    void refreshesSystemPromptWhenWorkspaceChangesBetweenTurns(@TempDir Path workspace1, @TempDir Path workspace2) {
        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse("Primeiro turno ok."),
                textResponse("Segundo turno ok.")
        ));

        TestHarness harness = createHarness(stubLlm);
        AgentSession session = new AgentSession("s6", "WorkspaceSwitch", workspace1.toString());
        session.setModel("local-test-model");

        harness.orchestrator.runTurn(session, "oi");
        session.setWorkspacePath(workspace2.toString());
        harness.orchestrator.runTurn(session, "agora outro workspace");

        assertThat(stubLlm.capturedRequests).hasSize(2);
        assertThat(stubLlm.capturedRequests.get(0).getMessages().getFirst().getContent())
                .contains(workspace1.toString());
        assertThat(stubLlm.capturedRequests.get(1).getMessages().getFirst().getContent())
                .contains(workspace2.toString());
    }

    @Test
    void repeatedFailingCallTripsCircuitBreakerEvenWhenMixedWithSuccessfulCall(@TempDir Path workspace) {
        LlmResponse mixedBatch = LlmResponse.builder()
                .toolCalls(List.of(
                        ToolCall.builder()
                                .id("bad")
                                .type("function")
                                .function(ToolCall.FunctionCall.builder()
                                        .name("read_file")
                                        .arguments("{\"path\":\"missing.txt\"}")
                                        .build())
                                .build(),
                        ToolCall.builder()
                                .id("ok")
                                .type("function")
                                .function(ToolCall.FunctionCall.builder()
                                        .name("write_file")
                                        .arguments("{\"path\":\"ok.txt\",\"content\":\"hi\"}")
                                        .build())
                                .build()
                ))
                .usage(TokenUsage.builder().promptTokens(100).completionTokens(20).totalTokens(120).build())
                .build();

        StubLlmClient stubLlm = new StubLlmClient(List.of(mixedBatch, mixedBatch, mixedBatch, mixedBatch));

        TestHarness harness = createHarness(stubLlm);
        harness.properties.getAgent().setMaxConsecutiveErrors(2);
        AgentSession session = new AgentSession("s7", "MixedCircuit", workspace.toString());
        session.setModel("local-test-model");

        harness.orchestrator.runTurn(session, "Teste loop misto");

        assertThat(harness.eventBus.getHistory("s7"))
                .extracting(AgentEvent::getType)
                .contains("circuit_breaker");
        assertThat(session.getHistory().getLast().getContent()).contains("circuit breaker");
    }

    @Test
    void failedRunCommandAbortsRemainingToolsInSameBatch(@TempDir Path workspace) {
        LlmResponse batchWithFailingCmd = LlmResponse.builder()
                .toolCalls(List.of(
                        ToolCall.builder()
                                .id("cmd_fail")
                                .type("function")
                                .function(ToolCall.FunctionCall.builder()
                                        .name("run_command")
                                        .arguments("{\"command\":\"exit 1\"}")
                                        .build())
                                .build(),
                        ToolCall.builder()
                                .id("write_after")
                                .type("function")
                                .function(ToolCall.FunctionCall.builder()
                                        .name("write_file")
                                        .arguments("{\"path\":\"should-not-exist.txt\",\"content\":\"nope\"}")
                                        .build())
                                .build()
                ))
                .usage(TokenUsage.builder().promptTokens(100).completionTokens(20).totalTokens(120).build())
                .build();

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                batchWithFailingCmd,
                textResponse("Comando falhou e parei o lote.")
        ));

        TestHarness harness = createHarness(stubLlm);
        AgentSession session = new AgentSession("s8", "FailFast", workspace.toString());
        session.setModel("local-test-model");
        session.setAutoApproveCommands(true);

        harness.orchestrator.runTurn(session, "Teste fail-fast");

        assertThat(Files.exists(workspace.resolve("should-not-exist.txt"))).isFalse();
        assertThat(stubLlm.capturedRequests.get(1).getMessages())
                .anySatisfy(msg -> {
                    assertThat(msg.getRole()).isEqualTo("tool");
                    assertThat(msg.getToolCallId()).isEqualTo("write_after");
                    assertThat(msg.getContent()).contains("IGNORADO: o comando anterior falhou");
                });
    }

    @Test
    void fallbackToolCallsUseTextUserResultsInsteadOfRoleTool(@TempDir Path workspace) throws Exception {
        Files.writeString(workspace.resolve("pom.xml"), "<project/>");

        LlmResponse fallbackCall = LlmResponse.builder()
                .content("Vou listar os arquivos.")
                .fallbackToolCalls(true)
                .toolCalls(List.of(ToolCall.builder()
                        .id("call_fallback_99")
                        .type("function")
                        .function(ToolCall.FunctionCall.builder()
                                .name("list_dir")
                                .arguments("{\"path\":\".\"}")
                                .build())
                        .build()))
                .usage(TokenUsage.builder().promptTokens(100).completionTokens(20).totalTokens(120).build())
                .build();

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                fallbackCall,
                textResponse("Encontrei pom.xml no diretório.")
        ));

        TestHarness harness = createHarness(stubLlm);
        AgentSession session = new AgentSession("s9", "FallbackHistory", workspace.toString());
        session.setModel("local-test-model");

        harness.orchestrator.runTurn(session, "Liste os arquivos");

        assertThat(stubLlm.capturedRequests).hasSize(2);
        assertThat(stubLlm.capturedRequests.get(1).getMessages())
                .noneMatch(msg -> "tool".equals(msg.getRole()))
                .anySatisfy(msg -> {
                    assertThat(msg.getRole()).isEqualTo("user");
                    assertThat(msg.getContent()).contains("[RESULTADO DAS FERRAMENTAS]").contains("pom.xml");
                });
    }

    @Test
    void stalledDuplicateEchoTriggersRecoveryAndSuppressesDuplicateBubble(@TempDir Path workspace) throws Exception {
        Files.writeString(workspace.resolve("App.java"), "class App {}");

        LlmResponse turn1 = LlmResponse.builder()
                .content("Vou listar os arquivos.\n\n### Passo 1: Listar arquivos no workspace\nAguardo o resultado da lista de arquivos.")
                .fallbackToolCalls(true)
                .toolCalls(List.of(ToolCall.builder()
                        .id("call_fallback_100")
                        .type("function")
                        .function(ToolCall.FunctionCall.builder()
                                .name("list_dir")
                                .arguments("{\"path\":\".\"}")
                                .build())
                        .build()))
                .usage(TokenUsage.builder().promptTokens(100).completionTokens(30).totalTokens(130).build())
                .build();

        // Turn 2 echoes the exact Passo 1 text without calling any tool (like session 864bba15).
        LlmResponse stalledEcho = textResponse(
                "### Passo 1: Listar arquivos no workspace\nAguardo o resultado da lista de arquivos.");

        LlmResponse turn3Recovered = textResponse("Analisei App.java e está tudo correto.");

        StubLlmClient stubLlm = new StubLlmClient(List.of(turn1, stalledEcho, turn3Recovered));

        TestHarness harness = createHarness(stubLlm);
        AgentSession session = new AgentSession("s10", "StallGuard", workspace.toString());
        session.setModel("local-test-model");

        harness.orchestrator.runTurn(session, "Verifique o projeto");

        assertThat(stubLlm.capturedRequests).hasSize(3);
        List<String> assistantContents = harness.eventBus.getHistory("s10").stream()
                .filter(ev -> "assistant_done".equals(ev.getType()))
                .map(ev -> String.valueOf(ev.getData().get("content")))
                .toList();
        assertThat(assistantContents).hasSize(2);
        assertThat(assistantContents.get(1)).isEqualTo("Analisei App.java e está tudo correto.");
    }

    @Test
    void editFileFeedsAppliedDiffBackToLlm(@TempDir Path workspace) throws Exception {
        Files.writeString(workspace.resolve("pom.xml"), "<build>\n  <name>a</name>\n</build>\n");

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                toolResponse("e1", "edit_file", "{\"path\":\"pom.xml\",\"target\":\"<name>a</name>\",\"replacement\":\"<name>b</name>\"}"),
                toolResponse("v1", "run_command", "{\"command\":\"echo ok\"}"),
                textResponse("Editado e verificado.")
        ));

        TestHarness harness = createHarness(stubLlm);
        AgentSession session = new AgentSession("s11", "EditDiff", workspace.toString());
        session.setModel("local-test-model");
        session.setAutoApproveCommands(true);

        harness.orchestrator.runTurn(session, "Altere o nome");

        assertThat(stubLlm.capturedRequests.get(1).getMessages())
                .anySatisfy(msg -> {
                    assertThat(msg.getRole()).isEqualTo("tool");
                    assertThat(msg.getContent()).contains("Diff aplicado:").contains("-  <name>a</name>").contains("+  <name>b</name>");
                });
    }

    @Test
    void verificationGateBlocksPrematureSuccessAfterUnverifiedFileEdit(@TempDir Path workspace) {
        StubLlmClient stubLlm = new StubLlmClient(List.of(
                toolResponse("w1", "write_file", "{\"path\":\"App.java\",\"content\":\"class App {}\"}"),
                textResponse("Tudo pronto!"),
                toolResponse("c1", "run_command", "{\"command\":\"echo verified\"}"),
                textResponse("Agora sim: App.java criado e verificado.")
        ));

        TestHarness harness = createHarness(stubLlm);
        AgentSession session = new AgentSession("s12", "VerifyGateEdit", workspace.toString());
        session.setModel("local-test-model");
        session.setAutoApproveCommands(true);

        harness.orchestrator.runTurn(session, "Crie App.java");

        assertThat(stubLlm.capturedRequests).hasSize(4);
        assertThat(stubLlm.capturedRequests.get(2).getMessages())
                .anySatisfy(msg -> {
                    assertThat(msg.getRole()).isEqualTo("user");
                    assertThat(msg.getContent()).contains("[VERIFICAÇÃO OBRIGATÓRIA]").contains("App.java");
                });
        List<String> assistantContents = harness.eventBus.getHistory("s12").stream()
                .filter(ev -> "assistant_done".equals(ev.getType()))
                .map(ev -> String.valueOf(ev.getData().get("content")))
                .toList();
        assertThat(assistantContents).containsExactly("Agora sim: App.java criado e verificado.");
    }

    @Test
    void verificationGateBlocksHallucinatedSuccessAfterFailedCommand(@TempDir Path workspace) {
        StubLlmClient stubLlm = new StubLlmClient(List.of(
                toolResponse("c_fail", "run_command", "{\"command\":\"exit 1\"}"),
                textResponse("Relatório Final: build bem-sucedido!"),
                toolResponse("c_ok", "run_command", "{\"command\":\"echo fixed\"}"),
                textResponse("Corrigido e validado com sucesso.")
        ));

        TestHarness harness = createHarness(stubLlm);
        AgentSession session = new AgentSession("s13", "VerifyGateFail", workspace.toString());
        session.setModel("local-test-model");
        session.setAutoApproveCommands(true);

        harness.orchestrator.runTurn(session, "Verifique o build");

        assertThat(stubLlm.capturedRequests).hasSize(4);
        assertThat(stubLlm.capturedRequests.get(2).getMessages())
                .anySatisfy(msg -> {
                    assertThat(msg.getRole()).isEqualTo("user");
                    assertThat(msg.getContent()).contains("[VERIFICAÇÃO OBRIGATÓRIA]").contains("último comando executado falhou");
                });
        List<String> assistantContents = harness.eventBus.getHistory("s13").stream()
                .filter(ev -> "assistant_done".equals(ev.getType()))
                .map(ev -> String.valueOf(ev.getData().get("content")))
                .toList();
        assertThat(assistantContents).containsExactly("Corrigido e validado com sucesso.");
    }

    @Test
    void runTurnAttachesImagesToHistoryEventAndTokenEstimate(@TempDir Path workspace) {
        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse("Vi a imagem com sucesso.")
        ));

        TestHarness harness = createHarness(stubLlm);
        AgentSession session = new AgentSession("s-img", "Vision", workspace.toString());
        session.setModel("gemma-4-26b-a4b-it");

        String sampleDataUrl = "data:image/png;base64,AAAA";
        harness.orchestrator.runTurn(session, "Analise esta tela", List.of(sampleDataUrl));

        assertThat(stubLlm.capturedRequests).hasSize(1);
        assertThat(stubLlm.capturedRequests.getFirst().getMessages().get(1).getImages())
                .containsExactly(sampleDataUrl);
        assertThat(harness.eventBus.getHistory("s-img"))
                .filteredOn(ev -> "user_message".equals(ev.getType()))
                .first()
                .satisfies(ev -> assertThat((List<?>) ev.getData().get("images")).hasSize(1));

        TokenEstimator estimator = new TokenEstimator();
        int textOnly = estimator.estimateTokens(List.of(com.devbuddy.llm.dto.ChatMessage.user("Analise esta tela")));
        int withImg = estimator.estimateTokens(List.of(
                com.devbuddy.llm.dto.ChatMessage.userWithImages("Analise esta tela", List.of(sampleDataUrl))));
        assertThat(withImg).isGreaterThan(textOnly);
    }

    @Test
    void repetitionLoopFinishReasonTriggersRecoveryWithoutPollutingHistory(@TempDir Path workspace) {
        LlmResponse looped = LlmResponse.builder()
                .content("Let's do the fix. Let's do the fix. Let's do the fix.")
                .finishReason("repetition_loop")
                .usage(TokenUsage.builder().promptTokens(100).completionTokens(100).totalTokens(200).build())
                .build();

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                looped,
                textResponse("Correção concluída com foco direto.")
        ));

        TestHarness harness = createHarness(stubLlm);
        AgentSession session = new AgentSession("s-loop", "LoopRecovery", workspace.toString());
        session.setModel("devbuddy-coder-128k:latest");

        harness.orchestrator.runTurn(session, "Corrija o serviço");

        assertThat(stubLlm.capturedRequests).hasSize(2);
        assertThat(stubLlm.capturedRequests.get(1).getMessages())
                .noneMatch(m -> m.getContent() != null && m.getContent().contains("Let's do the fix."))
                .anySatisfy(m -> {
                    assertThat(m.getRole()).isEqualTo("user");
                    assertThat(m.getContent()).contains("loop de repetição");
                });
        assertThat(harness.eventBus.getHistory("s-loop"))
                .extracting(AgentEvent::getType)
                .contains("circuit_breaker", "assistant_done");
        assertThat(session.getHistory().getLast().getContent()).isEqualTo("Correção concluída com foco direto.");
    }

    @Test
    void completesCleanlyWhenModelCallsNoOpExitZeroWithFinalSummary(@TempDir Path workspace) throws Exception {
        LlmResponse summaryWithExit0 = LlmResponse.builder()
                .content("Trabalho concluído com sucesso! Tudo verificado.")
                .toolCalls(List.of(ToolCall.builder()
                        .id("exit_call")
                        .type("function")
                        .function(ToolCall.FunctionCall.builder()
                                .name("run_command")
                                .arguments("{\"command\":\"exit 0\"}")
                                .build())
                        .build()))
                .usage(TokenUsage.builder().promptTokens(100).completionTokens(30).totalTokens(130).build())
                .build();

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                summaryWithExit0,
                textResponse("SHOULD_NOT_BE_CALLED")
        ));

        TestHarness harness = createHarness(stubLlm);
        AgentSession session = new AgentSession("s-exit0", "ExitZero", workspace.toString());
        session.setModel("qwen3-coder:30b");

        AgentOrchestrator.WorkerOutcome outcome = harness.orchestrator.runIsolatedWorker(
                session,
                "polish-final",
                "sys",
                "task",
                false,
                10,
                true,
                false,
                new CancellationToken()
        );

        assertThat(outcome.completedCleanly()).isTrue();
        assertThat(outcome.hitCircuitBreaker()).isFalse();
        assertThat(outcome.finalAnswer()).contains("Trabalho concluído com sucesso");
        assertThat(stubLlm.capturedRequests).hasSize(1);
    }

    @Test
    void stopsLoopWhenModelRepeatsIdenticalSuccessfulToolCallThreeTimes(@TempDir Path workspace) throws Exception {
        java.nio.file.Files.writeString(workspace.resolve("a.txt"), "ok");

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                toolResponse("r1", "read_file", "{\"path\":\"a.txt\"}"),
                toolResponse("r2", "read_file", "{\"path\":\"a.txt\"}"),
                toolResponse("r3", "read_file", "{\"path\":\"a.txt\"}"),
                textResponse("SHOULD_NOT_BE_CALLED")
        ));

        TestHarness harness = createHarness(stubLlm);
        AgentSession session = new AgentSession("s-rep-ok", "RepeatSuccessLoop", workspace.toString());
        session.setModel("qwen3-coder:30b");

        AgentOrchestrator.WorkerOutcome outcome = harness.orchestrator.runIsolatedWorker(
                session,
                "worker-m1",
                "sys",
                "task",
                false,
                10,
                true,
                false,
                new CancellationToken()
        );

        assertThat(outcome.completedCleanly()).isFalse();
        assertThat(outcome.hitCircuitBreaker()).isTrue();
        assertThat(stubLlm.capturedRequests).hasSize(3);
        assertThat(stubLlm.capturedRequests.get(2).getMessages())
                .anySatisfy(m -> {
                    assertThat(m.getRole()).isEqualTo("user");
                    assertThat(m.getContent()).contains("repetiu exatamente a mesma chamada de ferramenta");
                });
        assertThat(harness.eventBus.getHistory("s-rep-ok"))
                .extracting(AgentEvent::getType)
                .contains("circuit_breaker");
    }

    private String waitForApprovalId(EventBusService bus, String sessionId) {
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            for (AgentEvent ev : bus.getHistory(sessionId)) {
                if ("approval_required".equals(ev.getType())) {
                    return String.valueOf(ev.getData().get("approvalId"));
                }
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return null;
    }

    private LlmResponse toolResponse(String id, String name, String argsJson) {
        return LlmResponse.builder()
                .toolCalls(List.of(ToolCall.builder()
                        .id(id)
                        .type("function")
                        .function(ToolCall.FunctionCall.builder()
                                .name(name)
                                .arguments(argsJson)
                                .build())
                        .build()))
                .usage(TokenUsage.builder().promptTokens(100).completionTokens(20).totalTokens(120).build())
                .build();
    }

    private LlmResponse textResponse(String content) {
        return LlmResponse.builder()
                .content(content)
                .usage(TokenUsage.builder().promptTokens(120).completionTokens(15).totalTokens(135).build())
                .build();
    }

    private TestHarness createHarness(StubLlmClient stubLlm) {
        DevBuddyProperties props = new DevBuddyProperties();
        EventBusService eventBus = new EventBusService();
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        WorkspaceGuard guard = new WorkspaceGuard();
        UnifiedDiffGenerator diffGen = new UnifiedDiffGenerator();

        final AgentOrchestrator[] orchestratorHolder = new AgentOrchestrator[1];
        org.springframework.beans.factory.ObjectProvider<com.devbuddy.tool.SubagentRunner> provider =
                new org.springframework.beans.factory.ObjectProvider<>() {
                    @Override
                    public com.devbuddy.tool.SubagentRunner getObject(Object... args) {
                        return orchestratorHolder[0];
                    }

                    @Override
                    public com.devbuddy.tool.SubagentRunner getIfAvailable() {
                        return orchestratorHolder[0];
                    }

                    @Override
                    public com.devbuddy.tool.SubagentRunner getIfUnique() {
                        return orchestratorHolder[0];
                    }

                    @Override
                    public com.devbuddy.tool.SubagentRunner getObject() {
                        return orchestratorHolder[0];
                    }
                };

        ToolRegistry registry = new ToolRegistry(List.of(
                new ListDirTool(guard),
                new ReadFileTool(guard, props),
                new WriteFileTool(guard, diffGen),
                new EditFileTool(guard, diffGen),
                new SearchFilesTool(guard),
                new RunCommandTool(props),
                new UpdatePlanTool(eventBus),
                new DelegateSubagentTool(provider, props)
        ));

        AgentOrchestrator orchestrator = new AgentOrchestrator(
                stubLlm,
                registry,
                eventBus,
                approvalService,
                compactor,
                estimator,
                promptBuilder,
                new OperationClassifier(objectMapper),
                new com.devbuddy.skills.SkillService(props),
                objectMapper,
                props
        );
        orchestratorHolder[0] = orchestrator;
        return new TestHarness(orchestrator, eventBus, approvalService, props);
    }

    @Test
    void readOnlyWorkerForcesFinalAnswerWithoutToolsOnLastIteration(@TempDir Path tempDir) throws Exception {
        StubLlmClient stubLlm = new StubLlmClient(List.of(
                LlmResponse.builder()
                        .toolCalls(List.of(ToolCall.builder()
                                .id("c1")
                                .type("function")
                                .function(ToolCall.FunctionCall.builder()
                                        .name("list_dir")
                                        .arguments("{\"path\":\".\"}")
                                        .build())
                                .build()))
                        .usage(TokenUsage.builder().promptTokens(40).completionTokens(10).totalTokens(50).build())
                        .build(),
                LlmResponse.builder()
                        .content("Resumo final sintetizado com base na leitura.")
                        .usage(TokenUsage.builder().promptTokens(60).completionTokens(15).totalTokens(75).build())
                        .build()
        ));
        TestHarness harness = createHarness(stubLlm);
        AgentSession session = new AgentSession("ro1", "ReadOnly", tempDir.toString());
        session.setModel("qwen3.5:35b");

        AgentOrchestrator.WorkerOutcome outcome = harness.orchestrator().runIsolatedWorker(
                session,
                "architect-design",
                "Você é arquiteto somente leitura.",
                "Analise o workspace.",
                true,
                2,
                true,
                false,
                new CancellationToken()
        );

        assertThat(outcome.completedCleanly()).isTrue();
        assertThat(outcome.hitIterationLimit()).isFalse();
        assertThat(outcome.finalAnswer()).contains("Resumo final sintetizado");
        assertThat(stubLlm.capturedRequests).hasSize(2);
        assertThat(stubLlm.capturedRequests.get(0).getTools()).isNotEmpty();
        assertThat(stubLlm.capturedRequests.get(1).getTools()).isEmpty();
        assertThat(stubLlm.capturedRequests.get(1).getMessages())
                .anySatisfy(m -> assertThat(m.getContent()).contains("ÚLTIMA iteração disponível"));
    }

    @Test
    void injectsNonDestructiveEfficiencyNudgeAfterRepeatedEditsToSameFile(@TempDir Path tempDir) throws Exception {
        java.nio.file.Files.writeString(tempDir.resolve("app.js"), "v0");
        List<LlmResponse> responses = new java.util.ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            responses.add(LlmResponse.builder()
                    .toolCalls(List.of(ToolCall.builder()
                            .id("e" + i)
                            .type("function")
                            .function(ToolCall.FunctionCall.builder()
                                    .name("edit_file")
                                    .arguments("{\"path\":\"app.js\",\"target\":\"v" + (i - 1) + "\",\"replacement\":\"v" + i + "\"}")
                                    .build())
                            .build()))
                    .usage(TokenUsage.builder().promptTokens(40).completionTokens(10).totalTokens(50).build())
                    .build());
        }
        responses.add(LlmResponse.builder()
                .toolCalls(List.of(ToolCall.builder()
                        .id("v1")
                        .type("function")
                        .function(ToolCall.FunctionCall.builder()
                                .name("run_command")
                                .arguments("{\"command\":\"echo ok\"}")
                                .build())
                        .build()))
                .usage(TokenUsage.builder().promptTokens(50).completionTokens(10).totalTokens(60).build())
                .build());
        responses.add(LlmResponse.builder()
                .content("Causa raiz corrigida de uma vez.")
                .usage(TokenUsage.builder().promptTokens(60).completionTokens(10).totalTokens(70).build())
                .build());

        StubLlmClient stubLlm = new StubLlmClient(responses);
        TestHarness harness = createHarness(stubLlm);
        AgentSession session = new AgentSession("nudge1", "Nudge", tempDir.toString());
        session.setModel("qwen3.5:35b");

        AgentOrchestrator.WorkerOutcome outcome = harness.orchestrator().runIsolatedWorker(
                session,
                "worker-t-01.1",
                "Você é coder.",
                "Ajuste app.js.",
                false,
                0,
                true,
                false,
                new CancellationToken()
        );

        assertThat(outcome.completedCleanly()).isTrue();
        assertThat(outcome.hitCircuitBreaker()).isFalse();
        assertThat(java.nio.file.Files.readString(tempDir.resolve("app.js"))).isEqualTo("v5");
        assertThat(stubLlm.capturedRequests).hasSize(7);
        assertThat(stubLlm.capturedRequests.get(5).getMessages())
                .anySatisfy(m -> assertThat(m.getContent()).contains("[AVISO DE EFICIÊNCIA]").contains("app.js"));
    }

    private record TestHarness(
            AgentOrchestrator orchestrator,
            EventBusService eventBus,
            ApprovalService approvalService,
            DevBuddyProperties properties
    ) {
    }

    private static class StubLlmClient implements LlmClient {
        private final Queue<Object> actions;
        private final List<LlmRequest> capturedRequests = new java.util.ArrayList<>();

        StubLlmClient(List<LlmResponse> responses) {
            this.actions = new ArrayDeque<>(responses);
        }

        static StubLlmClient withActions(List<Object> actions) {
            StubLlmClient client = new StubLlmClient(List.of());
            client.actions.addAll(actions);
            return client;
        }

        @Override
        public List<ModelInfo> listModels() {
            return List.of(ModelInfo.builder().id("local-test-model").ownedBy("local").build());
        }

        @Override
        public LlmResponse streamChat(
                LlmRequest request,
                LlmStreamListener listener,
                CancellationToken cancel,
                Set<String> knownToolNames
        ) {
            capturedRequests.add(request);
            Object next = actions.poll();
            if (next instanceof RuntimeException ex) {
                throw ex;
            }
            LlmResponse response = (LlmResponse) next;
            if (response == null) {
                return LlmResponse.builder().content("Sem mais respostas no stub.").build();
            }
            if (response.getContent() != null && listener != null) {
                listener.onContentDelta(response.getContent());
            }
            return response;
        }
    }
}
