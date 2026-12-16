package com.justenoughagents.agent;

import com.justenoughagents.util.Java8Compat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public final class SkillManager {
    public static final class SkillEntry {
        private final String id, content;
        private final Path file;
        private final boolean enabled;

        public SkillEntry(String id, Path file, String content, boolean enabled) {
            this.id = id; this.file = file; this.content = content; this.enabled = enabled;
        }
        public String id() { return id; }
        public Path file() { return file; }
        public String content() { return content; }
        public boolean enabled() { return enabled; }
    }

    private SkillManager() {
    }

    public static Path skillsRoot(Path gameDir) {
        return gameDir.resolve("jea_local").resolve("skills");
    }

    public static String sanitizeSkillId(String raw) {
        if (Java8Compat.isBlank(raw)) return "custom-skill";
        String s = raw.trim().toLowerCase().replaceAll("[^a-z0-9_\\-]", "-").replaceAll("-+", "-");
        return s.isEmpty() ? "custom-skill" : s;
    }

    public static String defaultTemplate(String id) {
        return "# Skill: " + id + "\n\nWrite custom instructions, modpack tips, or rules for JEA here.\n";
    }

    public static List<SkillEntry> listSkills(Path gameDir) {
        List<SkillEntry> out = new ArrayList<SkillEntry>();
        if (gameDir == null) return out;
        Path root = skillsRoot(gameDir);
        if (!Files.isDirectory(root)) return out;
        try (Stream<Path> dirs = Files.list(root)) {
            List<Path> list = dirs.filter(Files::isDirectory).collect(Collectors.toList());
            Collections.sort(list, Comparator.comparing(p -> p.getFileName().toString()));
            for (Path dir : list) {
                Path md = dir.resolve("SKILL.md");
                if (Files.isRegularFile(md)) {
                    boolean enabled = !Files.exists(dir.resolve(".disabled"));
                    String content = Java8Compat.readString(md);
                    out.add(new SkillEntry(dir.getFileName().toString(), md, content, enabled));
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
        Java8Compat.writeString(md, content == null ? "" : content);
        return md;
    }

    public static void setSkillEnabled(Path gameDir, String id, boolean enabled) {
        Path flag = skillsRoot(gameDir).resolve(sanitizeSkillId(id)).resolve(".disabled");
        try {
            if (enabled) Files.deleteIfExists(flag);
            else Java8Compat.writeString(flag, "disabled");
        } catch (IOException ignored) {
        }
    }

    public static void deleteSkill(Path gameDir, String id) {
        Path dir = skillsRoot(gameDir).resolve(sanitizeSkillId(id));
        try {
            Files.deleteIfExists(dir.resolve("SKILL.md"));
            Files.deleteIfExists(dir.resolve(".disabled"));
            Files.deleteIfExists(dir);
        } catch (IOException ignored) {
        }
    }

    public static String buildActiveSkillsPromptSection(Path gameDir, int maxChars) {
        List<SkillEntry> skills = listSkills(gameDir);
        StringBuilder sb = new StringBuilder();
        for (SkillEntry s : skills) {
            if (!s.enabled() || Java8Compat.isBlank(s.content())) continue;
            String block = "## Skill: " + s.id() + "\n" + s.content().trim() + "\n\n";
            if (sb.length() + block.length() > maxChars) break;
            sb.append(block);
        }
        return sb.length() == 0 ? "" : "\n\n=== Active Player Skills ===\n" + sb.toString().trim();
    }
}
