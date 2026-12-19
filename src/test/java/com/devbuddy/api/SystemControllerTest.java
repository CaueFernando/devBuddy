package com.devbuddy.api;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "devbuddy.storage.settings-file=target/test-data/system-settings.json",
        "devbuddy.storage.sessions-dir=target/test-data/sessions"
})
class SystemControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void listsDirectoriesAndCreatesSubfolder(@TempDir Path tempDir) throws Exception {
        Files.createDirectories(tempDir.resolve("alpha"));
        Files.createDirectories(tempDir.resolve("beta"));
        Files.writeString(tempDir.resolve("ignored-file.txt"), "hi");

        mockMvc.perform(get("/api/system/fs/list")
                        .param("path", tempDir.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currentPath").value(tempDir.toAbsolutePath().normalize().toString()))
                .andExpect(jsonPath("$.roots").isArray())
                .andExpect(jsonPath("$.directories[0].name").value("alpha"))
                .andExpect(jsonPath("$.directories[1].name").value("beta"))
                .andExpect(jsonPath("$.directories.length()").value(2));

        String body = objectMapper.writeValueAsString(Map.of(
                "parentPath", tempDir.toString(),
                "name", "NovoProjeto"
        ));

        mockMvc.perform(post("/api/system/fs/mkdir")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.created").value(true));

        assertThat(Files.isDirectory(tempDir.resolve("NovoProjeto"))).isTrue();
    }

    @Test
    void rejectsTraversalFolderNameOnMkdir(@TempDir Path tempDir) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "parentPath", tempDir.toString(),
                "name", "../escape"
        ));

        mockMvc.perform(post("/api/system/fs/mkdir")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("bad_request"));
    }

    @Test
    void updatesAndValidatesContextWindowSettings() throws Exception {
        mockMvc.perform(get("/api/system/settings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contextWindowTokens").isNumber())
                .andExpect(jsonPath("$.compactThresholdRatio").isNumber())
                .andExpect(jsonPath("$.maxOutputTokens").isNumber());

        // Reject out-of-range value
        mockMvc.perform(patch("/api/system/settings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"contextWindowTokens\":100}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("bad_request"));

        // Accept valid update and verify /api/system/status reflects it live
        mockMvc.perform(patch("/api/system/settings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"contextWindowTokens\":65536,\"compactThresholdRatio\":0.85,\"maxOutputTokens\":16384}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contextWindowTokens").value(65536))
                .andExpect(jsonPath("$.compactThresholdRatio").value(0.85))
                .andExpect(jsonPath("$.maxOutputTokens").value(16384));

        mockMvc.perform(get("/api/system/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contextWindowTokens").value(65536))
                .andExpect(jsonPath("$.compactThresholdRatio").value(0.85))
                .andExpect(jsonPath("$.maxOutputTokens").value(16384));
    }

    @Test
    void updatesAndValidatesExecutionAndCheckInSettings() throws Exception {
        // Reject invalid execution settings
        mockMvc.perform(patch("/api/system/settings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"maxIterationsPerMilestone\":3}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("bad_request"));

        mockMvc.perform(patch("/api/system/settings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"maxAttemptsPerMilestone\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("bad_request"));

        mockMvc.perform(patch("/api/system/settings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orchestratorCheckInInterval\":2}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("bad_request"));

        // Accept valid unlimited iterations (0), attempts, and check-in interval
        mockMvc.perform(patch("/api/system/settings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"maxIterationsPerMilestone\":0,\"maxAttemptsPerMilestone\":4,\"orchestratorCheckInInterval\":12}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.maxIterationsPerMilestone").value(0))
                .andExpect(jsonPath("$.maxAttemptsPerMilestone").value(4))
                .andExpect(jsonPath("$.orchestratorCheckInInterval").value(12));

        mockMvc.perform(get("/api/system/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.maxIterationsPerMilestone").value(0))
                .andExpect(jsonPath("$.maxAttemptsPerMilestone").value(4))
                .andExpect(jsonPath("$.orchestratorCheckInInterval").value(12));
    }
}
