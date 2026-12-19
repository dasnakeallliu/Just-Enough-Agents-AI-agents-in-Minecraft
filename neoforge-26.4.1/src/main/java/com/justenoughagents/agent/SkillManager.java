package com.justenoughagents.agent;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Manages reusable SKILL.md files stored in <gameDir>/jea_local/skills/<skill-name>/SKILL.md
 * (and flat *.md files). Enabled skills are automatically injected into the AI Agent's system prompt.
 */
public final class SkillManager {
    private static final String DISABLED_FILE = "disabled_skills.txt";

    public record SkillEntry(
            String id,
            String displayName,
            Path filePath,
            boolean enabled,
            String content
    ) {
    }

    private SkillManager() {
    }

    public static Path getSkillsRoot(Path gameDir) {
        return gameDir.resolve("jea_local").resolve("skills");
    }

    public static String sanitizeSkillId(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Skill name cannot be empty.");
        }
        String cleaned = raw.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9_\\-]", "-")
                .replaceAll("-{2,}", "-")
                .replaceAll("^-|-$", "");
        if (cleaned.isEmpty() || cleaned.contains("..")) {
            throw new IllegalArgumentException("Invalid skill name: " + raw);
        }
        return cleaned;
    }

    /**
     * Ensures jea_local/skills/ exists and seeds a starter SKILL.md example if empty.
     */
    public static void ensureStarterSkill(Path gameDir) {
        Path root = getSkillsRoot(gameDir);
        try {
            if (!Files.exists(root)) {
                Files.createDirectories(root);
                String starter = """
                        ---
                        name: modpack-helper
                        description: Example skill showing how to guide Just Enough Agents with custom rules.
                        ---

                        # Modpack Helper Skill
                        - Prefer checking live recipes via `inspect_recipes` before guessing modded crafting steps.
                        - When suggesting automation, consider installed mods (AE2, Refined Storage, Mekanism, Create, ComputerCraft).
                        - Keep answers concise and structured with bullet points.
                        """;
                saveSkill(gameDir, "modpack-helper", starter);
            }
        } catch (IOException ignored) {
        }
    }

    public static List<SkillEntry> listSkills(Path gameDir) {
        List<SkillEntry> result = new ArrayList<>();
        if (gameDir == null) return result;
        ensureStarterSkill(gameDir);

        Path root = getSkillsRoot(gameDir);
        if (!Files.isDirectory(root)) return result;

        Set<String> disabled = loadDisabledIds(root);

        try (Stream<Path> entries = Files.list(root)) {
            for (Path entry : entries.toList()) {
                if (Files.isSymbolicLink(entry)) continue;
                String name = entry.getFileName().toString();
                if (Files.isDirectory(entry)) {
                    Path skillMd = entry.resolve("SKILL.md");
                    if (!Files.isRegularFile(skillMd)) {
                        skillMd = entry.resolve("skill.md");
                    }
                    if (Files.isRegularFile(skillMd)) {
                        String content = Files.readString(skillMd, StandardCharsets.UTF_8);
                        result.add(new SkillEntry(name, extractTitle(name, content), skillMd, !disabled.contains(name), content));
                    }
                } else if (Files.isRegularFile(entry) && name.toLowerCase(Locale.ROOT).endsWith(".md")) {
                    String id = name.substring(0, name.length() - 3);
                    String content = Files.readString(entry, StandardCharsets.UTF_8);
                    result.add(new SkillEntry(id, extractTitle(id, content), entry, !disabled.contains(id), content));
                }
            }
        } catch (IOException ignored) {
        }

        result.sort(Comparator.comparing(SkillEntry::id, String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    public static Path saveSkill(Path gameDir, String skillName, String content) throws IOException {
        String id = sanitizeSkillId(skillName);
        Path root = getSkillsRoot(gameDir).toAbsolutePath().normalize();
        Path skillDir = root.resolve(id).normalize();
        if (!skillDir.startsWith(root) || skillDir.equals(root)) {
            throw new SecurityException("Blocked unsafe skill path: " + skillName);
        }
        Files.createDirectories(skillDir);
        Path skillMd = skillDir.resolve("SKILL.md");
        Files.writeString(skillMd, content == null ? "" : content, StandardCharsets.UTF_8);
        return skillMd;
    }

    public static boolean deleteSkill(Path gameDir, String skillId) {
        if (gameDir == null || skillId == null || skillId.isBlank()) return false;
        try {
            String id = sanitizeSkillId(skillId);
            Path root = getSkillsRoot(gameDir).toAbsolutePath().normalize();
            Path dir = root.resolve(id).normalize();
            Path flat = root.resolve(id + ".md").normalize();

            boolean deleted = false;
            if (dir.startsWith(root) && Files.isDirectory(dir)) {
                Files.deleteIfExists(dir.resolve("SKILL.md"));
                Files.deleteIfExists(dir.resolve("skill.md"));
                try (Stream<Path> s = Files.list(dir)) {
                    if (s.findAny().isEmpty()) {
                        Files.deleteIfExists(dir);
                    }
                }
                deleted = true;
            }
            if (flat.startsWith(root) && Files.isRegularFile(flat)) {
                Files.deleteIfExists(flat);
                deleted = true;
            }
            if (deleted) {
                setSkillEnabled(gameDir, id, true); // clean from disabled list
            }
            return deleted;
        } catch (Exception e) {
            return false;
        }
    }

    public static void setSkillEnabled(Path gameDir, String skillId, boolean enabled) {
        if (gameDir == null || skillId == null || skillId.isBlank()) return;
        Path root = getSkillsRoot(gameDir);
        try {
            Files.createDirectories(root);
            Set<String> disabled = loadDisabledIds(root);
            if (enabled) {
                disabled.remove(skillId.trim());
            } else {
                disabled.add(skillId.trim());
            }
            List<String> sorted = new ArrayList<>(disabled);
            sorted.sort(String::compareToIgnoreCase);
            Files.writeString(root.resolve(DISABLED_FILE), String.join("\n", sorted), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
        }
    }

    /**
     * Builds the active SKILL.md prompt section injected into AgentOrchestrator.
     */
    public static String buildActiveSkillsPromptSection(Path gameDir, int maxChars) {
        List<SkillEntry> skills = listSkills(gameDir);
        StringBuilder sb = new StringBuilder();
        for (SkillEntry s : skills) {
            if (!s.enabled() || s.content().isBlank()) continue;
            String block = "\n### Skill: " + s.displayName() + " (" + s.id() + "/SKILL.md)\n" + s.content().trim() + "\n";
            if (sb.length() + block.length() > maxChars) {
                int remaining = Math.max(0, maxChars - sb.length());
                if (remaining > 80) {
                    sb.append(block, 0, remaining).append("\n...(skill truncated)\n");
                }
                break;
            }
            sb.append(block);
        }
        if (sb.isEmpty()) return "";
        return "\n\n## Active User Skills (SKILL.md)\nFollow these user-defined skill instructions when relevant:\n" + sb;
    }

    public static String defaultTemplate(String skillId) {
        String id = skillId == null || skillId.isBlank() ? "my-skill" : skillId;
        return "---\nname: " + id + "\ndescription: Describe when the agent should use this skill.\n---\n\n# " + id + "\n- Add your rules, modpack notes, or preferred Lua/command patterns here.\n";
    }

    private static Set<String> loadDisabledIds(Path root) {
        Set<String> set = new HashSet<>();
        Path f = root.resolve(DISABLED_FILE);
        if (Files.isRegularFile(f)) {
            try {
                for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                    String t = line.trim();
                    if (!t.isEmpty()) set.add(t);
                }
            } catch (IOException ignored) {
            }
        }
        return set;
    }

    private static String extractTitle(String fallbackId, String content) {
        if (content != null) {
            for (String line : content.split("\\r?\\n")) {
                String t = line.trim();
                if (t.toLowerCase(Locale.ROOT).startsWith("name:")) {
                    String val = t.substring(5).trim();
                    if (!val.isEmpty()) return val;
                }
            }
        }
        return fallbackId;
    }
}
