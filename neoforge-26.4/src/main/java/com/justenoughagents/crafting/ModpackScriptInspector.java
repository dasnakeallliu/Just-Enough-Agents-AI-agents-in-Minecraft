package com.justenoughagents.crafting;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Sandboxed read-only inspector for KubeJS (kubejs/**.js) and CraftTweaker (scripts/**.zs)
 * modpack script files so the AI Agent can see custom recipe tweaks, removals, and progression overrides.
 */
public final class ModpackScriptInspector {
    private static final int MAX_FILES_SCAN = 400;
    private static final long MAX_FILE_BYTES = 512L * 1024L;

    private ModpackScriptInspector() {
    }

    public record ScriptFileInfo(String relativePath, String kind, long sizeBytes) {
    }

    public static List<ScriptFileInfo> listScripts(Path gameDir, String filter) {
        List<ScriptFileInfo> results = new ArrayList<>();
        if (gameDir == null) return results;
        String q = filter == null ? "" : filter.trim().toLowerCase(Locale.ROOT);

        collectFromRoot(gameDir, gameDir.resolve("kubejs"), ".js", "KubeJS", q, results);
        collectFromRoot(gameDir, gameDir.resolve("scripts"), ".zs", "CraftTweaker", q, results);
        results.sort(Comparator.comparing(ScriptFileInfo::relativePath));
        return results;
    }

    private static void collectFromRoot(
            Path gameDir,
            Path root,
            String ext,
            String kind,
            String filterLower,
            List<ScriptFileInfo> out
    ) {
        if (!Files.isDirectory(root)) return;
        Path normGame = gameDir.toAbsolutePath().normalize();
        try (Stream<Path> walk = Files.walk(root, 6)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> !Files.isSymbolicLink(p))
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(ext))
                    .limit(MAX_FILES_SCAN)
                    .forEach(p -> {
                        try {
                            String rel = normGame.relativize(p.toAbsolutePath().normalize()).toString().replace('\\', '/');
                            if (filterLower.isEmpty() || rel.toLowerCase(Locale.ROOT).contains(filterLower)) {
                                out.add(new ScriptFileInfo(rel, kind, Files.size(p)));
                            }
                        } catch (IOException ignored) {
                        }
                    });
        } catch (IOException ignored) {
        }
    }

    /**
     * Searches across all KubeJS (.js) and CraftTweaker (.zs) files for a keyword, item ID, tag, or recipe ID.
     */
    public static String searchScripts(Path gameDir, String query, int maxMatches) {
        if (query == null || query.isBlank()) {
            return "Error: search query is required.";
        }
        List<ScriptFileInfo> files = listScripts(gameDir, "");
        if (files.isEmpty()) {
            return "No KubeJS (kubejs/**/*.js) or CraftTweaker (scripts/**/*.zs) scripts found in this instance.";
        }

        String qLower = query.trim().toLowerCase(Locale.ROOT);
        int limit = Math.max(1, Math.min(maxMatches, 40));
        List<String> matches = new ArrayList<>();

        for (ScriptFileInfo info : files) {
            if (matches.size() >= limit) break;
            if (info.sizeBytes() > MAX_FILE_BYTES) continue;
            Path p = gameDir.resolve(info.relativePath()).normalize();
            try {
                List<String> lines = Files.readAllLines(p, StandardCharsets.UTF_8);
                for (int i = 0; i < lines.size() && matches.size() < limit; i++) {
                    String line = lines.get(i);
                    if (line.toLowerCase(Locale.ROOT).contains(qLower)) {
                        String trimmed = line.trim();
                        if (trimmed.length() > 140) trimmed = trimmed.substring(0, 140) + "...";
                        matches.add(String.format("[%s] %s:%d -> %s", info.kind(), info.relativePath(), i + 1, trimmed));
                    }
                }
            } catch (IOException ignored) {
            }
        }

        if (matches.isEmpty()) {
            return "Searched " + files.size() + " KubeJS/CraftTweaker script(s): no matches for '" + query + "'.";
        }
        return "Found " + matches.size() + " match(es) across KubeJS/CraftTweaker scripts:\n" + String.join("\n", matches);
    }

    /**
     * Safely reads a line window from a KubeJS or CraftTweaker script file.
     * Strictly blocks path traversal outside kubejs/ or scripts/.
     */
    public static String readScript(Path gameDir, String relativePath, int startLine, int maxLines) {
        if (gameDir == null || relativePath == null || relativePath.isBlank()) {
            return "Error: relative_path is required (e.g. 'kubejs/server_scripts/recipes.js' or 'scripts/recipes.zs').";
        }
        String cleaned = relativePath.trim().replace('\\', '/');
        while (cleaned.startsWith("/")) cleaned = cleaned.substring(1);
        if (cleaned.contains("..") || cleaned.contains(":")) {
            throw new SecurityException("Blocked unsafe path traversal: " + relativePath);
        }

        Path normGame = gameDir.toAbsolutePath().normalize();
        Path kubejsRoot = normGame.resolve("kubejs").normalize();
        Path ctRoot = normGame.resolve("scripts").normalize();
        Path target = normGame.resolve(cleaned).normalize();

        boolean insideKubeJs = target.startsWith(kubejsRoot) && cleaned.toLowerCase(Locale.ROOT).endsWith(".js");
        boolean insideCt = target.startsWith(ctRoot) && cleaned.toLowerCase(Locale.ROOT).endsWith(".zs");
        if (!insideKubeJs && !insideCt) {
            throw new SecurityException("Read-only access is restricted strictly to kubejs/**/*.js and scripts/**/*.zs: " + relativePath);
        }
        if (Files.isSymbolicLink(target)) {
            throw new SecurityException("Refusing to read symbolic link: " + relativePath);
        }
        if (!Files.isRegularFile(target)) {
            return "Script not found: " + cleaned;
        }

        try {
            List<String> lines = Files.readAllLines(target, StandardCharsets.UTF_8);
            int from = Math.max(1, startLine);
            int count = Math.max(1, Math.min(maxLines, 120));
            int to = Math.min(lines.size(), from + count - 1);

            StringBuilder sb = new StringBuilder();
            sb.append("=== ").append(cleaned).append(" (lines ").append(from).append("-").append(to)
                    .append(" of ").append(lines.size()).append(") ===\n");
            for (int i = from - 1; i < to; i++) {
                sb.append(String.format("%4d | %s\n", i + 1, lines.get(i)));
                if (sb.length() > 4200) {
                    sb.append("...(truncated)\n");
                    break;
                }
            }
            return sb.toString();
        } catch (IOException e) {
            return "Failed to read script: " + e.getMessage();
        }
    }
}
