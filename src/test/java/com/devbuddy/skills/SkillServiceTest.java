package com.devbuddy.skills;

import com.devbuddy.config.DevBuddyProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class SkillServiceTest {

    @Test
    void loadsAndSelectsRelevantJavaAndWebSkills(@TempDir Path tempDir) throws Exception {
        Path skillsDir = tempDir.resolve("skills");
        Path workspaceDir = tempDir.resolve("workspace");
        Files.createDirectories(skillsDir);
        Files.createDirectories(workspaceDir);

        Files.writeString(skillsDir.resolve("java-springboot-25.md"),
                "# Java 25 Skill\nUse Spring Boot 4.2.1.", StandardCharsets.UTF_8);
        Files.writeString(skillsDir.resolve("web-ui-quality.md"),
                "# Web UI Skill\nUse clean CSS variables.", StandardCharsets.UTF_8);
        Files.writeString(skillsDir.resolve("rust-cli.md"),
                "# Rust CLI Skill\nUse clap.", StandardCharsets.UTF_8);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSkillsDir(skillsDir.toString());
        SkillService service = new SkillService(props);

        assertThat(service.listSkills()).hasSize(3);

        String block = service.buildRelevantSkillsBlock(workspaceDir, "Crie uma calculadora web em Java Spring Boot");
        assertThat(block)
                .contains("Java 25 Skill")
                .contains("Web UI Skill")
                .doesNotContain("Rust CLI Skill");

        String emuBlock = service.buildRelevantSkillsBlock(workspaceDir, "Crie uma plataforma de emulador de SNES");
        assertThat(emuBlock).contains("Web UI Skill");
    }
}
