package com.devbuddy.skills;

import com.devbuddy.config.DevBuddyProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Loads reusable local skill guides ({@code skills/*.md}) and Agent Skills packs
 * ({@code <dir>/<name>/SKILL.md}) with YAML frontmatter parsing, progressive-disclosure
 * catalog generation, and safe on-demand reading of skill bodies and companion files.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SkillService {

    private static final int MAX_INJECTED_CHARS = 16000;
    private static final int MAX_AUTONOMOUS_CORE_CHARS = 12000;
    private static final int MAX_CATALOG_CHARS = 5000;
    private static final int MAX_DESCRIPTION_CHARS = 170;
    private static final int MAX_READ_SKILL_CHARS = 16000;
    private static final int MAX_COMPANION_FILES = 30;
    private static final int MAX_COMPANION_DEPTH = 3;

    private static final Set<String> IGNORED_FLAT_MD = Set.of(
            "readme.md", "license.md", "contributing.md", "changelog.md"
    );
    private static final Set<String> IGNORED_SUBDIRS = Set.of(
            "template", "spec", ".git", ".claude-plugin", "node_modules", "target"
    );
    private static final Set<String> IGNORED_COMPANION_NAMES = Set.of(
            "skill.md", "license.txt", "license.md", ".git", "__pycache__"
    );

    private final DevBuddyProperties properties;

    public record SkillInfo(
            String id,
            String title,
            String description,
            String content,
            Path skillFile,
            Path skillDir,
            String sourceLabel
    ) {
        public SkillInfo(String id, String title, String content) {
            this(id, title, "", content, null, null, "local");
        }
    }

    public record SkillReadResult(boolean success, String content, String error) {
        public static SkillReadResult ok(String content) {
            return new SkillReadResult(true, content, null);
        }

        public static SkillReadResult error(String error) {
            return new SkillReadResult(false, null, error);
        }
    }

    public List<SkillInfo> listSkills() {
        Map<String, SkillInfo> byIdLower = new LinkedHashMap<>();

        Path primaryDir = resolveDir(properties.getStorage().getSkillsDir());
        if (primaryDir != null) {
            scanSkillsDirectory(primaryDir, "local", byIdLower);
        }

        List<String> extraDirs = properties.getStorage().getExtraSkillsDirs();
        if (extraDirs != null) {
            for (String extra : extraDirs) {
                Path extraDir = resolveDir(extra);
                if (extraDir != null && (primaryDir == null || !extraDir.equals(primaryDir))) {
                    scanSkillsDirectory(extraDir, deriveSourceLabel(extraDir), byIdLower);
                }
            }
        }

        List<SkillInfo> result = new ArrayList<>(byIdLower.values());
        result.sort(Comparator.comparing(s -> s.id().toLowerCase(Locale.ROOT)));
        return result;
    }

    public Optional<SkillInfo> findSkill(String skillId) {
        if (skillId == null || skillId.isBlank()) {
            return Optional.empty();
        }
        String needle = skillId.trim().toLowerCase(Locale.ROOT);
        return listSkills().stream()
                .filter(s -> s.id().toLowerCase(Locale.ROOT).equals(needle))
                .findFirst();
    }

    public Set<String> listInstalledSkillIdsLower() {
        Set<String> ids = new LinkedHashSet<>();
        for (SkillInfo skill : listSkills()) {
            if (skill.id() != null && !skill.id().isBlank()) {
                ids.add(skill.id().trim().toLowerCase(Locale.ROOT));
            }
        }
        return ids;
    }

    public String buildCompactInstalledIdsLine() {
        List<SkillInfo> all = listSkills();
        if (all.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (SkillInfo skill : all) {
            String id = skill.id() == null ? "" : skill.id().trim();
            if (id.isEmpty()) {
                continue;
            }
            String token = sb.isEmpty() ? id : ", " + id;
            if (sb.length() + token.length() > 900) {
                sb.append(", ...");
                break;
            }
            sb.append(token);
        }
        return sb.toString();
    }

    /**
     * Reads a skill's instructions or one of its companion files safely (no path traversal).
     */
    public SkillReadResult readSkill(String skillId, String relativeFile) {
        if (skillId == null || skillId.isBlank()) {
            return SkillReadResult.error("Parâmetro obrigatório 'skill_id' não informado.");
        }
        Optional<SkillInfo> skillOpt = findSkill(skillId);
        if (skillOpt.isEmpty()) {
            List<String> available = listSkills().stream()
                    .map(SkillInfo::id)
                    .limit(20)
                    .toList();
            String hint = available.isEmpty()
                    ? "Nenhuma skill carregada no catálogo."
                    : "Skills disponíveis (primeiras " + available.size() + "): " + String.join(", ", available);
            return SkillReadResult.error("Skill não encontrada: '" + skillId.trim() + "'. " + hint);
        }

        SkillInfo skill = skillOpt.get();
        if (relativeFile == null || relativeFile.isBlank()) {
            StringBuilder sb = new StringBuilder();
            sb.append("# Skill: ").append(skill.title()).append(" (").append(skill.id()).append(")\n\n");
            sb.append(skill.content() == null ? "" : skill.content().trim());

            if (skill.skillDir() != null && Files.isDirectory(skill.skillDir())) {
                List<String> companions = listCompanionFiles(skill.skillDir());
                if (!companions.isEmpty()) {
                    sb.append("\n\n---\nArquivos auxiliares disponíveis (use read_skill(skill_id=\"")
                            .append(skill.id())
                            .append("\", file=\"<caminho>\")):\n");
                    for (String rel : companions) {
                        sb.append("- ").append(rel).append("\n");
                    }
                }
            }
            return SkillReadResult.ok(capText(sb.toString().trim(), MAX_READ_SKILL_CHARS, "\n... (conteúdo truncado)"));
        }

        if (skill.skillDir() == null || !Files.isDirectory(skill.skillDir())) {
            return SkillReadResult.error("A skill '" + skill.id() + "' é um arquivo único e não possui arquivos auxiliares.");
        }

        Path base = skill.skillDir().toAbsolutePath().normalize();
        Path target = base.resolve(relativeFile.trim()).normalize();
        if (!target.startsWith(base)) {
            return SkillReadResult.error("Caminho inválido (fora do diretório da skill): " + relativeFile.trim());
        }
        if (!Files.exists(target)) {
            List<String> companions = listCompanionFiles(base);
            String hint = companions.isEmpty() ? "" : " Disponíveis: " + String.join(", ", companions);
            return SkillReadResult.error("Arquivo auxiliar não encontrado na skill '" + skill.id() + "': " + relativeFile.trim() + "." + hint);
        }
        if (Files.isDirectory(target)) {
            List<String> companions = listCompanionFiles(base);
            return SkillReadResult.error("O caminho '" + relativeFile.trim() + "' é um diretório. Arquivos disponíveis: " + String.join(", ", companions));
        }

        try {
            byte[] bytes = Files.readAllBytes(target);
            if (looksBinary(bytes)) {
                return SkillReadResult.error("Arquivo parece ser binário e não pode ser lido como texto: " + relativeFile.trim());
            }
            String text = new String(bytes, StandardCharsets.UTF_8);
            String header = "# Skill: " + skill.id() + " — " + relativeFile.trim().replace('\\', '/') + "\n\n";
            return SkillReadResult.ok(capText(header + text, MAX_READ_SKILL_CHARS, "\n... (conteúdo truncado)"));
        } catch (IOException e) {
            return SkillReadResult.error("Falha ao ler arquivo auxiliar '" + relativeFile.trim() + "': " + e.getMessage());
        }
    }

    /**
     * Builds the autonomous Progressive Disclosure prompt block:
     * injects matched core local skills in full and exposes all remaining skills as a lightweight
     * catalog that the model can load on demand via {@code read_skill}.
     */
    public String buildAutonomousSkillsBlock(Path workspaceRoot, String promptText) {
        List<SkillInfo> allSkills = listSkills();
        if (allSkills.isEmpty()) {
            return "";
        }

        String lowerPrompt = promptText == null ? "" : promptText.toLowerCase(Locale.ROOT);
        boolean isJavaProject = hasJavaWorkspace(workspaceRoot)
                || containsAny(lowerPrompt, "java", "spring", "springboot", "maven", "jdk", "lombok", "rest", "api");
        boolean isWebUiTask = hasWebWorkspace(workspaceRoot)
                || containsAny(lowerPrompt,
                        "web", "html", "css", "js", "javascript", "ui", "interface",
                        "front", "frontend", "pagina", "página", "tela", "site", "app",
                        "plataforma", "portal", "dashboard", "calculadora", "calculator",
                        "emulador", "emulator", "snes", "nes", "jogo", "game", "player",
                        "react", "vue", "vite", "tailwind", "bootstrap", "thymeleaf",
                        "primefaces", "jsf", "visual", "estilo", "design", "layout", "cdn");

        List<SkillInfo> coreInjected = new ArrayList<>();
        Set<String> injectedIds = new LinkedHashSet<>();
        for (SkillInfo skill : allSkills) {
            if (!"local".equals(skill.sourceLabel())) {
                continue;
            }
            if (matchesCoreAutoRule(skill.id(), lowerPrompt, isJavaProject, isWebUiTask)) {
                coreInjected.add(skill);
                injectedIds.add(skill.id().toLowerCase(Locale.ROOT));
            }
        }

        StringBuilder sb = new StringBuilder();
        if (!coreInjected.isEmpty()) {
            sb.append("SKILLS E PADRÕES TÉCNICOS ATIVOS:\n");
            for (SkillInfo skill : coreInjected) {
                String section = "\n--- SKILL: " + skill.title() + " ---\n" + skill.content() + "\n";
                if (sb.length() + section.length() > MAX_AUTONOMOUS_CORE_CHARS) {
                    int remaining = MAX_AUTONOMOUS_CORE_CHARS - sb.length();
                    if (remaining > 120) {
                        sb.append(section, 0, remaining).append("\n... (skill truncada)\n");
                    }
                    break;
                }
                sb.append(section);
            }
        }

        List<SkillInfo> catalogSkills = allSkills.stream()
                .filter(s -> !injectedIds.contains(s.id().toLowerCase(Locale.ROOT)))
                .toList();
        if (!catalogSkills.isEmpty()) {
            if (!sb.isEmpty()) {
                sb.append("\n\n");
            }
            StringBuilder catalog = new StringBuilder();
            catalog.append("SKILLS DISPONÍVEIS SOB DEMANDA (chame `read_skill(skill_id)` antes de planejar/codar se alguma se aplicar à tarefa):\n");
            for (SkillInfo skill : catalogSkills) {
                String desc = cleanOneLine(skill.description().isBlank() ? skill.title() : skill.description());
                desc = truncate(desc, MAX_DESCRIPTION_CHARS);
                String line = "- `" + skill.id() + "`: " + desc + "\n";
                if (catalog.length() + line.length() > MAX_CATALOG_CHARS) {
                    catalog.append("... (catálogo truncado)\n");
                    break;
                }
                catalog.append(line);
            }
            sb.append(catalog.toString().trim());
        }

        return sb.toString().trim();
    }

    /**
     * Selects relevant local skills based on workspace contents and prompt keywords.
     */
    public String buildRelevantSkillsBlock(Path workspaceRoot, String promptText) {
        return buildRelevantSkillsBlock(workspaceRoot, promptText, null);
    }

    /**
     * Selects local skills either from an explicit session allowlist ({@code enabledSkillIds != null})
     * or automatically from workspace contents and prompt keywords ({@code enabledSkillIds == null}).
     */
    public String buildRelevantSkillsBlock(Path workspaceRoot, String promptText, List<String> enabledSkillIds) {
        List<SkillInfo> allSkills = listSkills();
        if (allSkills.isEmpty()) {
            return "";
        }

        List<SkillInfo> selected = new ArrayList<>();
        if (enabledSkillIds != null) {
            if (enabledSkillIds.isEmpty()) {
                return "";
            }
            Set<String> allowed = new LinkedHashSet<>();
            for (String id : enabledSkillIds) {
                if (id != null && !id.isBlank()) {
                    allowed.add(id.trim().toLowerCase(Locale.ROOT));
                }
            }
            for (SkillInfo skill : allSkills) {
                if (allowed.contains(skill.id().toLowerCase(Locale.ROOT))) {
                    selected.add(skill);
                }
            }
        } else {
            String lowerPrompt = promptText == null ? "" : promptText.toLowerCase(Locale.ROOT);
            boolean isJavaProject = hasJavaWorkspace(workspaceRoot)
                    || containsAny(lowerPrompt, "java", "spring", "springboot", "maven", "jdk", "lombok", "rest", "api");
            boolean isWebUiTask = hasWebWorkspace(workspaceRoot)
                    || containsAny(lowerPrompt,
                            "web", "html", "css", "js", "javascript", "ui", "interface",
                            "front", "frontend", "pagina", "página", "tela", "site", "app",
                            "plataforma", "portal", "dashboard", "calculadora", "calculator",
                            "emulador", "emulator", "snes", "nes", "jogo", "game", "player",
                            "react", "vue", "vite", "tailwind", "bootstrap", "thymeleaf",
                            "primefaces", "jsf", "visual", "estilo", "design", "layout", "cdn");

            Set<String> selectedIds = new LinkedHashSet<>();
            for (SkillInfo skill : allSkills) {
                boolean match = matchesCoreAutoRule(skill.id(), lowerPrompt, isJavaProject, isWebUiTask);
                if (!match) {
                    String lowerId = skill.id().toLowerCase(Locale.ROOT);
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

    /**
     * Returns the skill IDs automatically detected from the workspace structure alone.
     */
    public List<String> detectAutoSkillIds(Path workspaceRoot) {
        List<SkillInfo> allSkills = listSkills();
        if (allSkills.isEmpty()) {
            return List.of();
        }
        boolean isJavaProject = hasJavaWorkspace(workspaceRoot);
        boolean isWebUiProject = hasWebWorkspace(workspaceRoot);
        List<String> matched = new ArrayList<>();
        for (SkillInfo skill : allSkills) {
            String lowerId = skill.id().toLowerCase(Locale.ROOT);
            if ((lowerId.contains("java") || lowerId.contains("spring")) && isJavaProject) {
                matched.add(skill.id());
            } else if ((lowerId.contains("web") || lowerId.contains("ui")) && isWebUiProject) {
                matched.add(skill.id());
            }
        }
        return matched;
    }

    private boolean matchesCoreAutoRule(String skillId, String lowerPrompt, boolean isJavaProject, boolean isWebUiTask) {
        String lowerId = skillId.toLowerCase(Locale.ROOT);
        if (lowerId.contains("java") || lowerId.contains("spring")) {
            return isJavaProject;
        }
        if (lowerId.contains("web") || lowerId.contains("ui")) {
            return isWebUiTask;
        }
        if (lowerId.contains("emul") || lowerId.contains("retro")) {
            return containsAny(lowerPrompt,
                    "emulador", "emulator", "snes", "ps1", "psx", "playstation",
                    "nintendo", "retro", "rom", "emulatorjs", "libretro", "snes9x", "pcsx");
        }
        if (lowerId.contains("qr") || lowerId.contains("controller")) {
            return containsAny(lowerPrompt,
                    "qrcode", "qr code", "qr-code", "joystick", "gamepad", "controle",
                    "controller", "netflix", "android tv", "smart tv", "websocket", "controle remoto");
        }
        return false;
    }

    private void scanSkillsDirectory(Path dir, String sourceLabel, Map<String, SkillInfo> targetByIdLower) {
        if (!Files.isDirectory(dir)) {
            return;
        }

        List<Path> entries;
        try (Stream<Path> stream = Files.list(dir)) {
            entries = stream
                    .sorted(Comparator.comparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)))
                    .toList();
        } catch (IOException e) {
            log.warn("Failed to enumerate skills directory {}: {}", dir, e.getMessage());
            return;
        }

        // 1. Flat *.md files directly in dir.
        for (Path entry : entries) {
            if (!Files.isRegularFile(entry)) {
                continue;
            }
            String filename = entry.getFileName().toString();
            String lower = filename.toLowerCase(Locale.ROOT);
            if (!lower.endsWith(".md") || IGNORED_FLAT_MD.contains(lower)) {
                continue;
            }
            String fallbackId = filename.substring(0, filename.length() - 3);
            SkillInfo info = parseSkillFile(entry, null, fallbackId, sourceLabel);
            if (info != null) {
                targetByIdLower.putIfAbsent(info.id().toLowerCase(Locale.ROOT), info);
            }
        }

        // 2. Direct child directories containing SKILL.md.
        for (Path entry : entries) {
            if (!Files.isDirectory(entry)) {
                continue;
            }
            String dirName = entry.getFileName().toString();
            String lowerDir = dirName.toLowerCase(Locale.ROOT);
            if (dirName.startsWith(".") || IGNORED_SUBDIRS.contains(lowerDir)) {
                continue;
            }
            Path skillMd = findSkillMdInDir(entry);
            if (skillMd != null) {
                SkillInfo info = parseSkillFile(skillMd, entry, dirName, sourceLabel);
                if (info != null) {
                    targetByIdLower.putIfAbsent(info.id().toLowerCase(Locale.ROOT), info);
                }
            }
        }
    }

    private Path findSkillMdInDir(Path dir) {
        Path exact = dir.resolve("SKILL.md");
        if (Files.isRegularFile(exact)) {
            return exact;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().equalsIgnoreCase("SKILL.md"))
                    .findFirst()
                    .orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    private SkillInfo parseSkillFile(Path file, Path skillDir, String fallbackId, String sourceLabel) {
        try {
            String raw = Files.readString(file, StandardCharsets.UTF_8)
                    .replace("\r\n", "\n")
                    .replace("\r", "\n");
            ParsedFrontmatter parsed = parseFrontmatter(raw);
            String id = parsed.name().isBlank() ? fallbackId : parsed.name();
            String body = parsed.body().trim();
            String title = extractTitle(body, id);
            String description = parsed.description().isBlank()
                    ? extractFirstProseDescription(body, title)
                    : parsed.description();
            return new SkillInfo(id, title, description, body, file, skillDir, sourceLabel);
        } catch (IOException e) {
            log.warn("Failed to read skill file {}: {}", file, e.getMessage());
            return null;
        }
    }

    private record ParsedFrontmatter(String name, String description, String body) {
    }

    private ParsedFrontmatter parseFrontmatter(String text) {
        if (text == null || !text.startsWith("---\n")) {
            return new ParsedFrontmatter("", "", text == null ? "" : text);
        }
        int closingIdx = text.indexOf("\n---", 4);
        if (closingIdx < 0) {
            return new ParsedFrontmatter("", "", text);
        }
        int bodyStart = text.indexOf('\n', closingIdx + 4);
        String frontmatter = text.substring(4, closingIdx);
        String body = bodyStart >= 0 ? text.substring(bodyStart + 1) : "";

        String name = "";
        String description = "";
        String[] lines = frontmatter.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.trim();
            if (trimmed.startsWith("name:")) {
                name = unquote(trimmed.substring("name:".length()).trim());
            } else if (trimmed.startsWith("description:")) {
                String valuePart = trimmed.substring("description:".length()).trim();
                if (valuePart.equals(">") || valuePart.equals(">-") || valuePart.equals("|") || valuePart.equals("|-")) {
                    boolean folded = valuePart.startsWith(">");
                    List<String> blockLines = new ArrayList<>();
                    while (i + 1 < lines.length) {
                        String next = lines[i + 1];
                        if (next.startsWith(" ") || next.startsWith("\t") || next.isBlank()) {
                            String nextTrim = next.trim();
                            if (!nextTrim.isEmpty()) {
                                blockLines.add(nextTrim);
                            }
                            i++;
                        } else {
                            break;
                        }
                    }
                    description = String.join(folded ? " " : "\n", blockLines).trim();
                } else {
                    description = unquote(valuePart);
                }
            }
        }
        return new ParsedFrontmatter(name, description, body);
    }

    private String unquote(String val) {
        if (val == null || val.length() < 2) {
            return val == null ? "" : val;
        }
        if ((val.startsWith("\"") && val.endsWith("\"")) || (val.startsWith("'") && val.endsWith("'"))) {
            return val.substring(1, val.length() - 1).trim();
        }
        return val;
    }

    private String extractFirstProseDescription(String body, String fallback) {
        if (body == null || body.isBlank()) {
            return fallback;
        }
        for (String line : body.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("```") || trimmed.startsWith("---")) {
                continue;
            }
            return truncate(cleanOneLine(trimmed), MAX_DESCRIPTION_CHARS);
        }
        return fallback;
    }

    private List<String> listCompanionFiles(Path skillDir) {
        List<String> files = new ArrayList<>();
        try {
            Files.walkFileTree(skillDir, Set.of(), MAX_COMPANION_DEPTH, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (!dir.equals(skillDir)) {
                        String name = dir.getFileName().toString().toLowerCase(Locale.ROOT);
                        if (IGNORED_COMPANION_NAMES.contains(name) || name.startsWith(".")) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (IGNORED_COMPANION_NAMES.contains(name)) {
                        return FileVisitResult.CONTINUE;
                    }
                    String rel = skillDir.relativize(file).toString().replace('\\', '/');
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
        } catch (IOException ignored) {
            // Non-critical companion listing.
        }
        Collections.sort(files);
        if (files.size() > MAX_COMPANION_FILES) {
            return List.copyOf(files.subList(0, MAX_COMPANION_FILES));
        }
        return files;
    }

    private String deriveSourceLabel(Path dir) {
        Path current = dir.toAbsolutePath().normalize();
        while (current != null) {
            Path fileName = current.getFileName();
            if (fileName == null) {
                break;
            }
            String name = fileName.toString();
            if (!name.equalsIgnoreCase("skills")) {
                return name;
            }
            current = current.getParent();
        }
        return dir.getFileName() != null ? dir.getFileName().toString() : "externa";
    }

    private boolean looksBinary(byte[] bytes) {
        int checkLen = Math.min(bytes.length, 4096);
        for (int i = 0; i < checkLen; i++) {
            if (bytes[i] == 0) {
                return true;
            }
        }
        return false;
    }

    private boolean hasJavaWorkspace(Path workspaceRoot) {
        return hasFile(workspaceRoot, "pom.xml")
                || hasFile(workspaceRoot, "build.gradle")
                || hasFile(workspaceRoot, "build.gradle.kts");
    }

    private boolean hasWebWorkspace(Path workspaceRoot) {
        return hasFile(workspaceRoot, "src/main/resources/static/index.html")
                || hasFile(workspaceRoot, "index.html");
    }

    private Path resolveDir(String configured) {
        if (configured == null || configured.isBlank()) {
            return null;
        }
        try {
            return Path.of(configured.trim()).toAbsolutePath().normalize();
        } catch (Exception e) {
            log.warn("Invalid skills directory '{}': {}", configured, e.getMessage());
            return null;
        }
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

    private String cleanOneLine(String text) {
        return text == null ? "" : text.replaceAll("\\s+", " ").trim();
    }

    private String truncate(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) {
            return text == null ? "" : text;
        }
        return text.substring(0, Math.max(0, maxChars - 3)).trim() + "...";
    }

    private String capText(String text, int maxChars, String suffix) {
        if (text == null || text.length() <= maxChars) {
            return text == null ? "" : text;
        }
        return text.substring(0, Math.max(0, maxChars - suffix.length())).trim() + suffix;
    }
}
