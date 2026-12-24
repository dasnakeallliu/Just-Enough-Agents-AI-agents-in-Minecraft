package com.justenoughagents.agent;

import com.justenoughagents.compat.GregTechMetaItemSupport;
import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.NonNullList;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.storage.loot.LootTableList;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.oredict.OreDictionary;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 1.12.2-optimized modpack inspector (pure Java 8):
 * - Item & GregTech MetaItem search (ForgeRegistries + CreativeTabs.SEARCH + OreDictionary)
 * - Worldgen & Ore Veins (GregTech config/gregtech/worldgen, CoFH World, OreSpawn, vanilla 1.12.2)
 * - Loot Tables & Drops (LootTableList + LootTweaker / CraftTweaker / GroovyScript)
 * - Sandboxed modpack script reader (scripts/, groovy/, config/modularmachinery/, config/gregtech/worldgen/)
 * - Custom Multiblock blueprint search (Modular Machinery JSONs + GroovyScript/CraftTweaker)
 */
public final class Modpack112Inspector {
    private Modpack112Inspector() {
    }

    public static String searchItems(String query, int limit) {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        int cap = Math.max(1, Math.min(limit <= 0 ? 20 : limit, 40));
        Set<String> matches = new LinkedHashSet<String>();

        // 1. Check OreDictionary matches first (great for GregTech plates/ingots/circuits)
        if (!q.isEmpty()) {
            try {
                for (String oreName : OreDictionary.getOreNames()) {
                    if (matches.size() >= cap) break;
                    if (!oreName.toLowerCase(Locale.ROOT).contains(q)) continue;
                    List<ItemStack> ores = OreDictionary.getOres(oreName);
                    for (int i = 0; i < Math.min(2, ores.size()) && matches.size() < cap; i++) {
                        ItemStack s = ores.get(i);
                        if (s == null || s.isEmpty()) continue;
                        ItemStack concrete = s.copy();
                        concrete.setCount(1);
                        if (concrete.getMetadata() == OreDictionary.WILDCARD_VALUE) {
                            concrete.setItemDamage(0);
                        }
                        String key = GregTechMetaItemSupport.itemKey(concrete);
                        matches.add(" - " + concrete.getDisplayName() + " (" + key + ") [OreDict: " + oreName + "]");
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        // 2. Scan ForgeRegistries.ITEMS including GregTech MetaItem subtypes
        for (Item item : ForgeRegistries.ITEMS.getValuesCollection()) {
            if (matches.size() >= cap) break;
            ResourceLocation reg = item.getRegistryName();
            if (reg == null) continue;
            try {
                if (item.getHasSubtypes()) {
                    NonNullList<ItemStack> subs = NonNullList.create();
                    item.getSubItems(CreativeTabs.SEARCH, subs);
                    int scanned = 0;
                    for (ItemStack sub : subs) {
                        if (matches.size() >= cap || ++scanned > 400) break;
                        if (sub == null || sub.isEmpty()) continue;
                        String key = GregTechMetaItemSupport.itemKey(sub);
                        String dn = sub.getDisplayName();
                        if (q.isEmpty() || key.toLowerCase(Locale.ROOT).contains(q)
                                || dn.toLowerCase(Locale.ROOT).contains(q)) {
                            matches.add(" - " + dn + " (" + key + ")");
                        }
                    }
                } else {
                    ItemStack stack = new ItemStack(item);
                    String key = reg.toString();
                    String dn = stack.getDisplayName();
                    if (q.isEmpty() || key.toLowerCase(Locale.ROOT).contains(q)
                            || dn.toLowerCase(Locale.ROOT).contains(q)) {
                        matches.add(" - " + dn + " (" + key + ")");
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        if (matches.isEmpty()) {
            return "No items matching '" + query + "' found.";
        }
        StringBuilder sb = new StringBuilder("Items matching '").append(query).append("' (").append(matches.size()).append("):\n");
        for (String line : matches) sb.append(line).append("\n");
        return sb.toString().trim();
    }

    public static String inspectWorldgen(Path gameDir, String query, int limit) {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        int cap = Math.max(1, Math.min(limit <= 0 ? 12 : limit, 25));
        List<String> hits = new ArrayList<String>();

        if (gameDir != null) {
            // 1. GregTech 1.12.2 Ore & Fluid Veins: config/gregtech/worldgen/**/*.json
            scanJsonDir(gameDir.resolve("config").resolve("gregtech").resolve("worldgen"), "GT Worldgen", q, cap, hits);
            // 2. CoFH World: config/cofh/world/*.json
            scanJsonDir(gameDir.resolve("config").resolve("cofh").resolve("world"), "CoFH World", q, cap, hits);
            // 3. OreSpawn 1.12.2: config/orespawn3/*.json
            scanJsonDir(gameDir.resolve("config").resolve("orespawn3"), "OreSpawn", q, cap, hits);
        }

        // 4. Vanilla 1.12.2 ore distribution reference
        String[][] vanillaOres = {
                {"coal", "Coal Ore: Y 0-128 (Overworld, any biome)"},
                {"iron", "Iron Ore: Y 0-63 (Overworld, common)"},
                {"gold", "Gold Ore: Y 0-31 (Overworld) / Y 32-79 (Mesa/Badlands)"},
                {"redstone", "Redstone Ore: Y 0-15 (Overworld)"},
                {"lapis", "Lapis Lazuli Ore: Y 0-30, peaks at Y 14-16 (Overworld)"},
                {"diamond", "Diamond Ore: Y 1-15, best at Y 11-12 (Overworld)"},
                {"emerald", "Emerald Ore: Y 4-31 (Extreme Hills / Mountains only)"},
                {"quartz", "Nether Quartz Ore: Y 10-117 (Nether)"}
        };
        for (String[] row : vanillaOres) {
            if (hits.size() >= cap) break;
            if (q.isEmpty() || row[0].contains(q) || row[1].toLowerCase(Locale.ROOT).contains(q)) {
                hits.add("• [Vanilla 1.12.2] " + row[1]);
            }
        }

        if (hits.isEmpty()) {
            return "No 1.12.2 worldgen/vein definitions matching '" + query + "' found.";
        }
        StringBuilder sb = new StringBuilder("1.12.2 Worldgen & Ore Veins (").append(hits.size()).append("):\n");
        for (String h : hits) sb.append(h).append("\n");
        return sb.toString().trim();
    }

    public static String inspectLootTables(Path gameDir, String query, int limit) {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        int cap = Math.max(1, Math.min(limit <= 0 ? 15 : limit, 30));
        List<String> hits = new ArrayList<String>();

        // 1. Live registered 1.12.2 LootTableList entries
        try {
            for (ResourceLocation rl : LootTableList.getAll()) {
                if (hits.size() >= cap) break;
                String s = rl.toString();
                if (q.isEmpty() || s.toLowerCase(Locale.ROOT).contains(q)) {
                    hits.add("• [LootTable] " + s);
                }
            }
        } catch (Throwable ignored) {
        }

        // 2. Search LootTweaker / CraftTweaker (.zs) and GroovyScript (.groovy) for loot edits
        if (gameDir != null && hits.size() < cap) {
            Path[] dirs = {
                    gameDir.resolve("scripts"),
                    gameDir.resolve("groovy"),
                    gameDir.resolve("config").resolve("loottweaker")
            };
            for (Path dir : dirs) {
                if (!Files.isDirectory(dir) || hits.size() >= cap) continue;
                try (Stream<Path> walk = Files.walk(dir, 5)) {
                    List<Path> files = walk.filter(Files::isRegularFile)
                            .filter(p -> {
                                String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                                return n.endsWith(".zs") || n.endsWith(".groovy") || n.endsWith(".json");
                            })
                            .collect(Collectors.<Path>toList());
                    for (Path f : files) {
                        if (hits.size() >= cap) break;
                        String content = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
                        String low = content.toLowerCase(Locale.ROOT);
                        if (!low.contains("loot") && !low.contains("drop")) continue;
                        if (!q.isEmpty() && !low.contains(q)) continue;
                        String rel = gameDir.relativize(f).toString().replace('\\', '/');
                        hits.add("• [Script/Loot] " + rel);
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        if (hits.isEmpty()) {
            return "No 1.12.2 loot tables or loot scripts matching '" + query + "' found.";
        }
        StringBuilder sb = new StringBuilder("1.12.2 Loot Tables & Drops (").append(hits.size()).append("):\n");
        for (String h : hits) sb.append(h).append("\n");
        return sb.toString().trim();
    }

    public static String readModpackScript(Path gameDir, String relativePath, int startLine, int maxLines) {
        if (gameDir == null || relativePath == null || relativePath.trim().isEmpty()) {
            return "Error: relative_path required (e.g. 'scripts/recipes.zs' or 'groovy/postInit/main.groovy').";
        }
        String cleaned = relativePath.trim().replace('\\', '/');
        while (cleaned.startsWith("/")) cleaned = cleaned.substring(1);
        if (cleaned.contains("..") || cleaned.contains(":")) {
            return "Blocked: path traversal is not allowed.";
        }
        String lower = cleaned.toLowerCase(Locale.ROOT);
        boolean allowed = lower.startsWith("scripts/") || lower.startsWith("groovy/")
                || lower.startsWith("config/modularmachinery/")
                || lower.startsWith("config/gregtech/worldgen/")
                || lower.startsWith("config/cofh/world/");
        if (!allowed) {
            return "Blocked: only scripts/, groovy/, config/modularmachinery/, config/gregtech/worldgen/, and config/cofh/world/ can be read.";
        }
        Path root = gameDir.toAbsolutePath().normalize();
        Path target = root.resolve(cleaned).normalize();
        if (!target.startsWith(root) || !Files.isRegularFile(target) || Files.isSymbolicLink(target)) {
            return "File not found: " + cleaned;
        }
        try {
            List<String> lines = Files.readAllLines(target, StandardCharsets.UTF_8);
            int start = Math.max(1, startLine) - 1;
            int count = Math.max(1, Math.min(maxLines <= 0 ? 80 : maxLines, 150));
            StringBuilder sb = new StringBuilder("File: ").append(cleaned)
                    .append(" (lines ").append(start + 1).append("-").append(Math.min(lines.size(), start + count))
                    .append(" of ").append(lines.size()).append(")\n");
            for (int i = start; i < Math.min(lines.size(), start + count); i++) {
                sb.append("L").append(i + 1).append(": ").append(lines.get(i)).append("\n");
            }
            return sb.toString().trim();
        } catch (Exception e) {
            return "Error reading " + cleaned + ": " + e.getMessage();
        }
    }

    public static String searchMultiblockDefinitions(Path gameDir, String query, int limit) {
        if (gameDir == null) return "";
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        int cap = Math.max(1, Math.min(limit <= 0 ? 8 : limit, 15));
        List<String> hits = new ArrayList<String>();
        scanJsonDir(gameDir.resolve("config").resolve("modularmachinery").resolve("machinery"), "ModularMachinery", q, cap, hits);
        if (hits.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("Custom Multiblock Blueprints:\n");
        for (String h : hits) sb.append(h).append("\n");
        return sb.toString().trim();
    }

    private static void scanJsonDir(Path dir, String label, String q, int cap, List<String> hits) {
        if (dir == null || !Files.isDirectory(dir) || hits.size() >= cap) return;
        try (Stream<Path> walk = Files.walk(dir, 5)) {
            List<Path> files = walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                    .collect(Collectors.<Path>toList());
            for (Path f : files) {
                if (hits.size() >= cap) break;
                try {
                    String raw = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
                    String name = dir.relativize(f).toString().replace('\\', '/');
                    if (!q.isEmpty() && !name.toLowerCase(Locale.ROOT).contains(q)
                            && !raw.toLowerCase(Locale.ROOT).contains(q)) {
                        continue;
                    }
                    String compact = raw.replaceAll("\\s+", " ").trim();
                    if (compact.length() > 220) compact = compact.substring(0, 220) + "...";
                    hits.add("• [" + label + "] " + name + "\n  " + compact);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }
}
