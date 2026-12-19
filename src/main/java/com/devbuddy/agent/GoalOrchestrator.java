package com.devbuddy.agent;

import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.llm.FallbackToolCallParser;
import com.devbuddy.persistence.SessionPersistenceService;
import com.devbuddy.skills.SkillService;
import com.devbuddy.workspace.GitCheckpointService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
@RequiredArgsConstructor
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

    public void runGoal(AgentSession session, String userPrompt) {
        CancellationToken cancel = new CancellationToken();
        session.setActiveCancellation(cancel);
        orchestrator.setSessionStatus(session, AgentSession.Status.RUNNING);
        eventBusService.emit(session.getId(), "main", "user_message", Map.of("content", userPrompt));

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
                executeGoalInternal(session, goal, cancel);
            } else {
                // Append refined instruction if user sends a follow-up in an existing goal session.
                goal.setGoalPrompt(goal.getGoalPrompt() + "\n\nInstrução adicional:\n" + userPrompt);
                goal.setActive(true);
                goal.setPaused(false);
                goal.setUpdatedAt(Instant.now());
                executeGoalInternal(session, goal, cancel);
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
            executeGoalInternal(session, goal, cancel);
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

    private void executeGoalInternal(AgentSession session, GoalState goal, CancellationToken cancel) {
        Path workspaceRoot = Path.of(session.getWorkspacePath()).toAbsolutePath().normalize();
        String skillsBlock = skillService.buildRelevantSkillsBlock(workspaceRoot, goal.getGoalPrompt());
        boolean forceAutoApprove = properties.getGoal().isAutoApproveInGoalMode();
        boolean useGit = properties.getGoal().isAutoGitCheckpoints() && gitCheckpointService.isGitAvailable();

        if (useGit) {
            useGit = gitCheckpointService.ensureRepository(workspaceRoot);
        }

        String plannerModel = orchestrator.resolvePlannerModel(session);
        String plannerBaseUrl = orchestrator.resolvePlannerBaseUrl();
        String workerModel = orchestrator.resolveWorkerModel(session);

        // Phase 1: Architect decomposition if milestones have not been generated yet.
        if (goal.getMilestones().isEmpty()) {
            emitGoalEvent(session, goal);
            AgentOrchestrator.WorkerOutcome architectOutcome = orchestrator.runIsolatedWorker(
                    session,
                    "architect",
                    systemPromptBuilder.buildArchitectPrompt(workspaceRoot.toString(), skillsBlock),
                    "Objetivo do usuário:\n" + goal.getGoalPrompt()
                            + "\n\nInspecione o workspace e retorne o JSON com os marcos ordenados.",
                    true,
                    10,
                    forceAutoApprove,
                    false,
                    plannerModel,
                    plannerBaseUrl,
                    cancel
            );
            cancel.throwIfCancelled();

            List<Milestone> parsedMilestones = parseMilestones(architectOutcome.finalAnswer(), goal.getGoalPrompt());
            goal.setMilestones(parsedMilestones);
            goal.setCurrentMilestoneIndex(0);
            goal.setUpdatedAt(Instant.now());
            syncPlanFromGoal(session, goal);
            writeProgressLog(workspaceRoot, goal, "Plano arquitetural criado com " + parsedMilestones.size() + " marcos.");
            emitGoalEvent(session, goal);
            persist(session);
        }

        int maxIterPerMilestone = Math.max(5, properties.getGoal().getMaxIterationsPerMilestone());
        int maxAttempts = Math.max(1, properties.getGoal().getMaxAttemptsPerMilestone());
        int maxReviewRounds = Math.max(0, properties.getGoal().getMaxReviewRounds());

        // Phase 2: Outer milestone loop with fresh context per milestone.
        List<Milestone> milestones = goal.getMilestones();
        for (int idx = 0; idx < milestones.size(); idx++) {
            cancel.throwIfCancelled();
            Milestone milestone = milestones.get(idx);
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
                milestone.setStatus("in_progress");
                milestone.setAttempts(milestone.getAttempts() + 1);
                goal.setUpdatedAt(Instant.now());
                syncPlanFromGoal(session, goal);
                emitGoalEvent(session, goal);
                persist(session);

                String progressContext = readProgressLog(workspaceRoot);
                String workerPrompt = buildMilestoneTaskPrompt(
                        goal, milestone, idx + 1, milestones.size(), progressContext, lastFailureNote);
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
                        cancel
                );
                cancel.throwIfCancelled();

                if (!workerOutcome.completedCleanly()) {
                    String reason = workerOutcome.hitCircuitBreaker()
                            ? "circuit breaker atingido"
                            : "limite de iterações atingido sem conclusão";
                    lastFailureNote = "Tentativa " + attempt + " falhou (" + reason + "): " + workerOutcome.finalAnswer();
                    writeProgressLog(workspaceRoot, goal,
                            "Marco " + (idx + 1) + " tentativa " + attempt + " falhou (" + reason + ").");

                    if (useGit && baselineHash.isPresent()) {
                        gitCheckpointService.rollbackTo(workspaceRoot, baselineHash.get());
                        eventBusService.emit(session.getId(), "main", "goal_rollback", Map.of(
                                "milestoneIndex", idx,
                                "milestoneTitle", milestone.getTitle(),
                                "commitHash", baselineHash.get(),
                                "reason", reason
                        ));
                    }
                    continue;
                }

                // Quality Gate Reviewer with clean context.
                if (maxReviewRounds > 0) {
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

                            Resumo do Worker:
                            %s

                            Diff atual do workspace:
                            %s
                            """.formatted(
                            idx + 1, milestones.size(), milestone.getTitle(),
                            milestone.getObjective(), milestone.getAcceptanceCriteria(),
                            workerOutcome.finalAnswer(), diffSummary
                    );

                    AgentOrchestrator.WorkerOutcome reviewOutcome = orchestrator.runIsolatedWorker(
                            session,
                            "reviewer-m" + (idx + 1),
                            systemPromptBuilder.buildReviewerPrompt(workspaceRoot.toString(), skillsBlock),
                            reviewTask,
                            true,
                            8,
                            forceAutoApprove,
                            false,
                            plannerModel,
                            plannerBaseUrl,
                            cancel
                    );
                    cancel.throwIfCancelled();

                    String reviewText = reviewOutcome.finalAnswer() == null ? "" : reviewOutcome.finalAnswer().trim();
                    milestone.setReviewNotes(reviewText);

                    if (reviewText.toUpperCase().contains("CHANGES_REQUESTED")) {
                        String polishTask = """
                                O Revisor de Qualidade pediu ajustes no Marco %d (%s):

                                %s

                                Aplique esses ajustes com foco cirúrgico, valide com `%s` e entregue o resumo final.
                                """.formatted(
                                idx + 1, milestone.getTitle(), reviewText,
                                milestone.getVerificationCommand() == null ? "mvn test" : milestone.getVerificationCommand()
                        );
                        AgentOrchestrator.WorkerOutcome polishOutcome = orchestrator.runIsolatedWorker(
                                session,
                                "polish-m" + (idx + 1),
                                systemPromptBuilder.buildMilestoneWorkerPrompt(workspaceRoot.toString(), skillsBlock),
                                polishTask,
                                false,
                                Math.max(10, maxIterPerMilestone / 2),
                                forceAutoApprove,
                                strictTests,
                                workerModel,
                                null,
                                cancel
                        );
                        cancel.throwIfCancelled();
                        milestone.setSummary(polishOutcome.finalAnswer());
                    } else {
                        milestone.setSummary(workerOutcome.finalAnswer());
                    }
                } else {
                    milestone.setSummary(workerOutcome.finalAnswer());
                }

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

        goal.setCompleted(true);
        goal.setActive(false);
        goal.setPaused(false);
        goal.setUpdatedAt(Instant.now());
        syncPlanFromGoal(session, goal);
        emitGoalEvent(session, goal);

        StringBuilder summary = new StringBuilder();
        summary.append("## Meta Autônoma Concluída ✅\n\n");
        for (int i = 0; i < milestones.size(); i++) {
            Milestone m = milestones.get(i);
            summary.append(i + 1).append(". **").append(m.getTitle()).append("**");
            if (m.getCheckpointHash() != null && !m.getCheckpointHash().isBlank()) {
                summary.append(" (`").append(m.getCheckpointHash()).append("`)");
            }
            summary.append("\n");
        }
        eventBusService.emit(session.getId(), "main", "assistant_done", Map.of("content", summary.toString().trim()));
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
