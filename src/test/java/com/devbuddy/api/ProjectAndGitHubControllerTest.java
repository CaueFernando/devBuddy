package com.devbuddy.api;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "devbuddy.storage.settings-file=target/test-data/settings.json",
        "devbuddy.storage.sessions-dir=target/test-data/sessions"
})
class ProjectAndGitHubControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void returnsProjectDefaultsAndGitHubStatus() throws Exception {
        mockMvc.perform(get("/api/github/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.connected").isBoolean());

        mockMvc.perform(get("/api/projects/defaults"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.projectsRoot").isString())
                .andExpect(jsonPath("$.gitAvailable").isBoolean())
                .andExpect(jsonPath("$.github.connected").isBoolean());
    }

    @Test
    void createsLocalProjectAndSessionAndRejectsInvalidName(@TempDir Path tempDir) throws Exception {
        String invalidBody = objectMapper.writeValueAsString(Map.of(
                "name", "invalid name with spaces",
                "parentPath", tempDir.toString()
        ));
        mockMvc.perform(post("/api/projects")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("bad_request"));

        String validBody = objectMapper.writeValueAsString(Map.of(
                "name", "api-test-project",
                "parentPath", tempDir.toString(),
                "description", "Created via MockMvc",
                "initGit", true,
                "createGithubRepo", false,
                "createSession", true,
                "model", "gemma-4-26b-a4b-it",
                "plannerModel", "gemma-4-31b-it"
        ));

        MvcResult result = mockMvc.perform(post("/api/projects")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.project.name").value("api-test-project"))
                .andExpect(jsonPath("$.project.gitInitialized").value(true))
                .andExpect(jsonPath("$.session.title").value("api-test-project"))
                .andExpect(jsonPath("$.session.model").value("gemma-4-26b-a4b-it"))
                .andExpect(jsonPath("$.session.plannerModel").value("gemma-4-31b-it"))
                .andReturn();

        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        String sessionId = json.path("session").path("id").asString("");
        assertThat(Files.isDirectory(tempDir.resolve("api-test-project"))).isTrue();
        assertThat(sessionId).isNotBlank();

        // Clean up the created test session so data/sessions stays clean
        mockMvc.perform(delete("/api/sessions/" + sessionId))
                .andExpect(status().isOk());
    }
}
