package com.devbuddy.agent;

import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.llm.FallbackToolCallParser;
import com.devbuddy.llm.LlmClient;
import com.devbuddy.llm.LlmStreamListener;
import com.devbuddy.llm.dto.LlmRequest;
import com.devbuddy.llm.dto.LlmResponse;
import com.devbuddy.llm.dto.ModelInfo;
import com.devbuddy.llm.dto.TokenUsage;
import com.devbuddy.llm.dto.ToolCall;
import com.devbuddy.persistence.SessionPersistenceService;
import com.devbuddy.skills.SkillRegistryService;
import com.devbuddy.skills.SkillService;
import com.devbuddy.tool.ToolRegistry;
import com.devbuddy.tool.impl.EditFileTool;
import com.devbuddy.tool.impl.ListDirTool;
import com.devbuddy.tool.impl.ReadFileTool;
import com.devbuddy.tool.impl.RunCommandTool;
import com.devbuddy.tool.impl.SearchFilesTool;
import com.devbuddy.tool.impl.UpdatePlanTool;
import com.devbuddy.tool.impl.WriteFileTool;
import com.devbuddy.workspace.GitCheckpointService;
import com.devbuddy.workspace.UnifiedDiffGenerator;
import com.devbuddy.workspace.WorkspaceGuard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class GoalOrchestratorTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void runsArchitectMilestonesReviewPolishAndGitCheckpoints(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setMaxReviewRounds(1);
        props.getGoal().setAutoGitCheckpoints(true);
        props.getGoal().setAutoApproveInGoalMode(true);

        String architectJson = """
                ```json
                {
                  "milestones": [
                    {
                      "title": "Criar estrutura inicial",
                      "objective": "Criar arquivo README.txt",
                      "acceptanceCriteria": "README.txt existe",
                      "verificationCommand": "echo ok"
                    },
                    {
                      "title": "Adicionar utilitario",
                      "objective": "Criar arquivo calc.txt",
                      "acceptanceCriteria": "calc.txt com soma e validacao",
                      "verificationCommand": "echo ok"
                    }
                  ]
                }
                ```
                """;

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                // 1) Architect
                textResponse(architectJson),
                // 2) Milestone 1 Worker
                toolResponse("m1_w", "write_file", "{\"path\":\"README.txt\",\"content\":\"hello\"}"),
                toolResponse("m1_v", "run_command", "{\"command\":\"echo ok\"}"),
                textResponse("Marco 1 concluído."),
                // 3) Milestone 1 Reviewer (APPROVED)
                textResponse("VERDICT: APPROVED\nTudo limpo."),
                // 4) Milestone 2 Worker
                toolResponse("m2_w", "write_file", "{\"path\":\"calc.txt\",\"content\":\"v1\"}"),
                toolResponse("m2_v", "run_command", "{\"command\":\"echo ok\"}"),
                textResponse("Marco 2 concluído."),
                // 5) Milestone 2 Reviewer (CHANGES_REQUESTED)
                textResponse("VERDICT: CHANGES_REQUESTED\n- Atualizar calc.txt para v2."),
                // 6) Milestone 2 Polish Worker
                toolResponse("m2_p", "write_file", "{\"path\":\"calc.txt\",\"content\":\"v2\"}"),
                toolResponse("m2_pv", "run_command", "{\"command\":\"echo ok\"}"),
                textResponse("Polimento concluído.")
        ));

        EventBusService eventBus = new EventBusService();
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        WorkspaceGuard guard = new WorkspaceGuard();
        UnifiedDiffGenerator diffGen = new UnifiedDiffGenerator();
        GitCheckpointService gitService = new GitCheckpointService();
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);

        ToolRegistry registry = new ToolRegistry(List.of(
                new ListDirTool(guard),
                new ReadFileTool(guard, props),
                new WriteFileTool(guard, diffGen),
                new EditFileTool(guard, diffGen),
                new SearchFilesTool(guard),
                new RunCommandTool(props),
                new UpdatePlanTool(eventBus)
        ));

        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );

        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, gitService,
                persistence, eventBus, approvalService, parser, objectMapper, props
        );

        AgentSession session = new AgentSession("goal1", "Goal Test", workspace.toString());
        session.setModel("local-test-model");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        goalOrchestrator.runGoal(session, "Crie o projeto de teste");

        assertThat(session.getGoalState()).isNotNull();
        assertThat(session.getGoalState().isCompleted()).isTrue();
        assertThat(session.getGoalState().getMilestones()).hasSize(2);
        assertThat(session.getGoalState().getMilestones())
                .allSatisfy(m -> {
                    assertThat(m.getStatus()).isEqualTo("done");
                    assertThat(m.getCheckpointHash()).isNotBlank();
                });

        assertThat(Files.readString(workspace.resolve("README.txt"))).isEqualTo("hello");
        assertThat(Files.readString(workspace.resolve("calc.txt"))).isEqualTo("v2");
        assertThat(Files.exists(workspace.resolve(".devbuddy/progress.md"))).isTrue();
        assertThat(persistence.loadAll()).hasSize(1);
    }

    @Test
    void routesArchitectAndReviewerToPlannerModelAndWorkersToWorkerModel(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("dual-proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setMaxReviewRounds(1);
        props.getGoal().setAutoGitCheckpoints(false);
        props.getGoal().setAutoApproveInGoalMode(true);
        props.getLlm().setPlannerBaseUrl("http://localhost:1236/v1");

        String architectJson = """
                ```json
                {
                  "milestones": [
                    {
                      "title": "Criar arquivo",
                      "objective": "Criar hello.txt",
                      "acceptanceCriteria": "hello.txt existe",
                      "verificationCommand": "echo ok"
                    }
                  ]
                }
                ```
                """;

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse(architectJson),
                toolResponse("w1", "write_file", "{\"path\":\"hello.txt\",\"content\":\"ok\"}"),
                toolResponse("w2", "run_command", "{\"command\":\"echo ok\"}"),
                textResponse("Worker concluiu."),
                textResponse("VERDICT: APPROVED\nTudo certo.")
        ));

        EventBusService eventBus = new EventBusService();
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        WorkspaceGuard guard = new WorkspaceGuard();
        UnifiedDiffGenerator diffGen = new UnifiedDiffGenerator();
        GitCheckpointService gitService = new GitCheckpointService();
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);

        ToolRegistry registry = new ToolRegistry(List.of(
                new ListDirTool(guard),
                new ReadFileTool(guard, props),
                new WriteFileTool(guard, diffGen),
                new EditFileTool(guard, diffGen),
                new SearchFilesTool(guard),
                new RunCommandTool(props),
                new UpdatePlanTool(eventBus)
        ));

        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );

        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, gitService,
                persistence, eventBus, approvalService, parser, objectMapper, props
        );

        AgentSession session = new AgentSession("dual1", "Dual Model", workspace.toString());
        session.setModel("gemma-4-26b-a4b-it");
        session.setPlannerModel("gemma-4-31b-it");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        goalOrchestrator.runGoal(session, "Teste dual model");

        assertThat(stubLlm.capturedRequests).hasSize(5);
        // 0: Architect -> planner model + planner baseUrl
        assertThat(stubLlm.capturedRequests.get(0).getModel()).isEqualTo("gemma-4-31b-it");
        assertThat(stubLlm.capturedRequests.get(0).getBaseUrlOverride()).isEqualTo("http://localhost:1236/v1");
        // 1, 2, 3: Worker -> worker model + default baseUrl
        assertThat(stubLlm.capturedRequests.get(1).getModel()).isEqualTo("gemma-4-26b-a4b-it");
        assertThat(stubLlm.capturedRequests.get(1).getBaseUrlOverride()).isNull();
        assertThat(stubLlm.capturedRequests.get(2).getModel()).isEqualTo("gemma-4-26b-a4b-it");
        assertThat(stubLlm.capturedRequests.get(3).getModel()).isEqualTo("gemma-4-26b-a4b-it");
        // 4: Reviewer -> planner model + planner baseUrl
        assertThat(stubLlm.capturedRequests.get(4).getModel()).isEqualTo("gemma-4-31b-it");
        assertThat(stubLlm.capturedRequests.get(4).getBaseUrlOverride()).isEqualTo("http://localhost:1236/v1");
    }

    @Test
    void reviewerCanReplanRemainingMilestonesAndRevalidatePolish(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("replan-proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setMaxReviewRounds(2);
        props.getGoal().setAutoGitCheckpoints(false);
        props.getGoal().setAutoApproveInGoalMode(true);

        String architectJson = """
                ```json
                {
                  "milestones": [
                    {
                      "title": "Base inicial",
                      "objective": "Criar base.txt",
                      "acceptanceCriteria": "base.txt existe",
                      "verificationCommand": "echo ok"
                    },
                    {
                      "title": "Marco antigo",
                      "objective": "Substituir depois",
                      "acceptanceCriteria": "ok",
                      "verificationCommand": "echo ok"
                    }
                  ]
                }
                ```
                """;

        String reviewer1Replan = """
                VERDICT: APPROVED
                Base sólida. Ajustando o restante do plano para incluir validação extra.

                ```json
                {
                  "replanReason": "Incluir validação de segurança e marco extra",
                  "remainingMilestones": [
                    {
                      "title": "Marco 2 Ajustado",
                      "objective": "Criar sec.txt",
                      "acceptanceCriteria": "sec.txt seguro",
                      "verificationCommand": "echo ok"
                    },
                    {
                      "title": "Marco 3 Extra",
                      "objective": "Criar final.txt",
                      "acceptanceCriteria": "final.txt existe",
                      "verificationCommand": "echo ok"
                    }
                  ]
                }
                ```
                """;

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                // 0) Architect
                textResponse(architectJson),
                // 1) m1 Worker
                textResponse("m1 pronto."),
                // 2) m1 Reviewer -> APPROVED + replan remaining milestones
                textResponse(reviewer1Replan),
                // 3) m2 Worker (new adjusted milestone)
                textResponse("m2 v1 pronto."),
                // 4) m2 Reviewer round 1 -> CHANGES_REQUESTED
                textResponse("VERDICT: CHANGES_REQUESTED\n- Ajustar validação em sec.txt"),
                // 5) m2 Polish Worker
                textResponse("m2 v2 polido."),
                // 6) m2 Reviewer round 2 -> APPROVED
                textResponse("VERDICT: APPROVED\nPolimento validado."),
                // 7) m3 Worker (extra milestone added by reviewer)
                textResponse("m3 pronto."),
                // 8) m3 Reviewer -> APPROVED
                textResponse("VERDICT: APPROVED\nTudo validado.")
        ));

        EventBusService eventBus = new EventBusService();
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        WorkspaceGuard guard = new WorkspaceGuard();
        UnifiedDiffGenerator diffGen = new UnifiedDiffGenerator();
        GitCheckpointService gitService = new GitCheckpointService();
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);

        ToolRegistry registry = new ToolRegistry(List.of(
                new ListDirTool(guard),
                new ReadFileTool(guard, props),
                new WriteFileTool(guard, diffGen),
                new EditFileTool(guard, diffGen),
                new SearchFilesTool(guard),
                new RunCommandTool(props)
        ));

        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );

        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, gitService,
                persistence, eventBus, approvalService, parser, objectMapper, props
        );

        AgentSession session = new AgentSession("replan1", "Replan Test", workspace.toString());
        session.setModel("coder-model");
        session.setPlannerModel("planner-model");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        goalOrchestrator.runGoal(session, "Executar meta com replanejamento");

        assertThat(session.getGoalState().isCompleted()).isTrue();
        assertThat(session.getGoalState().getMilestones())
                .extracting(Milestone::getTitle)
                .containsExactly("Base inicial", "Marco 2 Ajustado", "Marco 3 Extra");
        assertThat(stubLlm.capturedRequests).hasSize(9);
        assertThat(eventBus.getHistory("replan1"))
                .extracting(AgentEvent::getType)
                .contains("goal_replanned");
        assertThat(eventBus.getHistory("replan1"))
                .filteredOn(ev -> "assistant_done".equals(ev.getType()))
                .extracting(AgentEvent::getAgentName)
                .contains("reviewer-m1", "reviewer-m2", "polish-m2", "reviewer-m2-r2", "worker-m3", "reviewer-m3");
    }

    @Test
    void orchestratorRescuesFailedMilestoneBeforeRetry(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("rescue-proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setMaxAttemptsPerMilestone(2);
        props.getGoal().setMaxReviewRounds(1);
        props.getGoal().setAutoGitCheckpoints(false);
        props.getGoal().setAutoApproveInGoalMode(true);
        props.getAgent().setMaxConsecutiveErrors(1);

        String architectJson = """
                ```json
                {
                  "milestones": [
                    {
                      "title": "Marco Original",
                      "objective": "Ler arquivo inexistente",
                      "acceptanceCriteria": "Funcionar sem erro",
                      "verificationCommand": "echo ok"
                    }
                  ]
                }
                ```
                """;

        String rescueResponse = """
                Diagnóstico: o Coder tentou ler um arquivo que não existe no workspace.
                Plano cirúrgico: crie o arquivo primeiro ou conclua usando apenas os arquivos existentes.

                ```json
                {
                  "replanReason": "Ajustado objetivo após erro de arquivo ausente",
                  "updatedMilestone": {
                    "title": "Marco Corrigido pelo Orquestrador",
                    "objective": "Criar e validar o arquivo correto",
                    "acceptanceCriteria": "Arquivo criado e validado",
                    "verificationCommand": "echo ok"
                  }
                }
                ```
                """;

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                // 0) Architect
                textResponse(architectJson),
                // 1) m1 Worker attempt 1 -> failing tool call triggers circuit breaker (maxConsecutiveErrors=1)
                toolResponse("fail_1", "read_file", "{\"path\":\"missing.txt\"}"),
                // 2) m1 Worker attempt 1 -> second failing tool call stops worker via circuit breaker
                toolResponse("fail_2", "read_file", "{\"path\":\"missing.txt\"}"),
                // 3) Orchestrator Tech Lead Rescue (plannerModel)
                textResponse(rescueResponse),
                // 4) m1 Worker attempt 2 (receives rescue diagnosis)
                textResponse("Marco concluído seguindo diagnóstico do Orquestrador."),
                // 5) m1 Reviewer (APPROVED)
                textResponse("VERDICT: APPROVED\nTudo corrigido.")
        ));

        EventBusService eventBus = new EventBusService();
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        WorkspaceGuard guard = new WorkspaceGuard();
        UnifiedDiffGenerator diffGen = new UnifiedDiffGenerator();
        GitCheckpointService gitService = new GitCheckpointService();
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);

        ToolRegistry registry = new ToolRegistry(List.of(
                new ListDirTool(guard),
                new ReadFileTool(guard, props),
                new WriteFileTool(guard, diffGen),
                new EditFileTool(guard, diffGen),
                new SearchFilesTool(guard),
                new RunCommandTool(props)
        ));

        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );

        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, gitService,
                persistence, eventBus, approvalService, parser, objectMapper, props
        );

        AgentSession session = new AgentSession("rescue1", "Rescue Test", workspace.toString());
        session.setModel("coder-model");
        session.setPlannerModel("planner-model");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        goalOrchestrator.runGoal(session, "Teste de resgate pelo Orquestrador");

        assertThat(session.getGoalState().isCompleted()).isTrue();
        assertThat(session.getGoalState().getMilestones().getFirst().getTitle())
                .isEqualTo("Marco Corrigido pelo Orquestrador");
        assertThat(session.getOrchestratorInferences()).isEqualTo(1); // architect
        assertThat(session.getReviewerInferences()).isEqualTo(2); // qa-rescue + reviewer-m1
        assertThat(stubLlm.capturedRequests.get(3).getModel()).isEqualTo("planner-model");
        String retryUserPrompt = stubLlm.capturedRequests.get(4).getMessages().get(1).getContent();
        assertThat(retryUserPrompt).contains("ORIENTAÇÃO DO QA / TECH LEAD").contains("arquivo que não existe");
        assertThat(eventBus.getHistory("rescue1"))
                .extracting(AgentEvent::getType)
                .contains("goal_replanned");
    }

    @Test
    void reviewOnlyAtEndRunsOrchestratorOnlyAtStartAndFinish(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("end-review-proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setMaxReviewRounds(1);
        props.getGoal().setReviewOnlyAtEnd(true);
        props.getGoal().setOrchestratorCheckInInterval(0);
        props.getGoal().setAutoGitCheckpoints(false);
        props.getGoal().setAutoApproveInGoalMode(true);

        String architectJson = """
                ```json
                {
                  "milestones": [
                    {
                      "title": "Marco 1",
                      "objective": "Implementar parte 1",
                      "acceptanceCriteria": "ok",
                      "verificationCommand": "echo ok"
                    },
                    {
                      "title": "Marco 2",
                      "objective": "Implementar parte 2",
                      "acceptanceCriteria": "ok",
                      "verificationCommand": "echo ok"
                    }
                  ]
                }
                ```
                """;

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                // 0) Architect (planner-model)
                textResponse(architectJson),
                // 1) m1 Worker (coder-model) — no reviewer-m1 after!
                textResponse("Marco 1 pronto."),
                // 2) m2 Worker (coder-model) — no reviewer-m2 after!
                textResponse("Marco 2 pronto."),
                // 3) Final Reviewer (planner-model)
                textResponse("VERDICT: CHANGES_REQUESTED\n- Ajustar detalhe final."),
                // 4) Final Polish Worker (coder-model)
                textResponse("Polimento final concluído.")
        ));

        EventBusService eventBus = new EventBusService();
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        WorkspaceGuard guard = new WorkspaceGuard();
        UnifiedDiffGenerator diffGen = new UnifiedDiffGenerator();
        GitCheckpointService gitService = new GitCheckpointService();
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);

        ToolRegistry registry = new ToolRegistry(List.of(
                new ListDirTool(guard),
                new ReadFileTool(guard, props),
                new WriteFileTool(guard, diffGen),
                new EditFileTool(guard, diffGen),
                new SearchFilesTool(guard),
                new RunCommandTool(props)
        ));

        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );

        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, gitService,
                persistence, eventBus, approvalService, parser, objectMapper, props
        );

        AgentSession session = new AgentSession("endrev1", "End Review Test", workspace.toString());
        session.setModel("coder-model");
        session.setPlannerModel("planner-model");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        goalOrchestrator.runGoal(session, "Teste revisão só no início e fim");

        assertThat(session.getGoalState().isCompleted()).isTrue();
        assertThat(session.getOrchestratorInferences()).isEqualTo(2); // architect + reviewer-final
        assertThat(session.getCoderInferences()).isEqualTo(3); // worker-m1 + worker-m2 + polish-final
        assertThat(stubLlm.capturedRequests).hasSize(5);
        assertThat(stubLlm.capturedRequests.get(0).getModel()).isEqualTo("planner-model");
        assertThat(stubLlm.capturedRequests.get(1).getModel()).isEqualTo("coder-model");
        assertThat(stubLlm.capturedRequests.get(2).getModel()).isEqualTo("coder-model");
        assertThat(stubLlm.capturedRequests.get(3).getModel()).isEqualTo("planner-model");
        assertThat(stubLlm.capturedRequests.get(4).getModel()).isEqualTo("coder-model");
        assertThat(eventBus.getHistory("endrev1"))
                .filteredOn(ev -> "assistant_done".equals(ev.getType()))
                .extracting(AgentEvent::getAgentName)
                .contains("architect", "worker-m1", "worker-m2", "reviewer-final", "polish-final")
                .doesNotContain("reviewer-m1", "reviewer-m2");
    }

    @Test
    void forwardsInspectionScreenshotsToReviewer(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("visual-proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setMaxReviewRounds(1);
        props.getGoal().setReviewOnlyAtEnd(true);
        props.getGoal().setAutoGitCheckpoints(false);
        props.getGoal().setAutoApproveInGoalMode(true);

        String fakeShot = "data:image/jpeg;base64,/9j/4AAQSkZJRgABAQAAAQABAAD/";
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
                return com.devbuddy.tool.ToolResult.okWithImages("layout ok", List.of(fakeShot));
            }
        };

        String architectJson = """
                ```json
                {
                  "milestones": [
                    {
                      "title": "UI principal",
                      "objective": "Criar e inspecionar UI",
                      "acceptanceCriteria": "Sem erros",
                      "verificationCommand": "echo ok"
                    }
                  ]
                }
                ```
                """;

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse(architectJson),
                toolResponse("i1", "inspect_web_page", "{}"),
                textResponse("Marco concluído."),
                textResponse("VERDICT: APPROVED\nVisual sólido.")
        ));

        EventBusService eventBus = new EventBusService();
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);

        ToolRegistry registry = new ToolRegistry(List.of(fakeInspect));
        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );
        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, new GitCheckpointService(),
                persistence, eventBus, approvalService, parser, objectMapper, props
        );

        AgentSession session = new AgentSession("vis1", "Visual", workspace.toString());
        session.setModel("coder-model");
        session.setPlannerModel("planner-model");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        goalOrchestrator.runGoal(session, "Crie e revise a UI");

        assertThat(session.getGoalState().isCompleted()).isTrue();
        // Request 0: architect, Request 1-2: worker-m1, Request 3: reviewer-final
        LlmRequest reviewerRequest = stubLlm.capturedRequests.get(3);
        assertThat(reviewerRequest.getModel()).isEqualTo("planner-model");
        assertThat(reviewerRequest.getMessages().get(1).getImages()).containsExactly(fakeShot);
    }

    @Test
    void routesQaActorToReviewerModelAndLowTemperature(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("qa-proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setMaxReviewRounds(1);
        props.getGoal().setReviewOnlyAtEnd(false);
        props.getGoal().setAutoGitCheckpoints(false);
        props.getGoal().setAutoApproveInGoalMode(true);
        props.getLlm().setTemperature(0.85);
        props.getLlm().setReviewerTemperature(0.2);

        String architectJson = """
                ```json
                {
                  "milestones": [
                    {
                      "title": "Marco QA",
                      "objective": "Criar app.txt",
                      "acceptanceCriteria": "app.txt existe",
                      "verificationCommand": "echo ok"
                    }
                  ]
                }
                ```
                """;

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse(architectJson),                                 // 0: architect (Orq)
                textResponse("Marco concluído."),                            // 1: worker-m1 (Dev)
                textResponse("VERDICT: APPROVED\nRevisão QA ok."),           // 2: reviewer-m1 (QA)
                textResponse("VERDICT: APPROVED\nAvaliação global ok.")      // 3: reviewer-final (Orq)
        ));

        EventBusService eventBus = new EventBusService();
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);

        ToolRegistry registry = new ToolRegistry(List.of(new RunCommandTool(props)));
        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );
        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, new GitCheckpointService(),
                persistence, eventBus, approvalService, parser, objectMapper, props
        );

        AgentSession session = new AgentSession("qa1", "QA Actor", workspace.toString());
        session.setPlannerModel("qwen3.5:35b");
        session.setReviewerModel("__worker__");
        session.setModel("qwen3-coder:30b");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        goalOrchestrator.runGoal(session, "Testar 3 atores");

        assertThat(session.getGoalState().isCompleted()).isTrue();
        assertThat(stubLlm.capturedRequests).hasSize(4);
        assertThat(stubLlm.capturedRequests.get(0).getModel()).isEqualTo("qwen3.5:35b");
        assertThat(stubLlm.capturedRequests.get(1).getModel()).isEqualTo("qwen3-coder:30b");
        assertThat(stubLlm.capturedRequests.get(1).getTemperature()).isEqualTo(0.85);
        assertThat(stubLlm.capturedRequests.get(2).getModel()).isEqualTo("qwen3-coder:30b");
        assertThat(stubLlm.capturedRequests.get(2).getTemperature()).isEqualTo(0.2);
        assertThat(stubLlm.capturedRequests.get(3).getModel()).isEqualTo("qwen3.5:35b");
        assertThat(session.getOrchestratorInferences()).isEqualTo(2);
        assertThat(session.getReviewerInferences()).isEqualTo(1);
        assertThat(session.getCoderInferences()).isEqualTo(1);
    }

    @Test
    void finalOrchestratorReviewCanOpenNewMilestonesAndReenterLoop(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("final-replan-proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setMaxReviewRounds(1);
        props.getGoal().setMaxFinalReplanCycles(1);
        props.getGoal().setReviewOnlyAtEnd(true);
        props.getGoal().setAutoGitCheckpoints(false);
        props.getGoal().setAutoApproveInGoalMode(true);

        String architectJson = """
                ```json
                {
                  "milestones": [
                    {
                      "title": "Base",
                      "objective": "Criar base",
                      "acceptanceCriteria": "Base ok",
                      "verificationCommand": "echo ok"
                    }
                  ]
                }
                ```
                """;
        String finalReplanResponse = """
                VERDICT: NEW_MILESTONES
                Faltou a camada de documentação final.
                ```json
                {
                  "replanReason": "Faltou documentação",
                  "newMilestones": [
                    {
                      "title": "Documentação final",
                      "objective": "Criar README completo",
                      "acceptanceCriteria": "README ok",
                      "verificationCommand": "echo ok"
                    }
                  ]
                }
                ```
                """;

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse(architectJson),           // 0: architect
                textResponse("Base pronta."),          // 1: worker-m1
                textResponse(finalReplanResponse),     // 2: reviewer-final (opens m2)
                textResponse("Documentação pronta."),  // 3: worker-m2
                textResponse("VERDICT: APPROVED")      // 4: reviewer-final (approves all)
        ));

        EventBusService eventBus = new EventBusService();
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);

        ToolRegistry registry = new ToolRegistry(List.of(new RunCommandTool(props)));
        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );
        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, new GitCheckpointService(),
                persistence, eventBus, approvalService, parser, objectMapper, props
        );

        AgentSession session = new AgentSession("fr1", "Final Replan", workspace.toString());
        session.setPlannerModel("qwen3.5:35b");
        session.setModel("qwen3-coder:30b");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        goalOrchestrator.runGoal(session, "Construir projeto completo");

        assertThat(session.getGoalState().isCompleted()).isTrue();
        assertThat(session.getGoalState().getMilestones()).hasSize(2);
        assertThat(session.getGoalState().getMilestones().get(1).getTitle()).isEqualTo("Documentação final");
        assertThat(session.getOrchestratorInferences()).isEqualTo(3); // architect + 2x reviewer-final
        assertThat(session.getCoderInferences()).isEqualTo(2); // worker-m1 + worker-m2
        assertThat(eventBus.getHistory("fr1"))
                .extracting(AgentEvent::getType)
                .contains("goal_replanned");
    }

    @Test
    void finalReviewReceivesConsolidatedGitDiffFromGoalBaseline(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("diff-proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setMaxReviewRounds(1);
        props.getGoal().setReviewOnlyAtEnd(true);
        props.getGoal().setAutoGitCheckpoints(true);
        props.getGoal().setAutoApproveInGoalMode(true);

        String architectJson = """
                ```json
                {
                  "milestones": [
                    {
                      "title": "Criar hello",
                      "objective": "Criar hello.txt",
                      "acceptanceCriteria": "hello.txt existe",
                      "verificationCommand": "echo ok"
                    }
                  ]
                }
                ```
                """;

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse(architectJson),                                                           // 0: architect
                toolResponse("w1", "write_file", "{\"path\":\"hello.txt\",\"content\":\"conteudo-diff-teste\"}"), // 1: worker
                toolResponse("w2", "run_command", "{\"command\":\"echo ok\"}"),                        // 2: worker verify
                textResponse("Marco concluído com hello.txt."),                                        // 3: worker done
                textResponse("VERDICT: APPROVED\nDiff conferido.")                                     // 4: reviewer-final
        ));

        EventBusService eventBus = new EventBusService();
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        WorkspaceGuard guard = new WorkspaceGuard();
        UnifiedDiffGenerator diffGen = new UnifiedDiffGenerator();
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);

        ToolRegistry registry = new ToolRegistry(List.of(
                new WriteFileTool(guard, diffGen),
                new RunCommandTool(props)
        ));
        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );
        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, new GitCheckpointService(),
                persistence, eventBus, approvalService, parser, objectMapper, props
        );

        AgentSession session = new AgentSession("diff1", "Diff Baseline", workspace.toString());
        session.setPlannerModel("qwen3.5:35b");
        session.setModel("qwen3-coder:30b");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        goalOrchestrator.runGoal(session, "Criar hello.txt");

        assertThat(session.getGoalState().isCompleted()).isTrue();
        assertThat(session.getGoalState().getBaselineCommitHash()).isNotBlank();
        String finalReviewPrompt = stubLlm.capturedRequests.get(4).getMessages().get(1).getContent();
        assertThat(finalReviewPrompt)
                .contains("hello.txt")
                .contains("conteudo-diff-teste")
                .doesNotContain("(sem alterações pendentes)");
    }

    @Test
    void finalReviewRevalidatesAfterPolishWhenMaxReviewRoundsIsTwo(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("revalidate-proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setMaxReviewRounds(2);
        props.getGoal().setReviewOnlyAtEnd(true);
        props.getGoal().setAutoGitCheckpoints(false);
        props.getGoal().setAutoApproveInGoalMode(true);

        String architectJson = """
                ```json
                {
                  "milestones": [
                    {
                      "title": "Marco único",
                      "objective": "Implementar feature",
                      "acceptanceCriteria": "ok",
                      "verificationCommand": "echo ok"
                    }
                  ]
                }
                ```
                """;

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse(architectJson),                                    // 0: architect
                textResponse("Marco 1 pronto."),                                // 1: worker-m1
                textResponse("VERDICT: CHANGES_REQUESTED\n- Ajustar detalhe."), // 2: reviewer-final
                textResponse("Ajuste aplicado."),                               // 3: polish-final
                textResponse("VERDICT: APPROVED\nRevalidado com sucesso.")      // 4: reviewer-final-r2
        ));

        EventBusService eventBus = new EventBusService();
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);

        ToolRegistry registry = new ToolRegistry(List.of(new RunCommandTool(props)));
        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );
        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, new GitCheckpointService(),
                persistence, eventBus, approvalService, parser, objectMapper, props
        );

        AgentSession session = new AgentSession("rev2", "Final Revalidate", workspace.toString());
        session.setPlannerModel("planner-model");
        session.setModel("coder-model");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        goalOrchestrator.runGoal(session, "Teste revalidação final");

        assertThat(session.getGoalState().isCompleted()).isTrue();
        assertThat(session.getOrchestratorInferences()).isEqualTo(3); // architect + reviewer-final + reviewer-final-r2
        assertThat(session.getCoderInferences()).isEqualTo(2); // worker-m1 + polish-final
        assertThat(session.getReviewerInferences()).isEqualTo(0);
        assertThat(eventBus.getHistory("rev2"))
                .filteredOn(ev -> "assistant_done".equals(ev.getType()))
                .extracting(AgentEvent::getAgentName)
                .contains("reviewer-final", "polish-final", "reviewer-final-r2");
    }

    @Test
    void orchestratorRescuesFailedMilestoneEvenInReviewOnlyAtEndMode(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("end-rescue-proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setMaxAttemptsPerMilestone(2);
        props.getGoal().setMaxReviewRounds(1);
        props.getGoal().setReviewOnlyAtEnd(true);
        props.getGoal().setAutoGitCheckpoints(false);
        props.getGoal().setAutoApproveInGoalMode(true);
        props.getAgent().setMaxConsecutiveErrors(1);

        String architectJson = """
                ```json
                {
                  "milestones": [
                    {
                      "title": "Marco com falha inicial",
                      "objective": "Ler arquivo",
                      "acceptanceCriteria": "Funcionar sem erro",
                      "verificationCommand": "echo ok"
                    }
                  ]
                }
                ```
                """;

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse(architectJson),                                         // 0: architect
                toolResponse("f1", "read_file", "{\"path\":\"missing.txt\"}"),       // 1: fail 1
                toolResponse("f2", "read_file", "{\"path\":\"missing.txt\"}"),       // 2: fail 2 -> circuit breaker
                textResponse("Diagnóstico: arquivo missing.txt não existe ainda."),  // 3: orchestrator-rescue-m1
                textResponse("Marco concluído após resgate."),                       // 4: worker retry
                textResponse("VERDICT: APPROVED\nTudo certo.")                       // 5: reviewer-final
        ));

        EventBusService eventBus = new EventBusService();
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        WorkspaceGuard guard = new WorkspaceGuard();
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);

        ToolRegistry registry = new ToolRegistry(List.of(
                new ReadFileTool(guard, props),
                new RunCommandTool(props)
        ));
        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );
        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, new GitCheckpointService(),
                persistence, eventBus, approvalService, parser, objectMapper, props
        );

        AgentSession session = new AgentSession("endres1", "End Rescue Test", workspace.toString());
        session.setModel("coder-model");
        session.setPlannerModel("planner-model");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        goalOrchestrator.runGoal(session, "Teste resgate no modo só início e fim");

        assertThat(session.getGoalState().isCompleted()).isTrue();
        assertThat(session.getOrchestratorInferences()).isEqualTo(3); // architect + orchestrator-rescue-m1 + reviewer-final
        assertThat(session.getReviewerInferences()).isEqualTo(0);
        assertThat(stubLlm.capturedRequests.get(3).getModel()).isEqualTo("planner-model");
        String retryUserPrompt = stubLlm.capturedRequests.get(4).getMessages().get(1).getContent();
        assertThat(retryUserPrompt).contains("ORIENTAÇÃO DO QA / TECH LEAD").contains("missing.txt");
        assertThat(eventBus.getHistory("endres1"))
                .filteredOn(ev -> "assistant_done".equals(ev.getType()))
                .extracting(AgentEvent::getAgentName)
                .contains("orchestrator-rescue-m1");
    }

    @Test
    void architectClarificationTimeoutUsesRecommendedOptionAndProceedsToPlan(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("clarify-proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setReviewOnlyAtEnd(true);
        props.getGoal().setMaxReviewRounds(1);
        props.getGoal().setAutoGitCheckpoints(false);
        props.getGoal().setAutoApproveInGoalMode(true);
        props.getGoal().setEnablePrePlanClarification(true);
        props.getGoal().setUserInteractionTimeoutSeconds(1);

        String clarificationJson = """
                {
                  "needsClarification": true,
                  "context": "Não foi especificada a interface.",
                  "question": "Qual interface prefere?",
                  "recommendationReason": "Web é mais visual.",
                  "options": [
                    { "id": "web", "label": "Interface Web moderna", "impact": "Mais interativa", "recommended": true },
                    { "id": "cli", "label": "Apenas CLI", "impact": "Mais simples", "recommended": false }
                  ]
                }
                """;
        String planJson = """
                {
                  "uiSpec": "Tema escuro moderno centralizado",
                  "milestones": [
                    {
                      "title": "Criar app web",
                      "objective": "Implementar UI web",
                      "acceptanceCriteria": "Funciona",
                      "verificationCommand": "echo ok"
                    }
                  ]
                }
                """;

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse(clarificationJson),    // 0: architect asks clarification
                textResponse(planJson),             // 1: architect creates plan with decision
                textResponse("App web criado."),    // 2: worker-m1
                textResponse("VERDICT: APPROVED")   // 3: reviewer-final
        ));

        EventBusService eventBus = new EventBusService();
        UserInteractionService interactionService = new UserInteractionService(eventBus);
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);

        ToolRegistry registry = new ToolRegistry(List.of(new RunCommandTool(props)));
        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );
        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, new GitCheckpointService(),
                persistence, eventBus, approvalService, parser, objectMapper, props,
                new com.devbuddy.workspace.BackgroundProcessManager(), interactionService
        );

        AgentSession session = new AgentSession("clar1", "Clarify Test", workspace.toString());
        session.setPlannerModel("planner-model");
        session.setModel("coder-model");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        goalOrchestrator.runGoal(session, "Crie um app de tarefas");

        assertThat(session.getGoalState().isCompleted()).isTrue();
        assertThat(session.getGoalState().getUiSpec()).isEqualTo("Tema escuro moderno centralizado");
        assertThat(session.getGoalState().getUserDecisions()).hasSize(1);
        UserDecision decision = session.getGoalState().getUserDecisions().getFirst();
        assertThat(decision.getStage()).isEqualTo("clarification");
        assertThat(decision.isTimedOut()).isTrue();
        assertThat(decision.getSelectedOptionId()).isEqualTo("web");
        assertThat(stubLlm.capturedRequests.get(1).getMessages().get(1).getContent())
                .contains("Interface Web moderna");
        assertThat(stubLlm.capturedRequests.get(2).getMessages().get(1).getContent())
                .contains("Tema escuro moderno centralizado")
                .contains("Interface Web moderna");
        assertThat(Files.exists(workspace.resolve(".devbuddy/decisions.md"))).isTrue();
    }

    @Test
    void designerUxProposesVisualImprovementsAndOrchestratorReplansWhenAccepted(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("design-proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setReviewOnlyAtEnd(true);
        props.getGoal().setMaxReviewRounds(1);
        props.getGoal().setMaxFinalReplanCycles(2);
        props.getGoal().setAutoGitCheckpoints(false);
        props.getGoal().setAutoApproveInGoalMode(true);
        props.getGoal().setEnableDesignerReview(true);
        props.getGoal().setUserInteractionTimeoutSeconds(15);

        String fakeShot = "data:image/jpeg;base64,/9j/4AAQSkZJRgABAQAAAQABAAD/";
        com.devbuddy.tool.AgentTool fakeInspect = new com.devbuddy.tool.AgentTool() {
            @Override public String getName() { return "inspect_web_page"; }
            @Override public String getDescription() { return "fake"; }
            @Override public java.util.Map<String, Object> getParametersSchema() { return java.util.Map.of("type", "object"); }
            @Override public boolean isReadOnly() { return true; }
            @Override public com.devbuddy.tool.ToolResult execute(tools.jackson.databind.JsonNode arguments, com.devbuddy.tool.ToolContext context) {
                return com.devbuddy.tool.ToolResult.okWithImages("layout ok", List.of(fakeShot));
            }
        };

        String architectJson = """
                ```json
                {
                  "milestones": [
                    {
                      "title": "UI v1",
                      "objective": "Criar e inspecionar UI",
                      "acceptanceCriteria": "ok",
                      "verificationCommand": "echo ok"
                    }
                  ]
                }
                ```
                """;
        String designerJson = """
                VERDICT: IMPROVEMENTS_PROPOSED
                - Aumentar contraste do botão principal.
                - Melhorar espaçamento entre cards.
                QUESTION: Deseja aplicar essas melhorias visuais?
                """;
        String visualPlanJson = """
                ```json
                {
                  "replanReason": "Melhorias visuais aprovadas pelo usuário",
                  "newMilestones": [
                    {
                      "title": "Polimento visual UX",
                      "objective": "Ajustar contraste e espaçamento",
                      "acceptanceCriteria": "Visual aprimorado",
                      "verificationCommand": "echo ok"
                    }
                  ]
                }
                ```
                """;

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse(architectJson),            // 0: architect
                toolResponse("i1", "inspect_web_page", "{}"), // 1: worker-m1 captures screenshot
                textResponse("UI v1 concluída."),       // 2: worker-m1 done
                textResponse("VERDICT: APPROVED"),      // 3: reviewer-final approves technical
                textResponse(designerJson),             // 4: designer-ux (gemma4:26b)
                textResponse(visualPlanJson),           // 5: architect-visual (Orq)
                textResponse("Polimento UX aplicado."), // 6: worker-m2
                textResponse("VERDICT: APPROVED")       // 7: reviewer-final round 2
        ));

        EventBusService eventBus = new EventBusService();
        UserInteractionService interactionService = new UserInteractionService(eventBus);
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);

        ToolRegistry registry = new ToolRegistry(List.of(fakeInspect));
        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );
        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, new GitCheckpointService(),
                persistence, eventBus, approvalService, parser, objectMapper, props,
                new com.devbuddy.workspace.BackgroundProcessManager(), interactionService
        );

        AgentSession session = new AgentSession("des1", "Design Flow", workspace.toString());
        session.setPlannerModel("devbuddy-orchestrator-128k:latest");
        session.setReviewerModel("gemma4:26b");
        session.setModel("devbuddy-coder-128k:latest");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        java.util.concurrent.CompletableFuture<Void> runFuture = java.util.concurrent.CompletableFuture.runAsync(() ->
                goalOrchestrator.runGoal(session, "Crie o app web"));

        String interactionId = null;
        for (int i = 0; i < 80; i++) {
            for (AgentEvent ev : eventBus.getHistory("des1")) {
                if ("interaction_required".equals(ev.getType()) && ev.getData() != null) {
                    interactionId = String.valueOf(ev.getData().get("interactionId"));
                    break;
                }
            }
            if (interactionId != null) break;
            Thread.sleep(25);
        }
        assertThat(interactionId).isNotNull();
        assertThat(interactionService.resolve("des1", interactionId, "apply", "")).isTrue();
        runFuture.get(5, java.util.concurrent.TimeUnit.SECONDS);

        assertThat(session.getGoalState().isCompleted()).isTrue();
        assertThat(session.getGoalState().isVisualReviewCompleted()).isTrue();
        assertThat(session.getGoalState().getMilestones())
                .extracting(Milestone::getTitle)
                .containsExactly("UI v1", "Polimento visual UX");
        assertThat(stubLlm.capturedRequests.get(4).getModel()).isEqualTo("gemma4:26b");
        assertThat(stubLlm.capturedRequests.get(5).getModel()).isEqualTo("devbuddy-orchestrator-128k:latest");
        assertThat(session.getReviewerInferences()).isEqualTo(1);
    }

    @Test
    void designerUxNonVisionModelFallbackNotifiesUser(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("novis-proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setReviewOnlyAtEnd(true);
        props.getGoal().setMaxReviewRounds(1);
        props.getGoal().setAutoGitCheckpoints(false);
        props.getGoal().setAutoApproveInGoalMode(true);
        props.getGoal().setEnableDesignerReview(true);
        props.getGoal().setUserInteractionTimeoutSeconds(1);

        String fakeShot = "data:image/jpeg;base64,/9j/4AAQSkZJRgABAQAAAQABAAD/";
        com.devbuddy.tool.AgentTool fakeInspect = new com.devbuddy.tool.AgentTool() {
            @Override public String getName() { return "inspect_web_page"; }
            @Override public String getDescription() { return "fake"; }
            @Override public java.util.Map<String, Object> getParametersSchema() { return java.util.Map.of("type", "object"); }
            @Override public boolean isReadOnly() { return true; }
            @Override public com.devbuddy.tool.ToolResult execute(tools.jackson.databind.JsonNode arguments, com.devbuddy.tool.ToolContext context) {
                return com.devbuddy.tool.ToolResult.okWithImages("layout ok", List.of(fakeShot));
            }
        };

        LlmResponse strippedDesignerResp = LlmResponse.builder()
                .content("VERDICT: VISUAL_CRITICAL\nNão consigo enxergar imagens.")
                .imagesStripped(true)
                .usage(TokenUsage.builder().promptTokens(20).completionTokens(10).totalTokens(30).build())
                .build();

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse("{\"milestones\":[{\"title\":\"UI\",\"objective\":\"Criar UI\",\"acceptanceCriteria\":\"ok\",\"verificationCommand\":\"echo ok\"}]}"),
                toolResponse("i1", "inspect_web_page", "{}"),
                textResponse("UI pronta."),
                textResponse("VERDICT: APPROVED"),
                strippedDesignerResp
        ));

        EventBusService eventBus = new EventBusService();
        UserInteractionService interactionService = new UserInteractionService(eventBus);
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);

        ToolRegistry registry = new ToolRegistry(List.of(fakeInspect));
        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );
        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, new GitCheckpointService(),
                persistence, eventBus, approvalService, parser, objectMapper, props,
                new com.devbuddy.workspace.BackgroundProcessManager(), interactionService
        );

        AgentSession session = new AgentSession("novis1", "No Vision", workspace.toString());
        session.setPlannerModel("planner-model");
        session.setReviewerModel("text-only-model");
        session.setModel("coder-model");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        goalOrchestrator.runGoal(session, "Crie UI");

        assertThat(session.getGoalState().isCompleted()).isTrue();
        assertThat(session.getGoalState().getUserDecisions()).hasSize(1);
        assertThat(session.getGoalState().getUserDecisions().getFirst().getSelectedOptionId()).isEqualTo("approve");
        assertThat(eventBus.getHistory("novis1"))
                .filteredOn(ev -> "interaction_required".equals(ev.getType()))
                .singleElement()
                .satisfies(ev -> assertThat(String.valueOf(ev.getData().get("context")))
                        .contains("não suporta imagens"));
    }

    @Test
    void existingProjectSignalsSurgicalMaintenanceModeToArchitect(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("existing-proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace.resolve("src/main/resources/static"));
        Files.createDirectories(skillsDir);
        Files.writeString(workspace.resolve("pom.xml"), "<project/>");
        Files.writeString(workspace.resolve("src/main/resources/static/index.html"), "<html></html>");

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setReviewOnlyAtEnd(true);
        props.getGoal().setMaxReviewRounds(1);
        props.getGoal().setAutoGitCheckpoints(false);
        props.getGoal().setAutoApproveInGoalMode(true);

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse("{\"milestones\":[{\"title\":\"Adicionar botão\",\"objective\":\"Editar index.html\",\"acceptanceCriteria\":\"ok\",\"verificationCommand\":\"echo ok\"}]}"),
                textResponse("Botão adicionado."),
                textResponse("VERDICT: APPROVED")
        ));

        EventBusService eventBus = new EventBusService();
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);

        ToolRegistry registry = new ToolRegistry(List.of(new RunCommandTool(props)));
        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );
        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, new GitCheckpointService(),
                persistence, eventBus, approvalService, parser, objectMapper, props
        );

        AgentSession session = new AgentSession("maint1", "Maintenance", workspace.toString());
        session.setPlannerModel("qwen3.5:35b");
        session.setModel("qwen3-coder:30b");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        goalOrchestrator.runGoal(session, "Adicione o botão de upload no index.html");

        assertThat(session.getGoalState().isCompleted()).isTrue();
        String architectUserPrompt = stubLlm.capturedRequests.get(0).getMessages().get(1).getContent();
        assertThat(architectUserPrompt)
                .contains("PROJETO EXISTENTE")
                .contains("requisitos e atividades cirúrgicas");
    }

    @Test
    void extractsAndInjectsArchitectureContractIntoWorkerAndFinalReviewer(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("contract-proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setReviewOnlyAtEnd(true);
        props.getGoal().setMaxReviewRounds(1);
        props.getGoal().setAutoGitCheckpoints(false);
        props.getGoal().setAutoApproveInGoalMode(true);

        String architectJson = """
                {
                  "architectureContract": "Arquivos: index.html, controller.html | WS: /ws/controller | REST: GET /api/pairing",
                  "milestones": [
                    {
                      "title": "Implementar base",
                      "objective": "Criar rotas do contrato",
                      "acceptanceCriteria": "ok",
                      "verificationCommand": "echo ok"
                    }
                  ]
                }
                """;

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse(architectJson),
                textResponse("Base implementada."),
                textResponse("VERDICT: APPROVED")
        ));

        EventBusService eventBus = new EventBusService();
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);

        ToolRegistry registry = new ToolRegistry(List.of(new RunCommandTool(props)));
        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );
        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, new GitCheckpointService(),
                persistence, eventBus, approvalService, parser, objectMapper, props
        );

        AgentSession session = new AgentSession("ctr1", "Contract Test", workspace.toString());
        session.setPlannerModel("qwen3.5:35b");
        session.setModel("qwen3-coder:30b");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        goalOrchestrator.runGoal(session, "Crie emulador TV com controle QR Code");

        assertThat(session.getGoalState().isCompleted()).isTrue();
        assertThat(session.getGoalState().getArchitectureContract())
                .contains("/ws/controller")
                .contains("/api/pairing");
        assertThat(stubLlm.capturedRequests.get(1).getMessages().get(1).getContent())
                .contains("CONTRATO ARQUITETURAL")
                .contains("/ws/controller");
        assertThat(stubLlm.capturedRequests.get(2).getMessages().get(1).getContent())
                .contains("CONTRATO ARQUITETURAL FIXO")
                .contains("/api/pairing");
    }

    @Test
    void intentRouterAnswersQuestionDirectlyWithoutCreatingGoal(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("q-proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setEnableIntentRouting(true);

        String routerJson = """
                {
                  "intent": "QUESTION",
                  "reason": "Pergunta conceitual sobre EmulatorJS",
                  "directAnswer": "Use uma tag `<div>` como container do `EJS_player`."
                }
                """;
        StubLlmClient stubLlm = new StubLlmClient(List.of(textResponse(routerJson)));

        EventBusService eventBus = new EventBusService();
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);
        ToolRegistry registry = new ToolRegistry(List.of(new RunCommandTool(props)));
        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );
        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, new GitCheckpointService(),
                persistence, eventBus, approvalService, parser, objectMapper, props
        );

        AgentSession session = new AgentSession("q1", "Question Test", workspace.toString());
        session.setPlannerModel("qwen3.5:35b");
        session.setModel("qwen3-coder:30b");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        goalOrchestrator.runGoal(session, "Como configuro o container do EmulatorJS?");

        assertThat(session.getGoalState()).isNull();
        assertThat(stubLlm.capturedRequests).hasSize(1);
        assertThat(stubLlm.capturedRequests.getFirst().getModel()).isEqualTo("qwen3.5:35b");
        assertThat(eventBus.getHistory("q1"))
                .extracting(AgentEvent::getType)
                .contains("intent_routed", "assistant_done");
        assertThat(eventBus.getHistory("q1"))
                .filteredOn(ev -> "assistant_done".equals(ev.getType()) && "router".equals(ev.getAgentName()))
                .anySatisfy(ev -> assertThat(String.valueOf(ev.getData().get("content"))).contains("EJS_player"));
    }

    @Test
    void intentRouterHandlesCourseCorrectionByUpdatingTargetPortAndResuming(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("corr-proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setEnableIntentRouting(true);
        props.getGoal().setEnableSpecApprovalGate(false);
        props.getGoal().setAutoGitCheckpoints(false);
        props.getGoal().setAutoApproveInGoalMode(true);
        props.getGoal().setMaxReviewRounds(1);

        String routerJson = """
                {
                  "intent": "CORRECTION",
                  "reason": "Usuário corrigiu a porta alvo para 8081",
                  "directAnswer": ""
                }
                """;
        String correctionJson = """
                Ajustando porta alvo para 8081.
                ```json
                {
                  "replanReason": "Mudança de porta de 8080 para 8081",
                  "targetPort": 8081,
                  "architectureUpdate": "Servidor alvo deve escutar na porta 8081",
                  "guidance": "Inicie e inspecione exclusivamente http://localhost:8081/"
                }
                ```
                """;
        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse(routerJson),
                textResponse(correctionJson),
                textResponse("Atividade concluída na porta 8081."),
                textResponse("VERDICT: APPROVED\nValidado na porta 8081.")
        ));

        EventBusService eventBus = new EventBusService();
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);
        ToolRegistry registry = new ToolRegistry(List.of(new RunCommandTool(props)));
        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );
        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, new GitCheckpointService(),
                persistence, eventBus, approvalService, parser, objectMapper, props
        );

        AgentSession session = new AgentSession("corr1", "Correction Test", workspace.toString());
        session.setPlannerModel("qwen3.5:35b");
        session.setModel("qwen3-coder:30b");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);
        session.setGoalState(GoalState.builder()
                .goalPrompt("Corrigir renderização do vídeo")
                .paused(true)
                .active(false)
                .completed(false)
                .targetPort(8080)
                .currentMilestoneIndex(0)
                .requirements(List.of(RequirementSpec.builder()
                        .id("REQ-01")
                        .title("Renderizar vídeo")
                        .description("Canvas renderiza frames")
                        .acceptanceCriteria("Canvas ativo")
                        .status("in_progress")
                        .taskIds(List.of("T-01.1"))
                        .build()))
                .milestones(List.of(Milestone.builder()
                        .id("T-01.1")
                        .requirementId("REQ-01")
                        .requirementTitle("Renderizar vídeo")
                        .title("Ajustar container do canvas")
                        .objective("Corrigir div #game")
                        .acceptanceCriteria("Sem erro")
                        .verificationCommand("echo ok")
                        .status("in_progress")
                        .build()))
                .build());

        goalOrchestrator.runGoal(session, "PAREM DE TIRAR PRINT DA PORTA 8080! O APP É NA 8081");

        assertThat(session.getGoalState().isCompleted()).isTrue();
        assertThat(session.getGoalState().getTargetPort()).isEqualTo(8081);
        assertThat(Files.exists(workspace.resolve(".devbuddy/spec/architecture.md"))).isTrue();
        assertThat(Files.readString(workspace.resolve(".devbuddy/spec/architecture.md"))).contains("8081");
        String workerPrompt = stubLlm.capturedRequests.get(2).getMessages().get(1).getContent();
        assertThat(workerPrompt)
                .startsWith("[CORREÇÃO PRIORITÁRIA DO USUÁRIO / TECH LEAD]")
                .contains("http://localhost:8081/");
    }

    @Test
    void specDrivenFlowWritesArtifactsApprovalGateAndRunsBatchedRequirementQa(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("spec-proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setEnableIntentRouting(true);
        props.getGoal().setEnableSpecApprovalGate(true);
        props.getGoal().setStrictArchitectJson(true);
        props.getGoal().setUserInteractionTimeoutSeconds(1);
        props.getGoal().setMaxReviewRounds(1);
        props.getGoal().setAutoGitCheckpoints(false);
        props.getGoal().setAutoApproveInGoalMode(true);

        String routerJson = """
                { "intent": "PROJECT_OR_FEATURE", "reason": "Feature completa com UI", "directAnswer": "" }
                """;
        String architectJson = """
                {
                  "targetPort": 8081,
                  "uiSpec": "Tema escuro limpo",
                  "architectureContract": "index.html, js/app.js | porta 8081",
                  "architectureDoc": "# Arquitetura\\n\\n```mermaid\\nflowchart LR\\n  UI --> Core\\n```",
                  "wireframeDoc": "# Wireframe\\n\\n```text\\n+------+\\n| Game |\\n+------+\\n```",
                  "requirements": [
                    {
                      "id": "REQ-01",
                      "title": "Renderização de Vídeo",
                      "description": "Exibir canvas ativo do emulador",
                      "acceptanceCriteria": "Canvas renderiza sem erros",
                      "tasks": [
                        {
                          "id": "T-01.1",
                          "title": "Ajustar container HTML",
                          "objective": "Usar div #game",
                          "technicalSpec": "Editar index.html",
                          "targetFiles": ["index.html"],
                          "acceptanceCriteria": "div #game presente",
                          "verificationCommand": "echo ok"
                        },
                        {
                          "id": "T-01.2",
                          "title": "Inicializar EmulatorJS",
                          "objective": "Apontar EJS_player para #game",
                          "technicalSpec": "Editar js/app.js",
                          "targetFiles": ["js/app.js"],
                          "acceptanceCriteria": "EJS_player correto",
                          "verificationCommand": "echo ok"
                        }
                      ]
                    }
                  ]
                }
                """;

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse(routerJson),                           // 0: router
                textResponse(architectJson),                        // 1: architect
                textResponse("T-01.1 concluída."),                  // 2: worker-t-01.1 (Coder)
                textResponse("T-01.2 concluída."),                  // 3: worker-t-01.2 (Coder, no QA between tasks!)
                textResponse("VERDICT: APPROVED\nREQ-01 sólido.")   // 4: reviewer-req-req-01 (Orq)
        ));

        EventBusService eventBus = new EventBusService();
        UserInteractionService interactionService = new UserInteractionService(eventBus);
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);
        ToolRegistry registry = new ToolRegistry(List.of(new RunCommandTool(props)));
        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );
        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, new GitCheckpointService(),
                persistence, eventBus, approvalService, parser, objectMapper, props,
                new com.devbuddy.workspace.BackgroundProcessManager(), interactionService
        );

        AgentSession session = new AgentSession("spec1", "Spec Driven", workspace.toString());
        session.setPlannerModel("qwen3.5:35b");
        session.setModel("qwen3-coder:30b");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        goalOrchestrator.runGoal(session, "Corrigir vídeo do emulador e melhorar layout");

        assertThat(session.getGoalState().isCompleted()).isTrue();
        assertThat(session.getGoalState().isSpecApproved()).isTrue();
        assertThat(session.getGoalState().getTargetPort()).isEqualTo(8081);
        assertThat(Files.exists(workspace.resolve(".devbuddy/spec/architecture.md"))).isTrue();
        assertThat(Files.exists(workspace.resolve(".devbuddy/spec/wireframe.md"))).isTrue();
        assertThat(Files.exists(workspace.resolve(".devbuddy/spec/requirements.md"))).isTrue();
        assertThat(Files.exists(workspace.resolve(".devbuddy/spec/spec.json"))).isTrue();

        assertThat(stubLlm.capturedRequests).hasSize(5);
        assertThat(stubLlm.capturedRequests.get(0).getModel()).isEqualTo("qwen3.5:35b"); // router
        assertThat(stubLlm.capturedRequests.get(1).getModel()).isEqualTo("qwen3.5:35b"); // architect
        assertThat(stubLlm.capturedRequests.get(2).getModel()).isEqualTo("qwen3-coder:30b"); // T-01.1
        assertThat(stubLlm.capturedRequests.get(3).getModel()).isEqualTo("qwen3-coder:30b"); // T-01.2
        assertThat(stubLlm.capturedRequests.get(4).getModel()).isEqualTo("qwen3.5:35b"); // QA REQ-01
        assertThat(stubLlm.capturedRequests.get(2).getMessages().get(1).getContent())
                .contains("REQ-01").contains("T-01.1").contains("index.html").contains("8081");
        assertThat(session.getGoalState().getUserDecisions())
                .anySatisfy(d -> {
                    assertThat(d.getStage()).isEqualTo("spec_approval");
                    assertThat(d.isTimedOut()).isTrue();
                    assertThat(d.getSelectedOptionId()).isEqualTo("approve");
                });
        assertThat(session.getGoalState().getRequirements().getFirst().getStatus()).isEqualTo("done");
    }

    @Test
    void specApprovalGateRevisesSpecWhenUserProvidesFeedback(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("revise-proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setEnableIntentRouting(false);
        props.getGoal().setEnableSpecApprovalGate(true);
        props.getGoal().setStrictArchitectJson(true);
        props.getGoal().setUserInteractionTimeoutSeconds(15);
        props.getGoal().setMaxReviewRounds(1);
        props.getGoal().setAutoGitCheckpoints(false);
        props.getGoal().setAutoApproveInGoalMode(true);

        String v1Json = """
                {
                  "targetPort": 8081,
                  "architectureDoc": "# Arch v1",
                  "requirements": [
                    {
                      "id": "REQ-01",
                      "title": "Versão inicial",
                      "description": "v1",
                      "acceptanceCriteria": "ok",
                      "tasks": [{ "id": "T-01.1", "title": "Tarefa v1", "objective": "v1", "targetFiles": ["a.txt"], "verificationCommand": "echo ok" }]
                    }
                  ]
                }
                """;
        String v2Json = """
                {
                  "targetPort": 8082,
                  "architectureDoc": "# Arch v2 (porta 8082)",
                  "requirements": [
                    {
                      "id": "REQ-01",
                      "title": "Versão revisada",
                      "description": "v2",
                      "acceptanceCriteria": "ok",
                      "tasks": [{ "id": "T-01.1", "title": "Tarefa v2", "objective": "v2", "targetFiles": ["b.txt"], "verificationCommand": "echo ok" }]
                    }
                  ]
                }
                """;

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse(v1Json),
                textResponse(v2Json),
                textResponse("Tarefa v2 concluída."),
                textResponse("VERDICT: APPROVED")
        ));

        EventBusService eventBus = new EventBusService();
        UserInteractionService interactionService = new UserInteractionService(eventBus);
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);
        ToolRegistry registry = new ToolRegistry(List.of(new RunCommandTool(props)));
        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );
        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, new GitCheckpointService(),
                persistence, eventBus, approvalService, parser, objectMapper, props,
                new com.devbuddy.workspace.BackgroundProcessManager(), interactionService
        );

        AgentSession session = new AgentSession("revspec1", "Revise Spec", workspace.toString());
        session.setPlannerModel("qwen3.5:35b");
        session.setModel("qwen3-coder:30b");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        java.util.concurrent.CompletableFuture<Void> runFuture = java.util.concurrent.CompletableFuture.runAsync(() ->
                goalOrchestrator.runGoal(session, "Construir app"));

        // First gate: request revision with custom feedback
        String firstId = awaitLatestInteractionId(eventBus, "revspec1", null);
        assertThat(interactionService.resolve("revspec1", firstId, "revise", "Use porta 8082 e arquivo b.txt")).isTrue();

        // Second gate: approve revised spec
        String secondId = awaitLatestInteractionId(eventBus, "revspec1", firstId);
        assertThat(interactionService.resolve("revspec1", secondId, "approve", "")).isTrue();

        runFuture.get(5, java.util.concurrent.TimeUnit.SECONDS);

        assertThat(session.getGoalState().isCompleted()).isTrue();
        assertThat(session.getGoalState().getTargetPort()).isEqualTo(8082);
        assertThat(session.getGoalState().getRequirements().getFirst().getTitle()).isEqualTo("Versão revisada");
        assertThat(Files.readString(workspace.resolve(".devbuddy/spec/architecture.md"))).contains("8082");
    }

    @Test
    void strictArchitectJsonRetriesOnceAndFailsVisiblyInsteadOfGenericFallback(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("bad-arch-proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setEnableIntentRouting(false);
        props.getGoal().setStrictArchitectJson(true);
        props.getGoal().setAutoGitCheckpoints(false);

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse("Aqui vai uma explicação em texto sem JSON válido."),
                textResponse("Ainda sem JSON válido na segunda tentativa.")
        ));

        EventBusService eventBus = new EventBusService();
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);
        ToolRegistry registry = new ToolRegistry(List.of(new RunCommandTool(props)));
        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );
        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, new GitCheckpointService(),
                persistence, eventBus, approvalService, parser, objectMapper, props
        );

        AgentSession session = new AgentSession("badarch1", "Bad Architect", workspace.toString());
        session.setPlannerModel("qwen3.5:35b");
        session.setModel("qwen3-coder:30b");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        goalOrchestrator.runGoal(session, "Conserte o bug");

        assertThat(stubLlm.capturedRequests).hasSize(2);
        assertThat(session.getGoalState().getMilestones()).isEmpty();
        assertThat(session.getGoalState().isPaused()).isTrue();
        assertThat(session.getGoalState().isCompleted()).isFalse();
        assertThat(eventBus.getHistory("badarch1"))
                .extracting(AgentEvent::getType)
                .contains("run_error");
    }

    @Test
    void multiStageSpecRunsPoArchitectAndTechLeadInSeparateContextsForNewProject(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("gym-app");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setEnableIntentRouting(true);
        props.getGoal().setEnableMultiStageSpec(true);
        props.getGoal().setEnableGlobalFinalReview(true);
        props.getGoal().setEnableSpecApprovalGate(true);
        props.getGoal().setStrictArchitectJson(true);
        props.getGoal().setUserInteractionTimeoutSeconds(1);
        props.getGoal().setMaxReviewRounds(1);
        props.getGoal().setAutoGitCheckpoints(false);
        props.getGoal().setAutoApproveInGoalMode(true);
        props.getLlm().setTemperature(0.85);
        props.getLlm().setReviewerTemperature(0.2);

        String routerJson = """
                { "intent": "NEW_PROJECT", "reason": "Projeto novo do zero", "directAnswer": "" }
                """;
        String poMd = "# Visão de Produto\n\nApp para gestão de academias com alunos e check-in.";
        String archAndWfMd = """
                # Arquitetura

                ```mermaid
                flowchart LR
                  UI --> API
                ```
                Porta alvo: 8081

                ===WIREFRAME===

                # Wireframe & Direção Visual

                ```text
                +------------------+
                | Dashboard Gym    |
                +------------------+
                ```
                """;
        String techLeadJson = """
                {
                  "targetPort": 8081,
                  "uiSpec": "Dashboard escuro limpo",
                  "architectureContract": "index.html, app.js, porta 8081",
                  "requirements": [
                    {
                      "id": "REQ-01",
                      "title": "Cadastro de Alunos",
                      "description": "Criar e listar alunos",
                      "acceptanceCriteria": "Lista funcional",
                      "tasks": [
                        {
                          "id": "T-01.1",
                          "title": "Criar estrutura inicial",
                          "objective": "Criar index.html",
                          "technicalSpec": "Adicionar formulário de aluno",
                          "targetFiles": ["index.html"],
                          "acceptanceCriteria": "Formulário visível",
                          "verificationCommand": "echo ok"
                        }
                      ]
                    }
                  ]
                }
                """;

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse(routerJson),                           // 0: router
                textResponse(poMd),                                 // 1: product-owner (pure MD)
                textResponse(archAndWfMd),                          // 2: architect-design (pure MD + ===WIREFRAME===)
                textResponse(techLeadJson),                         // 3: tech-lead-planner (lean JSON, temp 0.2)
                textResponse("T-01.1 concluída."),                  // 4: worker-t-01.1 (Coder)
                textResponse("VERDICT: APPROVED\nREQ-01 ok."),      // 5: reviewer-req-req-01 (QA)
                textResponse("VERDICT: APPROVED\nIntegração ok.")   // 6: reviewer-final (Global)
        ));

        EventBusService eventBus = new EventBusService();
        UserInteractionService interactionService = new UserInteractionService(eventBus);
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);
        ToolRegistry registry = new ToolRegistry(List.of(new RunCommandTool(props)));
        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );
        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, new GitCheckpointService(),
                persistence, eventBus, approvalService, parser, objectMapper, props,
                new com.devbuddy.workspace.BackgroundProcessManager(), interactionService
        );

        AgentSession session = new AgentSession("ms1", "Multi Stage New Project", workspace.toString());
        session.setPlannerModel("qwen3.5:35b");
        session.setModel("qwen3-coder:30b");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        goalOrchestrator.runGoal(session, "Crie um sistema para gerenciamento de academias");

        assertThat(session.getGoalState().isCompleted()).isTrue();
        assertThat(session.getGoalState().isSpecApproved()).isTrue();
        assertThat(Files.readString(workspace.resolve(".devbuddy/spec/product.md"))).contains("gestão de academias");
        assertThat(Files.readString(workspace.resolve(".devbuddy/spec/architecture.md"))).contains("mermaid");
        assertThat(Files.readString(workspace.resolve(".devbuddy/spec/wireframe.md"))).contains("Dashboard Gym");
        assertThat(Files.exists(workspace.resolve(".devbuddy/spec/requirements.md"))).isTrue();
        assertThat(stubLlm.capturedRequests).hasSize(7);
        assertThat(stubLlm.capturedRequests.get(1).getModel()).isEqualTo("qwen3.5:35b"); // PO
        assertThat(stubLlm.capturedRequests.get(2).getModel()).isEqualTo("qwen3.5:35b"); // Architect
        assertThat(stubLlm.capturedRequests.get(2).getMessages().get(1).getContent()).contains("gestão de academias");
        assertThat(stubLlm.capturedRequests.get(3).getModel()).isEqualTo("qwen3.5:35b"); // Tech Lead
        assertThat(stubLlm.capturedRequests.get(3).getTemperature()).isEqualTo(0.2);
        assertThat(stubLlm.capturedRequests.get(4).getModel()).isEqualTo("qwen3-coder:30b"); // Coder
        assertThat(stubLlm.capturedRequests.get(5).getModel()).isEqualTo("qwen3.5:35b"); // QA REQ-01
        assertThat(stubLlm.capturedRequests.get(6).getModel()).isEqualTo("qwen3.5:35b"); // Global reviewer-final
        assertThat(eventBus.getHistory("ms1"))
                .filteredOn(ev -> "assistant_done".equals(ev.getType()))
                .extracting(AgentEvent::getAgentName)
                .contains("product-owner", "architect-design", "tech-lead-planner", "worker-t-01.1", "reviewer-req-req-01", "reviewer-final");
    }

    @Test
    void multiStageSpecSkipsPoForExistingProjectBugfix(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("existing-bugfix");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);
        Files.writeString(workspace.resolve("pom.xml"), "<project/>");

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setEnableIntentRouting(true);
        props.getGoal().setEnableMultiStageSpec(true);
        props.getGoal().setEnableGlobalFinalReview(false);
        props.getGoal().setEnableSpecApprovalGate(false);
        props.getGoal().setStrictArchitectJson(true);
        props.getGoal().setMaxReviewRounds(1);
        props.getGoal().setAutoGitCheckpoints(false);
        props.getGoal().setAutoApproveInGoalMode(true);

        String routerJson = """
                { "intent": "FEATURE_OR_BUGFIX", "reason": "Bug em projeto existente", "directAnswer": "" }
                """;
        String archMd = "# Arquitetura\n\nCorreção pontual do canvas na porta 8081.";
        String techLeadJson = """
                {
                  "targetPort": 8081,
                  "architectureContract": "index.html | porta 8081",
                  "requirements": [
                    {
                      "id": "REQ-01",
                      "title": "Corrigir vídeo",
                      "description": "Corrigir canvas",
                      "acceptanceCriteria": "Vídeo visível",
                      "tasks": [
                        {
                          "id": "T-01.1",
                          "title": "Ajustar div #game",
                          "objective": "Corrigir seletor",
                          "targetFiles": ["index.html"],
                          "verificationCommand": "echo ok"
                        }
                      ]
                    }
                  ]
                }
                """;

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse(routerJson),
                textResponse(archMd),
                textResponse(techLeadJson),
                textResponse("Corrigido."),
                textResponse("VERDICT: APPROVED")
        ));

        EventBusService eventBus = new EventBusService();
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);
        ToolRegistry registry = new ToolRegistry(List.of(new RunCommandTool(props)));
        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );
        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, new GitCheckpointService(),
                persistence, eventBus, approvalService, parser, objectMapper, props
        );

        AgentSession session = new AgentSession("bug1", "Bugfix No PO", workspace.toString());
        session.setPlannerModel("qwen3.5:35b");
        session.setModel("qwen3-coder:30b");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        goalOrchestrator.runGoal(session, "O vídeo do emulador não aparece");

        assertThat(session.getGoalState().isCompleted()).isTrue();
        assertThat(Files.exists(workspace.resolve(".devbuddy/spec/product.md"))).isFalse();
        assertThat(Files.exists(workspace.resolve(".devbuddy/spec/architecture.md"))).isTrue();
        assertThat(eventBus.getHistory("bug1"))
                .filteredOn(ev -> "assistant_done".equals(ev.getType()))
                .extracting(AgentEvent::getAgentName)
                .doesNotContain("product-owner")
                .contains("architect-design", "tech-lead-planner", "worker-t-01.1", "reviewer-req-req-01");
    }

    @Test
    void globalFinalReviewInSpecDrivenModeCanOpenCorrectiveRequirementAndComplete(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("global-fix-proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setEnableIntentRouting(false);
        props.getGoal().setEnableMultiStageSpec(false);
        props.getGoal().setEnableGlobalFinalReview(true);
        props.getGoal().setMaxFinalReplanCycles(1);
        props.getGoal().setMaxReviewRounds(1);
        props.getGoal().setAutoGitCheckpoints(false);
        props.getGoal().setAutoApproveInGoalMode(true);

        String architectJson = """
                {
                  "targetPort": 8081,
                  "requirements": [
                    {
                      "id": "REQ-01",
                      "title": "Dashboard base",
                      "description": "Criar dashboard",
                      "acceptanceCriteria": "Dashboard renderiza",
                      "tasks": [
                        { "id": "T-01.1", "title": "Implementar dashboard", "objective": "Criar UI", "targetFiles": ["index.html"], "verificationCommand": "echo ok" }
                      ]
                    }
                  ]
                }
                """;
        String globalReplan = """
                VERDICT: NEW_MILESTONES
                Faltou conectar a rota de autenticação ao dashboard.
                ```json
                {
                  "replanReason": "Conectar auth ao dashboard",
                  "newMilestones": [
                    {
                      "title": "Ligar redirect de login ao dashboard",
                      "objective": "Corrigir integração auth -> dashboard",
                      "acceptanceCriteria": "Usuário logado acessa dashboard",
                      "verificationCommand": "echo ok"
                    }
                  ]
                }
                ```
                """;

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse(architectJson),                // 0: architect
                textResponse("Dashboard pronto."),          // 1: worker-t-01.1
                textResponse("VERDICT: APPROVED"),          // 2: reviewer-req-req-01
                textResponse(globalReplan),                 // 3: reviewer-final opens REQ-FIX-1
                textResponse("Integração corrigida."),      // 4: worker-t-fix-1.1
                textResponse("VERDICT: APPROVED"),          // 5: reviewer-req-req-fix-1
                textResponse("VERDICT: APPROVED")           // 6: reviewer-final final approval
        ));

        EventBusService eventBus = new EventBusService();
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);
        ToolRegistry registry = new ToolRegistry(List.of(new RunCommandTool(props)));
        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );
        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, new GitCheckpointService(),
                persistence, eventBus, approvalService, parser, objectMapper, props
        );

        AgentSession session = new AgentSession("gfix1", "Global Fix", workspace.toString());
        session.setPlannerModel("qwen3.5:35b");
        session.setModel("qwen3-coder:30b");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        goalOrchestrator.runGoal(session, "Criar dashboard autenticado");

        assertThat(session.getGoalState().isCompleted()).isTrue();
        assertThat(session.getGoalState().getRequirements())
                .extracting(RequirementSpec::getId)
                .containsExactly("REQ-01", "REQ-FIX-1");
        assertThat(session.getGoalState().getRequirements())
                .allSatisfy(r -> assertThat(r.getStatus()).isEqualTo("done"));
        assertThat(stubLlm.capturedRequests).hasSize(7);
        String finalReviewPrompt = stubLlm.capturedRequests.get(3).getMessages().get(1).getContent();
        assertThat(finalReviewPrompt).contains("REQ-01").contains("8081");
    }

    @Test
    void multiStageSpecPassesRecentChatContextToRouterAndArchitectAndIgnoresErrorArchDoc(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("ctx-proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace.resolve("InspirationModel"));
        Files.createDirectories(skillsDir);
        Files.writeString(workspace.resolve("pom.xml"), "<project/>");

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setEnableIntentRouting(true);
        props.getGoal().setEnableMultiStageSpec(true);
        props.getGoal().setEnableGlobalFinalReview(false);
        props.getGoal().setEnableSpecApprovalGate(false);
        props.getGoal().setStrictArchitectJson(true);
        props.getGoal().setMaxReviewRounds(1);
        props.getGoal().setAutoGitCheckpoints(false);
        props.getGoal().setAutoApproveInGoalMode(true);

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                // Turn 1 (QUESTION)
                textResponse("{\"intent\":\"QUESTION\",\"reason\":\"Análise\",\"directAnswer\":\"A pasta InspirationModel tem o emulador SNES completo.\"}"),
                // Turn 2 (FEATURE_OR_BUGFIX): router -> architect-design -> tech-lead-planner -> worker -> QA
                textResponse("{\"intent\":\"FEATURE_OR_BUGFIX\",\"reason\":\"Criar plano baseado em InspirationModel\",\"directAnswer\":\"\"}"),
                textResponse("# Arquitetura\n\nCopiar estrutura validada de InspirationModel na porta 8081."),
                textResponse("{\"targetPort\":8081,\"architectureContract\":\"InspirationModel -> src/\",\"requirements\":[{\"id\":\"REQ-01\",\"title\":\"Replicar base\",\"description\":\"Base\",\"acceptanceCriteria\":\"ok\",\"tasks\":[{\"id\":\"T-01.1\",\"title\":\"Ajustar app.js\",\"objective\":\"Portar init\",\"targetFiles\":[\"src/main/resources/static/js/app.js\"],\"verificationCommand\":\"echo ok\"}]}]}"),
                textResponse("Portado com sucesso."),
                textResponse("VERDICT: APPROVED")
        ));

        EventBusService eventBus = new EventBusService();
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);
        ToolRegistry registry = new ToolRegistry(List.of(new RunCommandTool(props)));
        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );
        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, new GitCheckpointService(),
                persistence, eventBus, approvalService, parser, objectMapper, props
        );

        AgentSession session = new AgentSession("ctx1", "Context Memory", workspace.toString());
        session.setPlannerModel("qwen3.5:35b");
        session.setModel("qwen3-coder:30b");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        goalOrchestrator.runGoal(session, "Verifique os arquivos de InspirationModel");
        goalOrchestrator.runGoal(session, "Agora crie um plano baseado no projeto completo que está aí");

        assertThat(session.getGoalState().isCompleted()).isTrue();
        // Turn 2 router (idx 1) and architect-design (idx 2) must both see InspirationModel from Turn 1
        assertThat(stubLlm.capturedRequests.get(1).getMessages().get(1).getContent())
                .contains("HISTÓRICO RECENTE DA CONVERSA")
                .contains("InspirationModel");
        assertThat(stubLlm.capturedRequests.get(2).getMessages().get(1).getContent())
                .contains("HISTÓRICO RECENTE DA CONVERSA")
                .contains("InspirationModel");
    }

    @Test
    void preservesPartialWorkspaceWorkWithoutRollbackWhenWorkerFails(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("no-rollback-proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setMaxAttemptsPerMilestone(2);
        props.getGoal().setMaxReviewRounds(0);
        props.getGoal().setAutoGitCheckpoints(true);
        props.getGoal().setAutoRollbackOnFailure(false);
        props.getGoal().setAutoApproveInGoalMode(true);
        props.getAgent().setMaxConsecutiveErrors(1);

        String architectJson = """
                {
                  "milestones": [
                    {
                      "title": "Criar arquivo parcial",
                      "objective": "Criar partial.txt e concluir",
                      "acceptanceCriteria": "partial.txt existe",
                      "verificationCommand": "echo ok"
                    }
                  ]
                }
                """;

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse(architectJson),
                toolResponse("w1", "write_file", "{\"path\":\"partial.txt\",\"content\":\"trabalho-parcial-salvo\"}"),
                toolResponse("f1", "read_file", "{\"path\":\"nao-existe.txt\"}"),
                toolResponse("f2", "read_file", "{\"path\":\"nao-existe.txt\"}"), // triggers circuit breaker
                textResponse("Diagnóstico: arquivo nao-existe.txt não existe; continue com partial.txt."),
                textResponse("Concluído aproveitando partial.txt.")
        ));

        EventBusService eventBus = new EventBusService();
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        WorkspaceGuard guard = new WorkspaceGuard();
        UnifiedDiffGenerator diffGen = new UnifiedDiffGenerator();
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);
        ToolRegistry registry = new ToolRegistry(List.of(
                new WriteFileTool(guard, diffGen),
                new ReadFileTool(guard, props),
                new RunCommandTool(props)
        ));
        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );
        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, new GitCheckpointService(),
                persistence, eventBus, approvalService, parser, objectMapper, props
        );

        AgentSession session = new AgentSession("norb1", "No Rollback", workspace.toString());
        session.setPlannerModel("qwen3.5:35b");
        session.setModel("qwen3-coder:30b");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        goalOrchestrator.runGoal(session, "Teste sem rollback destrutivo");

        assertThat(session.getGoalState().isCompleted()).isTrue();
        assertThat(Files.exists(workspace.resolve("partial.txt"))).isTrue();
        assertThat(Files.readString(workspace.resolve("partial.txt"))).isEqualTo("trabalho-parcial-salvo");
        assertThat(eventBus.getHistory("norb1"))
                .extracting(AgentEvent::getType)
                .doesNotContain("goal_rollback");
        String retryPrompt = stubLlm.capturedRequests.get(5).getMessages().get(1).getContent();
        assertThat(retryPrompt).contains("PRESERVADAS no workspace");
    }

    @Test
    void sharesContinuousContextAcrossTasksWithinSameRequirementAndResetsForNextRequirement(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("cont-ctx-proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setEnableIntentRouting(false);
        props.getGoal().setEnableMultiStageSpec(false);
        props.getGoal().setEnableSpecApprovalGate(false);
        props.getGoal().setMaxReviewRounds(1);
        props.getGoal().setAutoGitCheckpoints(false);
        props.getGoal().setAutoApproveInGoalMode(true);

        String architectJson = """
                {
                  "targetPort": 8081,
                  "requirements": [
                    {
                      "id": "REQ-01",
                      "title": "Renderização",
                      "description": "Montar emulador",
                      "acceptanceCriteria": "Renderiza",
                      "tasks": [
                        { "id": "T-01.1", "title": "Prep container", "objective": "Preparar div", "targetFiles": ["index.html"], "verificationCommand": "echo ok" },
                        { "id": "T-01.2", "title": "Mount core", "objective": "Montar core", "targetFiles": ["app.js"], "verificationCommand": "echo ok" }
                      ]
                    },
                    {
                      "id": "REQ-02",
                      "title": "Controles",
                      "description": "Teclado",
                      "acceptanceCriteria": "Responde",
                      "tasks": [
                        { "id": "T-02.1", "title": "Mapear teclas", "objective": "Adicionar keydown", "targetFiles": ["app.js"], "verificationCommand": "echo ok" }
                      ]
                    }
                  ]
                }
                """;

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse(architectJson),                                 // 0: architect
                textResponse("MEMORIA_SECRETA_T011: div #game pronta."),     // 1: worker-t-01.1 (REQ-01)
                textResponse("T-01.2 concluída aproveitando contexto."),     // 2: worker-t-01.2 (REQ-01, shared!)
                textResponse("VERDICT: APPROVED"),                           // 3: QA REQ-01
                textResponse("T-02.1 concluída em contexto limpo."),         // 4: worker-t-02.1 (REQ-02, fresh!)
                textResponse("VERDICT: APPROVED")                            // 5: QA REQ-02
        ));

        EventBusService eventBus = new EventBusService();
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);
        ToolRegistry registry = new ToolRegistry(List.of(new RunCommandTool(props)));
        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );
        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, new GitCheckpointService(),
                persistence, eventBus, approvalService, parser, objectMapper, props
        );

        AgentSession session = new AgentSession("cc1", "Continuous Context", workspace.toString());
        session.setPlannerModel("qwen3.5:35b");
        session.setModel("qwen3.5:35b");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        goalOrchestrator.runGoal(session, "Testar contexto contínuo por requisito");

        assertThat(session.getGoalState().isCompleted()).isTrue();
        // T-01.2 (idx 2) must carry T-01.1's assistant answer in its history
        assertThat(stubLlm.capturedRequests.get(2).getMessages())
                .anySatisfy(m -> assertThat(m.getContent()).contains("MEMORIA_SECRETA_T011"))
                .anySatisfy(m -> assertThat(m.getContent()).contains("[CONTINUAÇÃO DO REQUISITO REQ-01"));
        // T-02.1 (idx 4) must start with a fresh history (only system + user + assistant, no REQ-01 conversation turns)
        assertThat(stubLlm.capturedRequests.get(4).getMessages()).hasSize(3);
        assertThat(stubLlm.capturedRequests.get(4).getMessages())
                .noneSatisfy(m -> assertThat(m.getContent()).contains("[CONTINUAÇÃO DO REQUISITO REQ-01"));
    }

    @Test
    void rescueReplanKeepsRequirementsTreeConsistentWithoutOrphanTasks(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("replan-tree-proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setMaxAttemptsPerMilestone(2);
        props.getGoal().setMaxReviewRounds(1);
        props.getGoal().setAutoGitCheckpoints(false);
        props.getGoal().setAutoApproveInGoalMode(true);
        props.getAgent().setMaxConsecutiveErrors(1);

        String architectJson = """
                {
                  "targetPort": 8081,
                  "requirements": [
                    {
                      "id": "REQ-01",
                      "title": "Base",
                      "description": "Base",
                      "acceptanceCriteria": "ok",
                      "tasks": [{ "id": "T-01.1", "title": "Init", "objective": "Init", "verificationCommand": "echo ok" }]
                    },
                    {
                      "id": "REQ-02",
                      "title": "Validação Final",
                      "description": "Validar",
                      "acceptanceCriteria": "ok",
                      "tasks": [{ "id": "T-02.1", "title": "Validar antigo", "objective": "Antigo", "verificationCommand": "echo ok" }]
                    }
                  ]
                }
                """;
        String rescueJson = """
                Diagnóstico ajustado.
                ```json
                {
                  "replanReason": "Substituir validação antiga por checagem E2E",
                  "remainingMilestones": [
                    {
                      "title": "Validar E2E",
                      "objective": "Testar fluxo completo",
                      "acceptanceCriteria": "ok",
                      "verificationCommand": "echo ok"
                    }
                  ]
                }
                ```
                """;

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse(architectJson),                                 // 0: architect
                toolResponse("e1", "read_file", "{\"path\":\"missing.x\"}"), // 1: fail 1
                toolResponse("e2", "read_file", "{\"path\":\"missing.x\"}"), // 2: fail 2 -> CB
                textResponse(rescueJson),                                    // 3: orchestrator rescue replans remaining
                textResponse("T-01.1 concluída."),                           // 4: retry T-01.1
                textResponse("VERDICT: APPROVED"),                           // 5: QA REQ-01
                textResponse("Validar E2E concluída."),                      // 6: replanned task (linked to REQ-02!)
                textResponse("VERDICT: APPROVED")                            // 7: QA REQ-02
        ));

        EventBusService eventBus = new EventBusService();
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        WorkspaceGuard guard = new WorkspaceGuard();
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);
        ToolRegistry registry = new ToolRegistry(List.of(new ReadFileTool(guard, props), new RunCommandTool(props)));
        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );
        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, new GitCheckpointService(),
                persistence, eventBus, approvalService, parser, objectMapper, props
        );

        AgentSession session = new AgentSession("rt1", "Replan Tree", workspace.toString());
        session.setPlannerModel("qwen3.5:35b");
        session.setModel("qwen3.5:35b");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        goalOrchestrator.runGoal(session, "Testar replan sem órfãos");

        assertThat(session.getGoalState().isCompleted()).isTrue();
        assertThat(session.getGoalState().getMilestones())
                .allSatisfy(m -> assertThat(m.getRequirementId()).isNotBlank());
        assertThat(session.getGoalState().getRequirements())
                .allSatisfy(r -> assertThat(r.getStatus()).isEqualTo("done"));
        RequirementSpec req2 = session.getGoalState().getRequirements().get(1);
        assertThat(req2.getId()).isEqualTo("REQ-02");
        assertThat(req2.getTaskIds()).hasSize(1);
    }

    @Test
    void injectsWorkspaceContextIntoRouterAndArchitectAndUpdatesProjectMd(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("jsnes-proj");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace.resolve("src/main/resources/static"));
        Files.createDirectories(workspace.resolve(".devbuddy"));
        Files.createDirectories(skillsDir);

        Files.writeString(workspace.resolve("pom.xml"), """
                <project>
                  <groupId>com.example</groupId>
                  <artifactId>jsnes-emulator</artifactId>
                  <properties><java.version>21</java.version></properties>
                </project>
                """, StandardCharsets.UTF_8);
        Files.writeString(workspace.resolve("src/main/resources/static/app.js"), "function initGamepad() {}", StandardCharsets.UTF_8);
        Files.writeString(workspace.resolve(".devbuddy/project.md"), "Emulador SNES JSnes — manter suporte a gamepad.\n", StandardCharsets.UTF_8);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setEnableIntentRouting(true);
        props.getGoal().setEnableMultiStageSpec(true);
        props.getGoal().setEnableSpecApprovalGate(false);
        props.getGoal().setEnableGlobalFinalReview(false);
        props.getGoal().setAutoGitCheckpoints(false);
        props.getGoal().setAutoApproveInGoalMode(true);
        props.getGoal().setMaxReviewRounds(0);

        String routerJson = """
                {
                  "intent": "FEATURE_OR_BUGFIX",
                  "reason": "Correção no joystick do emulador existente",
                  "directAnswer": ""
                }
                """;
        String archDoc = "# Arquitetura\n\nCorrigir leitura do Gamepad em `app.js` na porta 8081.";
        String techLeadJson = """
                {
                  "targetPort": 8081,
                  "uiSpec": "",
                  "architectureContract": "src/main/resources/static/app.js",
                  "requirements": [
                    {
                      "id": "REQ-01",
                      "title": "Corrigir joystick",
                      "description": "Corrigir mapeamento dos botões",
                      "acceptanceCriteria": "Botões respondem",
                      "tasks": [
                        {
                          "id": "T-01.1",
                          "title": "Ajustar initGamepad",
                          "objective": "Corrigir índice dos botões",
                          "technicalSpec": "Editar app.js",
                          "targetFiles": ["src/main/resources/static/app.js"],
                          "acceptanceCriteria": "Testado",
                          "verificationCommand": "echo ok"
                        }
                      ]
                    }
                  ]
                }
                """;

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse(routerJson),     // 0: router
                textResponse(archDoc),        // 1: architect-design
                textResponse(techLeadJson),   // 2: tech-lead-planner
                textResponse("Joystick OK.")  // 3: worker T-01.1
        ));

        EventBusService eventBus = new EventBusService();
        ApprovalService approvalService = new ApprovalService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);
        ToolRegistry registry = new ToolRegistry(List.of(new RunCommandTool(props)));
        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );
        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, new GitCheckpointService(),
                persistence, eventBus, approvalService, parser, objectMapper, props
        );

        AgentSession session = new AgentSession("wsctx1", "Workspace Context", workspace.toString());
        session.setPlannerModel("qwen3.5:35b");
        session.setModel("qwen3.5:35b");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);

        goalOrchestrator.runGoal(session, "corrige o joystick");

        assertThat(session.getGoalState().isCompleted()).isTrue();
        String routerUserMsg = stubLlm.capturedRequests.get(0).getMessages().get(1).getContent();
        String archUserMsg = stubLlm.capturedRequests.get(1).getMessages().get(1).getContent();
        assertThat(routerUserMsg)
                .contains("CONTEXTO DO PROJETO (WORKSPACE):")
                .contains("Emulador SNES JSnes")
                .contains("pom.xml");
        assertThat(archUserMsg)
                .contains("CONTEXTO DO PROJETO (WORKSPACE):")
                .contains("Emulador SNES JSnes")
                .contains("pom.xml");

        String projectMd = Files.readString(workspace.resolve(".devbuddy/project.md"), StandardCharsets.UTF_8);
        assertThat(projectMd)
                .contains("Emulador SNES JSnes — manter suporte a gamepad.")
                .contains("<!-- DEVBUDDY:AUTO-START -->")
                .contains("**Porta alvo:** 8081")
                .contains("REQ-01: Corrigir joystick");
    }

    @Test
    void autoSkillDiscoveryPromptsUserInstallsSelectedAndEmitsSkillsUpdated(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("proj-3d");
        Path sessionsDir = tempDir.resolve("sessions");
        Path skillsDir = tempDir.resolve("skills");
        Files.createDirectories(workspace);
        Files.createDirectories(skillsDir);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(sessionsDir.toString());
        props.getStorage().setSkillsDir(skillsDir.toString());
        props.getGoal().setEnableIntentRouting(true);
        props.getGoal().setEnableAutoSkillDiscovery(true);
        props.getGoal().setUserInteractionTimeoutSeconds(10);
        props.getGoal().setEnableMultiStageSpec(true);
        props.getGoal().setEnablePrePlanClarification(false);
        props.getGoal().setEnableSpecApprovalGate(false);
        props.getGoal().setEnableGlobalFinalReview(false);
        props.getGoal().setAutoGitCheckpoints(false);
        props.getGoal().setMaxReviewRounds(0);
        props.getGoal().setReviewOnlyAtEnd(true);
        props.getGoal().setAutoApproveInGoalMode(true);

        String routerJson = """
                {
                  "intent": "NEW_PROJECT",
                  "reason": "Novo visualizador 3D com Three.js",
                  "directAnswer": "",
                  "missingSkillQueries": ["threejs"]
                }
                """;
        String productDoc = "# Visão de Produto\n\nVisualizador 3D interativo.";
        String archDoc = "# Arquitetura\n\nCena Three.js simples na porta 8081.";
        String techLeadJson = """
                {
                  "targetPort": 8081,
                  "uiSpec": "",
                  "architectureContract": "index.html",
                  "requirements": [
                    {
                      "id": "REQ-01",
                      "title": "Renderizar cena 3D",
                      "description": "Criar cubo girando",
                      "acceptanceCriteria": "Cena ativa",
                      "tasks": [
                        {
                          "id": "T-01.1",
                          "title": "Criar cena",
                          "objective": "Criar index.html",
                          "technicalSpec": "Usar Three.js",
                          "targetFiles": ["index.html"],
                          "acceptanceCriteria": "Funciona",
                          "verificationCommand": "echo ok"
                        }
                      ]
                    }
                  ]
                }
                """;

        StubLlmClient stubLlm = new StubLlmClient(List.of(
                textResponse(routerJson),     // 0: router
                textResponse(productDoc),     // 1: product-owner
                textResponse(archDoc),        // 2: architect-design
                textResponse(techLeadJson),   // 3: tech-lead-planner
                textResponse("Cena OK.")      // 4: worker T-01.1
        ));

        EventBusService eventBus = new EventBusService();
        ApprovalService approvalService = new ApprovalService(eventBus);
        UserInteractionService interactionService = new UserInteractionService(eventBus);
        TokenEstimator estimator = new TokenEstimator();
        ContextCompactor compactor = new ContextCompactor(stubLlm, estimator, eventBus, props);
        SystemPromptBuilder promptBuilder = new SystemPromptBuilder();
        SkillService skillService = new SkillService(props);
        SessionPersistenceService persistence = new SessionPersistenceService(props, objectMapper);
        FallbackToolCallParser parser = new FallbackToolCallParser(objectMapper);
        ToolRegistry registry = new ToolRegistry(List.of(new RunCommandTool(props)));
        AgentOrchestrator agentOrchestrator = new AgentOrchestrator(
                stubLlm, registry, eventBus, approvalService, compactor, estimator,
                promptBuilder, new OperationClassifier(objectMapper), skillService, objectMapper, props
        );

        List<String> installedSourcesCaptured = new java.util.ArrayList<>();
        SkillRegistryService stubRegistry = new SkillRegistryService() {
            @Override
            public boolean isNpxAvailable() {
                return true;
            }

            @Override
            public List<SkillCandidate> searchSkills(List<String> queries, Set<String> installedSkillIdsLower, int maxTotal) {
                return List.of(
                        new SkillCandidate("acme/skills@threejs-pro", "acme/skills", "threejs-pro", "120K installs", "https://skills.sh/acme/skills/threejs-pro"),
                        new SkillCandidate("other/pack@webgl-extra", "other/pack", "webgl-extra", "22K installs", "https://skills.sh/other/pack/webgl-extra")
                );
            }

            @Override
            public List<InstallOutcome> installSkills(List<String> sources) {
                installedSourcesCaptured.addAll(sources);
                // Simulate newly installed SKILL.md landing in skillsDir.
                try {
                    Path installedDir = skillsDir.resolve("threejs-pro");
                    Files.createDirectories(installedDir);
                    Files.writeString(installedDir.resolve("SKILL.md"), "---\nname: threejs-pro\ndescription: Three.js best practices\n---\n# Three.js Pro\n", StandardCharsets.UTF_8);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
                return sources.stream()
                        .map(s -> new InstallOutcome(s, "threejs-pro", true, "ok"))
                        .toList();
            }
        };

        GoalOrchestrator goalOrchestrator = new GoalOrchestrator(
                agentOrchestrator, promptBuilder, skillService, new GitCheckpointService(),
                persistence, eventBus, approvalService, parser, objectMapper, props,
                new com.devbuddy.workspace.BackgroundProcessManager(),
                interactionService,
                new com.devbuddy.workspace.WorkspaceContextService(new GitCheckpointService(), objectMapper),
                stubRegistry
        );

        AgentSession session = new AgentSession("skill-disc-1", "Skill Discovery", workspace.toString());
        session.setPlannerModel("local-test-model");
        session.setModel("local-test-model");
        session.setMode(AgentMode.AUTONOMOUS_GOAL);
        session.setWebAccessEnabled(true);

        Thread runThread = Thread.ofVirtual().start(() -> goalOrchestrator.runGoal(session, "crie um app 3D com threejs"));

        String interactionId = awaitLatestInteractionId(eventBus, session.getId(), "");
        AgentEvent interactionEv = eventBus.getHistory(session.getId()).stream()
                .filter(e -> "interaction_required".equals(e.getType()))
                .findFirst()
                .orElseThrow();
        assertThat(interactionEv.getData().get("stage")).isEqualTo("skill_discovery");
        assertThat(interactionEv.getData().get("metadata")).isNotNull();

        boolean resolved = interactionService.resolve(
                session.getId(),
                interactionId,
                "install",
                "[\"acme/skills@threejs-pro\"]"
        );
        assertThat(resolved).isTrue();
        runThread.join(10_000);

        assertThat(runThread.isAlive()).isFalse();
        assertThat(installedSourcesCaptured).containsExactly("acme/skills@threejs-pro");
        assertThat(session.getGoalState().isCompleted()).isTrue();
        assertThat(eventBus.getHistory(session.getId()))
                .anySatisfy(e -> {
                    assertThat(e.getType()).isEqualTo("skills_updated");
                    assertThat(String.valueOf(e.getData().get("installed"))).contains("threejs-pro");
                });
        // Newly installed skill should be visible to Product Owner / Architect prompts.
        String poSystemPrompt = stubLlm.capturedRequests.get(1).getMessages().get(0).getContent();
        assertThat(poSystemPrompt).contains("threejs-pro");
    }

    private String awaitLatestInteractionId(EventBusService eventBus, String sessionId, String excludeId) throws InterruptedException {
        for (int i = 0; i < 120; i++) {
            List<AgentEvent> history = eventBus.getHistory(sessionId);
            for (int j = history.size() - 1; j >= 0; j--) {
                AgentEvent ev = history.get(j);
                if ("interaction_required".equals(ev.getType()) && ev.getData() != null) {
                    String id = String.valueOf(ev.getData().get("interactionId"));
                    if (!id.equals(excludeId)) {
                        return id;
                    }
                }
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Timed out waiting for interaction_required event in session " + sessionId);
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
                .usage(TokenUsage.builder().promptTokens(50).completionTokens(10).totalTokens(60).build())
                .build();
    }

    private LlmResponse textResponse(String content) {
        return LlmResponse.builder()
                .content(content)
                .usage(TokenUsage.builder().promptTokens(60).completionTokens(10).totalTokens(70).build())
                .build();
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
            return next != null ? next : LlmResponse.builder().content("VERDICT: APPROVED").build();
        }
    }
}
