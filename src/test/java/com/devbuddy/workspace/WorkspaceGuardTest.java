package com.devbuddy.workspace;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkspaceGuardTest {

    private final WorkspaceGuard guard = new WorkspaceGuard();

    @Test
    void allowsRelativePathsInsideWorkspace(@TempDir Path tempDir) {
        Path resolved = guard.resolveSafe(tempDir, "src/main/App.java");
        assertThat(resolved).isEqualTo(tempDir.toAbsolutePath().normalize().resolve("src/main/App.java"));
        assertThat(guard.relativize(tempDir, resolved)).isEqualTo("src/main/App.java");
    }

    @Test
    void rejectsPathTraversalOutsideWorkspace(@TempDir Path tempDir) {
        assertThatThrownBy(() -> guard.resolveSafe(tempDir, "../secret.txt"))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("Acesso negado");
    }
}
