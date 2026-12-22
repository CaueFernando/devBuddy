package com.devbuddy.tool;

import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.skills.SkillService;
import com.devbuddy.tool.impl.ReadSkillTool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ReadSkillToolTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void readsSkillContentCompanionFilesAndRejectsTraversal(@TempDir Path tempDir) throws Exception {
        Path localDir = tempDir.resolve("skills");
        Path packDir = tempDir.resolve("Pack/skills");
        Files.createDirectories(localDir);
        Files.createDirectories(packDir.resolve("webapp-testing"));

        Files.writeString(packDir.resolve("webapp-testing/SKILL.md"), """
                ---
                name: webapp-testing
                description: Testing local web applications.
                ---
                # Webapp Testing
                Run smoke checks against localhost.
                """, StandardCharsets.UTF_8);
        Files.writeString(packDir.resolve("webapp-testing/GUIDE.md"), "GUIDE_CONTENT", StandardCharsets.UTF_8);
        Files.writeString(packDir.resolve("outside.txt"), "SECRET", StandardCharsets.UTF_8);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSkillsDir(localDir.toString());
        props.getStorage().setExtraSkillsDirs(List.of(packDir.toString()));
        ReadSkillTool tool = new ReadSkillTool(new SkillService(props));

        assertThat(tool.isReadOnly()).isTrue();
        assertThat(tool.getName()).isEqualTo("read_skill");

        ToolResult ok = tool.execute(objectMapper.readTree("{\"skill_id\":\"webapp-testing\"}"), null);
        assertThat(ok.success()).isTrue();
        assertThat(ok.output()).contains("Run smoke checks against localhost.").contains("GUIDE.md");

        ToolResult companion = tool.execute(objectMapper.readTree("{\"skill_id\":\"webapp-testing\",\"file\":\"GUIDE.md\"}"), null);
        assertThat(companion.success()).isTrue();
        assertThat(companion.output()).contains("GUIDE_CONTENT");

        ToolResult missing = tool.execute(objectMapper.readTree("{\"skill_id\":\"unknown-skill\"}"), null);
        assertThat(missing.success()).isFalse();
        assertThat(missing.output()).contains("não encontrada");

        ToolResult traversal = tool.execute(objectMapper.readTree("{\"skill_id\":\"webapp-testing\",\"file\":\"../outside.txt\"}"), null);
        assertThat(traversal.success()).isFalse();
        assertThat(traversal.output()).contains("inválido");
    }
}
