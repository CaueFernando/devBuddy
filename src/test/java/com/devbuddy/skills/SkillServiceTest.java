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

        String explicitBlock = service.buildRelevantSkillsBlock(
                workspaceDir, "Qualquer prompt", java.util.List.of("rust-cli"));
        assertThat(explicitBlock)
                .contains("Rust CLI Skill")
                .doesNotContain("Java 25 Skill")
                .doesNotContain("Web UI Skill");

        assertThat(service.buildRelevantSkillsBlock(workspaceDir, "Java Spring Boot", java.util.List.of()))
                .isEmpty();

        Files.writeString(workspaceDir.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        assertThat(service.detectAutoSkillIds(workspaceDir)).containsExactly("java-springboot-25");
    }

    @Test
    void autoSelectsRetroEmulationAndQrControllerSkillsForTvProject(@TempDir Path tempDir) throws Exception {
        Path skillsDir = tempDir.resolve("skills");
        Path workspaceDir = tempDir.resolve("workspace");
        Files.createDirectories(skillsDir);
        Files.createDirectories(workspaceDir);

        Files.writeString(skillsDir.resolve("retro-emulation-web.md"),
                "# Retro Emulation Skill\nUse EmulatorJS.", StandardCharsets.UTF_8);
        Files.writeString(skillsDir.resolve("qr-remote-controller.md"),
                "# QR Controller Skill\nUse WebSocket.", StandardCharsets.UTF_8);
        Files.writeString(skillsDir.resolve("java-springboot-25.md"),
                "# Java 25 Skill\nSpring Boot.", StandardCharsets.UTF_8);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSkillsDir(skillsDir.toString());
        SkillService service = new SkillService(props);

        String tvPrompt = "Crie um emulador de SNES e PS1 para Android TV com controle no celular via QR Code";
        String tvSkills = service.buildRelevantSkillsBlock(workspaceDir, tvPrompt);
        assertThat(tvSkills)
                .contains("Retro Emulation Skill")
                .contains("QR Controller Skill");

        String crudSkills = service.buildRelevantSkillsBlock(workspaceDir, "Crie uma API REST CRUD de clientes em Java Spring Boot");
        assertThat(crudSkills)
                .contains("Java 25 Skill")
                .doesNotContain("Retro Emulation Skill")
                .doesNotContain("QR Controller Skill");
    }
}
