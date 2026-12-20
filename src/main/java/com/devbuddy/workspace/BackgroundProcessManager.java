package com.devbuddy.workspace;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Manages asynchronous background processes (e.g., Spring Boot Tomcat, Vite, Node dev servers)
 * scoped to DevBuddy sessions, redirecting output to {@code .devbuddy/logs/<id>.log} so tools
 * never hang until timeout and orphan processes are reliably terminated.
 */
@Slf4j
@Service
public class BackgroundProcessManager {

    private static final int MAX_MEMORY_TAIL_LINES = 500;
    private static final int DEFAULT_TAIL_LINES = 120;
    private static final int MIN_TAIL_LINES = 10;
    private static final int MAX_TAIL_LINES = 400;

    private static final Pattern BUILT_IN_READY_PATTERN = Pattern.compile(
            "(?i)(Tomcat started on port|Netty started on port|Undertow started on port|Jetty started on port|"
                    + "Started .+ in [0-9.,]+ seconds|Local:\\s+https?://|Listening on (?:https?://|0\\.0\\.0\\.0|127\\.0\\.0\\.1|localhost)|"
                    + "Uvicorn running on|Serving HTTP on|Application startup complete)"
    );

    private static final Pattern SERVER_LISTENING_PATTERN = Pattern.compile(
            "(?i)(Tomcat started on port|Netty started on port|Undertow started on port|Jetty started on port|"
                    + "Local:\\s+https?://|Listening on (?:https?://|0\\.0\\.0\\.0|127\\.0\\.0\\.1|localhost)|"
                    + "Uvicorn running on|Serving HTTP on|Running on https?://)"
    );

    private static final Pattern BLOCKING_SERVER_CMD_PATTERN = Pattern.compile(
            "(?i)(spring-boot:run|\\bbootRun\\b|\\bnpm\\s+(?:run\\s+)?(?:dev|start)\\b|"
                    + "\\byarn\\s+(?:run\\s+)?dev\\b|\\bpnpm\\s+(?:run\\s+)?dev\\b|"
                    + "\\bnext\\s+dev\\b|\\bng\\s+serve\\b|\\bvite\\b(?!\\s+build)|"
                    + "\\buvicorn\\b|\\bflask\\s+run\\b|http\\.server\\b|"
                    + "manage\\.py\\s+runserver\\b|\\bnodemon\\b|\\bwebpack\\s+serve\\b)"
    );

    private static final Pattern TEST_CMD_PATTERN = Pattern.compile(
            "(?i)(\\bmvn\\b.*\\b(?:test|verify)\\b|\\bgradle\\b.*\\btest\\b|"
                    + "\\bnpm\\s+(?:run\\s+)?test\\b|\\bpytest\\b|\\bjest\\b|\\bvitest\\b)"
    );

    private static final Pattern BUILD_ONLY_CMD_PATTERN = Pattern.compile(
            "(?i)(\\bmvn\\b.*\\b(?:test|verify|package|compile|install|clean)\\b|"
                    + "\\bgradle\\b.*\\b(?:test|build|compile|check)\\b|"
                    + "\\bnpm\\s+run\\s+(?:build|test|lint)\\b)"
    );

    public record ProcessSnapshot(
            String id,
            String sessionId,
            String command,
            String workDir,
            String logFile,
            boolean running,
            Integer exitCode,
            boolean readyDetected,
            long uptimeSeconds,
            String logOutput
    ) {
        public String toFormattedText() {
            String status = running ? "RUNNING" : "EXITED (exit code: " + (exitCode == null ? "?" : exitCode) + ")";
            StringBuilder sb = new StringBuilder();
            sb.append("process_id: ").append(id).append("\n");
            sb.append("status: ").append(status).append("\n");
            sb.append("ready_detected: ").append(readyDetected).append("\n");
            sb.append("uptime_seconds: ").append(uptimeSeconds).append("\n");
            sb.append("log_file: ").append(logFile).append("\n");
            sb.append("command: ").append(command).append("\n");
            sb.append("--- logs ---\n");
            sb.append(logOutput == null || logOutput.isBlank() ? "(sem saída registrada ainda)" : logOutput);
            return sb.toString().trim();
        }
    }

    private static final class ManagedProcess {
        final String id;
        final String sessionId;
        final String command;
        final Path workDir;
        final Path logFile;
        final Process process;
        final Instant startedAt;
        final AtomicBoolean readyDetected;
        final Deque<String> tailLines = new ArrayDeque<>();
        volatile Thread readerThread;

        ManagedProcess(
                String id,
                String sessionId,
                String command,
                Path workDir,
                Path logFile,
                Process process,
                Instant startedAt,
                boolean initialReady
        ) {
            this.id = id;
            this.sessionId = sessionId;
            this.command = command;
            this.workDir = workDir;
            this.logFile = logFile;
            this.process = process;
            this.startedAt = startedAt;
            this.readyDetected = new AtomicBoolean(initialReady);
        }

        void appendTailLine(String line) {
            synchronized (tailLines) {
                if (tailLines.size() >= MAX_MEMORY_TAIL_LINES) {
                    tailLines.removeFirst();
                }
                tailLines.addLast(line);
            }
        }

        String readTail(int maxLines) {
            int limit = Math.clamp(maxLines, MIN_TAIL_LINES, MAX_TAIL_LINES);
            if (Files.exists(logFile)) {
                try {
                    List<String> all = Files.readAllLines(logFile, StandardCharsets.UTF_8);
                    int start = Math.max(0, all.size() - limit);
                    return String.join("\n", all.subList(start, all.size()));
                } catch (IOException ignored) {
                    // Fall back to in-memory buffer.
                }
            }
            synchronized (tailLines) {
                int skip = Math.max(0, tailLines.size() - limit);
                return tailLines.stream().skip(skip).reduce((a, b) -> a + "\n" + b).orElse("");
            }
        }

        ProcessSnapshot snapshot(int maxLines) {
            boolean alive = process.isAlive();
            Integer exitCode = alive ? null : safeExitCode(process);
            long uptime = Math.max(0L, Duration.between(startedAt, Instant.now()).getSeconds());
            return new ProcessSnapshot(
                    id,
                    sessionId,
                    command,
                    workDir.toString(),
                    logFile.toString(),
                    alive,
                    exitCode,
                    readyDetected.get(),
                    uptime,
                    readTail(maxLines)
            );
        }
    }

    private final ConcurrentHashMap<String, ManagedProcess> processes = new ConcurrentHashMap<>();
    private final AtomicInteger counter = new AtomicInteger(0);

    public ProcessSnapshot startProcess(
            String sessionId,
            Path workDir,
            String command,
            int startupWaitSeconds,
            String readyRegex
    ) {
        String safeSessionId = normalizeSessionId(sessionId);
        Path normalizedDir = workDir.toAbsolutePath().normalize();
        String id = "bg-" + counter.incrementAndGet();
        Path logFile = createLogFile(normalizedDir, id);

        boolean isWindows = isWindows();
        String effectiveCommand = isWindows
                ? "[Console]::OutputEncoding = [System.Text.Encoding]::UTF8; $OutputEncoding = [System.Text.Encoding]::UTF8; " + command
                : command;
        ProcessBuilder pb = isWindows
                ? new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", effectiveCommand)
                : new ProcessBuilder("sh", "-c", effectiveCommand);
        pb.directory(normalizedDir.toFile());
        pb.redirectErrorStream(true);

        Process process;
        try {
            process = pb.start();
        } catch (IOException e) {
            throw new IllegalStateException("Falha ao iniciar processo em background: " + e.getMessage(), e);
        }

        Pattern customPattern = compileOptionalPattern(readyRegex);
        ManagedProcess managed = new ManagedProcess(
                id, safeSessionId, command, normalizedDir, logFile, process, Instant.now(), false
        );
        processes.put(id, managed);

        Thread reader = Thread.ofVirtual().name("bg-log-" + id).start(() -> streamToLog(managed, customPattern));
        managed.readerThread = reader;

        int waitSecs = Math.clamp(startupWaitSeconds, 1, 30);
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(waitSecs);
        boolean readySeen = false;
        while (System.nanoTime() < deadlineNanos) {
            if (!process.isAlive()) {
                break;
            }
            if (managed.readyDetected.get() && !readySeen) {
                readySeen = true;
                sleepQuietly(400);
                break;
            }
            sleepQuietly(150);
        }
        if (!process.isAlive()) {
            try {
                reader.join(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return managed.snapshot(DEFAULT_TAIL_LINES);
    }

    /**
     * Adopts an already running synchronous process that started listening on a port,
     * continuing to stream its remaining stdout/stderr to a log file under {@code .devbuddy/logs/}.
     */
    public ProcessSnapshot registerAdoptedProcess(
            String sessionId,
            Path workDir,
            String command,
            Process process,
            String initialOutput,
            BufferedReader remainingReader
    ) {
        String safeSessionId = normalizeSessionId(sessionId);
        Path normalizedDir = workDir.toAbsolutePath().normalize();
        String id = "bg-" + counter.incrementAndGet();
        Path logFile = createLogFile(normalizedDir, id);

        ManagedProcess managed = new ManagedProcess(
                id, safeSessionId, command, normalizedDir, logFile, process, Instant.now(), true
        );
        if (initialOutput != null && !initialOutput.isEmpty()) {
            try {
                Files.writeString(
                        logFile,
                        initialOutput.endsWith("\n") ? initialOutput : initialOutput + "\n",
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.TRUNCATE_EXISTING
                );
            } catch (IOException e) {
                log.warn("Could not write initial adopted log {}: {}", logFile, e.getMessage());
            }
            for (String line : initialOutput.split("\\R")) {
                managed.appendTailLine(line);
            }
        }

        processes.put(id, managed);
        Thread reader = Thread.ofVirtual().name("bg-log-" + id).start(() -> appendRemainingToLog(managed, remainingReader));
        managed.readerThread = reader;
        return managed.snapshot(DEFAULT_TAIL_LINES);
    }

    public ProcessSnapshot readLogs(String sessionId, String processId, int tailLines) {
        ManagedProcess managed = requireOwnedProcess(sessionId, processId);
        return managed.snapshot(tailLines);
    }

    public List<ProcessSnapshot> listProcesses(String sessionId) {
        String safeSessionId = normalizeSessionId(sessionId);
        List<ProcessSnapshot> result = new ArrayList<>();
        for (ManagedProcess mp : processes.values()) {
            if (safeSessionId.equals(mp.sessionId)) {
                result.add(mp.snapshot(20));
            }
        }
        result.sort(Comparator.comparing(ProcessSnapshot::id));
        return result;
    }

    public ProcessSnapshot stopProcess(String sessionId, String processId) {
        ManagedProcess managed = requireOwnedProcess(sessionId, processId);
        destroyTree(managed.process);
        try {
            managed.process.waitFor(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        Thread reader = managed.readerThread;
        if (reader != null) {
            try {
                reader.join(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        ProcessSnapshot snap = managed.snapshot(DEFAULT_TAIL_LINES);
        processes.remove(managed.id);
        return snap;
    }

    public int stopAllForSession(String sessionId) {
        String safeSessionId = normalizeSessionId(sessionId);
        List<ManagedProcess> toStop = processes.values().stream()
                .filter(mp -> safeSessionId.equals(mp.sessionId))
                .toList();
        int stopped = 0;
        for (ManagedProcess mp : toStop) {
            boolean wasAlive = mp.process.isAlive();
            destroyTree(mp.process);
            try {
                mp.process.waitFor(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            processes.remove(mp.id);
            if (wasAlive) {
                stopped++;
            }
        }
        return stopped;
    }

    @PreDestroy
    public void stopAllOnShutdown() {
        for (ManagedProcess mp : new ArrayList<>(processes.values())) {
            destroyTree(mp.process);
        }
        processes.clear();
    }

    public static boolean isLikelyBlockingServerCommand(String command) {
        if (command == null || command.isBlank()) {
            return false;
        }
        String trimmed = command.trim();
        if (isTestCommand(trimmed)) {
            return false;
        }
        if (BUILD_ONLY_CMD_PATTERN.matcher(trimmed).find() && !trimmed.toLowerCase(Locale.ROOT).contains("spring-boot:run")) {
            return false;
        }
        return BLOCKING_SERVER_CMD_PATTERN.matcher(trimmed).find();
    }

    public static boolean isTestCommand(String command) {
        if (command == null || command.isBlank()) {
            return false;
        }
        return TEST_CMD_PATTERN.matcher(command).find();
    }

    public static boolean isServerListeningLine(String line) {
        if (line == null || line.isBlank()) {
            return false;
        }
        return SERVER_LISTENING_PATTERN.matcher(line).find();
    }

    public static boolean isBuiltInReadyLine(String line) {
        if (line == null || line.isBlank()) {
            return false;
        }
        return BUILT_IN_READY_PATTERN.matcher(line).find();
    }

    private ManagedProcess requireOwnedProcess(String sessionId, String processId) {
        if (processId == null || processId.isBlank()) {
            throw new IllegalArgumentException("Parâmetro obrigatório 'process_id' não informado.");
        }
        String safeSessionId = normalizeSessionId(sessionId);
        ManagedProcess managed = processes.get(processId.trim());
        if (managed == null || !safeSessionId.equals(managed.sessionId)) {
            throw new IllegalArgumentException("Processo em background não encontrado nesta sessão: '" + processId + "'.");
        }
        return managed;
    }

    private void streamToLog(ManagedProcess managed, Pattern customPattern) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(managed.process.getInputStream(), StandardCharsets.UTF_8));
             BufferedWriter writer = Files.newBufferedWriter(
                     managed.logFile,
                     StandardCharsets.UTF_8,
                     StandardOpenOption.CREATE,
                     StandardOpenOption.TRUNCATE_EXISTING
             )) {
            String line;
            while ((line = reader.readLine()) != null) {
                writer.write(line);
                writer.newLine();
                writer.flush();
                managed.appendTailLine(line);
                if (!managed.readyDetected.get() && matchesReady(line, customPattern)) {
                    managed.readyDetected.set(true);
                }
            }
        } catch (IOException ignored) {
            // Stream closed on termination.
        }
    }

    private void appendRemainingToLog(ManagedProcess managed, BufferedReader reader) {
        try (BufferedReader r = reader;
             BufferedWriter writer = Files.newBufferedWriter(
                     managed.logFile,
                     StandardCharsets.UTF_8,
                     StandardOpenOption.CREATE,
                     StandardOpenOption.APPEND
             )) {
            String line;
            while ((line = r.readLine()) != null) {
                writer.write(line);
                writer.newLine();
                writer.flush();
                managed.appendTailLine(line);
            }
        } catch (IOException ignored) {
            // Stream closed on termination.
        }
    }

    private static boolean matchesReady(String line, Pattern customPattern) {
        if (customPattern != null && customPattern.matcher(line).find()) {
            return true;
        }
        return BUILT_IN_READY_PATTERN.matcher(line).find();
    }

    private static Pattern compileOptionalPattern(String regex) {
        if (regex == null || regex.isBlank()) {
            return null;
        }
        try {
            return Pattern.compile(regex);
        } catch (PatternSyntaxException e) {
            log.warn("Invalid ready_pattern regex '{}': {}", regex, e.getMessage());
            return null;
        }
    }

    private static Path createLogFile(Path workDir, String id) {
        Path logsDir = workDir.resolve(".devbuddy").resolve("logs");
        try {
            Files.createDirectories(logsDir);
        } catch (IOException e) {
            log.warn("Could not create background logs directory {}: {}", logsDir, e.getMessage());
            try {
                return Files.createTempFile("devbuddy-" + id + "-", ".log");
            } catch (IOException ex) {
                throw new IllegalStateException("Não foi possível criar arquivo de log temporário: " + ex.getMessage(), ex);
            }
        }
        return logsDir.resolve(id + ".log");
    }

    private static String normalizeSessionId(String sessionId) {
        return (sessionId == null || sessionId.isBlank()) ? "default" : sessionId.trim();
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private static Integer safeExitCode(Process process) {
        try {
            return process.exitValue();
        } catch (IllegalThreadStateException e) {
            return null;
        }
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public static void destroyTree(Process process) {
        if (process == null) {
            return;
        }
        try {
            process.toHandle().descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
        } catch (Exception ignored) {
            // Best-effort cleanup.
        }
    }
}
