package com.devbuddy.agent;

import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.llm.LlmClient;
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

    private record TestHarness(
            AgentOrchestrator orchestrator,
            EventBusService eventBus,
            ApprovalService approvalService,
            DevBuddyProperties properties
    ) {
    }

    private static class StubLlmClient implements LlmClient {
        private final Queue<LlmResponse> responses;
        private final List<LlmRequest> capturedRequests = new java.util.ArrayList<>();

        StubLlmClient(List<LlmResponse> responses) {
            this.responses = new ArrayDeque<>(responses);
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
            LlmResponse next = responses.poll();
            if (next == null) {
                return LlmResponse.builder().content("Sem mais respostas no stub.").build();
            }
            if (next.getContent() != null && listener != null) {
                listener.onContentDelta(next.getContent());
            }
            return next;
        }
    }
}
