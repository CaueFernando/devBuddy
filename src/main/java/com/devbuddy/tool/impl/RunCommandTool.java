package com.devbuddy.tool.impl;

import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.tool.AgentTool;
import com.devbuddy.tool.ToolContext;
import com.devbuddy.tool.ToolResult;
import com.devbuddy.workspace.BackgroundProcessManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * Executes a shell command inside the workspace root with timeout, cancellation cleanup,
 * and automatic background promotion for long-running servers (Tomcat, Vite, Node, etc.).
 */
@Slf4j
@Component
public class RunCommandTool implements AgentTool {

    private static final Pattern KILL_VERB_PATTERN = Pattern.compile(
            "(?i)\\b(stop-process|taskkill|kill-process|tskill|kill|fuser\\s+-k|kill-port)\\b"
    );
    private static final Pattern MASS_KILL_JAVA_PATTERN = Pattern.compile(
            "(?is)("
                    + "stop-process[^\\r\\n;|]*-name\\s+[\"']?javaw?(?:\\.exe|\\*)?[\"']?(?:\\s|$|[;|])"
                    + "|get-process\\s+(?:-name\\s+)?[\"']?javaw?(?:\\.exe|\\*)?[\"']?[^\\r\\n]*\\|\\s*stop-process"
                    + "|taskkill[^\\r\\n]*/im\\s+[\"']?javaw?(?:\\.exe|\\*)?[\"']?(?:\\s|$|[;|])"
                    + "|\\b(pkill|killall)\\b[^\\r\\n]*\\bjavaw?(?:\\.exe)?\\b"
                    + "|wmic\\s+process\\s+where[^\\r\\n]*java[^\\r\\n]*\\bdelete\\b"
                    + ")"
    );

    private final DevBuddyProperties properties;
    private final BackgroundProcessManager backgroundProcessManager;
    private final int protectedPort;

    public RunCommandTool(DevBuddyProperties properties) {
        this(properties, new BackgroundProcessManager(), 8080);
    }

    public RunCommandTool(DevBuddyProperties properties, BackgroundProcessManager backgroundProcessManager) {
        this(properties, backgroundProcessManager, 8080);
    }

    @Autowired
    public RunCommandTool(
            DevBuddyProperties properties,
            BackgroundProcessManager backgroundProcessManager,
            @Value("${server.port:8080}") int serverPort
    ) {
        this.properties = properties;
        this.backgroundProcessManager = backgroundProcessManager;
        this.protectedPort = serverPort > 0 ? serverPort : 8080;
    }

    static Optional<String> detectProtectedProcessKillViolation(String command, int protectedPort, long selfPid) {
        if (command == null || command.isBlank()) {
            return Optional.empty();
        }
        String lower = command.toLowerCase(Locale.ROOT);
        int port = protectedPort > 0 ? protectedPort : 8080;
        int suggestedPort = port + 1;

        if (MASS_KILL_JAVA_PATTERN.matcher(command).find()) {
            return Optional.of("BLOQUEADO: comandos que encerram processos Java em massa (ex.: Stop-Process -Name java / taskkill /IM java.exe / pkill java) "
                    + "matam o próprio DevBuddy (porta " + port + "). Use `manage_background_process` (action='stop') para encerrar apenas processos iniciados pela sessão "
                    + "ou inicie sua aplicação em outra porta (ex.: " + suggestedPort + ", 3001).");
        }

        boolean hasKillVerb = KILL_VERB_PATTERN.matcher(lower).find();
        if (!hasKillVerb) {
            return Optional.empty();
        }

        if (selfPid > 0) {
            Pattern selfPidPattern = Pattern.compile("(?<!\\d)" + selfPid + "(?!\\d)");
            if (selfPidPattern.matcher(command).find()) {
                return Optional.of("BLOQUEADO: este comando tenta encerrar o PID " + selfPid + ", que pertence ao próprio DevBuddy (porta " + port + "). "
                        + "A porta e o processo do DevBuddy JAMAIS podem ser encerrados. Use `manage_background_process` (action='stop') e suba sua aplicação em outra porta (ex.: " + suggestedPort + ", 3001).");
            }
        }

        Pattern portRefPattern = Pattern.compile(
                "(?i)("
                        + "localport\\s*(?::|=|\\s)\\s*" + port + "\\b"
                        + "|:" + port + "\\b"
                        + "|\\bport\\s+" + port + "\\b"
                        + "|\\b" + port + "/tcp\\b"
                        + "|kill-port\\s+" + port + "\\b"
                        + "|findstr[^\\r\\n]*\\b" + port + "\\b"
                        + ")"
        );
        if (portRefPattern.matcher(command).find()) {
            return Optional.of("BLOQUEADO: a porta " + port + " pertence ao próprio DevBuddy e JAMAIS pode ser fechada ou encerrada. "
                    + "Use `manage_background_process` (action='stop') para encerrar apenas o seu servidor e inicie sua aplicação em outra porta livre (ex.: --server.port=" + suggestedPort + " ou 3001).");
        }

        return Optional.empty();
    }

    @Override
    public String getName() {
        return "run_command";
    }

    @Override
    public String getDescription() {
        return "Executa um comando no terminal dentro do diretório do workspace (PowerShell no Windows, sh no Linux/Mac). Use background=true para servidores bloqueantes (Tomcat, spring-boot:run, java -jar, npm run dev), gravando a saída em .devbuddy/logs/ e retornando process_id.";
    }

    @Override
    public boolean isCommandTool() {
        return true;
    }

    @Override
    public Map<String, Object> getParametersSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "command", Map.of(
                                "type", "string",
                                "description", "Comando completo a executar no shell."
                        ),
                        "timeout_seconds", Map.of(
                                "type", "integer",
                                "description", "Timeout opcional em segundos (padrão configurado)."
                        ),
                        "background", Map.of(
                                "type", "boolean",
                                "description", "Se true, inicia o processo de forma assíncrona, grava saída em .devbuddy/logs/<id>.log e retorna process_id imediatamente após o boot."
                        ),
                        "startup_wait_seconds", Map.of(
                                "type", "integer",
                                "description", "Segundos máximos aguardando inicialização/ready quando background=true (padrão 5, 8 para Maven/Spring Boot)."
                        ),
                        "ready_pattern", Map.of(
                                "type", "string",
                                "description", "Regex opcional indicando que o servidor em background está pronto."
                        )
                ),
                "required", List.of("command")
        );
    }

    @Override
    public ToolResult execute(JsonNode arguments, ToolContext context) {
        String command = arguments.path("command").asString("");
        if (command.isBlank()) {
            return ToolResult.error("Parâmetro obrigatório 'command' não informado.");
        }

        Optional<String> protectedViolation = detectProtectedProcessKillViolation(
                command, protectedPort, ProcessHandle.current().pid());
        if (protectedViolation.isPresent()) {
            return ToolResult.error(protectedViolation.get());
        }

        Path workDir = context.getWorkspaceRoot().toAbsolutePath().normalize();
        if (!Files.exists(workDir) || !Files.isDirectory(workDir)) {
            return ToolResult.error("Diretório de workspace inválido: " + workDir);
        }

        String sessionId = context.getSession() != null ? context.getSession().getId() : "default";
        boolean explicitBackground = arguments.path("background").asBoolean(false);
        boolean autoBackground = !explicitBackground && BackgroundProcessManager.isLikelyBlockingServerCommand(command);

        if (explicitBackground || autoBackground) {
            int defaultWait = isJavaOrMavenCommand(command) ? 8 : 5;
            int startupWait = arguments.path("startup_wait_seconds").asInt(defaultWait);
            String readyPattern = arguments.path("ready_pattern").asString("");

            try {
                BackgroundProcessManager.ProcessSnapshot snap = backgroundProcessManager.startProcess(
                        sessionId, workDir, command, startupWait, readyPattern
                );
                String prefix = autoBackground
                        ? "[AUTO-BACKGROUND] Comando de servidor detectado e iniciado de forma assíncrona para evitar timeout.\n"
                        : "[BACKGROUND] Processo iniciado de forma assíncrona.\n";
                String guidance = snap.running()
                        ? "\n\nUse `local_http_request` / `inspect_web_page` para testar, `manage_background_process` (action='logs') para acompanhar os logs e `manage_background_process` (action='stop', process_id='" + snap.id() + "') para encerrar ao terminar."
                        : "\n\nO processo já encerrou durante a inicialização. Verifique os logs acima.";
                return ToolResult.ok(prefix + snap.toFormattedText() + guidance);
            } catch (Exception e) {
                return ToolResult.error("Falha ao iniciar processo em background: " + e.getMessage());
            }
        }

        int defaultTimeout = properties.getWorkspace().getCommandTimeoutSeconds();
        int timeoutSeconds = Math.clamp(
                arguments.path("timeout_seconds").asInt(defaultTimeout),
                5,
                Math.max(defaultTimeout, 600)
        );

        boolean isWindows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        String effectiveCommand = isWindows
                ? "[Console]::OutputEncoding = [System.Text.Encoding]::UTF8; $OutputEncoding = [System.Text.Encoding]::UTF8; " + command
                : command;
        ProcessBuilder pb = isWindows
                ? new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", effectiveCommand)
                : new ProcessBuilder("sh", "-c", effectiveCommand);
        pb.directory(workDir.toFile());
        pb.redirectErrorStream(true);

        Process process;
        try {
            process = pb.start();
        } catch (IOException e) {
            return ToolResult.error("Falha ao iniciar processo: " + e.getMessage());
        }

        AtomicBoolean adopted = new AtomicBoolean(false);
        if (context.getCancellationToken() != null) {
            context.getCancellationToken().onCancel(() -> {
                if (!adopted.get()) {
                    BackgroundProcessManager.destroyTree(process);
                }
            });
        }

        boolean isTestCmd = BackgroundProcessManager.isTestCommand(command);
        CompletableFuture<BackgroundProcessManager.ProcessSnapshot> adoptedFuture = new CompletableFuture<>();
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));

        CompletableFuture<String> outputFuture = CompletableFuture.supplyAsync(() -> {
            StringBuilder sb = new StringBuilder();
            try {
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line).append("\n");
                    if (!isTestCmd && BackgroundProcessManager.isServerListeningLine(line)) {
                        try {
                            Thread.sleep(1500);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                        if (process.isAlive()) {
                            adopted.set(true);
                            BackgroundProcessManager.ProcessSnapshot snap = backgroundProcessManager.registerAdoptedProcess(
                                    sessionId, workDir, command, process, sb.toString(), reader
                            );
                            adoptedFuture.complete(snap);
                            return sb.toString();
                        }
                    }
                }
            } catch (IOException ignored) {
                // Stream closed on destroy/cancel.
            }
            return sb.toString();
        });

        try {
            long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
            while (System.nanoTime() < deadlineNanos) {
                if (adoptedFuture.isDone()) {
                    BackgroundProcessManager.ProcessSnapshot snap = adoptedFuture.getNow(null);
                    if (snap != null) {
                        String message = "[AUTO-BACKGROUND] Servidor detectado escutando em execução e promovido para background para evitar timeout.\n"
                                + snap.toFormattedText()
                                + "\n\nUse `local_http_request` / `inspect_web_page` para testar, `manage_background_process` (action='logs') para acompanhar os logs e `manage_background_process` (action='stop', process_id='" + snap.id() + "') para encerrar ao terminar.";
                        return ToolResult.ok(message);
                    }
                }
                if (process.waitFor(150, TimeUnit.MILLISECONDS)) {
                    break;
                }
            }

            if (adoptedFuture.isDone()) {
                BackgroundProcessManager.ProcessSnapshot snap = adoptedFuture.getNow(null);
                if (snap != null) {
                    String message = "[AUTO-BACKGROUND] Servidor detectado escutando em execução e promovido para background para evitar timeout.\n"
                            + snap.toFormattedText()
                            + "\n\nUse `local_http_request` / `inspect_web_page` para testar, `manage_background_process` (action='logs') para acompanhar os logs e `manage_background_process` (action='stop', process_id='" + snap.id() + "') para encerrar ao terminar.";
                    return ToolResult.ok(message);
                }
            }

            if (process.isAlive()) {
                BackgroundProcessManager.destroyTree(process);
                String partial = outputFuture.getNow("");
                return ToolResult.error("Comando excedeu o timeout de " + timeoutSeconds + "s.\nSaída parcial:\n" + partial);
            }

            if (context.getCancellationToken() != null && context.getCancellationToken().isCancelled()) {
                BackgroundProcessManager.destroyTree(process);
                return ToolResult.error("Comando cancelado pelo usuário.");
            }

            String output = outputFuture.get(5, TimeUnit.SECONDS).trim();
            int exitCode = process.exitValue();
            String formatted = "Exit code: " + exitCode + "\n" + (output.isEmpty() ? "(sem saída)" : output);
            return exitCode == 0 ? ToolResult.ok(formatted) : ToolResult.error(formatted);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (!adopted.get()) {
                BackgroundProcessManager.destroyTree(process);
            }
            return ToolResult.error("Execução interrompida.");
        } catch (Exception e) {
            if (!adopted.get()) {
                BackgroundProcessManager.destroyTree(process);
            }
            return ToolResult.error("Erro ao coletar saída do comando: " + e.getMessage());
        } finally {
            if (!adopted.get()) {
                try {
                    reader.close();
                } catch (IOException ignored) {
                    // Best-effort close.
                }
            }
        }
    }

    private static boolean isJavaOrMavenCommand(String command) {
        String lower = command.toLowerCase(Locale.ROOT);
        return lower.contains("mvn") || lower.contains("java ") || lower.contains("gradle") || lower.contains("spring-boot");
    }
}
