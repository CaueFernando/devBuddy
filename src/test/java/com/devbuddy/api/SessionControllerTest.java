package com.devbuddy.api;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "devbuddy.storage.settings-file=target/test-data/settings.json",
        "devbuddy.storage.sessions-dir=target/test-data/sessions"
})
class SessionControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void streamEventsForMissingSessionReturns404Cleanly() throws Exception {
        mockMvc.perform(get("/api/sessions/missing-id/events")
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isNotFound());
    }

    @Test
    void missingSessionJsonEndpointReturns400Json() throws Exception {
        mockMvc.perform(get("/api/sessions/missing-id")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.error").value("bad_request"));
    }

    @Test
    void errorOnSseOnlyAcceptHeaderFallsBackToTextPlain() throws Exception {
        mockMvc.perform(post("/api/sessions/missing-id/messages")
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"oi\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN));
    }

    @Test
    void rejectsInvalidImageDataUrlOnSubmitMessage() throws Exception {
        String createdJson = mockMvc.perform(post("/api/sessions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"img-test\"}"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        String sessionId = new tools.jackson.databind.ObjectMapper().readTree(createdJson).path("id").asString();

        try {
            mockMvc.perform(post("/api/sessions/" + sessionId + "/messages")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"message\":\"oi\",\"images\":[\"https://evil.example/a.png\"]}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value("bad_request"));
        } finally {
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/sessions/" + sessionId));
        }
    }

    @Test
    void defaultsToAutonomousGoalAndNormalizesLegacyPlanAndExecute() throws Exception {
        String createdDefault = mockMvc.perform(post("/api/sessions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"auto-default\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("AUTONOMOUS_GOAL"))
                .andReturn().getResponse().getContentAsString();
        String defaultId = new tools.jackson.databind.ObjectMapper().readTree(createdDefault).path("id").asString();

        String createdLegacy = mockMvc.perform(post("/api/sessions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"legacy-plan\",\"mode\":\"PLAN_AND_EXECUTE\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("AUTONOMOUS_GOAL"))
                .andReturn().getResponse().getContentAsString();
        String legacyId = new tools.jackson.databind.ObjectMapper().readTree(createdLegacy).path("id").asString();

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/sessions/" + defaultId));
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/sessions/" + legacyId));
    }

    @Test
    void getSessionSpecReturnsStructuredSpecPayload() throws Exception {
        String createdJson = mockMvc.perform(post("/api/sessions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"spec-test\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String sessionId = new tools.jackson.databind.ObjectMapper().readTree(createdJson).path("id").asString();

        try {
            mockMvc.perform(get("/api/sessions/" + sessionId + "/spec")
                            .accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.requirements").isArray())
                    .andExpect(jsonPath("$.milestones").isArray())
                    .andExpect(jsonPath("$.specApproved").value(false));
        } finally {
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/sessions/" + sessionId));
        }
    }

    @Test
    void projectContextEndpointsReadAndPersistProjectMd(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("README.md"), "# Demo App\n", StandardCharsets.UTF_8);
        String body = new tools.jackson.databind.ObjectMapper().writeValueAsString(
                java.util.Map.of("title", "ctx-test", "workspacePath", tempDir.toString()));
        String createdJson = mockMvc.perform(post("/api/sessions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String sessionId = new tools.jackson.databind.ObjectMapper().readTree(createdJson).path("id").asString();

        try {
            mockMvc.perform(get("/api/sessions/" + sessionId + "/project-context")
                            .accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.filePath").value(".devbuddy/project.md"))
                    .andExpect(jsonPath("$.workspaceSnapshot").value(org.hamcrest.Matchers.containsString("README.md")));

            String putBody = new tools.jackson.databind.ObjectMapper().writeValueAsString(
                    java.util.Map.of("content", "# Projeto JSnes\nSempre preservar suporte a gamepad."));
            mockMvc.perform(put("/api/sessions/" + sessionId + "/project-context")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(putBody))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.saved").value(true))
                    .andExpect(jsonPath("$.projectDoc").value(org.hamcrest.Matchers.containsString("Projeto JSnes")))
                    .andExpect(jsonPath("$.workspaceSnapshot").value(org.hamcrest.Matchers.containsString("Projeto JSnes")));

            Path savedFile = tempDir.resolve(".devbuddy/project.md");
            assertThat(Files.exists(savedFile)).isTrue();
            assertThat(Files.readString(savedFile, StandardCharsets.UTF_8)).contains("Projeto JSnes");

            mockMvc.perform(get("/api/sessions/" + sessionId + "/spec")
                            .accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.projectDoc").value(org.hamcrest.Matchers.containsString("Projeto JSnes")))
                    .andExpect(jsonPath("$.workspaceSnapshot").value(org.hamcrest.Matchers.containsString(".devbuddy/project.md")));
        } finally {
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/sessions/" + sessionId));
        }
    }
}
