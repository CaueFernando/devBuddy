package com.devbuddy.workspace;

import com.devbuddy.agent.AgentMode;
import com.devbuddy.config.DevBuddySettingsService;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

/**
 * Creates Antigravity-style local projects (directory scaffolding + {@code .gitignore} + {@code README.md} + Git init).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProjectService {

    private static final Pattern VALID_PROJECT_NAME = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,99}$");

    private final DevBuddySettingsService settingsService;
    private final GitCheckpointService gitCheckpointService;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CreateProjectRequest {
        private String name;
        private String parentPath;
        private String description;
        @Builder.Default
        private Boolean initGit = true;
        @Builder.Default
        private Boolean createSession = true;
        private String model;
        private String plannerModel;
        private AgentMode mode;

        public boolean shouldInitGit() {
            return initGit == null || initGit;
        }

        public boolean shouldCreateSession() {
            return createSession == null || createSession;
        }
    }

    public record CreateProjectResult(
            String name,
            String workspacePath,
            boolean gitInitialized,
            String warning
    ) {
    }

    public CreateProjectResult createProject(CreateProjectRequest request) {
        if (request == null || request.getName() == null || request.getName().isBlank()) {
            throw new IllegalArgumentException("Informe o nome do projeto.");
        }
        String name = request.getName().trim();
        if (!VALID_PROJECT_NAME.matcher(name).matches() || name.contains("..")) {
            throw new IllegalArgumentException(
                    "Nome de projeto inválido: '" + name + "'. Use letras, números, '-', '_' ou '.' sem espaços."
            );
        }

        String parentRaw = (request.getParentPath() != null && !request.getParentPath().isBlank())
                ? request.getParentPath().trim()
                : settingsService.getEffectiveProjectsRoot();

        Path parentDir = Path.of(parentRaw).toAbsolutePath().normalize();
        try {
            Files.createDirectories(parentDir);
        } catch (IOException e) {
            throw new IllegalArgumentException("Não foi possível criar/acessar a pasta base: " + parentDir + " (" + e.getMessage() + ")");
        }

        Path projectDir = parentDir.resolve(name).normalize();
        if (!parentDir.equals(projectDir.getParent())) {
            throw new IllegalArgumentException("Nome de projeto inválido.");
        }
        if (Files.exists(projectDir)) {
            throw new IllegalArgumentException("Já existe uma pasta ou arquivo com esse nome: " + projectDir);
        }

        try {
            Files.createDirectories(projectDir);
        } catch (IOException e) {
            throw new IllegalStateException("Falha ao criar pasta do projeto: " + e.getMessage(), e);
        }

        settingsService.updateProjectsRoot(parentDir.toString());

        boolean gitInitialized = false;
        String warning = null;

        if (request.shouldInitGit()) {
            if (!gitCheckpointService.isGitAvailable()) {
                warning = "Git não encontrado neste sistema; pasta criada sem repositório Git.";
            } else {
                gitInitialized = gitCheckpointService.initializeNewProjectRepository(
                        projectDir, name, request.getDescription());
                if (!gitInitialized) {
                    warning = "Pasta criada, mas não foi possível inicializar o repositório Git local.";
                }
            }
        }

        log.info("Created DevBuddy project '{}' at {} (git={})", name, projectDir, gitInitialized);

        return new CreateProjectResult(
                name,
                projectDir.toString(),
                gitInitialized,
                warning
        );
    }
}
