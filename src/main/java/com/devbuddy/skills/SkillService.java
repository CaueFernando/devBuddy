package com.devbuddy.skills;

import com.devbuddy.config.DevBuddyProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Loads reusable local skill guides ({@code skills/*.md}) and selects relevant skills
 * for injection into agent and milestone prompts without bloating the context window.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SkillService {

    private static final int MAX_INJECTED_CHARS = 8000;

    private final DevBuddyProperties properties;

    public record SkillInfo(String id, String title, String content) {
    }

    public List<SkillInfo> listSkills() {
        Path dir = resolveSkillsDir();
        if (dir == null || !Files.isDirectory(dir)) {
            return List.of();
        }

        List<SkillInfo> skills = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            List<Path> files = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".md"))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)))
                    .toList();

            for (Path file : files) {
                try {
                    String filename = file.getFileName().toString();
                    String id = filename.substring(0, filename.length() - 3);
                    String content = Files.readString(file, StandardCharsets.UTF_8).trim();
                    String title = extractTitle(content, id);
                    skills.add(new SkillInfo(id, title, content));
                } catch (IOException e) {
                    log.warn("Failed to read skill file {}: {}", file, e.getMessage());
                }
            }
        } catch (IOException e) {
            log.warn("Failed to enumerate skills directory {}: {}", dir, e.getMessage());
        }
        return skills;
    }

    /**
     * Selects relevant local skills based on workspace contents and prompt keywords.
     */
    public String buildRelevantSkillsBlock(Path workspaceRoot, String promptText) {
        List<SkillInfo> allSkills = listSkills();
        if (allSkills.isEmpty()) {
            return "";
        }

        String lowerPrompt = promptText == null ? "" : promptText.toLowerCase(Locale.ROOT);
        boolean isJavaProject = hasFile(workspaceRoot, "pom.xml")
                || hasFile(workspaceRoot, "build.gradle")
                || hasFile(workspaceRoot, "build.gradle.kts")
                || containsAny(lowerPrompt, "java", "spring", "springboot", "maven", "jdk", "lombok", "rest", "api");
        boolean isWebUiTask = hasFile(workspaceRoot, "src/main/resources/static/index.html")
                || hasFile(workspaceRoot, "index.html")
                || containsAny(lowerPrompt,
                        "web", "html", "css", "js", "javascript", "ui", "interface",
                        "front", "frontend", "pagina", "página", "tela", "site", "app",
                        "plataforma", "portal", "dashboard", "calculadora", "calculator",
                        "emulador", "emulator", "snes", "nes", "jogo", "game", "player",
                        "react", "vue", "vite", "tailwind", "bootstrap", "thymeleaf",
                        "primefaces", "jsf", "visual", "estilo", "design", "layout", "cdn");

        Set<String> selectedIds = new LinkedHashSet<>();
        List<SkillInfo> selected = new ArrayList<>();

        for (SkillInfo skill : allSkills) {
            String lowerId = skill.id().toLowerCase(Locale.ROOT);
            boolean match = false;
            if (lowerId.contains("java") || lowerId.contains("spring")) {
                match = isJavaProject;
            } else if (lowerId.contains("web") || lowerId.contains("ui")) {
                match = isWebUiTask;
            } else {
                String[] tokens = lowerId.split("[-_\\s]+");
                for (String token : tokens) {
                    if (token.length() >= 3 && lowerPrompt.contains(token)) {
                        match = true;
                        break;
                    }
                }
            }
            if (match && selectedIds.add(skill.id())) {
                selected.add(skill);
            }
        }

        if (selected.isEmpty()) {
            return "";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("SKILLS E PADRÕES TÉCNICOS ATIVOS:\n");
        for (SkillInfo skill : selected) {
            String section = "\n--- SKILL: " + skill.title() + " ---\n" + skill.content() + "\n";
            if (sb.length() + section.length() > MAX_INJECTED_CHARS) {
                int remaining = MAX_INJECTED_CHARS - sb.length();
                if (remaining > 120) {
                    sb.append(section, 0, remaining).append("\n... (skill truncada)\n");
                }
                break;
            }
            sb.append(section);
        }
        return sb.toString().trim();
    }

    private Path resolveSkillsDir() {
        String configured = properties.getStorage().getSkillsDir();
        if (configured == null || configured.isBlank()) {
            return null;
        }
        return Path.of(configured.trim()).toAbsolutePath().normalize();
    }

    private boolean hasFile(Path root, String relativePath) {
        if (root == null) {
            return false;
        }
        try {
            return Files.exists(root.resolve(relativePath));
        } catch (Exception ignored) {
            return false;
        }
    }

    private boolean containsAny(String text, String... keywords) {
        for (String kw : keywords) {
            if (text.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    private String extractTitle(String content, String fallback) {
        if (content != null) {
            for (String line : content.split("\n")) {
                String trimmed = line.trim();
                if (trimmed.startsWith("#")) {
                    return trimmed.replaceFirst("^#+\\s*", "").trim();
                }
            }
        }
        return fallback;
    }
}
