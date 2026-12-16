package com.justenoughagents.agent;

import com.justenoughagents.config.JeaConfig;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Manages SKILL.md files under <gameDir>/jea_local/skills/ and reads modpack creator jeapack.md (pure Java 8).
 */
public final class SkillManager {
    public static final class SkillEntry {
        private final String id, content;
        private final boolean enabled;
        public SkillEntry(String id, String content, boolean enabled) {
            this.id = id; this.content = content; this.enabled = enabled;
        }
        public String id() { return id; }
        public String content() { return content; }
        public boolean enabled() { return enabled; }
    }

    private SkillManager() {
    }

    public static Path skillsRoot(Path gameDir) {
        return gameDir.resolve("jea_local").resolve("skills");
    }

    public static List<SkillEntry> listSkills(Path gameDir) {
        if (gameDir == null) return Collections.emptyList();
        Path root = skillsRoot(gameDir);
        if (!Files.isDirectory(root)) return Collections.emptyList();
        List<SkillEntry> out = new ArrayList<SkillEntry>();
        try (Stream<Path> dirs = Files.list(root)) {
            List<Path> sorted = dirs.filter(Files::isDirectory).sorted().collect(Collectors.<Path>toList());
            for (Path dir : sorted) {
                Path md = dir.resolve("SKILL.md");
                if (Files.isRegularFile(md)) {
                    boolean disabled = Files.exists(dir.resolve(".disabled"));
                    String content = new String(Files.readAllBytes(md), StandardCharsets.UTF_8);
                    out.add(new SkillEntry(dir.getFileName().toString(), content, !disabled));
                }
            }
        } catch (IOException ignored) {
        }
        return out;
    }

    public static Path saveSkill(Path gameDir, String rawId, String content) throws IOException {
        String id = sanitizeSkillId(rawId);
        Path dir = skillsRoot(gameDir).resolve(id);
        Files.createDirectories(dir);
        Path md = dir.resolve("SKILL.md");
        Files.write(md, (content == null ? "" : content).getBytes(StandardCharsets.UTF_8));
        return md;
    }

    public static void setSkillEnabled(Path gameDir, String rawId, boolean enabled) {
        Path flag = skillsRoot(gameDir).resolve(sanitizeSkillId(rawId)).resolve(".disabled");
        try {
            if (enabled) Files.deleteIfExists(flag);
            else Files.write(flag, "disabled".getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    public static void deleteSkill(Path gameDir, String rawId) {
        if (gameDir == null) return;
        Path dir = skillsRoot(gameDir).resolve(sanitizeSkillId(rawId));
        if (!Files.isDirectory(dir)) return;
        try {
            Files.deleteIfExists(dir.resolve("SKILL.md"));
            Files.deleteIfExists(dir.resolve(".disabled"));
            Files.deleteIfExists(dir);
        } catch (IOException ignored) {
        }
    }

    public static String defaultTemplate(String skillName) {
        String id = sanitizeSkillId(skillName);
        return "# Skill: " + id + "\n\n"
                + "Write reusable instructions or modpack rules here.\n"
                + "Example:\n"
                + "- Always prefer Thermal / AE2 machines when crafting.\n"
                + "- Explain steps concisely with exact item IDs.\n";
    }

    public static String sanitizeSkillId(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "custom-skill";
        String s = raw.trim().toLowerCase().replaceAll("[^a-z0-9_\\-]", "-");
        return s.isEmpty() ? "custom-skill" : s;
    }

    public static String buildActiveSkillsPromptSection(Path gameDir, int maxChars) {
        List<SkillEntry> skills = listSkills(gameDir);
        StringBuilder sb = new StringBuilder();
        for (SkillEntry s : skills) {
            if (!s.enabled() || s.content().trim().isEmpty()) continue;
            String block = "[Skill: " + s.id() + "]\n" + s.content().trim() + "\n";
            if (sb.length() + block.length() > maxChars) break;
            sb.append(block);
        }
        return sb.length() == 0 ? "" : "\n\n=== Active SKILL.md Guides ===\n" + sb.toString().trim();
    }

    public static String readJeapackGuide(Path gameDir, int maxChars) {
        if (gameDir == null) return "";
        Path normRoot = gameDir.toAbsolutePath().normalize();
        List<Path> candidates = new ArrayList<Path>();
        if (JeaConfig.jeapackGuidePath != null && !JeaConfig.jeapackGuidePath.trim().isEmpty()) {
            Path custom = normRoot.resolve(JeaConfig.jeapackGuidePath.trim()).normalize();
            if (custom.startsWith(normRoot)) candidates.add(custom);
        }
        candidates.add(normRoot.resolve("jeapack.md"));
        candidates.add(normRoot.resolve("config").resolve("jeapack.md"));
        for (Path p : candidates) {
            if (Files.isRegularFile(p) && !Files.isSymbolicLink(p)) {
                try {
                    String raw = new String(Files.readAllBytes(p), StandardCharsets.UTF_8).trim();
                    if (raw.isEmpty()) return "";
                    return raw.length() > maxChars ? raw.substring(0, maxChars) + "\n...(truncated)" : raw;
                } catch (IOException ignored) {
                }
            }
        }
        return "";
    }
}
