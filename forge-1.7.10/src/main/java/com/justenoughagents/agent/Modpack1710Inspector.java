package com.justenoughagents.agent;

import com.justenoughagents.compat.GregTech5MetaItemSupport;
import cpw.mods.fml.common.registry.GameData;
import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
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
 * Minecraft 1.7.10-optimized modpack inspector (pure Java 8):
 * - Item & GT5 MetaItem search (GameData.getItemRegistry + CreativeTabs.tabAllSearch + OreDictionary)
 * - Worldgen & Ore Veins (GregTech 5 config/GregTech/WorldGeneration.cfg, CoFH World, vanilla 1.7.10)
 * - MineTweaker3 scripts/*.zs & loot/drop scripts
 * - Sandboxed modpack script/config reader
 */
public final class Modpack1710Inspector {
    private Modpack1710Inspector() {
    }

    @SuppressWarnings("unchecked")
    public static String searchItems(String query, int limit) {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        int cap = Math.max(1, Math.min(limit <= 0 ? 20 : limit, 40));
        Set<String> matches = new LinkedHashSet<String>();

        if (!q.isEmpty()) {
            try {
                for (String oreName : OreDictionary.getOreNames()) {
                    if (matches.size() >= cap) break;
                    if (!oreName.toLowerCase(Locale.ROOT).contains(q)) continue;
                    List<ItemStack> ores = OreDictionary.getOres(oreName);
                    for (int i = 0; i < Math.min(2, ores.size()) && matches.size() < cap; i++) {
                        ItemStack s = ores.get(i);
                        if (GregTech5MetaItemSupport.isEmpty(s)) continue;
                        ItemStack concrete = s.copy();
                        concrete.stackSize = 1;
                        if (concrete.getItemDamage() == OreDictionary.WILDCARD_VALUE) {
                            concrete.setItemDamage(0);
                        }
                        String key = GregTech5MetaItemSupport.itemKey(concrete);
                        matches.add(" - " + concrete.getDisplayName() + " (" + key + ") [OreDict: " + oreName + "]");
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        for (Object obj : GameData.getItemRegistry()) {
            if (matches.size() >= cap) break;
            if (!(obj instanceof Item)) continue;
            Item item = (Item) obj;
            String reg = GregTech5MetaItemSupport.registryNameOf(item);
            if (reg.isEmpty()) continue;
            try {
                if (item.getHasSubtypes()) {
                    List<ItemStack> subs = new ArrayList<ItemStack>();
                    item.getSubItems(item, CreativeTabs.tabAllSearch, subs);
                    int scanned = 0;
                    for (ItemStack sub : subs) {
                        if (matches.size() >= cap || ++scanned > 400) break;
                        if (GregTech5MetaItemSupport.isEmpty(sub)) continue;
                        String key = GregTech5MetaItemSupport.itemKey(sub);
                        String dn = sub.getDisplayName();
                        if (q.isEmpty() || key.toLowerCase(Locale.ROOT).contains(q)
                                || dn.toLowerCase(Locale.ROOT).contains(q)) {
                            matches.add(" - " + dn + " (" + key + ")");
                        }
                    }
                } else {
                    ItemStack stack = new ItemStack(item);
                    String dn = stack.getDisplayName();
                    if (q.isEmpty() || reg.toLowerCase(Locale.ROOT).contains(q)
                            || dn.toLowerCase(Locale.ROOT).contains(q)) {
                        matches.add(" - " + dn + " (" + reg + ")");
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
            // 1. GregTech 5 / GTNH WorldGeneration.cfg
            Path gtCfg = gameDir.resolve("config").resolve("GregTech").resolve("WorldGeneration.cfg");
            if (Files.isRegularFile(gtCfg)) {
                try {
                    List<String> lines = Files.readAllLines(gtCfg, StandardCharsets.UTF_8);
                    for (int i = 0; i < lines.size() && hits.size() < cap; i++) {
                        String line = lines.get(i).trim();
                        if (line.isEmpty() || line.startsWith("#")) continue;
                        if (q.isEmpty() ? line.endsWith("{") : line.toLowerCase(Locale.ROOT).contains(q)) {
                            hits.add("• [GT5 WorldGen] L" + (i + 1) + ": " + line);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            // 2. CoFH World: config/cofh/world/*.json
            scanJsonDir(gameDir.resolve("config").resolve("cofh").resolve("world"), "CoFH World", q, cap, hits);
        }

        String[][] vanillaOres = {
                {"coal", "Coal Ore: Y 0-128 (Overworld)"},
                {"iron", "Iron Ore: Y 0-63 (Overworld)"},
                {"gold", "Gold Ore: Y 0-31 (Overworld)"},
                {"redstone", "Redstone Ore: Y 0-15 (Overworld)"},
                {"lapis", "Lapis Lazuli Ore: Y 0-30, peaks at Y 14-16 (Overworld)"},
                {"diamond", "Diamond Ore: Y 1-15, best at Y 11-12 (Overworld)"},
                {"emerald", "Emerald Ore: Y 4-31 (Extreme Hills only)"},
                {"quartz", "Nether Quartz Ore: Y 10-117 (Nether)"}
        };
        for (String[] row : vanillaOres) {
            if (hits.size() >= cap) break;
            if (q.isEmpty() || row[0].contains(q) || row[1].toLowerCase(Locale.ROOT).contains(q)) {
                hits.add("• [Vanilla 1.7.10] " + row[1]);
            }
        }

        if (hits.isEmpty()) {
            return "No 1.7.10 worldgen/vein definitions matching '" + query + "' found.";
        }
        StringBuilder sb = new StringBuilder("1.7.10 Worldgen & Ore Veins (").append(hits.size()).append("):\n");
        for (String h : hits) sb.append(h).append("\n");
        return sb.toString().trim();
    }

    public static String inspectLootTables(Path gameDir, String query, int limit) {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        int cap = Math.max(1, Math.min(limit <= 0 ? 15 : limit, 30));
        List<String> hits = new ArrayList<String>();

        if (gameDir != null) {
            Path[] dirs = {
                    gameDir.resolve("scripts"),
                    gameDir.resolve("config").resolve("CustomChestLoot"),
                    gameDir.resolve("config").resolve("MobProperties")
            };
            for (Path dir : dirs) {
                if (!Files.isDirectory(dir) || hits.size() >= cap) continue;
                try (Stream<Path> walk = Files.walk(dir, 5)) {
                    List<Path> files = walk.filter(Files::isRegularFile)
                            .collect(Collectors.<Path>toList());
                    for (Path f : files) {
                        if (hits.size() >= cap) break;
                        String content = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
                        String low = content.toLowerCase(Locale.ROOT);
                        if (!low.contains("loot") && !low.contains("drop") && !low.contains("chest")) continue;
                        if (!q.isEmpty() && !low.contains(q)) continue;
                        hits.add("• [1.7.10 Loot] " + gameDir.relativize(f).toString().replace('\\', '/'));
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        if (hits.isEmpty()) {
            return "No 1.7.10 custom loot/drop scripts matching '" + query + "' found.";
        }
        StringBuilder sb = new StringBuilder("1.7.10 Loot & Drops (").append(hits.size()).append("):\n");
        for (String h : hits) sb.append(h).append("\n");
        return sb.toString().trim();
    }

    public static String readModpackScript(Path gameDir, String relativePath, int startLine, int maxLines) {
        if (gameDir == null || relativePath == null || relativePath.trim().isEmpty()) {
            return "Error: relative_path required (e.g. 'scripts/gregtech.zs').";
        }
        String cleaned = relativePath.trim().replace('\\', '/');
        while (cleaned.startsWith("/")) cleaned = cleaned.substring(1);
        if (cleaned.contains("..") || cleaned.contains(":")) {
            return "Blocked: path traversal is not allowed.";
        }
        String lower = cleaned.toLowerCase(Locale.ROOT);
        boolean allowed = lower.startsWith("scripts/") || lower.startsWith("config/gregtech/")
                || lower.startsWith("config/cofh/world/");
        if (!allowed) {
            return "Blocked: only scripts/, config/GregTech/, and config/cofh/world/ can be read.";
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
