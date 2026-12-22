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

    @Test
    void loadsSkillMdPacksWithMultilineYamlFrontmatterAndSkipsTemplates(@TempDir Path tempDir) throws Exception {
        Path localDir = tempDir.resolve("skills");
        Path packDir = tempDir.resolve("SkillsPct/skills/skills");
        Files.createDirectories(localDir);
        Files.createDirectories(packDir.resolve("frontend-design"));
        Files.createDirectories(packDir.resolve("academy-guide"));
        Files.createDirectories(packDir.resolve("template"));

        Files.writeString(localDir.resolve("frontend-design.md"),
                "# Local Frontend Override\nPreferir layout cockpit.", StandardCharsets.UTF_8);

        Files.writeString(packDir.resolve("frontend-design/SKILL.md"), """
                ---
                name: frontend-design
                description: External pack version that should be overridden by local skill.
                ---
                # External Frontend
                Should not win.
                """, StandardCharsets.UTF_8);

        Files.writeString(packDir.resolve("academy-guide/SKILL.md"), """
                ---
                name: academy-guide
                description: >
                  Recommends matching courses and tutorials
                  from the learning hub.
                ---
                # Academy Guide
                Detailed guide content.
                """, StandardCharsets.UTF_8);

        Files.writeString(packDir.resolve("template/SKILL.md"), """
                ---
                name: template-example
                description: Must be ignored.
                ---
                # Template
                """, StandardCharsets.UTF_8);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSkillsDir(localDir.toString());
        props.getStorage().setExtraSkillsDirs(java.util.List.of(packDir.toString()));
        SkillService service = new SkillService(props);

        var loaded = service.listSkills();
        assertThat(loaded).extracting(SkillService.SkillInfo::id)
                .containsExactly("academy-guide", "frontend-design");

        SkillService.SkillInfo overridden = service.findSkill("frontend-design").orElseThrow();
        assertThat(overridden.sourceLabel()).isEqualTo("local");
        assertThat(overridden.title()).isEqualTo("Local Frontend Override");

        SkillService.SkillInfo academy = service.findSkill("academy-guide").orElseThrow();
        assertThat(academy.sourceLabel()).isEqualTo("SkillsPct");
        assertThat(academy.description()).isEqualTo("Recommends matching courses and tutorials from the learning hub.");
    }

    @Test
    void buildsAutonomousSkillsBlockWithCoreAndOnDemandCatalog(@TempDir Path tempDir) throws Exception {
        Path localDir = tempDir.resolve("skills");
        Path packDir = tempDir.resolve("MyPack/skills");
        Path workspaceDir = tempDir.resolve("ws");
        Files.createDirectories(localDir);
        Files.createDirectories(packDir.resolve("pdf"));
        Files.createDirectories(workspaceDir);

        Files.writeString(localDir.resolve("java-springboot-25.md"),
                "# Java 25 Skill\nUse Spring Boot 4.2.1.", StandardCharsets.UTF_8);
        Files.writeString(packDir.resolve("pdf/SKILL.md"), """
                ---
                name: pdf
                description: Extract text and fill PDF forms.
                ---
                # PDF Toolkit
                VERY_LONG_BODY_ONLY_ON_DEMAND
                """, StandardCharsets.UTF_8);
        Files.writeString(workspaceDir.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSkillsDir(localDir.toString());
        props.getStorage().setExtraSkillsDirs(java.util.List.of(packDir.toString()));
        SkillService service = new SkillService(props);

        String block = service.buildAutonomousSkillsBlock(workspaceDir, "Criar endpoint REST");
        assertThat(block)
                .contains("Java 25 Skill")
                .contains("Use Spring Boot 4.2.1.")
                .contains("SKILLS DISPONÍVEIS SOB DEMANDA")
                .contains("`pdf`: Extract text and fill PDF forms.")
                .doesNotContain("VERY_LONG_BODY_ONLY_ON_DEMAND");
    }

    @Test
    void readsSkillAndCompanionFileAndBlocksPathTraversal(@TempDir Path tempDir) throws Exception {
        Path localDir = tempDir.resolve("skills");
        Path packDir = tempDir.resolve("Pack/skills");
        Files.createDirectories(localDir);
        Files.createDirectories(packDir.resolve("pdf"));

        Files.writeString(packDir.resolve("secret.txt"), "NOPE", StandardCharsets.UTF_8);
        Files.writeString(packDir.resolve("pdf/SKILL.md"), """
                ---
                name: pdf
                description: PDF tools.
                ---
                # PDF Toolkit
                Read REFERENCE.md for advanced usage.
                """, StandardCharsets.UTF_8);
        Files.writeString(packDir.resolve("pdf/REFERENCE.md"), "ADVANCED_PDF_REF", StandardCharsets.UTF_8);

        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSkillsDir(localDir.toString());
        props.getStorage().setExtraSkillsDirs(java.util.List.of(packDir.toString()));
        SkillService service = new SkillService(props);

        var mainRes = service.readSkill("pdf", null);
        assertThat(mainRes.success()).isTrue();
        assertThat(mainRes.content())
                .contains("Read REFERENCE.md for advanced usage.")
                .contains("REFERENCE.md");

        var refRes = service.readSkill("pdf", "REFERENCE.md");
        assertThat(refRes.success()).isTrue();
        assertThat(refRes.content()).contains("ADVANCED_PDF_REF");

        var traversalRes = service.readSkill("pdf", "../secret.txt");
        assertThat(traversalRes.success()).isFalse();
        assertThat(traversalRes.error()).contains("inválido");
    }
}
