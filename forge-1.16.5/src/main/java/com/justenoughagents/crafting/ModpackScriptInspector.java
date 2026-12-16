package com.justenoughagents.crafting;

import com.justenoughagents.util.Java8Compat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public final class ModpackScriptInspector {
    private ModpackScriptInspector() {
    }

    public static String searchScripts(Path gameDir, String query, int limit) {
        if (gameDir == null) return "Game directory unavailable.";
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        int max = Math.max(1, Math.min(limit <= 0 ? 8 : limit, 15));
        List<Path> roots = Java8Compat.listOf(gameDir.resolve("kubejs"), gameDir.resolve("scripts"));
        StringBuilder sb = new StringBuilder();
        int hits = 0;

        for (Path root : roots) {
            if (!Files.isDirectory(root) || hits >= max) continue;
            try (Stream<Path> walk = Files.walk(root, 6)) {
                List<Path> files = walk.filter(Files::isRegularFile)
                        .filter(p -> {
                            String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                            return n.endsWith(".js") || n.endsWith(".zs") || n.endsWith(".json");
                        }).collect(Collectors.toList());
                for (Path f : files) {
                    if (hits >= max) break;
                    try {
                        String raw = Java8Compat.readString(f);
                        if (!q.isEmpty() && !raw.toLowerCase(Locale.ROOT).contains(q)) continue;
                        String rel = gameDir.relativize(f).toString().replace('\\', '/');
                        sb.append("- ").append(rel).append("\n");
                        String[] lines = raw.split("\\r?\\n");
                        int shown = 0;
                        for (int i = 0; i < lines.length && shown < 5; i++) {
                            if (q.isEmpty() || lines[i].toLowerCase(Locale.ROOT).contains(q)) {
                                sb.append("  L").append(i + 1).append(": ").append(lines[i].trim()).append("\n");
                                shown++;
                            }
                        }
                        hits++;
                    } catch (Exception ignored) {
                    }
                }
            } catch (IOException ignored) {
            }
        }
        return hits == 0 ? "No KubeJS/CraftTweaker scripts matched '" + query + "'." : sb.toString().trim();
    }
}
