package com.devbuddy.workspace;

import com.devbuddy.agent.GoalState;
import com.devbuddy.agent.RequirementSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class WorkspaceContextServiceTest {

    private final WorkspaceContextService service = new WorkspaceContextService(
            new GitCheckpointService(), new ObjectMapper());

    @Test
    void detectsEmptyWorkspace(@TempDir Path tempDir) {
        String block = service.buildWorkspaceContextBlock(tempDir);
        assertThat(block)
                .contains("CONTEXTO DO PROJETO (WORKSPACE):")
                .contains("WORKSPACE VAZIO");
    }

    @Test
    void detectsMavenStackPortAndIgnoresBuildDirs(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("pom.xml"), """
                <project>
                  <parent>
                    <groupId>org.springframework.boot</groupId>
                    <artifactId>spring-boot-starter-parent</artifactId>
                    <version>3.5.0</version>
                  </parent>
                  <groupId>com.example</groupId>
                  <artifactId>jsnes-web</artifactId>
                  <name>JSnes Web</name>
                  <properties>
                    <java.version>21</java.version>
                  </properties>
                  <dependencies>
                    <dependency>
                      <groupId>org.springframework.boot</groupId>
                      <artifactId>spring-boot-starter-web</artifactId>
                    </dependency>
                  </dependencies>
                </project>
                """, StandardCharsets.UTF_8);
        Path props = tempDir.resolve("src/main/resources/application.properties");
        Files.createDirectories(props.getParent());
        Files.writeString(props, "server.port=8081\n", StandardCharsets.UTF_8);

        Path appJs = tempDir.resolve("src/main/resources/static/app.js");
        Files.createDirectories(appJs.getParent());
        Files.writeString(appJs, "console.log('ok');", StandardCharsets.UTF_8);

        Path targetFile = tempDir.resolve("target/classes/App.class");
        Files.createDirectories(targetFile.getParent());
        Files.writeString(targetFile, "binary", StandardCharsets.UTF_8);

        Path nodeMod = tempDir.resolve("node_modules/pkg/index.js");
        Files.createDirectories(nodeMod.getParent());
        Files.writeString(nodeMod, "module.exports = {};", StandardCharsets.UTF_8);

        String block = service.buildWorkspaceContextBlock(tempDir);
        assertThat(block)
                .contains("PROJETO EXISTENTE")
                .contains("Maven (JSnes Web · com.example:jsnes-web)")
                .contains("Java 21")
                .contains("Spring Boot 3.5.0")
                .contains("spring-boot-starter-web")
                .contains("server.port=8081")
                .contains("src/main/resources/static/app.js")
                .doesNotContain("target/classes/App.class")
                .doesNotContain("node_modules/pkg/index.js");
    }

    @Test
    void detectsNodePackageJsonStack(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("package.json"), """
                {
                  "name": "snes-arcade",
                  "description": "Web emulator frontend",
                  "scripts": { "dev": "vite", "build": "vite build" },
                  "dependencies": { "react": "^19.0.0" },
                  "devDependencies": { "vite": "^6.0.0" }
                }
                """, StandardCharsets.UTF_8);

        String block = service.buildWorkspaceContextBlock(tempDir);
        assertThat(block)
                .contains("Node.js (snes-arcade)")
                .contains("Web emulator frontend")
                .contains("dev")
                .contains("react")
                .contains("vite");
    }

    @Test
    void respectsDocumentPriorityProjectMdOverAgentsMdAndReadme(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("README.md"), "README_MARKER", StandardCharsets.UTF_8);
        String readmeBlock = service.buildWorkspaceContextBlock(tempDir);
        assertThat(readmeBlock).contains("README.md:").contains("README_MARKER");

        Files.writeString(tempDir.resolve("AGENTS.md"), "AGENTS_MARKER", StandardCharsets.UTF_8);
        String agentsBlock = service.buildWorkspaceContextBlock(tempDir);
        assertThat(agentsBlock).contains("AGENTS.md").contains("AGENTS_MARKER").doesNotContain("README_MARKER");

        service.saveProjectContextFile(tempDir, "PROJECT_MD_MARKER");
        String projectBlock = service.buildWorkspaceContextBlock(tempDir);
        assertThat(projectBlock)
                .contains(".devbuddy/project.md")
                .contains("PROJECT_MD_MARKER")
                .doesNotContain("AGENTS_MARKER");
    }

    @Test
    void upsertAutoProjectContextCreatesAndPreservesUserNotes(@TempDir Path tempDir) {
        GoalState firstGoal = GoalState.builder()
                .goalPrompt("Criar emulador SNES com controle")
                .targetPort(8081)
                .architectureContract("index.html + app.js + RomController")
                .uiSpec("Tema escuro arcade")
                .requirements(List.of(RequirementSpec.builder()
                        .id("REQ-01")
                        .title("Carregar ROM")
                        .status("done")
                        .build()))
                .build();

        service.upsertAutoProjectContext(tempDir, firstGoal);
        String initial = service.readProjectContextFile(tempDir);
        assertThat(initial)
                .contains(WorkspaceContextService.AUTO_START_MARKER)
                .contains(WorkspaceContextService.AUTO_END_MARKER)
                .contains("**Porta alvo:** 8081")
                .contains("REQ-01: Carregar ROM [done]")
                .contains("## Notas do Usuário");

        String userEdited = initial + "\nRegra fixa: nunca quebrar o mapeamento do gamepad Xbox.\n";
        service.saveProjectContextFile(tempDir, userEdited);

        GoalState secondGoal = GoalState.builder()
                .goalPrompt("Corrigir joystick")
                .targetPort(8082)
                .architectureContract("index.html + gamepad.js")
                .requirements(List.of(RequirementSpec.builder()
                        .id("REQ-02")
                        .title("Corrigir gamepad")
                        .status("in_progress")
                        .build()))
                .build();

        service.upsertAutoProjectContext(tempDir, secondGoal);
        String updated = service.readProjectContextFile(tempDir);
        assertThat(updated)
                .contains("**Porta alvo:** 8082")
                .contains("REQ-02: Corrigir gamepad [in_progress]")
                .doesNotContain("REQ-01: Carregar ROM [done]")
                .contains("Regra fixa: nunca quebrar o mapeamento do gamepad Xbox.");
    }
}
