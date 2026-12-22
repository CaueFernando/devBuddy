package com.devbuddy.workspace;

import com.devbuddy.agent.GoalState;
import com.devbuddy.agent.Milestone;
import com.devbuddy.agent.RequirementSpec;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Builds a fast, zero-LLM deterministic snapshot of the active workspace (identity, stack,
 * compact file tree, recent commits, and project instructions document) and manages the
 * persistent {@code .devbuddy/project.md} file inside each workspace.
 */
@Slf4j
@Service
public class WorkspaceContextService {

    public static final String PROJECT_CONTEXT_RELATIVE_PATH = ".devbuddy/project.md";
    public static final String AUTO_START_MARKER = "<!-- DEVBUDDY:AUTO-START -->";
    public static final String AUTO_END_MARKER = "<!-- DEVBUDDY:AUTO-END -->";

    private static final Set<String> IGNORED_DIRS = Set.of(
            ".git", "target", "build", "node_modules", "dist", "out",
            ".idea", ".vscode", ".gradle", ".mvn", ".devbuddy",
            "__pycache__", ".venv", "venv"
    );

    private static final int MAX_FILES_IN_TREE = 40;
    private static final int MAX_TREE_DEPTH = 5;
    private static final int MAX_CONTEXT_BLOCK_CHARS = 2800;

    private static final Pattern XML_TAG_PATTERN = Pattern.compile("<artifactId>\\s*([^<\\s]+)\\s*</artifactId>");
    private static final Pattern XML_GROUP_PATTERN = Pattern.compile("<groupId>\\s*([^<\\s]+)\\s*</groupId>");
    private static final Pattern XML_NAME_PATTERN = Pattern.compile("<name>\\s*([^<]+?)\\s*</name>");
    private static final Pattern XML_JAVA_VERSION_PATTERN = Pattern.compile("<java\\.version>\\s*([^<\\s]+)\\s*</java\\.version>");
    private static final Pattern XML_PARENT_BLOCK_PATTERN = Pattern.compile("(?s)<parent>(.*?)</parent>");
    private static final Pattern XML_DEPENDENCIES_BLOCK_PATTERN = Pattern.compile("(?s)<dependencies>(.*?)</dependencies>");
    private static final Pattern XML_VERSION_PATTERN = Pattern.compile("<version>\\s*([^<\\s]+)\\s*</version>");
    private static final Pattern PROPS_PORT_PATTERN = Pattern.compile("(?m)^\\s*server\\.port\\s*=\\s*(\\d+)\\s*$");
    private static final Pattern YML_SERVER_PORT_PATTERN = Pattern.compile("(?ms)^server:\\s*(?:\\R[ \\t]+[^\\r\\n]+)*?\\R[ \\t]+port:\\s*(\\d+)\\b");

    private final GitCheckpointService gitCheckpointService;
    private final ObjectMapper objectMapper;

    public WorkspaceContextService() {
        this(new GitCheckpointService(), new ObjectMapper());
    }

    @Autowired
    public WorkspaceContextService(GitCheckpointService gitCheckpointService, ObjectMapper objectMapper) {
        this.gitCheckpointService = gitCheckpointService != null ? gitCheckpointService : new GitCheckpointService();
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
    }

    /**
     * Builds a concise, prompt-ready {@code CONTEXTO DO PROJETO (WORKSPACE)} snapshot.
     */
    public String buildWorkspaceContextBlock(Path workspaceRoot) {
        if (workspaceRoot == null || !Files.isDirectory(workspaceRoot)) {
            return "";
        }
        Path root = workspaceRoot.toAbsolutePath().normalize();
        List<String> files = collectRelevantFiles(root, MAX_FILES_IN_TREE, MAX_TREE_DEPTH);
        boolean existingProject = !files.isEmpty();
        String folderName = root.getFileName() != null ? root.getFileName().toString() : root.toString();
        String stackSummary = detectStackSummary(root);
        List<String> recentCommits = gitCheckpointService.getRecentCommits(root, 5);

        StringBuilder sb = new StringBuilder();
        sb.append("CONTEXTO DO PROJETO (WORKSPACE):\n");
        sb.append("- Projeto: ").append(folderName).append(" (").append(root).append(")\n");
        sb.append("- Status: ").append(existingProject ? "PROJETO EXISTENTE" : "WORKSPACE VAZIO").append("\n");
        if (!stackSummary.isBlank()) {
            sb.append("- Stack detectada: ").append(stackSummary).append("\n");
        }
        if (!files.isEmpty()) {
            sb.append("- Arquivos principais (").append(files.size())
                    .append(files.size() >= MAX_FILES_IN_TREE ? "+" : "").append("):\n");
            for (String rel : files) {
                sb.append("  ").append(rel).append("\n");
            }
        }
        if (!recentCommits.isEmpty()) {
            sb.append("- Commits recentes:\n");
            for (String commit : recentCommits) {
                sb.append("  - ").append(commit).append("\n");
            }
        }

        ProjectDoc bestDoc = readBestProjectDoc(root);
        if (bestDoc != null) {
            sb.append("- ").append(bestDoc.label()).append(":\n");
            sb.append(bestDoc.content()).append("\n");
        } else {
            String specSummary = readLatestSpecSummary(root);
            if (!specSummary.isBlank()) {
                sb.append("- Spec anterior (.devbuddy/spec/spec.json):\n");
                sb.append(specSummary).append("\n");
            }
        }

        String result = sb.toString().trim();
        if (result.length() > MAX_CONTEXT_BLOCK_CHARS) {
            return result.substring(0, MAX_CONTEXT_BLOCK_CHARS - 20).trim() + "\n... (truncado)";
        }
        return result;
    }

    public String readProjectContextFile(Path workspaceRoot) {
        if (workspaceRoot == null) {
            return "";
        }
        Path file = workspaceRoot.toAbsolutePath().normalize().resolve(".devbuddy").resolve("project.md");
        if (!Files.isRegularFile(file)) {
            return "";
        }
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.warn("Could not read {}: {}", file, e.getMessage());
            return "";
        }
    }

    public void saveProjectContextFile(Path workspaceRoot, String content) {
        if (workspaceRoot == null) {
            throw new IllegalArgumentException("Workspace inválido.");
        }
        Path devbuddyDir = workspaceRoot.toAbsolutePath().normalize().resolve(".devbuddy");
        try {
            Files.createDirectories(devbuddyDir);
            Files.writeString(devbuddyDir.resolve("project.md"), content == null ? "" : content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new RuntimeException("Falha ao salvar .devbuddy/project.md: " + e.getMessage(), e);
        }
    }

    /**
     * Generates or refreshes the auto-managed summary block in {@code .devbuddy/project.md}
     * while preserving any user-written notes outside the {@code DEVBUDDY:AUTO} markers.
     */
    public void upsertAutoProjectContext(Path workspaceRoot, GoalState goal) {
        if (workspaceRoot == null || goal == null || !Files.isDirectory(workspaceRoot)) {
            return;
        }
        Path root = workspaceRoot.toAbsolutePath().normalize();
        String folderName = root.getFileName() != null ? root.getFileName().toString() : root.toString();
        String stackSummary = detectStackSummary(root);

        StringBuilder auto = new StringBuilder();
        auto.append(AUTO_START_MARKER).append("\n");
        auto.append("# Contexto do Projeto: ").append(folderName).append("\n\n");
        if (!stackSummary.isBlank()) {
            auto.append("- **Stack:** ").append(stackSummary).append("\n");
        }
        if (goal.getTargetPort() != null && goal.getTargetPort() > 0) {
            auto.append("- **Porta alvo:** ").append(goal.getTargetPort()).append("\n");
        }
        if (goal.getGoalPrompt() != null && !goal.getGoalPrompt().isBlank()) {
            auto.append("- **Último objetivo:** ").append(compactText(goal.getGoalPrompt(), 220)).append("\n");
        }

        if (goal.getArchitectureContract() != null && !goal.getArchitectureContract().isBlank()) {
            auto.append("\n## Contrato Arquitetural\n\n")
                    .append(truncate(goal.getArchitectureContract().trim(), 600)).append("\n");
        }
        if (goal.getUiSpec() != null && !goal.getUiSpec().isBlank()) {
            auto.append("\n## Direção Visual\n\n")
                    .append(truncate(goal.getUiSpec().trim(), 260)).append("\n");
        }

        List<RequirementSpec> reqs = goal.getRequirements();
        if (reqs != null && !reqs.isEmpty()) {
            auto.append("\n## Requisitos Recentes\n\n");
            int limit = Math.min(8, reqs.size());
            for (int i = 0; i < limit; i++) {
                RequirementSpec req = reqs.get(i);
                auto.append("- ")
                        .append(req.getId() == null ? "REQ" : req.getId())
                        .append(": ")
                        .append(req.getTitle() == null ? "" : req.getTitle().trim())
                        .append(" [").append(req.getStatus() == null ? "pending" : req.getStatus()).append("]\n");
            }
        } else if (goal.getMilestones() != null && !goal.getMilestones().isEmpty()) {
            auto.append("\n## Requisitos Recentes\n\n");
            int limit = Math.min(8, goal.getMilestones().size());
            for (int i = 0; i < limit; i++) {
                Milestone m = goal.getMilestones().get(i);
                auto.append("- ")
                        .append(m.getId() == null ? ("M" + (i + 1)) : m.getId())
                        .append(": ")
                        .append(m.getTitle() == null ? "" : m.getTitle().trim())
                        .append(" [").append(m.getStatus() == null ? "pending" : m.getStatus()).append("]\n");
            }
        }
        auto.append(AUTO_END_MARKER);
        String autoBlock = auto.toString();

        String existing = readProjectContextFile(root);
        String nextContent;
        if (existing.isBlank()) {
            nextContent = autoBlock
                    + "\n\n## Notas do Usuário\n\n"
                    + "<!-- Adicione aqui regras, preferências ou contexto fixo deste projeto -->\n";
        } else {
            int start = existing.indexOf(AUTO_START_MARKER);
            int end = existing.indexOf(AUTO_END_MARKER);
            if (start >= 0 && end > start) {
                nextContent = existing.substring(0, start)
                        + autoBlock
                        + existing.substring(end + AUTO_END_MARKER.length());
            } else {
                nextContent = existing.stripTrailing() + "\n\n" + autoBlock + "\n";
            }
        }

        try {
            saveProjectContextFile(root, nextContent);
        } catch (Exception e) {
            log.warn("Failed to auto-update .devbuddy/project.md in {}: {}", root, e.getMessage());
        }
    }

    private List<String> collectRelevantFiles(Path root, int maxFiles, int maxDepth) {
        List<String> files = new ArrayList<>();
        try {
            Files.walkFileTree(root, Set.of(), maxDepth, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (!dir.equals(root)) {
                        Path name = dir.getFileName();
                        if (name != null && IGNORED_DIRS.contains(name.toString())) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    String rel = root.relativize(file).toString().replace('\\', '/');
                    if (!rel.isBlank()) {
                        files.add(rel);
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            log.debug("Failed walking workspace {}: {}", root, e.getMessage());
        }
        Collections.sort(files);
        if (files.size() > maxFiles) {
            return List.copyOf(files.subList(0, maxFiles));
        }
        return files;
    }

    private String detectStackSummary(Path root) {
        List<String> parts = new ArrayList<>();

        Path pom = root.resolve("pom.xml");
        if (Files.isRegularFile(pom)) {
            parts.add(describeMavenProject(pom));
        }

        Path packageJson = root.resolve("package.json");
        if (Files.isRegularFile(packageJson)) {
            parts.add(describeNodeProject(packageJson));
        }

        if (Files.isRegularFile(root.resolve("build.gradle")) || Files.isRegularFile(root.resolve("build.gradle.kts"))) {
            parts.add("Gradle");
        }
        if (Files.isRegularFile(root.resolve("pyproject.toml")) || Files.isRegularFile(root.resolve("requirements.txt"))) {
            parts.add("Python");
        }
        if (Files.isRegularFile(root.resolve("Cargo.toml"))) {
            parts.add("Rust");
        }
        if (Files.isRegularFile(root.resolve("go.mod"))) {
            parts.add("Go");
        }

        String configuredPort = detectConfiguredPort(root);
        if (!configuredPort.isBlank()) {
            parts.add("server.port=" + configuredPort);
        }

        return String.join(" | ", parts.stream().filter(s -> s != null && !s.isBlank()).toList());
    }

    private String describeMavenProject(Path pomPath) {
        try {
            String xml = Files.readString(pomPath, StandardCharsets.UTF_8);
            String withoutParent = XML_PARENT_BLOCK_PATTERN.matcher(xml).replaceAll("");
            String withoutDeps = XML_DEPENDENCIES_BLOCK_PATTERN.matcher(withoutParent).replaceAll("");

            String name = firstGroup(XML_NAME_PATTERN, withoutDeps);
            String artifactId = firstGroup(XML_TAG_PATTERN, withoutDeps);
            String groupId = firstGroup(XML_GROUP_PATTERN, withoutDeps);
            String javaVersion = firstGroup(XML_JAVA_VERSION_PATTERN, xml);

            String springBootVersion = "";
            Matcher parentMatcher = XML_PARENT_BLOCK_PATTERN.matcher(xml);
            if (parentMatcher.find()) {
                String parentBlock = parentMatcher.group(1);
                if (parentBlock.contains("spring-boot-starter-parent")) {
                    springBootVersion = firstGroup(XML_VERSION_PATTERN, parentBlock);
                }
            }

            Set<String> deps = new LinkedHashSet<>();
            Matcher depsBlockMatcher = XML_DEPENDENCIES_BLOCK_PATTERN.matcher(xml);
            if (depsBlockMatcher.find()) {
                Matcher depIdMatcher = XML_TAG_PATTERN.matcher(depsBlockMatcher.group(1));
                while (depIdMatcher.find() && deps.size() < 5) {
                    deps.add(depIdMatcher.group(1));
                }
            }

            StringBuilder sb = new StringBuilder("Maven");
            String coord = "";
            if (!groupId.isBlank() && !artifactId.isBlank()) {
                coord = groupId + ":" + artifactId;
            } else if (!artifactId.isBlank()) {
                coord = artifactId;
            }
            if (!name.isBlank() && !name.equals(artifactId)) {
                sb.append(" (").append(name).append(coord.isBlank() ? "" : " · " + coord).append(")");
            } else if (!coord.isBlank()) {
                sb.append(" (").append(coord).append(")");
            }
            if (!javaVersion.isBlank()) {
                sb.append(", Java ").append(javaVersion);
            }
            if (!springBootVersion.isBlank()) {
                sb.append(", Spring Boot ").append(springBootVersion);
            }
            if (!deps.isEmpty()) {
                sb.append(", deps: ").append(String.join(", ", deps));
            }
            return sb.toString();
        } catch (IOException e) {
            return "Maven";
        }
    }

    private String describeNodeProject(Path packageJsonPath) {
        try {
            JsonNode root = objectMapper.readTree(Files.readString(packageJsonPath, StandardCharsets.UTF_8));
            String name = root.path("name").asString("").trim();
            String desc = root.path("description").asString("").trim();

            List<String> scripts = new ArrayList<>();
            JsonNode scriptsNode = root.path("scripts");
            if (scriptsNode.isObject()) {
                for (Iterator<Map.Entry<String, JsonNode>> it = scriptsNode.properties().iterator(); it.hasNext() && scripts.size() < 5; ) {
                    scripts.add(it.next().getKey());
                }
            }

            Set<String> deps = new LinkedHashSet<>();
            addObjectKeys(root.path("dependencies"), deps, 6);
            addObjectKeys(root.path("devDependencies"), deps, 6);

            StringBuilder sb = new StringBuilder("Node.js");
            if (!name.isBlank()) {
                sb.append(" (").append(name).append(")");
            }
            if (!desc.isBlank()) {
                sb.append(" — ").append(compactText(desc, 80));
            }
            if (!scripts.isEmpty()) {
                sb.append(", scripts: ").append(String.join(", ", scripts));
            }
            if (!deps.isEmpty()) {
                sb.append(", deps: ").append(String.join(", ", deps));
            }
            return sb.toString();
        } catch (Exception e) {
            return "Node.js";
        }
    }

    private void addObjectKeys(JsonNode node, Set<String> target, int maxTotal) {
        if (node == null || !node.isObject() || target.size() >= maxTotal) {
            return;
        }
        for (Iterator<Map.Entry<String, JsonNode>> it = node.properties().iterator(); it.hasNext() && target.size() < maxTotal; ) {
            target.add(it.next().getKey());
        }
    }

    private String detectConfiguredPort(Path root) {
        Path props = root.resolve("src/main/resources/application.properties");
        if (Files.isRegularFile(props)) {
            try {
                Matcher m = PROPS_PORT_PATTERN.matcher(Files.readString(props, StandardCharsets.UTF_8));
                if (m.find()) {
                    return m.group(1);
                }
            } catch (IOException ignored) {
                // Non-critical port detection.
            }
        }
        for (String ymlName : List.of("src/main/resources/application.yml", "src/main/resources/application.yaml")) {
            Path yml = root.resolve(ymlName);
            if (Files.isRegularFile(yml)) {
                try {
                    Matcher m = YML_SERVER_PORT_PATTERN.matcher(Files.readString(yml, StandardCharsets.UTF_8));
                    if (m.find()) {
                        return m.group(1);
                    }
                } catch (IOException ignored) {
                    // Non-critical port detection.
                }
            }
        }
        return "";
    }

    private record ProjectDoc(String label, String content) {
    }

    private ProjectDoc readBestProjectDoc(Path root) {
        String projectMd = readProjectContextFile(root);
        if (!projectMd.isBlank()) {
            return new ProjectDoc("Resumo do projeto (.devbuddy/project.md)", truncate(projectMd.trim(), 1100));
        }
        for (String name : List.of("AGENTS.md", "CLAUDE.md")) {
            Path candidate = root.resolve(name);
            if (Files.isRegularFile(candidate)) {
                String content = readFileQuietly(candidate);
                if (!content.isBlank()) {
                    return new ProjectDoc("Instruções do projeto (" + name + ")", truncate(content.trim(), 1000));
                }
            }
        }
        Path readme = root.resolve("README.md");
        if (Files.isRegularFile(readme)) {
            String content = readFileQuietly(readme);
            if (!content.isBlank()) {
                return new ProjectDoc("README.md", truncate(content.trim(), 800));
            }
        }
        return null;
    }

    private String readLatestSpecSummary(Path root) {
        Path specFile = root.resolve(".devbuddy").resolve("spec").resolve("spec.json");
        if (!Files.isRegularFile(specFile)) {
            return "";
        }
        try {
            JsonNode node = objectMapper.readTree(Files.readString(specFile, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            if (node.hasNonNull("targetPort") && node.path("targetPort").asInt(0) > 0) {
                sb.append("Porta alvo: ").append(node.path("targetPort").asInt()).append("\n");
            }
            String contract = node.path("architectureContract").asString("").trim();
            if (!contract.isBlank()) {
                sb.append("Contrato: ").append(truncate(contract, 380));
            }
            return sb.toString().trim();
        } catch (Exception e) {
            return "";
        }
    }

    private String readFileQuietly(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private String firstGroup(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        return matcher.find() ? matcher.group(1).trim() : "";
    }

    private String compactText(String text, int maxChars) {
        String singleLine = text.replaceAll("\\s+", " ").trim();
        return truncate(singleLine, maxChars);
    }

    private String truncate(String text, int maxChars) {
        if (text == null) {
            return "";
        }
        if (text.length() <= maxChars) {
            return text;
        }
        return text.substring(0, Math.max(0, maxChars - 3)).trim() + "...";
    }
}
