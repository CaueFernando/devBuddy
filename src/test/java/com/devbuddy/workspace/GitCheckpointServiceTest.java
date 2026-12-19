package com.devbuddy.workspace;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class GitCheckpointServiceTest {

    private final GitCheckpointService gitService = new GitCheckpointService();

    @Test
    void initializesRepoCommitsCheckpointDiffsAndRollsBackPreservingProgressLog(@TempDir Path workspace) throws Exception {
        assertThat(gitService.isGitAvailable()).isTrue();
        Files.writeString(workspace.resolve("App.java"), "class App { int v = 1; }\n", StandardCharsets.UTF_8);

        assertThat(gitService.ensureRepository(workspace)).isTrue();
        Optional<String> baseHash = gitService.getHeadHash(workspace);
        assertThat(baseHash).isPresent();

        // Save progress log that must survive rollback.
        Files.createDirectories(workspace.resolve(".devbuddy"));
        Files.writeString(workspace.resolve(".devbuddy/progress.md"), "# Progress\n- m1 started\n", StandardCharsets.UTF_8);

        // Apply good change and commit checkpoint.
        Files.writeString(workspace.resolve("App.java"), "class App { int v = 2; }\n", StandardCharsets.UTF_8);
        String diff = gitService.getDiffSummary(workspace, baseHash.get());
        assertThat(diff).contains("App.java").contains("-class App { int v = 1; }").contains("+class App { int v = 2; }");

        Optional<String> checkpoint = gitService.createCheckpoint(workspace, "devbuddy: milestone 1");
        assertThat(checkpoint).isPresent();
        assertThat(checkpoint.get()).isNotEqualTo(baseHash.get());

        // Break workspace and rollback to milestone 1 checkpoint.
        Files.writeString(workspace.resolve("App.java"), "BROKEN", StandardCharsets.UTF_8);
        Files.writeString(workspace.resolve("trash.txt"), "remove-me", StandardCharsets.UTF_8);

        assertThat(gitService.rollbackTo(workspace, checkpoint.get())).isTrue();
        assertThat(Files.readString(workspace.resolve("App.java"))).contains("int v = 2;");
        assertThat(Files.exists(workspace.resolve("trash.txt"))).isFalse();
        assertThat(Files.readString(workspace.resolve(".devbuddy/progress.md"))).contains("m1 started");
    }
}
