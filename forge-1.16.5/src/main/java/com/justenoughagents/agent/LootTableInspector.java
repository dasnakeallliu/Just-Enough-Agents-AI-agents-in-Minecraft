package com.justenoughagents.agent;

import com.justenoughagents.util.Java8Compat;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ResourceLocation;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public final class LootTableInspector {
    private LootTableInspector() {
    }

    public static String inspectLootTables(MinecraftServer server, Path gameDir, String query, int limit) {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) return "Provide a mob, block, chest, or item keyword.";
        int max = Math.max(1, Math.min(limit <= 0 ? 10 : limit, 20));
        StringBuilder sb = new StringBuilder();
        int found = 0;

        if (server != null) {
            Set<ResourceLocation> ids = server.getLootTables().getIds();
            List<ResourceLocation> sorted = new ArrayList<ResourceLocation>(ids);
            Collections.sort(sorted, (a, b) -> a.toString().compareTo(b.toString()));
            for (ResourceLocation id : sorted) {
                if (found >= max) break;
                if (id.toString().toLowerCase(Locale.ROOT).contains(q)) {
                    sb.append("- ").append(id).append("\n");
                    found++;
                }
            }
        }
        if (gameDir != null && found < max) {
            Path kube = gameDir.resolve("kubejs").resolve("server_scripts");
            if (Files.isDirectory(kube)) {
                try (Stream<Path> walk = Files.walk(kube, 5)) {
                    List<Path> files = walk.filter(Files::isRegularFile)
                            .filter(p -> p.getFileName().toString().endsWith(".js")).collect(Collectors.toList());
                    for (Path f : files) {
                        if (found >= max) break;
                        String raw = Java8Compat.readString(f);
                        String lower = raw.toLowerCase(Locale.ROOT);
                        if ((lower.contains("loot") || lower.contains("drops")) && lower.contains(q)) {
                            sb.append("- KubeJS Loot Script: ").append(gameDir.relativize(f)).append("\n");
                            found++;
                        }
                    }
                } catch (IOException ignored) {
                }
            }
        }
        return found == 0 ? "No loot tables found matching '" + query + "'." : sb.toString().trim();
    }
}
