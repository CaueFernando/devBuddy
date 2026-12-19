package com.devbuddy.workspace;

import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.config.DevBuddySettingsService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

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
        GitHubService gitHubService = new GitHubService(HttpClient.newHttpClient(), mapper, props, settings);
        ProjectService projectService = new ProjectService(settings, gitService, gitHubService);

        ProjectService.CreateProjectResult created = projectService.createProject(
                ProjectService.CreateProjectRequest.builder()
                        .name("demo-app")
                        .parentPath(projectsRoot.toString())
                        .description("Meu app de teste")
                        .initGit(true)
                        .createGithubRepo(false)
                        .build()
        );

        Path projectDir = Path.of(created.workspacePath());
        assertThat(created.gitInitialized()).isTrue();
        assertThat(created.githubCreated()).isFalse();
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

    @Test
    void createsProjectWithGitHubRepoAndPushesToBareRemoteWithoutEmbeddingToken(@TempDir Path tempDir) throws Exception {
        Path bareRepo = tempDir.resolve("remote-repo.git");
        Files.createDirectories(bareRepo);
        Process p = new ProcessBuilder("git", "init", "--bare", "-b", "main")
                .directory(bareRepo.toFile())
                .redirectErrorStream(true)
                .start();
        assertThat(p.waitFor()).isZero();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        String bareUrl = bareRepo.toUri().toString();
        server.createContext("/user", exchange -> {
            byte[] bytes = "{\"login\":\"devuser\",\"name\":\"Dev User\",\"html_url\":\"https://github.com/devuser\"}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.createContext("/user/repos", exchange -> {
            String json = """
                    {
                      "name": "cloud-app",
                      "full_name": "devuser/cloud-app",
                      "html_url": "https://github.com/devuser/cloud-app",
                      "clone_url": "%s",
                      "private": true,
                      "default_branch": "main"
                    }
                    """.formatted(bareUrl);
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(201, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();

        try {
            Path projectsRoot = tempDir.resolve("projects");
            DevBuddyProperties props = new DevBuddyProperties();
            props.getStorage().setSettingsFile(tempDir.resolve("settings.json").toString());
            props.getWorkspace().setProjectsRoot(projectsRoot.toString());
            props.getGithub().setApiBaseUrl("http://127.0.0.1:" + port);

            ObjectMapper mapper = new ObjectMapper();
            DevBuddySettingsService settings = new DevBuddySettingsService(props, mapper);
            GitCheckpointService gitService = new GitCheckpointService();
            GitHubService gitHubService = new GitHubService(HttpClient.newHttpClient(), mapper, props, settings);
            gitHubService.connect("ghp_superSecretToken123456");

            ProjectService projectService = new ProjectService(settings, gitService, gitHubService);
            ProjectService.CreateProjectResult created = projectService.createProject(
                    ProjectService.CreateProjectRequest.builder()
                            .name("cloud-app")
                            .parentPath(projectsRoot.toString())
                            .description("Synced repo")
                            .initGit(true)
                            .createGithubRepo(true)
                            .privateRepo(true)
                            .build()
            );

            assertThat(created.gitInitialized()).isTrue();
            assertThat(created.githubCreated()).isTrue();
            assertThat(created.pushed()).isTrue();
            assertThat(created.githubFullName()).isEqualTo("devuser/cloud-app");
            assertThat(created.warning()).isNull();

            Path gitConfig = Path.of(created.workspacePath()).resolve(".git/config");
            assertThat(Files.readString(gitConfig)).doesNotContain("superSecretToken123456");

            // Confirm commit actually landed in bare remote
            Process logProc = new ProcessBuilder("git", "log", "-1", "--oneline", "main")
                    .directory(bareRepo.toFile())
                    .redirectErrorStream(true)
                    .start();
            String logOut = new String(logProc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(logProc.waitFor()).isZero();
            assertThat(logOut).contains("chore: initial commit");

            // Also verify pushWorkspace succeeds cleanly
            GitCheckpointService.GitPushResult pushAgain = projectService.pushWorkspace(created.workspacePath());
            assertThat(pushAgain.success()).isTrue();
        } finally {
            server.stop(0);
        }
    }
}
