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
                .contains("1 a 3 marcos cirúrgicos");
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
