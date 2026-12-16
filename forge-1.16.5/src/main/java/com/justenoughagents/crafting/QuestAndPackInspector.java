package com.justenoughagents.crafting;

import com.justenoughagents.config.JeaModpackConfig;
import com.justenoughagents.util.Java8Compat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public final class QuestAndPackInspector {
    private QuestAndPackInspector() {
    }

    public static Optional<Path> findJeapackFile(Path gameDir) {
        if (gameDir == null) return Optional.empty();
        Path normRoot = gameDir.toAbsolutePath().normalize();
        List<Path> candidates = new ArrayList<Path>();
        String configured = JeaModpackConfig.getJeapackGuidePath();
        if (!Java8Compat.isBlank(configured)) {
            Path custom = normRoot.resolve(configured).normalize();
            if (custom.startsWith(normRoot)) candidates.add(custom);
        }
        candidates.add(normRoot.resolve("jeapack.md"));
        candidates.add(normRoot.resolve("JEAPACK.md"));
        candidates.add(normRoot.resolve("config").resolve("jeapack.md"));
        candidates.add(normRoot.resolve("kubejs").resolve("jeapack.md"));
        for (Path p : candidates) {
            if (Files.isRegularFile(p) && !Files.isSymbolicLink(p)) return Optional.of(p);
        }
        return Optional.empty();
    }

    public static String readJeapackGuide(Path gameDir, int maxChars) {
        Optional<Path> opt = findJeapackFile(gameDir);
        if (!opt.isPresent()) return "";
        try {
            String raw = Java8Compat.readString(opt.get()).trim();
            if (raw.isEmpty()) return "";
            return raw.length() > maxChars ? raw.substring(0, maxChars) + "\n...(jeapack.md truncated)" : raw;
        } catch (IOException e) {
            return "";
        }
    }

    public static String buildJeapackPromptSection(Path gameDir, int maxChars) {
        String guide = readJeapackGuide(gameDir, maxChars);
        if (Java8Compat.isBlank(guide)) return "";
        return "\n\n=== Modpack Creator Notice (jeapack.md) ===\n" + guide;
    }

    public static String inspectQuests(Path gameDir, String query, int limit) {
        if (gameDir == null) return "No game directory available.";
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        int max = Math.max(1, Math.min(limit <= 0 ? 12 : limit, 20));
        StringBuilder sb = new StringBuilder();
        int found = 0;

        Path ftbDir = gameDir.resolve("config").resolve("ftbquests").resolve("quests").resolve("chapters");
        if (Files.isDirectory(ftbDir)) {
            try (Stream<Path> walk = Files.walk(ftbDir, 4)) {
                List<Path> files = walk.filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().endsWith(".snbt"))
                        .collect(Collectors.toList());
                for (Path f : files) {
                    if (found >= max) break;
                    try {
                        String content = Java8Compat.readString(f);
                        if (!q.isEmpty() && !content.toLowerCase(Locale.ROOT).contains(q)
                                && !f.getFileName().toString().toLowerCase(Locale.ROOT).contains(q)) continue;
                        sb.append("- FTB Quest Chapter: ").append(f.getFileName()).append("\n");
                        String[] lines = content.split("\\r?\\n");
                        int shown = 0;
                        for (String line : lines) {
                            String trimmed = line.trim();
                            if (trimmed.startsWith("title:") || trimmed.startsWith("subtitle:") || trimmed.contains("item:")) {
                                sb.append("  ").append(trimmed).append("\n");
                                if (++shown >= 8) break;
                            }
                        }
                        found++;
                    } catch (Exception ignored) {
                    }
                }
            } catch (IOException ignored) {
            }
        }

        Path bqFile = gameDir.resolve("config").resolve("betterquesting").resolve("DefaultQuests.json");
        if (Files.isRegularFile(bqFile) && found < max) {
            try {
                String content = Java8Compat.readString(bqFile);
                if (q.isEmpty() || content.toLowerCase(Locale.ROOT).contains(q)) {
                    sb.append("- Better Questing database found at config/betterquesting/DefaultQuests.json (")
                            .append(content.length()).append(" chars)\n");
                    found++;
                }
            } catch (Exception ignored) {
            }
        }

        return found == 0 ? "No FTB Quests or Better Questing files found matching '" + query + "'." : sb.toString().trim();
    }
}
