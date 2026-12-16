package com.justenoughagents.agent;

import com.justenoughagents.util.Java8Compat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public final class MultiblockInspector {
    private MultiblockInspector() {
    }

    public static boolean isLikelyMultiblockCore(TargetInspector.TargetInfo target) {
        if (target == null || target.isEntity() || target.registryId() == null) return false;
        String id = target.registryId().toLowerCase(Locale.ROOT);
        String name = target.displayName() != null ? target.displayName().toLowerCase(Locale.ROOT) : "";
        String[] tokens = {
                "controller", "multiblock", "blast_furnace", "distillation_tower", "coke_oven",
                "smeltery", "foundry", "fission_reactor", "fusion_reactor", "turbine_controller",
                "reactor_core", "custom_machine", "modular_machinery", "masterful", "arc_furnace", "beacon"
        };
        for (String tok : tokens) {
            if (id.contains(tok) || name.contains(tok)) return true;
        }
        return false;
    }

    public static String inspectMultiblocks(Path gameDir, String query, int limit) {
        if (gameDir == null) return "Game directory unavailable.";
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        int max = Math.max(1, Math.min(limit <= 0 ? 6 : limit, 12));
        List<Path> roots = Java8Compat.listOf(
                gameDir.resolve("kubejs").resolve("startup_scripts"),
                gameDir.resolve("kubejs").resolve("server_scripts"),
                gameDir.resolve("kubejs").resolve("data"),
                gameDir.resolve("config").resolve("masterful_machinery"),
                gameDir.resolve("config").resolve("custommachinery")
        );
        StringBuilder sb = new StringBuilder();
        int hits = 0;
        for (Path root : roots) {
            if (!Files.isDirectory(root) || hits >= max) continue;
            try (Stream<Path> walk = Files.walk(root, 6)) {
                List<Path> files = walk.filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().endsWith(".js") || p.getFileName().toString().endsWith(".json"))
                        .collect(Collectors.toList());
                for (Path f : files) {
                    if (hits >= max) break;
                    try {
                        String raw = Java8Compat.readString(f);
                        String lower = raw.toLowerCase(Locale.ROOT);
                        if (!lower.contains("multiblock") && !lower.contains("pattern") && !lower.contains("aisle")) continue;
                        if (!q.isEmpty() && !lower.contains(q) && !f.getFileName().toString().toLowerCase(Locale.ROOT).contains(q)) continue;
                        sb.append("- ").append(gameDir.relativize(f).toString().replace('\\', '/')).append("\n");
                        String[] lines = raw.split("\\r?\\n");
                        for (int i = 0; i < Math.min(lines.length, 16); i++) {
                            sb.append("  ").append(lines[i]).append("\n");
                        }
                        hits++;
                    } catch (Exception ignored) {
                    }
                }
            } catch (IOException ignored) {
            }
        }
        return hits == 0 ? "No multiblock scripts/JSONs found matching '" + query + "'." : sb.toString().trim();
    }
}
