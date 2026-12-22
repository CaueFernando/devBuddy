package com.devbuddy.workspace;

import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.config.DevBuddySettingsService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProjectServiceTest {

    @Test
    void createsLocalProjectWithMainBranchStarterFilesAndRejectsInvalidOrDuplicateNames(@TempDir Path tempDir) throws Exception {
        Path projectsRoot = tempDir.resolve("projects");
        DevBuddyProperties props = new DevBuddyProperties();
        props.getStorage().setSettingsFile(tempDir.resolve("settings.json").toString());
        props.getWorkspace().setProjectsRoot(projectsRoot.toString());

        ObjectMapper mapper = new ObjectMapper();
        DevBuddySettingsService settings = new DevBuddySettingsService(props, mapper);
        GitCheckpointService gitService = new GitCheckpointService();
        ProjectService projectService = new ProjectService(settings, gitService);

        ProjectService.CreateProjectResult created = projectService.createProject(
                ProjectService.CreateProjectRequest.builder()
                        .name("demo-app")
                        .parentPath(projectsRoot.toString())
                        .description("Meu app de teste")
                        .initGit(true)
                        .build()
        );

        Path projectDir = Path.of(created.workspacePath());
        assertThat(created.gitInitialized()).isTrue();
        assertThat(created.warning()).isNull();
        assertThat(Files.isRegularFile(projectDir.resolve("README.md"))).isTrue();
        assertThat(Files.readString(projectDir.resolve("README.md"))).contains("# demo-app").contains("Meu app de teste");
        assertThat(Files.isRegularFile(projectDir.resolve(".gitignore"))).isTrue();
        assertThat(Files.exists(projectDir.resolve(".git"))).isTrue();
        assertThat(gitService.getHeadHash(projectDir)).isPresent();

        // Duplicate name rejected
        assertThatThrownBy(() -> projectService.createProject(
                ProjectService.CreateProjectRequest.builder()
                        .name("demo-app")
                        .parentPath(projectsRoot.toString())
                        .build()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Já existe");

        // Invalid name rejected
        assertThatThrownBy(() -> projectService.createProject(
                ProjectService.CreateProjectRequest.builder()
                        .name("../evil")
                        .parentPath(projectsRoot.toString())
                        .build()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("inválido");
    }
}
