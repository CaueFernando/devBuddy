package com.devbuddy.persistence;

import com.devbuddy.agent.AgentEvent;
import com.devbuddy.agent.AgentMode;
import com.devbuddy.agent.AgentSession;
import com.devbuddy.agent.GoalState;
import com.devbuddy.agent.Milestone;
import com.devbuddy.agent.PlanStep;
import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.llm.dto.ChatMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SessionPersistenceServiceTest {

    @Test
    void savesLoadsAndDeletesSessionWithGoalState(@TempDir Path tempDir) {
        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(tempDir.toString());
        SessionPersistenceService service = new SessionPersistenceService(props, new ObjectMapper());

        AgentSession session = new AgentSession("abc12345", "Projeto Teste", tempDir.toString());
        session.setMode(AgentMode.AUTONOMOUS_GOAL);
        session.setModel("qwen3-coder-30b-a3b-instruct");
        session.setReviewerModel("qwen3:30b");
        session.setEnabledSkills(List.of("java-springboot-25", "web-ui-quality"));
        session.recordInference("ORCHESTRATOR", 1200L);
        session.recordInference("REVIEWER", 850L);
        session.recordInference("CODER", 3400L);
        session.recordInference("CODER", 600L);
        session.addMessage(ChatMessage.user("Crie uma API"));
        session.setPlan(List.of(PlanStep.builder().title("Marco 1").status("done").build()));
        session.setGoalState(GoalState.builder()
                .goalPrompt("Crie uma API")
                .active(true)
                .milestones(List.of(Milestone.builder()
                        .id("m1")
                        .title("Marco 1")
                        .status("done")
                        .checkpointHash("a1b2c3d")
                        .build()))
                .startedAt(Instant.now())
                .updatedAt(Instant.now())
                .build());

        AgentEvent event = AgentEvent.builder()
                .id("ev1")
                .type("user_message")
                .sessionId("abc12345")
                .agentName("main")
                .timestamp(Instant.now())
                .data(Map.of("content", "Crie uma API"))
                .build();

        service.save(session, List.of(event));

        List<PersistedSessionData> loaded = service.loadAll();
        assertThat(loaded).hasSize(1);
        PersistedSessionData data = loaded.getFirst();
        assertThat(data.getId()).isEqualTo("abc12345");
        assertThat(data.getMode()).isEqualTo(AgentMode.AUTONOMOUS_GOAL);
        assertThat(data.getGoalState().getMilestones().getFirst().getCheckpointHash()).isEqualTo("a1b2c3d");
        assertThat(data.getReviewerModel()).isEqualTo("qwen3:30b");
        assertThat(data.getEnabledSkills()).containsExactly("java-springboot-25", "web-ui-quality");
        assertThat(data.getOrchestratorInferences()).isEqualTo(1);
        assertThat(data.getReviewerInferences()).isEqualTo(1);
        assertThat(data.getCoderInferences()).isEqualTo(2);
        assertThat(data.getOrchestratorTokens()).isEqualTo(1200L);
        assertThat(data.getReviewerTokens()).isEqualTo(850L);
        assertThat(data.getCoderTokens()).isEqualTo(4000L);
        assertThat(data.getEvents()).hasSize(1);

        service.delete("abc12345");
        assertThat(service.loadAll()).isEmpty();
    }

    @Test
    void loadsLegacySessionJsonWithoutInferenceFields(@TempDir Path tempDir) throws Exception {
        java.nio.file.Files.writeString(tempDir.resolve("legacy1.json"), """
                {"id":"legacy1","title":"Antiga","workspacePath":"C:/tmp","autoApproveWrites":true,"autoApproveCommands":false,"lastPromptTokens":0,"totalTokensUsed":0,"history":[],"plan":[],"events":[]}
                """);
        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(tempDir.toString());
        SessionPersistenceService service = new SessionPersistenceService(props, new ObjectMapper());

        List<PersistedSessionData> loaded = service.loadAll();
        assertThat(loaded).hasSize(1);
        assertThat(loaded.getFirst().getOrchestratorInferences()).isNull();
        assertThat(loaded.getFirst().getReviewerInferences()).isNull();
        assertThat(loaded.getFirst().getCoderInferences()).isNull();
        assertThat(loaded.getFirst().getEnabledSkills()).isNull();
    }

    @Test
    void loadsLegacySessionJsonWithNullVisualReviewCompleted(@TempDir Path tempDir) throws Exception {
        java.nio.file.Files.writeString(tempDir.resolve("legacy2.json"), """
                {"id":"legacy2","title":"Antiga 2","workspacePath":"C:/tmp","goalState":{"goalPrompt":"teste","visualReviewCompleted":null},"history":[],"plan":[],"events":[]}
                """);
        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSessionsDir(tempDir.toString());
        SessionPersistenceService service = new SessionPersistenceService(props, new ObjectMapper());

        List<PersistedSessionData> loaded = service.loadAll();
        assertThat(loaded).hasSize(1);
        assertThat(loaded.getFirst().getGoalState()).isNotNull();
        assertThat(loaded.getFirst().getGoalState().isVisualReviewCompleted()).isFalse();
    }
}
