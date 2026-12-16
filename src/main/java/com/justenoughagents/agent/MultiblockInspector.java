package com.justenoughagents.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Inspects modded & KubeJS custom multiblocks:
 * 1. Live GregTech CEu Modern (gtceu) MultiblockMachineDefinition registry (includes built-in + KubeJS GTCEu multiblocks!)
 * 2. Live Patchouli MultiblockRegistry (Botania, Ars, Blood Magic, custom pack books)
 * 3. KubeJS startup_scripts & server_scripts custom multiblock definitions (FactoryBlockPattern, aisle, CustomMachinery, etc.)
 * 4. JSON multiblock definitions in kubejs/data, config/custommachinery, config/masterful_machinery, config/modular_machinery, openloader, global_packs
 */
public final class MultiblockInspector {
    private static final int MAX_RESULTS = 12;

    private MultiblockInspector() {
    }

    public static String inspectMultiblocks(Path gameDir, String query, int limit) {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        int max = Math.max(1, Math.min(limit <= 0 ? 6 : limit, MAX_RESULTS));

        StringBuilder sb = new StringBuilder();
        int totalFound = 0;

        // 1. Live GregTech CEu Modern multiblocks (covers built-in AND KubeJS GTCEu multiblocks!)
        if (isModLoadedSafe("gtceu")) {
            List<String> gtHits = inspectGtceuMultiblocks(q, max);
            if (!gtHits.isEmpty()) {
                sb.append("=== GregTech CEu Multiblocks (").append(gtHits.size()).append(") ===\n");
                for (String s : gtHits) sb.append(s).append("\n");
                totalFound += gtHits.size();
            }
        }

        // 2. Live Patchouli multiblocks
        if (isModLoadedSafe("patchouli") && totalFound < max) {
            List<String> patchHits = inspectPatchouliMultiblocks(q, max - totalFound);
            if (!patchHits.isEmpty()) {
                sb.append("=== Patchouli Multiblocks (").append(patchHits.size()).append(") ===\n");
                for (String s : patchHits) sb.append(s).append("\n");
                totalFound += patchHits.size();
            }
        }

        // 3. KubeJS custom multiblock scripts (startup_scripts + server_scripts)
        if (gameDir != null) {
            List<String> scriptHits = scanKubeJsMultiblockScripts(gameDir, q, Math.max(4, max));
            if (!scriptHits.isEmpty()) {
                sb.append("=== KubeJS Custom Multiblock Scripts (").append(scriptHits.size()).append(") ===\n");
                for (String s : scriptHits) sb.append(s).append("\n");
                totalFound += scriptHits.size();
            }

            // 4. JSON multiblock definitions (Custom Machinery, Masterful/Modular Machinery, Patchouli book JSONs, KubeJS data)
            List<String> jsonHits = scanMultiblockJsonFiles(gameDir, q, Math.max(4, max));
            if (!jsonHits.isEmpty()) {
                sb.append("=== Modpack / Datapack Multiblock JSONs (").append(jsonHits.size()).append(") ===\n");
                for (String s : jsonHits) sb.append(s).append("\n");
                totalFound += jsonHits.size();
            }
        }

        if (totalFound == 0) {
            return q.isEmpty()
                    ? "No multiblocks found in live registries (GTCEu/Patchouli) or KubeJS/modpack folders."
                    : "No multiblocks found matching '" + query.trim() + "'. Try a broader keyword (e.g. 'blast_furnace', 'distillation', 'altar', 'turbine', or leave blank to list available multiblocks).";
        }
        return sb.toString().trim();
    }

    /**
     * Fast client-safe heuristic + live GTCEu registry check to detect whether a looked-at block
     * is a multiblock controller / core (e.g. GTCEu multiblocks, KubeJS GTCEu/CustomMachinery controllers,
     * Mekanism/Create/Immersive Engineering/Botania/Tinkers multiblock cores).
     */
    public static boolean isLikelyMultiblockCore(TargetInspector.TargetInfo target) {
        if (target == null || target.isEntity() || target.registryId() == null) {
            return false;
        }
        String id = target.registryId().toLowerCase(Locale.ROOT);
        String name = target.displayName() != null ? target.displayName().toLowerCase(Locale.ROOT) : "";

        // 1. Exact check against live GregTech CEu Modern MultiblockMachineDefinition registry (includes KubeJS GTCEu!)
        if (isModLoadedSafe("gtceu") && isGtceuMultiblockId(id)) {
            return true;
        }

        // 2. Common multiblock controller / core patterns across modded Minecraft & KubeJS
        String[] coreTokens = {
                "controller", "multiblock", "blast_furnace", "distillation_tower", "pyrolyse",
                "coke_oven", "smeltery", "foundry", "fission_reactor", "fusion_reactor",
                "turbine_controller", "reactor_core", "reactor_controller", "evaporation_controller",
                "induction_casing", "runic_altar", "terrestrial_agglomeration", "alfheim_portal",
                "custom_machine", "modular_machinery", "masterful", "arc_furnace", "excavator",
                "crusher_core", "diesel_generator", "squeezer", "fermenter", "refinery",
                "boiler_controller", "draconic_reactor", "matrix_controller", "beacon"
        };
        for (String tok : coreTokens) {
            if (id.contains(tok) || name.contains(tok)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isGtceuMultiblockId(String registryId) {
        try {
            Class<?> registriesClass = Class.forName("com.gregtechceu.gtceu.api.registry.GTRegistries");
            Field machinesField = registriesClass.getField("MACHINES");
            Object machinesReg = machinesField.get(null);
            Method valuesMethod = machinesReg.getClass().getMethod("values");
            Iterable<?> values = (Iterable<?>) valuesMethod.invoke(machinesReg);
            Class<?> multiDefClass = Class.forName("com.gregtechceu.gtceu.api.machine.MultiblockMachineDefinition");
            for (Object def : values) {
                if (!multiDefClass.isInstance(def)) continue;
                Object idObj = invokeNoArg(def, "getId");
                if (idObj != null && idObj.toString().equalsIgnoreCase(registryId)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean isModLoadedSafe(String modId) {
        try {
            return ModList.get() != null && ModList.get().isLoaded(modId);
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ---- 1. GregTech CEu Modern reflection adapter ----

    private static List<String> inspectGtceuMultiblocks(String q, int max) {
        List<String> out = new ArrayList<>();
        try {
            Class<?> registriesClass = Class.forName("com.gregtechceu.gtceu.api.registry.GTRegistries");
            Field machinesField = registriesClass.getField("MACHINES");
            Object machinesReg = machinesField.get(null);
            Method valuesMethod = machinesReg.getClass().getMethod("values");
            Iterable<?> values = (Iterable<?>) valuesMethod.invoke(machinesReg);

            Class<?> multiDefClass = Class.forName("com.gregtechceu.gtceu.api.machine.MultiblockMachineDefinition");

            for (Object def : values) {
                if (out.size() >= max) break;
                if (!multiDefClass.isInstance(def)) continue;

                Object idObj = invokeNoArg(def, "getId");
                String id = idObj != null ? idObj.toString() : def.toString();
                if (!q.isEmpty() && !id.toLowerCase(Locale.ROOT).contains(q)) {
                    continue;
                }

                StringBuilder entry = new StringBuilder();
                entry.append("• ").append(id).append(" [GTCEu Multiblock]\n");

                Object recipeTypes = invokeNoArg(def, "getRecipeTypes");
                if (recipeTypes instanceof Object[] arr && arr.length > 0) {
                    List<String> rtNames = new ArrayList<>();
                    for (Object rt : arr) {
                        if (rt != null) rtNames.add(rt.toString());
                    }
                    entry.append("  Recipe Types: ").append(String.join(", ", rtNames)).append("\n");
                }

                // Extract shape & block counts from getMatchingShapes() -> MultiblockShapeInfo.getBlocks() (BlockInfo[][][])
                Object shapesObj = invokeNoArg(def, "getMatchingShapes");
                if (shapesObj instanceof List<?> shapes && !shapes.isEmpty()) {
                    Object firstShape = shapes.get(0);
                    Object blocksObj = invokeNoArg(firstShape, "getBlocks");
                    if (blocksObj instanceof Object[][][] grid) {
                        summarizeBlockInfoGrid(grid, entry);
                    }
                }
                out.add(entry.toString());
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void summarizeBlockInfoGrid(Object[][][] grid, StringBuilder out) {
        int dimX = grid.length;
        int dimY = dimX > 0 && grid[0] != null ? grid[0].length : 0;
        int dimZ = dimY > 0 && grid[0][0] != null ? grid[0][0].length : 0;
        out.append("  Dimensions (X×Y×Z): ").append(dimX).append("×").append(dimY).append("×").append(dimZ).append("\n");

        Map<String, Integer> blockCounts = new LinkedHashMap<>();
        for (Object[][] slice : grid) {
            if (slice == null) continue;
            for (Object[] row : slice) {
                if (row == null) continue;
                for (Object cell : row) {
                    if (cell == null) continue;
                    Object stateObj = invokeNoArg(cell, "getBlockState");
                    if (stateObj instanceof BlockState state && !state.isAir()) {
                        var key = ForgeRegistries.BLOCKS.getKey(state.getBlock());
                        String bId = key != null ? key.toString() : state.getBlock().toString();
                        blockCounts.merge(bId, 1, Integer::sum);
                    }
                }
            }
        }
        if (!blockCounts.isEmpty()) {
            out.append("  Required Blocks (default shape):\n");
            int shown = 0;
            for (Map.Entry<String, Integer> e : blockCounts.entrySet()) {
                if (shown >= 14) {
                    out.append("    - ... (+").append(blockCounts.size() - shown).append(" more block types)\n");
                    break;
                }
                out.append("    - ").append(e.getValue()).append("x ").append(e.getKey()).append("\n");
                shown++;
            }
        }
    }

    // ---- 2. Patchouli reflection adapter ----

    private static List<String> inspectPatchouliMultiblocks(String q, int max) {
        List<String> out = new ArrayList<>();
        try {
            Class<?> regClass = Class.forName("vazkii.patchouli.common.multiblock.MultiblockRegistry");
            Field mapField = regClass.getDeclaredField("MULTIBLOCKS");
            mapField.setAccessible(true);
            Object mapObj = mapField.get(null);
            if (!(mapObj instanceof Map<?, ?> map)) return out;

            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (out.size() >= max) break;
                String id = String.valueOf(entry.getKey());
                if (!q.isEmpty() && !id.toLowerCase(Locale.ROOT).contains(q)) {
                    continue;
                }
                Object mb = entry.getValue();
                StringBuilder sb = new StringBuilder();
                sb.append("• ").append(id).append(" [Patchouli Multiblock]\n");
                Object sizeObj = invokeNoArg(mb, "getSize");
                if (sizeObj != null) {
                    sb.append("  Size: ").append(sizeObj).append("\n");
                }
                out.add(sb.toString());
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    // ---- 3. KubeJS Custom Multiblock Script Scanner ----

    public static List<String> scanKubeJsMultiblockScripts(Path gameDir, String q, int max) {
        List<String> out = new ArrayList<>();
        List<Path> scriptDirs = List.of(
                gameDir.resolve("kubejs").resolve("startup_scripts"),
                gameDir.resolve("kubejs").resolve("server_scripts")
        );

        for (Path dir : scriptDirs) {
            if (!Files.isDirectory(dir) || out.size() >= max) continue;
            try (Stream<Path> walk = Files.walk(dir, 6)) {
                List<Path> files = walk
                        .filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().endsWith(".js"))
                        .toList();
                for (Path file : files) {
                    if (out.size() >= max) break;
                    try {
                        String content = Files.readString(file, StandardCharsets.UTF_8);
                        String lower = content.toLowerCase(Locale.ROOT);
                        boolean isMultiblockScript = lower.contains("factoryblockpattern")
                                || lower.contains(".aisle(")
                                || lower.contains("multiblock")
                                || lower.contains("custommachinery")
                                || lower.contains("patchouliapi")
                                || lower.contains("modular_machinery");
                        if (!isMultiblockScript) continue;
                        if (!q.isEmpty() && !lower.contains(q) && !file.getFileName().toString().toLowerCase(Locale.ROOT).contains(q)) {
                            continue;
                        }

                        String rel = gameDir.relativize(file).toString().replace('\\', '/');
                        out.add(extractKubeJsMultiblockExcerpt(rel, content, q));
                    } catch (Exception ignored) {
                    }
                }
            } catch (IOException ignored) {
            }
        }
        return out;
    }

    private static String extractKubeJsMultiblockExcerpt(String relPath, String content, String q) {
        StringBuilder sb = new StringBuilder();
        sb.append("• ").append(relPath).append("\n");
        String[] lines = content.split("\\r?\\n");

        // Find first line matching query (or first multiblock keyword) and print a useful 28-line window
        int anchor = 0;
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i].toLowerCase(Locale.ROOT);
            if (!q.isEmpty() && l.contains(q)) {
                anchor = Math.max(0, i - 2);
                break;
            }
            if (q.isEmpty() && (l.contains("factoryblockpattern") || l.contains(".aisle(") || l.contains("multiblock"))) {
                anchor = Math.max(0, i - 3);
                break;
            }
        }
        int end = Math.min(lines.length, anchor + 28);
        for (int i = anchor; i < end; i++) {
            sb.append("  L").append(i + 1).append(": ").append(lines[i]).append("\n");
        }
        if (end < lines.length) {
            sb.append("  ... (use `read_modpack_script` on '").append(relPath).append("' for full file)\n");
        }
        return sb.toString();
    }

    // ---- 4. JSON Multiblock Definitions (Custom Machinery / Masterful / Modular / Patchouli / KubeJS data) ----

    public static List<String> scanMultiblockJsonFiles(Path gameDir, String q, int max) {
        List<String> out = new ArrayList<>();
        List<Path> roots = List.of(
                gameDir.resolve("kubejs").resolve("data"),
                gameDir.resolve("kubejs").resolve("assets"),
                gameDir.resolve("config").resolve("custommachinery"),
                gameDir.resolve("config").resolve("masterful_machinery"),
                gameDir.resolve("config").resolve("modular_machinery"),
                gameDir.resolve("config").resolve("openloader").resolve("data"),
                gameDir.resolve("global_packs").resolve("required_data")
        );

        for (Path root : roots) {
            if (!Files.isDirectory(root) || out.size() >= max) continue;
            try (Stream<Path> walk = Files.walk(root, 8)) {
                List<Path> jsonFiles = walk
                        .filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().endsWith(".json"))
                        .filter(p -> {
                            String norm = p.toString().replace('\\', '/').toLowerCase(Locale.ROOT);
                            return norm.contains("multiblock")
                                    || norm.contains("machines/")
                                    || norm.contains("structures/")
                                    || norm.contains("patchouli_books/");
                        })
                        .toList();
                for (Path file : jsonFiles) {
                    if (out.size() >= max) break;
                    try {
                        String raw = Files.readString(file, StandardCharsets.UTF_8);
                        String lower = raw.toLowerCase(Locale.ROOT);
                        if (!lower.contains("pattern") && !lower.contains("multiblock") && !lower.contains("structure")) {
                            continue;
                        }
                        String rel = gameDir.relativize(file).toString().replace('\\', '/');
                        if (!q.isEmpty() && !lower.contains(q) && !rel.toLowerCase(Locale.ROOT).contains(q)) {
                            continue;
                        }
                        JsonElement el = JsonParser.parseString(raw);
                        if (el.isJsonObject()) {
                            out.add(summarizeMultiblockJson(rel, el.getAsJsonObject()));
                        }
                    } catch (Exception ignored) {
                    }
                }
            } catch (IOException ignored) {
            }
        }
        return out;
    }

    /**
     * Pure-JSON multiblock summarizer supporting Patchouli multiblock JSONs,
     * Custom Machinery / Masterful Machinery / Modular Machinery patterns & key legends.
     */
    public static String summarizeMultiblockJson(String idOrPath, JsonObject root) {
        StringBuilder sb = new StringBuilder();
        String name = root.has("name") && root.get("name").isJsonPrimitive()
                ? root.get("name").getAsString()
                : idOrPath;
        sb.append("• ").append(name);
        if (!name.equals(idOrPath)) {
            sb.append(" (").append(idOrPath).append(")");
        }
        sb.append("\n");

        // Unwrap Patchouli page or nested "multiblock" / "structure" object if present
        JsonObject target = root;
        if (root.has("multiblock") && root.get("multiblock").isJsonObject()) {
            target = root.getAsJsonObject("multiblock");
        } else if (root.has("structure") && root.get("structure").isJsonObject()) {
            target = root.getAsJsonObject("structure");
        } else if (root.has("pages") && root.get("pages").isJsonArray()) {
            for (JsonElement p : root.getAsJsonArray("pages")) {
                if (p.isJsonObject() && p.getAsJsonObject().has("multiblock") && p.getAsJsonObject().get("multiblock").isJsonObject()) {
                    target = p.getAsJsonObject().getAsJsonObject("multiblock");
                    break;
                }
            }
        }

        // Extract legend ("mapping" in Patchouli, "keys" or "key" in Custom/Masterful Machinery)
        JsonObject legend = null;
        if (target.has("mapping") && target.get("mapping").isJsonObject()) {
            legend = target.getAsJsonObject("mapping");
        } else if (target.has("keys") && target.get("keys").isJsonObject()) {
            legend = target.getAsJsonObject("keys");
        } else if (target.has("key") && target.get("key").isJsonObject()) {
            legend = target.getAsJsonObject("key");
        }

        Map<Character, String> keyMap = new LinkedHashMap<>();
        if (legend != null) {
            sb.append("  Key Legend:\n");
            for (Map.Entry<String, JsonElement> e : legend.entrySet()) {
                String val = e.getValue().isJsonPrimitive() ? e.getValue().getAsString() : e.getValue().toString();
                if (!e.getKey().isEmpty()) {
                    keyMap.put(e.getKey().charAt(0), val);
                }
                sb.append("    '").append(e.getKey()).append("' = ").append(val).append("\n");
            }
        }

        // Extract pattern layers (2D array of strings: layers -> rows)
        JsonArray pattern = target.has("pattern") && target.get("pattern").isJsonArray()
                ? target.getAsJsonArray("pattern") : null;
        if (pattern != null && !pattern.isEmpty()) {
            Map<String, Integer> counts = new LinkedHashMap<>();
            sb.append("  Pattern Layers (").append(pattern.size()).append("):\n");
            int maxLayers = Math.min(pattern.size(), 8);
            for (int l = 0; l < pattern.size(); l++) {
                JsonElement layerEl = pattern.get(l);
                if (!layerEl.isJsonArray()) continue;
                JsonArray rows = layerEl.getAsJsonArray();
                if (l < maxLayers) {
                    sb.append("    Layer ").append(l + 1).append(": ");
                }
                List<String> rowStrings = new ArrayList<>();
                for (JsonElement rEl : rows) {
                    if (!rEl.isJsonPrimitive()) continue;
                    String row = rEl.getAsString();
                    rowStrings.add(row);
                    for (int c = 0; c < row.length(); c++) {
                        char ch = row.charAt(c);
                        if (ch == ' ' || ch == '_') continue;
                        String blockName = keyMap.getOrDefault(ch, "'" + ch + "'");
                        counts.merge(blockName, 1, Integer::sum);
                    }
                }
                if (l < maxLayers) {
                    sb.append(String.join(" | ", rowStrings)).append("\n");
                }
            }
            if (pattern.size() > maxLayers) {
                sb.append("    ... (+").append(pattern.size() - maxLayers).append(" more layers)\n");
            }
            if (!counts.isEmpty()) {
                sb.append("  Block Totals: ");
                List<String> parts = new ArrayList<>();
                for (Map.Entry<String, Integer> e : counts.entrySet()) {
                    parts.add(e.getValue() + "x " + e.getKey());
                }
                sb.append(String.join(", ", parts)).append("\n");
            }
        }
        return sb.toString();
    }

    private static Object invokeNoArg(Object target, String methodName) {
        if (target == null) return null;
        try {
            Method m = target.getClass().getMethod(methodName);
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
