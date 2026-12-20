package com.devbuddy.workspace;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class BackgroundProcessManagerTest {

    @Test
    void classifiesBlockingServerCommandsWithoutFlaggingTestsOrBuilds() {
        assertThat(BackgroundProcessManager.isLikelyBlockingServerCommand("mvn spring-boot:run")).isTrue();
        assertThat(BackgroundProcessManager.isLikelyBlockingServerCommand("mvn spring-boot:run \"-Dspring-boot.run.arguments=--server.port=8081\"")).isTrue();
        assertThat(BackgroundProcessManager.isLikelyBlockingServerCommand("npm run dev")).isTrue();
        assertThat(BackgroundProcessManager.isLikelyBlockingServerCommand("npx vite")).isTrue();
        assertThat(BackgroundProcessManager.isLikelyBlockingServerCommand("python -m http.server 8081")).isTrue();
        assertThat(BackgroundProcessManager.isLikelyBlockingServerCommand("uvicorn app:main")).isTrue();

        assertThat(BackgroundProcessManager.isLikelyBlockingServerCommand("mvn test")).isFalse();
        assertThat(BackgroundProcessManager.isLikelyBlockingServerCommand("mvn verify")).isFalse();
        assertThat(BackgroundProcessManager.isLikelyBlockingServerCommand("mvn \"-DskipTests\" package")).isFalse();
        assertThat(BackgroundProcessManager.isLikelyBlockingServerCommand("gradle test")).isFalse();
        assertThat(BackgroundProcessManager.isLikelyBlockingServerCommand("npm test")).isFalse();
        assertThat(BackgroundProcessManager.isLikelyBlockingServerCommand("npm run build")).isFalse();
        assertThat(BackgroundProcessManager.isLikelyBlockingServerCommand("npx vite build")).isFalse();

        assertThat(BackgroundProcessManager.isServerListeningLine("Tomcat started on port 8081 (http)")).isTrue();
        assertThat(BackgroundProcessManager.isServerListeningLine("  ➜  Local:   http://localhost:5173/")).isTrue();
        assertThat(BackgroundProcessManager.isServerListeningLine("Started MyAppTests in 1.23 seconds")).isFalse();
    }

    @Test
    void startsDetectsReadyReadsLogsAndStopsProcess(@TempDir Path workspace) {
        BackgroundProcessManager manager = new BackgroundProcessManager();
        boolean isWindows = System.getProperty("os.name", "").toLowerCase().contains("win");
        String cmd = isWindows
                ? "Write-Output 'Local: http://localhost:19999/'; Start-Sleep -Seconds 30"
                : "echo 'Local: http://localhost:19999/'; sleep 30";

        try {
            BackgroundProcessManager.ProcessSnapshot started =
                    manager.startProcess("s-bg", workspace, cmd, 8, null);

            assertThat(started.running()).isTrue();
            assertThat(started.readyDetected()).isTrue();
            assertThat(started.logOutput()).contains("Local: http://localhost:19999/");
            assertThat(Files.exists(Path.of(started.logFile()))).isTrue();

            assertThat(manager.listProcesses("s-bg")).hasSize(1);
            assertThat(manager.listProcesses("other-session")).isEmpty();

            BackgroundProcessManager.ProcessSnapshot logs = manager.readLogs("s-bg", started.id(), 50);
            assertThat(logs.logOutput()).contains("Local: http://localhost:19999/");

            BackgroundProcessManager.ProcessSnapshot stopped = manager.stopProcess("s-bg", started.id());
            assertThat(stopped.running()).isFalse();
            assertThat(manager.listProcesses("s-bg")).isEmpty();
        } finally {
            manager.stopAllForSession("s-bg");
        }
    }

    @Test
    void stopAllForSessionTerminatesAllActiveProcesses(@TempDir Path workspace) {
        BackgroundProcessManager manager = new BackgroundProcessManager();
        boolean isWindows = System.getProperty("os.name", "").toLowerCase().contains("win");
        String cmd = isWindows
                ? "Write-Output 'ready'; Start-Sleep -Seconds 30"
                : "echo 'ready'; sleep 30";

        try {
            manager.startProcess("s-all", workspace, cmd, 2, "ready");
            manager.startProcess("s-all", workspace, cmd, 2, "ready");
            assertThat(manager.listProcesses("s-all")).hasSize(2);

            int stopped = manager.stopAllForSession("s-all");
            assertThat(stopped).isEqualTo(2);
            assertThat(manager.listProcesses("s-all")).isEmpty();
        } finally {
            manager.stopAllOnShutdown();
        }
    }
}
