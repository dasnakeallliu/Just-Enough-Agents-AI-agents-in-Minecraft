package com.justenoughagents.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.loot.LootTable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Inspects Minecraft 1.20.1 loot tables & drops:
 * 1. Live MinecraftServer LootDataManager (all vanilla, modded, and datapack entity/block/chest/gameplay loot tables)
 * 2. Both forward lookup ("what does wither_skeleton / diamond_ore / end_city_treasure drop?")
 *    and reverse lookup ("which mobs/blocks/chests drop nether_star / blaze_rod?")
 * 3. KubeJS / LootJS loot scripts and local datapack loot_tables/*.json fallback (useful on remote servers)
 */
public final class LootTableInspector {
    private static final int MAX_RESULTS = 20;

    private LootTableInspector() {
    }

    public static String inspectLootTables(MinecraftServer server, Path gameDir, String query, String mode, int limit) {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) {
            return "Please provide a query (e.g. a mob like 'wither_skeleton', block like 'diamond_ore', chest like 'end_city_treasure', or item like 'blaze_rod').";
        }
        String m = (mode == null || mode.isBlank()) ? "auto" : mode.trim().toLowerCase(Locale.ROOT);
        int max = Math.max(1, Math.min(limit <= 0 ? 10 : limit, MAX_RESULTS));

        StringBuilder sb = new StringBuilder();
        int found = 0;

        if (server != null) {
            var reloadable = server.reloadableRegistries();
            List<Identifier> sortedKeys = new ArrayList<>();
            reloadable.lookup().lookup(Registries.LOOT_TABLE).ifPresent(reg ->
                    reg.listElementIds().forEach(rk -> sortedKeys.add(rk.identifier()))
            );
            sortedKeys.sort((a, b) -> a.toString().compareTo(b.toString()));

            List<String> tableMatches = new ArrayList<>();
            List<String> reverseMatches = new ArrayList<>();
            boolean searchByTable = !"item".equals(m);
            boolean searchByItem = !"table".equals(m);

            // First pass: direct loot table ID matches
            Set<Identifier> matchedIds = new LinkedHashSet<>();
            if (searchByTable) {
                for (Identifier id : sortedKeys) {
                    if (tableMatches.size() >= max) break;
                    String idStr = id.toString().toLowerCase(Locale.ROOT);
                    if (idStr.contains(q)) {
                        LootTable table = reloadable.getLootTable(ResourceKey.create(Registries.LOOT_TABLE, id));
                        JsonObject json = toJson(table);
                        if (json != null) {
                            tableMatches.add(summarizeLootTableJson(id.toString(), json));
                            matchedIds.add(id);
                        }
                    }
                }
            }

            // Second pass: reverse lookup (which loot tables drop this item?)
            if (searchByItem && (tableMatches.size() < max || "item".equals(m))) {
                int remaining = "item".equals(m) ? max : Math.max(4, max - tableMatches.size());
                for (Identifier id : sortedKeys) {
                    if (reverseMatches.size() >= remaining) break;
                    if (matchedIds.contains(id)) continue;
                    LootTable table = reloadable.getLootTable(ResourceKey.create(Registries.LOOT_TABLE, id));
                    JsonObject json = toJson(table);
                    if (json == null) continue;

                    Set<String> drops = extractDroppedItemIds(json);
                    boolean dropsMatch = false;
                    for (String drop : drops) {
                        if (drop.toLowerCase(Locale.ROOT).contains(q)) {
                            dropsMatch = true;
                            break;
                        }
                    }
                    if (dropsMatch) {
                        reverseMatches.add(summarizeLootTableJson(id.toString(), json));
                    }
                }
            }

            if (!tableMatches.isEmpty()) {
                sb.append("=== Matching Loot Tables (").append(tableMatches.size()).append(") ===\n");
                for (String s : tableMatches) {
                    sb.append(s).append("\n");
                }
                found += tableMatches.size();
            }
            if (!reverseMatches.isEmpty()) {
                sb.append("=== Loot Sources Dropping '").append(query.trim()).append("' (").append(reverseMatches.size()).append(") ===\n");
                for (String s : reverseMatches) {
                    sb.append(s).append("\n");
                }
                found += reverseMatches.size();
            }
        } else {
            sb.append("(Note: Connected to a remote server without local LootDataManager; scanning local datapack & KubeJS/LootJS loot files instead.)\n");
            if (gameDir != null) {
                List<String> fileMatches = scanLocalLootJsonFiles(gameDir, q, m, max);
                if (!fileMatches.isEmpty()) {
                    sb.append("=== Local Datapack / KubeJS Loot Tables (").append(fileMatches.size()).append(") ===\n");
                    for (String s : fileMatches) {
                        sb.append(s).append("\n");
                    }
                    found += fileMatches.size();
                }
            }
        }

        // Also check KubeJS / LootJS scripts for custom loot modifications
        if (gameDir != null) {
            String scriptHits = scanKubeJsLootScripts(gameDir, q, 5);
            if (!scriptHits.isBlank()) {
                sb.append("\n=== KubeJS / LootJS Loot Modifiers ===\n").append(scriptHits);
                found++;
            }
        }

        if (found == 0) {
            return "No loot tables or drops found matching '" + query.trim() + "' (mode=" + m + ").";
        }
        return sb.toString().trim();
    }

    private static JsonObject toJson(LootTable table) {
        if (table == null || table == LootTable.EMPTY) return null;
        try {
            var res = LootTable.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, table).result();
            if (res.isPresent() && res.get().isJsonObject()) {
                return res.get().getAsJsonObject();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * Pure-JSON loot table summarizer — turns a Minecraft loot table JSON into a compact,
     * human & LLM-readable summary of pools, rolls, items/tags, weights, counts, and conditions.
     */
    public static String summarizeLootTableJson(String tableId, JsonObject root) {
        StringBuilder sb = new StringBuilder();
        sb.append("• ").append(tableId);
        if (root.has("type") && root.get("type").isJsonPrimitive()) {
            String type = root.get("type").getAsString().replace("minecraft:", "");
            sb.append(" [").append(type).append("]");
        }
        sb.append("\n");

        JsonArray pools = root.has("pools") && root.get("pools").isJsonArray()
                ? root.getAsJsonArray("pools") : null;
        if (pools == null || pools.isEmpty()) {
            sb.append("  (empty loot table)\n");
            return sb.toString();
        }

        for (int p = 0; p < pools.size(); p++) {
            JsonElement pEl = pools.get(p);
            if (!pEl.isJsonObject()) continue;
            JsonObject pool = pEl.getAsJsonObject();

            String rolls = formatNumberProvider(pool.get("rolls"), "1");
            String bonusRolls = pool.has("bonus_rolls") ? formatNumberProvider(pool.get("bonus_rolls"), "0") : "";
            String poolConds = formatConditions(pool.get("conditions"));

            sb.append("  Pool ").append(p + 1).append(" (rolls=").append(rolls);
            if (!bonusRolls.isEmpty() && !"0".equals(bonusRolls) && !"0.0".equals(bonusRolls)) {
                sb.append(", bonus_rolls=").append(bonusRolls);
            }
            if (!poolConds.isEmpty()) {
                sb.append(", if: ").append(poolConds);
            }
            sb.append("):\n");

            JsonArray entries = pool.has("entries") && pool.get("entries").isJsonArray()
                    ? pool.getAsJsonArray("entries") : null;
            if (entries == null || entries.isEmpty()) {
                sb.append("    - (no entries)\n");
                continue;
            }

            int totalWeight = 0;
            for (JsonElement eEl : entries) {
                if (eEl.isJsonObject()) {
                    JsonObject eObj = eEl.getAsJsonObject();
                    totalWeight += eObj.has("weight") && eObj.get("weight").isJsonPrimitive()
                            ? eObj.get("weight").getAsInt() : 1;
                }
            }

            List<String> lines = new ArrayList<>();
            for (JsonElement eEl : entries) {
                if (eEl.isJsonObject()) {
                    collectEntrySummaries(eEl.getAsJsonObject(), totalWeight, lines);
                }
            }
            int shown = 0;
            for (String line : lines) {
                if (shown >= 18) {
                    sb.append("    - ... (+").append(lines.size() - shown).append(" more entries)\n");
                    break;
                }
                sb.append("    - ").append(line).append("\n");
                shown++;
            }
        }
        return sb.toString();
    }

    private static void collectEntrySummaries(JsonObject entry, int poolTotalWeight, List<String> out) {
        String type = entry.has("type") && entry.get("type").isJsonPrimitive()
                ? entry.get("type").getAsString().replace("minecraft:", "")
                : "item";

        if ("alternatives".equals(type) || "group".equals(type) || "sequence".equals(type)) {
            if (entry.has("children") && entry.get("children").isJsonArray()) {
                for (JsonElement child : entry.getAsJsonArray("children")) {
                    if (child.isJsonObject()) {
                        collectEntrySummaries(child.getAsJsonObject(), poolTotalWeight, out);
                    }
                }
            }
            return;
        }

        String name;
        if ("empty".equals(type)) {
            name = "(nothing)";
        } else if ("tag".equals(type)) {
            name = "#" + (entry.has("name") ? entry.get("name").getAsString() : "unknown_tag");
        } else if ("loot_table".equals(type)) {
            name = "table:" + (entry.has("name") ? entry.get("name").getAsString() : "unknown_table");
        } else {
            name = entry.has("name") ? entry.get("name").getAsString() : "(" + type + ")";
        }

        StringBuilder line = new StringBuilder(name);
        int weight = entry.has("weight") && entry.get("weight").isJsonPrimitive() ? entry.get("weight").getAsInt() : 1;
        if (poolTotalWeight > 1 && poolTotalWeight > weight) {
            double pct = (100.0 * weight) / poolTotalWeight;
            line.append(String.format(Locale.ROOT, " (w=%d, %.1f%%)", weight, pct));
        }

        String funcs = formatFunctions(entry.get("functions"));
        if (!funcs.isEmpty()) {
            line.append(" [").append(funcs).append("]");
        }
        String conds = formatConditions(entry.get("conditions"));
        if (!conds.isEmpty()) {
            line.append(" {if: ").append(conds).append("}");
        }
        out.add(line.toString());
    }

    public static Set<String> extractDroppedItemIds(JsonObject root) {
        Set<String> ids = new LinkedHashSet<>();
        if (root == null || !root.has("pools") || !root.get("pools").isJsonArray()) {
            return ids;
        }
        for (JsonElement pEl : root.getAsJsonArray("pools")) {
            if (!pEl.isJsonObject()) continue;
            JsonObject pool = pEl.getAsJsonObject();
            if (pool.has("entries") && pool.get("entries").isJsonArray()) {
                for (JsonElement eEl : pool.getAsJsonArray("entries")) {
                    if (eEl.isJsonObject()) {
                        collectEntryIds(eEl.getAsJsonObject(), ids);
                    }
                }
            }
        }
        return ids;
    }

    private static void collectEntryIds(JsonObject entry, Set<String> out) {
        if (entry.has("name") && entry.get("name").isJsonPrimitive()) {
            out.add(entry.get("name").getAsString());
        }
        if (entry.has("children") && entry.get("children").isJsonArray()) {
            for (JsonElement c : entry.getAsJsonArray("children")) {
                if (c.isJsonObject()) {
                    collectEntryIds(c.getAsJsonObject(), out);
                }
            }
        }
    }

    private static String formatNumberProvider(JsonElement el, String def) {
        if (el == null || el.isJsonNull()) return def;
        if (el.isJsonPrimitive()) {
            String s = el.getAsString();
            return s.endsWith(".0") ? s.substring(0, s.length() - 2) : s;
        }
        if (el.isJsonObject()) {
            JsonObject obj = el.getAsJsonObject();
            if (obj.has("min") && obj.has("max")) {
                return formatNumberProvider(obj.get("min"), "?") + ".." + formatNumberProvider(obj.get("max"), "?");
            }
            if (obj.has("value")) {
                return formatNumberProvider(obj.get("value"), def);
            }
            if (obj.has("n") && obj.has("p")) {
                return "binomial(n=" + formatNumberProvider(obj.get("n"), "?") + ",p=" + formatNumberProvider(obj.get("p"), "?") + ")";
            }
        }
        return def;
    }

    private static String formatFunctions(JsonElement funcsEl) {
        if (funcsEl == null || !funcsEl.isJsonArray()) return "";
        List<String> parts = new ArrayList<>();
        for (JsonElement fEl : funcsEl.getAsJsonArray()) {
            if (!fEl.isJsonObject()) continue;
            JsonObject f = fEl.getAsJsonObject();
            String fn = f.has("function") ? f.get("function").getAsString().replace("minecraft:", "") : "";
            switch (fn) {
                case "set_count" -> parts.add("count=" + formatNumberProvider(f.get("count"), "?"));
                case "looting_enchant" -> parts.add("looting+" + formatNumberProvider(f.get("count"), "?"));
                case "apply_bonus" -> {
                    String ench = f.has("enchantment") ? f.get("enchantment").getAsString().replace("minecraft:", "") : "fortune";
                    parts.add("bonus:" + ench);
                }
                case "furnace_smelt" -> parts.add("smelt_if_burning");
                case "enchant_randomly" -> parts.add("random_enchant");
                case "enchant_with_levels" -> parts.add("enchant_lvl=" + formatNumberProvider(f.get("levels"), "?"));
                case "set_damage" -> parts.add("damaged");
                case "explosion_decay" -> {
                    // very noisy on every block, omit
                }
                default -> {
                    if (!fn.isEmpty()) parts.add(fn);
                }
            }
        }
        return String.join(", ", parts);
    }

    private static String formatConditions(JsonElement condsEl) {
        if (condsEl == null || !condsEl.isJsonArray()) return "";
        List<String> parts = new ArrayList<>();
        for (JsonElement cEl : condsEl.getAsJsonArray()) {
            if (!cEl.isJsonObject()) continue;
            JsonObject c = cEl.getAsJsonObject();
            String cond = c.has("condition") ? c.get("condition").getAsString().replace("minecraft:", "") : "";
            switch (cond) {
                case "killed_by_player" -> parts.add("killed_by_player");
                case "survives_explosion" -> {
                    // default for almost all blocks, omit noise
                }
                case "random_chance" -> parts.add("chance=" + formatNumberProvider(c.get("chance"), "?"));
                case "random_chance_with_looting" -> {
                    String ch = formatNumberProvider(c.get("chance"), "?");
                    String lm = formatNumberProvider(c.get("looting_multiplier"), "?");
                    parts.add("chance=" + ch + "+looting*" + lm);
                }
                case "match_tool" -> {
                    String raw = c.toString().toLowerCase(Locale.ROOT);
                    if (raw.contains("silk_touch")) {
                        parts.add("silk_touch");
                    } else if (raw.contains("shears")) {
                        parts.add("shears");
                    } else {
                        parts.add("match_tool");
                    }
                }
                case "entity_properties" -> parts.add("entity_props");
                default -> {
                    if (!cond.isEmpty()) parts.add(cond);
                }
            }
        }
        return String.join(", ", parts);
    }

    private static List<String> scanLocalLootJsonFiles(Path gameDir, String q, String mode, int max) {
        List<String> results = new ArrayList<>();
        List<Path> roots = List.of(
                gameDir.resolve("kubejs").resolve("data"),
                gameDir.resolve("config").resolve("openloader").resolve("data"),
                gameDir.resolve("global_packs").resolve("required_data")
        );
        boolean searchByTable = !"item".equals(mode);
        boolean searchByItem = !"table".equals(mode);

        for (Path root : roots) {
            if (!Files.isDirectory(root) || results.size() >= max) continue;
            try (Stream<Path> walk = Files.walk(root, 8)) {
                List<Path> jsonFiles = walk
                        .filter(Files::isRegularFile)
                        .filter(p -> p.toString().replace('\\', '/').contains("/loot_tables/"))
                        .filter(p -> p.getFileName().toString().endsWith(".json"))
                        .toList();
                for (Path file : jsonFiles) {
                    if (results.size() >= max) break;
                    String norm = file.toString().replace('\\', '/');
                    int idx = norm.indexOf("/loot_tables/");
                    String rel = idx >= 0 ? norm.substring(idx + "/loot_tables/".length()) : file.getFileName().toString();
                    String tableId = rel.endsWith(".json") ? rel.substring(0, rel.length() - 5) : rel;

                    try {
                        String raw = Files.readString(file, StandardCharsets.UTF_8);
                        JsonElement el = JsonParser.parseString(raw);
                        if (!el.isJsonObject()) continue;
                        JsonObject obj = el.getAsJsonObject();

                        boolean matched = (searchByTable && tableId.toLowerCase(Locale.ROOT).contains(q));
                        if (!matched && searchByItem) {
                            for (String drop : extractDroppedItemIds(obj)) {
                                if (drop.toLowerCase(Locale.ROOT).contains(q)) {
                                    matched = true;
                                    break;
                                }
                            }
                        }
                        if (matched) {
                            results.add(summarizeLootTableJson(tableId, obj));
                        }
                    } catch (Exception ignored) {
                    }
                }
            } catch (IOException ignored) {
            }
        }
        return results;
    }

    private static String scanKubeJsLootScripts(Path gameDir, String q, int maxHits) {
        Path serverScripts = gameDir.resolve("kubejs").resolve("server_scripts");
        if (!Files.isDirectory(serverScripts)) return "";

        StringBuilder sb = new StringBuilder();
        int hits = 0;
        try (Stream<Path> walk = Files.walk(serverScripts, 6)) {
            List<Path> scripts = walk
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".js"))
                    .toList();
            for (Path script : scripts) {
                if (hits >= maxHits) break;
                try {
                    String content = Files.readString(script, StandardCharsets.UTF_8);
                    String lower = content.toLowerCase(Locale.ROOT);
                    boolean isLootScript = lower.contains("lootjs") || lower.contains("loottable") || lower.contains("loot_table");
                    if (!isLootScript || !lower.contains(q)) continue;

                    String rel = gameDir.relativize(script).toString().replace('\\', '/');
                    sb.append("• ").append(rel).append(":\n");
                    String[] lines = content.split("\\r?\\n");
                    int printed = 0;
                    for (int i = 0; i < lines.length && printed < 6; i++) {
                        if (lines[i].toLowerCase(Locale.ROOT).contains(q)) {
                            sb.append("  L").append(i + 1).append(": ").append(lines[i].trim()).append("\n");
                            printed++;
                        }
                    }
                    hits++;
                } catch (Exception ignored) {
                }
            }
        } catch (IOException ignored) {
        }
        return sb.toString();
    }
}
