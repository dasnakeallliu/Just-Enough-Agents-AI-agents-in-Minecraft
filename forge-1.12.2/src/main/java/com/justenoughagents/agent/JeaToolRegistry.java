package com.justenoughagents.agent;

import com.google.gson.JsonObject;
import com.justenoughagents.api.JeaAddonTool;
import com.justenoughagents.api.JeaApi;
import com.justenoughagents.compat.GregTechMetaItemSupport;
import com.justenoughagents.config.JeaApiKeyStore;
import com.justenoughagents.config.JeaConfig;
import com.justenoughagents.crafting.CraftingTreeResult;
import com.justenoughagents.crafting.CraftingTreeSolver;
import com.justenoughagents.crafting.Minecraft112RecipeSource;
import com.justenoughagents.graph.GraphModel;
import com.justenoughagents.llm.LlmModels;
import com.justenoughagents.network.ClientSessionState;
import com.justenoughagents.network.JeaNetwork;
import com.justenoughagents.safety.ActionExecutionMode;
import com.justenoughagents.safety.ActionExecutor;
import com.justenoughagents.safety.FairPlayGuard;
import com.justenoughagents.safety.PendingActionManager;
import com.justenoughagents.safety.ScriptSafetyClassifier;
import com.justenoughagents.storage.StorageAggregator;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.oredict.OreDictionary;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Built-in + Addon AI Agent tools for Minecraft 1.12.2 Forge (pure Java 8).
 */
public final class JeaToolRegistry {
    private JeaToolRegistry() {
    }

    public static List<AgentTool> buildDefaultTools(
            final Supplier<TargetInspector.TargetInfo> targetSupplier,
            final Supplier<EntityPlayer> playerSupplier,
            final int storageScanRadius,
            final int maxCommandBatch
    ) {
        return buildDefaultTools(targetSupplier, playerSupplier, null, storageScanRadius, maxCommandBatch);
    }

    public static List<AgentTool> buildDefaultTools(
            final Supplier<TargetInspector.TargetInfo> targetSupplier,
            final Supplier<EntityPlayer> playerSupplier,
            final Supplier<java.nio.file.Path> worldDirSupplier,
            final int storageScanRadius,
            final int maxCommandBatch
    ) {
        List<AgentTool> tools = new ArrayList<AgentTool>();

        // 1. Inspect looked-at target
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("inspect_target",
                        "Inspects the block or entity the player is currently looking at (ID, mod, OreDict, TileEntity/Entity NBT).",
                        Collections.<LlmModels.ToolParameter>emptyList());
            }
            @Override
            public String execute(JsonObject args) {
                TargetInspector.TargetInfo t = targetSupplier != null ? targetSupplier.get() : null;
                return t == null ? "Player is not looking at any block or entity." : t.toPromptContext();
            }
        });

        // 2. Player status
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("get_player_status",
                        "Returns the player's coordinates, dimension, biome, health, food, game mode, and held item.",
                        Collections.<LlmModels.ToolParameter>emptyList());
            }
            @Override
            public String execute(JsonObject args) {
                EntityPlayer p = playerSupplier != null ? playerSupplier.get() : null;
                if (p == null) return "Player unavailable.";
                BlockPos pos = p.getPosition();
                String biome = p.world.getBiome(pos).getBiomeName();
                ItemStack held = p.getHeldItemMainhand();
                return String.format(Locale.ROOT,
                        "Player: %s | Pos: [%d, %d, %d] | Dim: %d | Biome: %s | HP: %.1f/%.1f | Food: %d | Held: %s",
                        p.getName(), pos.getX(), pos.getY(), pos.getZ(), p.dimension, biome,
                        p.getHealth(), p.getMaxHealth(), p.getFoodStats().getFoodLevel(),
                        held.isEmpty() ? "Empty" : held.getDisplayName() + " x" + held.getCount());
            }
        });

        // 3. Scan nearby entities (FairPlayGuard enforced!)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("scan_nearby_entities",
                        "Scans nearby living entities within radius (respects Survival/non-OP line-of-sight rules).",
                        Collections.singletonList(new LlmModels.ToolParameter("radius", "integer", "Radius in blocks (default 24, max 48)", false)));
            }
            @Override
            public String execute(JsonObject args) {
                EntityPlayer p = playerSupplier != null ? playerSupplier.get() : null;
                if (p == null) return "Player unavailable.";
                int r = args.has("radius") ? Math.min(48, Math.max(4, args.get("radius").getAsInt())) : 24;
                boolean priv = FairPlayGuard.hasPrivilegedWorldVision(p);
                AxisAlignedBB box = p.getEntityBoundingBox().grow(r);
                List<Entity> list = p.world.getEntitiesWithinAABBExcludingEntity(p, box);
                StringBuilder sb = new StringBuilder();
                int count = 0;
                for (Entity e : list) {
                    if (!e.isEntityAlive()) continue;
                    if (!priv && !FairPlayGuard.canPlayerSeeEntity(p, e)) continue;
                    sb.append(" - ").append(e.getDisplayName().getUnformattedText())
                            .append(" at [").append((int) e.posX).append(", ").append((int) e.posY).append(", ").append((int) e.posZ).append("]\n");
                    if (++count >= 25) break;
                }
                return count == 0 ? "No visible entities found within " + r + " blocks." : sb.toString().trim();
            }
        });

        // 4. Scan nearby blocks (FairPlayGuard enforced!)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("scan_nearby_blocks",
                        "Scans nearby blocks matching a keyword within radius (respects Survival/non-OP line-of-sight anti-X-Ray).",
                        Arrays.asList(
                                new LlmModels.ToolParameter("keyword", "string", "Block ID substring (e.g. 'chest', 'furnace', 'casing')", true),
                                new LlmModels.ToolParameter("radius", "integer", "Radius (default 12, max 20)", false)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                EntityPlayer p = playerSupplier != null ? playerSupplier.get() : null;
                if (p == null) return "Player unavailable.";
                String kw = args.has("keyword") ? args.get("keyword").getAsString().trim().toLowerCase(Locale.ROOT) : "";
                int r = args.has("radius") ? Math.min(20, Math.max(2, args.get("radius").getAsInt())) : 12;
                boolean priv = FairPlayGuard.hasPrivilegedWorldVision(p);
                BlockPos o = p.getPosition();
                StringBuilder sb = new StringBuilder();
                int found = 0;
                for (int dx = -r; dx <= r && found < 25; dx++) {
                    for (int dy = -6; dy <= 6 && found < 25; dy++) {
                        for (int dz = -r; dz <= r && found < 25; dz++) {
                            BlockPos pos = o.add(dx, dy, dz);
                            IBlockState st = p.world.getBlockState(pos);
                            ResourceLocation key = st.getBlock().getRegistryName();
                            if (key == null) continue;
                            String id = key.toString();
                            if (!kw.isEmpty() && !id.toLowerCase(Locale.ROOT).contains(kw)) continue;
                            if (!priv && !FairPlayGuard.canPlayerSeeBlock(p, pos)) continue;
                            sb.append(" - ").append(id).append(" at [").append(pos.getX()).append(", ").append(pos.getY()).append(", ").append(pos.getZ()).append("]\n");
                            found++;
                        }
                    }
                }
                return found == 0 ? "No visible blocks matching '" + kw + "' found." : sb.toString().trim();
            }
        });

        // 5. List installed mods
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("list_installed_mods",
                        "Lists installed Minecraft 1.12.2 Forge mods.",
                        Collections.singletonList(new LlmModels.ToolParameter("filter", "string", "Optional keyword filter", false)));
            }
            @Override
            public String execute(JsonObject args) {
                String filter = args.has("filter") ? args.get("filter").getAsString().trim().toLowerCase(Locale.ROOT) : "";
                StringBuilder sb = new StringBuilder();
                int count = 0;
                for (ModContainer m : Loader.instance().getActiveModList()) {
                    if (!filter.isEmpty() && !m.getModId().toLowerCase(Locale.ROOT).contains(filter)
                            && !m.getName().toLowerCase(Locale.ROOT).contains(filter)) continue;
                    sb.append(" - ").append(m.getName()).append(" (").append(m.getModId()).append(" ").append(m.getVersion()).append(")\n");
                    if (++count >= 50) break;
                }
                return count == 0 ? "No matching mods." : sb.toString().trim();
            }
        });

        // 6. Inspect 1.12.2 recipes
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("inspect_recipes",
                        "Reads live Minecraft 1.12.2 Forge recipes & furnace smelting (outputs and reverse uses).",
                        Arrays.asList(
                                new LlmModels.ToolParameter("item_id", "string", "Item registry ID e.g. 'minecraft:piston'", true),
                                new LlmModels.ToolParameter("mode", "string", "'output', 'uses', or 'both'", false),
                                new LlmModels.ToolParameter("limit", "integer", "Max results (default 10)", false)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                String id = args != null && args.has("item_id") && !args.get("item_id").isJsonNull()
                        ? args.get("item_id").getAsString().trim() : "";
                if (id.isEmpty()) return "Error: item_id required.";
                if (!id.contains(":") && !id.contains("@") && !id.contains("{") && !OreDictionary.doesOreNameExist(id)) {
                    id = "minecraft:" + id;
                }
                id = GregTechMetaItemSupport.normalizeQueryToItemKey(id);
                String mode = args != null && args.has("mode") && !args.get("mode").isJsonNull()
                        ? args.get("mode").getAsString().trim().toLowerCase(Locale.ROOT) : "both";
                int limit = args != null && args.has("limit") && !args.get("limit").isJsonNull()
                        ? args.get("limit").getAsInt() : 10;
                return Minecraft112RecipeSource.getCached().describeRecipes(id, mode, limit);
            }
        });

        // 7. Calculate Crafting Tree (GregTech-safe!)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("calculate_crafting_tree",
                        "Computes a full crafting tree and missing raw materials subtracting Player Inventory, Modded Storage, and Nearby Chests (ignoring Lootr). Supports GregTech/addon @meta and {nbt} keys.",
                        Arrays.asList(
                                new LlmModels.ToolParameter("item_id", "string", "Target item ID e.g. 'minecraft:piston' or 'gregtech:meta_item_1@461{Configuration=2}'", true),
                                new LlmModels.ToolParameter("quantity", "integer", "Quantity (default 1)", false)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                String id = args != null && args.has("item_id") && !args.get("item_id").isJsonNull()
                        ? args.get("item_id").getAsString().trim() : "";
                if (id.isEmpty()) return "Error: item_id required.";
                if (!id.contains(":") && !id.contains("@") && !id.contains("{") && !OreDictionary.doesOreNameExist(id)) {
                    id = "minecraft:" + id;
                }
                id = GregTechMetaItemSupport.normalizeQueryToItemKey(id);
                long qty = args != null && args.has("quantity") && !args.get("quantity").isJsonNull()
                        ? Math.max(1L, args.get("quantity").getAsLong()) : 1L;
                StorageAggregator.StorageSnapshot snap = StorageAggregator.collect(playerSupplier.get(), storageScanRadius);
                CraftingTreeSolver solver = new CraftingTreeSolver(Minecraft112RecipeSource.getCached());
                CraftingTreeResult res = solver.solve(id, qty, snap.totals(), snap.byItemAndSource());
                return res.toAsciiSummary();
            }
        });

        // 8. Check storage (targeted filter)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("check_storage",
                        "Checks available item counts across Player Inventory, Modded Storage, and Nearby Chests (ignoring Lootr).",
                        Collections.singletonList(new LlmModels.ToolParameter("filter", "string", "Optional item filter", false)));
            }
            @Override
            public String execute(JsonObject args) {
                String filter = args.has("filter") ? args.get("filter").getAsString().trim().toLowerCase(Locale.ROOT) : "";
                StorageAggregator.StorageSnapshot snap = StorageAggregator.collect(playerSupplier.get(), storageScanRadius);
                StringBuilder sb = new StringBuilder("Sources: ").append(snap.activeSources()).append("\n");
                int c = 0;
                for (java.util.Map.Entry<String, Long> e : snap.totals().entrySet()) {
                    if (!filter.isEmpty() && !e.getKey().toLowerCase(Locale.ROOT).contains(filter)) continue;
                    sb.append(" - ").append(e.getKey()).append(": ").append(e.getValue()).append("\n");
                    if (++c >= 40) break;
                }
                return c == 0 ? sb + "No matching items." : sb.toString().trim();
            }
        });

        // 8b. Stock Summary (bounded overview: Player Inventory, Modded Storage AE2/RS > Nearby Chests, ignoring Lootr)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("stock_summary",
                        "Summarizes top items across Player Inventory, Modded Storage (AE2/RS > chests), and Nearby Chests (ignoring Lootr) with a strict upper limit (default 30, hard max 60).",
                        Arrays.asList(
                                new LlmModels.ToolParameter("filter", "string", "Optional substring filter on item ID", false),
                                new LlmModels.ToolParameter("limit", "integer", "Max items to return (default 30, hard max 60)", false)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                String filter = args.has("filter") ? args.get("filter").getAsString().trim() : "";
                int limit = args.has("limit") ? args.get("limit").getAsInt() : StorageAggregator.DEFAULT_STOCK_SUMMARY_LIMIT;
                StorageAggregator.StorageSnapshot snap = StorageAggregator.collect(playerSupplier.get(), storageScanRadius);
                return StorageAggregator.formatStockSummary(snap, filter, limit);
            }
        });

        // 9. Native 1.12.2 OreDictionary lookup
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("inspect_ore_dictionary",
                        "Queries Minecraft 1.12.2 Forge OreDictionary entries (e.g. 'ingotIron', 'oreCopper', 'plankWood').",
                        Collections.singletonList(new LlmModels.ToolParameter("query", "string", "OreDict name or keyword", true)));
            }
            @Override
            public String execute(JsonObject args) {
                String q = (args != null && args.has("query") && !args.get("query").isJsonNull())
                        ? args.get("query").getAsString().trim().toLowerCase(Locale.ROOT) : "";
                StringBuilder sb = new StringBuilder();
                int found = 0;
                for (String name : OreDictionary.getOreNames()) {
                    if (!name.toLowerCase(Locale.ROOT).contains(q)) continue;
                    List<ItemStack> ores = OreDictionary.getOres(name);
                    sb.append("• ").append(name).append(" (").append(ores.size()).append(" items): ");
                    for (int i = 0; i < Math.min(6, ores.size()); i++) {
                        if (i > 0) sb.append(", ");
                        ItemStack ore = ores.get(i);
                        String k = GregTechMetaItemSupport.itemKey(ore);
                        if (!k.isEmpty()) {
                            sb.append(k);
                        } else {
                            ResourceLocation rk = ore.getItem().getRegistryName();
                            sb.append(rk != null ? rk.toString() : ore.getDisplayName());
                        }
                    }
                    sb.append("\n");
                    if (++found >= 15) break;
                }
                return found == 0 ? "No OreDictionary entries matching '" + q + "'." : sb.toString().trim();
            }
        });

        // 10. Search CraftTweaker (.zs) & GroovyScript (.groovy) modpack scripts
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("inspect_crafttweaker_scripts",
                        "Searches CraftTweaker (scripts/*.zs) and GroovyScript (groovy/**/*.groovy) modpack recipe files.",
                        Collections.singletonList(new LlmModels.ToolParameter("query", "string", "Keyword or item ID to search in scripts/*.zs & groovy/*.groovy", true)));
            }
            @Override
            public String execute(JsonObject args) {
                String q = args.has("query") ? args.get("query").getAsString().trim().toLowerCase(Locale.ROOT) : "";
                Path gameDir = JeaApiKeyStore.resolveGameDir();
                Path[] dirs = { gameDir.resolve("scripts"), gameDir.resolve("groovy") };
                StringBuilder sb = new StringBuilder();
                int hits = 0;
                for (Path dir : dirs) {
                    if (!Files.isDirectory(dir) || hits >= 8) continue;
                    try (Stream<Path> walk = Files.walk(dir, 5)) {
                        List<Path> files = walk.filter(Files::isRegularFile)
                                .filter(p -> {
                                    String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                                    return n.endsWith(".zs") || n.endsWith(".groovy");
                                })
                                .collect(Collectors.<Path>toList());
                        for (Path f : files) {
                            if (hits >= 8) break;
                            String content = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
                            if (!q.isEmpty() && !content.toLowerCase(Locale.ROOT).contains(q)) continue;
                            sb.append("• ").append(gameDir.relativize(f).toString().replace('\\', '/')).append(":\n");
                            String[] lines = content.split("\\r?\\n");
                            int printed = 0;
                            for (int i = 0; i < lines.length && printed < 6; i++) {
                                if (q.isEmpty() || lines[i].toLowerCase(Locale.ROOT).contains(q)) {
                                    sb.append("  L").append(i + 1).append(": ").append(lines[i].trim()).append("\n");
                                    printed++;
                                }
                            }
                            hits++;
                        }
                    } catch (Exception ignored) {
                    }
                }
                return hits == 0 ? "No CraftTweaker (.zs) or GroovyScript (.groovy) matches for '" + q + "'." : sb.toString().trim();
            }
        });

        // 10b. Read a specific modpack script file (CraftTweaker / GroovyScript / ModularMachinery / GT Worldgen)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("read_modpack_script",
                        "Reads lines from a 1.12.2 modpack script/config file under scripts/, groovy/, config/modularmachinery/, config/gregtech/worldgen/, or config/cofh/world/.",
                        Arrays.asList(
                                new LlmModels.ToolParameter("relative_path", "string", "Path relative to gameDir e.g. 'scripts/gregtech.zs'", true),
                                new LlmModels.ToolParameter("start_line", "integer", "1-based start line (default 1)", false),
                                new LlmModels.ToolParameter("max_lines", "integer", "Max lines to read (default 80, max 150)", false)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                String rel = args.has("relative_path") ? args.get("relative_path").getAsString() : "";
                int start = args.has("start_line") ? args.get("start_line").getAsInt() : 1;
                int max = args.has("max_lines") ? args.get("max_lines").getAsInt() : 80;
                return Modpack112Inspector.readModpackScript(JeaApiKeyStore.resolveGameDir(), rel, start, max);
            }
        });

        // 10c. Search items (1.12.2 GregTech MetaItem + OreDict + ForgeRegistries.ITEMS)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("search_items",
                        "Searches registered 1.12.2 items, GregTech MetaItems (with @meta), and OreDictionary entries by name or ID.",
                        Arrays.asList(
                                new LlmModels.ToolParameter("query", "string", "Item name, registry ID, or OreDict keyword (e.g. 'electric motor', 'plateSteel')", true),
                                new LlmModels.ToolParameter("limit", "integer", "Max results (default 20, max 40)", false)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                String q = args.has("query") ? args.get("query").getAsString() : "";
                int lim = args.has("limit") ? args.get("limit").getAsInt() : 20;
                return Modpack112Inspector.searchItems(q, lim);
            }
        });

        // 10d. Inspect 1.12.2 Worldgen & Ore Veins (GregTech veins, CoFH World, OreSpawn, Vanilla 1.12.2)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("inspect_worldgen",
                        "Inspects 1.12.2 ore generation & veins: GregTech config/gregtech/worldgen JSONs, CoFH World, OreSpawn, and vanilla 1.12.2 Y-levels.",
                        Arrays.asList(
                                new LlmModels.ToolParameter("query", "string", "Ore, mineral, or vein name (e.g. 'copper', 'cassiterite', 'tetrahedrite', 'diamond')", false),
                                new LlmModels.ToolParameter("limit", "integer", "Max results (default 12)", false)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                String q = args.has("query") ? args.get("query").getAsString() : "";
                int lim = args.has("limit") ? args.get("limit").getAsInt() : 12;
                return Modpack112Inspector.inspectWorldgen(JeaApiKeyStore.resolveGameDir(), q, lim);
            }
        });

        // 10e. Inspect 1.12.2 Loot Tables & Drops
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("inspect_loot_tables",
                        "Inspects 1.12.2 LootTableList entries and LootTweaker/CraftTweaker/GroovyScript drop modifications.",
                        Arrays.asList(
                                new LlmModels.ToolParameter("query", "string", "Mob, chest, or item keyword", false),
                                new LlmModels.ToolParameter("limit", "integer", "Max results (default 15)", false)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                String q = args.has("query") ? args.get("query").getAsString() : "";
                int lim = args.has("limit") ? args.get("limit").getAsInt() : 15;
                return Modpack112Inspector.inspectLootTables(JeaApiKeyStore.resolveGameDir(), q, lim);
            }
        });

        // 10f. Read a previously written script from jea_scripts/ sandbox
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("read_sandbox_script",
                        "Reads an existing script file from the safe jea_scripts/ sandbox folder so the agent can inspect or revise it.",
                        Collections.singletonList(new LlmModels.ToolParameter("relative_path", "string", "Relative path inside jea_scripts/", true)));
            }
            @Override
            public String execute(JsonObject args) {
                String rel = args.has("relative_path") ? args.get("relative_path").getAsString().trim() : "";
                try {
                    Path root = JeaApiKeyStore.resolveGameDir().resolve("jea_scripts");
                    Path target = com.justenoughagents.safety.PathSandbox.resolveSafePath(root, rel, "");
                    if (!Files.isRegularFile(target)) return "Sandbox script not found: " + rel;
                    String content = new String(Files.readAllBytes(target), StandardCharsets.UTF_8);
                    return content.length() > 6000 ? content.substring(0, 6000) + "\n...(truncated)" : content;
                } catch (Exception e) {
                    return "Cannot read sandbox script: " + e.getMessage();
                }
            }
        });

        // 10g. Post a clickable coordinate waypoint into player chat (1.12.2 JourneyMap / VoxelMap friendly)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("post_waypoint",
                        "Posts a labeled coordinate waypoint ([name, x, y, z, dim]) directly into the player's chat (compatible with 1.12.2 JourneyMap/VoxelMap).",
                        Arrays.asList(
                                new LlmModels.ToolParameter("label", "string", "Waypoint label (e.g. 'Copper Vein' or 'EBF Base')", true),
                                new LlmModels.ToolParameter("x", "integer", "X coordinate", true),
                                new LlmModels.ToolParameter("y", "integer", "Y coordinate", true),
                                new LlmModels.ToolParameter("z", "integer", "Z coordinate", true)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                EntityPlayer p = playerSupplier != null ? playerSupplier.get() : null;
                if (p == null) return "Player unavailable.";
                String label = args.has("label") ? args.get("label").getAsString().trim() : "Waypoint";
                int x = args.has("x") ? args.get("x").getAsInt() : p.getPosition().getX();
                int y = args.has("y") ? args.get("y").getAsInt() : p.getPosition().getY();
                int z = args.has("z") ? args.get("z").getAsInt() : p.getPosition().getZ();
                String msg = String.format(Locale.ROOT, "[name:\"%s\", x:%d, y:%d, z:%d, dim:%d]", label, x, y, z, p.dimension);
                p.sendMessage(new net.minecraft.util.text.TextComponentString(
                        net.minecraft.util.text.TextFormatting.AQUA + "[JEA Waypoint] "
                                + net.minecraft.util.text.TextFormatting.WHITE + msg));
                return "Posted waypoint to chat: " + msg;
            }
        });

        // 11. Read modpack guide (jeapack.md)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("read_modpack_guide",
                        "Reads the modpack creator's jeapack.md guide file.",
                        Collections.<LlmModels.ToolParameter>emptyList());
            }
            @Override
            public String execute(JsonObject args) {
                String g = SkillManager.readJeapackGuide(JeaApiKeyStore.resolveGameDir(), 8000);
                return g.isEmpty() ? "No jeapack.md found." : g;
            }
        });

        // 11b. Read Quest Books (Better Questing, FTB Quests 1.12.2, HQM)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("read_quest_books",
                        "Searches Better Questing (DefaultQuests.json / split DefaultQuests/), FTB Quests 1.12.2, and HQM quests for titles, descriptions, and required items.",
                        Arrays.asList(
                                new LlmModels.ToolParameter("query", "string", "Quest title, item ID, or keyword (empty lists first quests)", false),
                                new LlmModels.ToolParameter("limit", "integer", "Max results (default 12, max 25)", false)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                String q = args.has("query") ? args.get("query").getAsString().trim() : "";
                int lim = args.has("limit") ? args.get("limit").getAsInt() : 12;
                return QuestBookReader.searchQuests(JeaApiKeyStore.resolveGameDir(), q, lim);
            }
        });

        // 11b2. Inspect Completed Quests (Better Questing, FTB Quests 1.12.2, HQM player progress)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("inspect_completed_quests",
                        "Checks which quests a player has completed or started in the active world (Better Questing QuestProgress.json / split QuestProgress/, FTB Quests, HQM), enriched with quest titles, chapters, and items. Defaults to the asking player.",
                        Arrays.asList(
                                new LlmModels.ToolParameter("player", "string", "Optional player name or UUID (defaults to asking player)", false),
                                new LlmModels.ToolParameter("query", "string", "Optional filter by quest title, chapter, quest ID, or item ID", false),
                                new LlmModels.ToolParameter("status", "string", "Filter mode: 'completed' (default), 'in_progress', or 'all'", false),
                                new LlmModels.ToolParameter("limit", "integer", "Max quests per section (default 25, max 60)", false)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                EntityPlayer p = playerSupplier != null ? playerSupplier.get() : null;
                String requested = (args != null && args.has("player") && !args.get("player").isJsonNull())
                        ? args.get("player").getAsString().trim() : "";
                String liveName = (p != null && p.getName() != null) ? p.getName().trim() : "";
                String liveUuid = (p != null && p.getUniqueID() != null) ? p.getUniqueID().toString() : "";
                String playerNameHint = "";
                String playerUuidHint = "";
                if (requested.isEmpty()) {
                    requested = !liveUuid.isEmpty() ? liveUuid : liveName;
                    playerNameHint = liveName;
                    playerUuidHint = liveUuid;
                } else if (!liveName.isEmpty() && !liveUuid.isEmpty()
                        && (requested.equalsIgnoreCase(liveName)
                            || requested.replace("-", "").equalsIgnoreCase(liveUuid.replace("-", "")))) {
                    playerNameHint = liveName;
                    playerUuidHint = liveUuid;
                }
                String query = (args != null && args.has("query") && !args.get("query").isJsonNull())
                        ? args.get("query").getAsString().trim() : "";
                String status = (args != null && args.has("status") && !args.get("status").isJsonNull())
                        ? args.get("status").getAsString().trim() : "completed";
                int limit = (args != null && args.has("limit") && !args.get("limit").isJsonNull())
                        ? args.get("limit").getAsInt() : 25;
                java.nio.file.Path worldDir = worldDirSupplier != null ? worldDirSupplier.get() : null;
                if (worldDir == null && p != null && p.getServer() != null) {
                    java.io.File wd = p.getServer().getActiveAnvilConverter().getFile(p.getServer().getFolderName(), "");
                    if (wd != null) worldDir = wd.toPath();
                }
                return QuestBookReader.inspectCompletedQuests(
                        JeaApiKeyStore.resolveGameDir(), worldDir, requested, query, status, limit,
                        playerNameHint, playerUuidHint);
            }
        });

        // 11c. Inspect Multiblock Structure (GregTech MetaTileEntity + surrounding casings/hatches + Modular Machinery)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("inspect_multiblock",
                        "Inspects the multiblock controller the player is looking at (GregTech formed status/tier, surrounding casings/coils/hatches/buses, and Modular Machinery JSONs).",
                        Collections.singletonList(new LlmModels.ToolParameter("radius", "integer", "Scan radius around controller (default 4, max 7)", false)));
            }
            @Override
            public String execute(JsonObject args) {
                EntityPlayer p = playerSupplier != null ? playerSupplier.get() : null;
                TargetInspector.TargetInfo t = targetSupplier != null ? targetSupplier.get() : null;
                if (p == null || t == null || t.isEntity() || t.blockPos() == null) {
                    return "Player is not looking at a multiblock block.";
                }
                int r = args.has("radius") ? Math.min(7, Math.max(2, args.get("radius").getAsInt())) : 4;
                boolean priv = FairPlayGuard.hasPrivilegedWorldVision(p);
                BlockPos center = t.blockPos();
                StringBuilder sb = new StringBuilder();
                sb.append("Multiblock Core: ").append(t.displayName()).append(" (").append(t.registryId()).append(")")
                        .append(" at [").append(center.getX()).append(", ").append(center.getY()).append(", ").append(center.getZ()).append("]\n");
                net.minecraft.tileentity.TileEntity te = p.world.getTileEntity(center);
                if (te != null) {
                    GregTechMetaItemSupport.MetaTileEntityInfo mte = GregTechMetaItemSupport.inspectMetaTileEntity(te);
                    if (mte != null) {
                        sb.append(mte.extraSummary()).append("\n");
                    }
                }
                java.util.Map<String, Integer> blockCounts = new java.util.LinkedHashMap<String, Integer>();
                for (int dx = -r; dx <= r; dx++) {
                    for (int dy = -r; dy <= r; dy++) {
                        for (int dz = -r; dz <= r; dz++) {
                            if (dx == 0 && dy == 0 && dz == 0) continue;
                            BlockPos pos = center.add(dx, dy, dz);
                            if (p.world.isAirBlock(pos)) continue;
                            if (!priv && !FairPlayGuard.canPlayerSeeBlock(p, pos)) continue;
                            IBlockState st = p.world.getBlockState(pos);
                            net.minecraft.tileentity.TileEntity subTe = p.world.getTileEntity(pos);
                            String label = null;
                            if (subTe != null) {
                                GregTechMetaItemSupport.MetaTileEntityInfo subMte = GregTechMetaItemSupport.inspectMetaTileEntity(subTe);
                                if (subMte != null) label = subMte.displayName() + " (" + subMte.metaTileId() + ")";
                            }
                            if (label == null) {
                                ItemStack stack = new ItemStack(st.getBlock(), 1, st.getBlock().getMetaFromState(st));
                                String k = !stack.isEmpty() ? GregTechMetaItemSupport.itemKey(stack)
                                        : (st.getBlock().getRegistryName() != null ? st.getBlock().getRegistryName().toString() : "unknown");
                                String dn = !stack.isEmpty() ? stack.getDisplayName() : k;
                                label = dn + " (" + k + ")";
                            }
                            Integer prev = blockCounts.get(label);
                            blockCounts.put(label, prev == null ? 1 : prev + 1);
                        }
                    }
                }
                sb.append("Visible nearby blocks within r=").append(r).append(":\n");
                int shown = 0;
                for (java.util.Map.Entry<String, Integer> e : blockCounts.entrySet()) {
                    sb.append(" - ").append(e.getKey()).append(" x").append(e.getValue()).append("\n");
                    if (++shown >= 25) break;
                }
                String blueprints = Modpack112Inspector.searchMultiblockDefinitions(
                        JeaApiKeyStore.resolveGameDir(), t.displayName(), 4);
                if (!blueprints.isEmpty()) {
                    sb.append("\n").append(blueprints);
                }
                return sb.toString().trim();
            }
        });

        // 12. Create visual graph
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("create_graph",
                        "Creates an interactive visual node-and-edge graph shown in the Graph tab & bottom-right Mini Graph HUD.",
                        Arrays.asList(
                                new LlmModels.ToolParameter("title", "string", "Graph title", true),
                                new LlmModels.ToolParameter("nodes_json", "string", "JSON array of nodes", true),
                                new LlmModels.ToolParameter("edges_json", "string", "JSON array of edges", true)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                String title = args.has("title") ? args.get("title").getAsString() : "Agent Graph";
                String nodes = args.has("nodes_json") ? args.get("nodes_json").getAsString() : "[]";
                String edges = args.has("edges_json") ? args.get("edges_json").getAsString() : "[]";
                try {
                    GraphModel.GraphDocument doc = GraphModel.fromAgentJson(title, nodes, edges);
                    GraphModel.GraphStore.getInstance().addGraph(doc);
                    return "Created visual graph '" + doc.title() + "' (" + doc.nodes().size() + " nodes).";
                } catch (Exception e) {
                    return "Invalid graph JSON: " + e.getMessage();
                }
            }
        });

        // 13. Set / clear live HUD task
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("set_task",
                        "Sets, updates, or clears the live top-right Task HUD window with live material counting.",
                        Arrays.asList(
                                new LlmModels.ToolParameter("action", "string", "'set' (default), 'complete_step', or 'clear'", false),
                                new LlmModels.ToolParameter("title", "string", "Task title", false),
                                new LlmModels.ToolParameter("materials_json", "string", "JSON array of required items", false),
                                new LlmModels.ToolParameter("steps_json", "string", "Optional JSON array of checklist steps", false),
                                new LlmModels.ToolParameter("step_number", "integer", "1-based step index for complete_step", false)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                String action = args.has("action") ? args.get("action").getAsString().trim().toLowerCase(Locale.ROOT) : "set";
                if ("clear".equals(action)) {
                    TaskTracker.getInstance().clearTask();
                    return "Cleared active task.";
                }
                if ("complete_step".equals(action)) {
                    int idx = args.has("step_number") ? args.get("step_number").getAsInt() : 1;
                    return TaskTracker.getInstance().markStepDone(idx, true) ? "Marked step #" + idx + " done." : "Invalid step.";
                }
                String title = args.has("title") ? args.get("title").getAsString() : "Active Task";
                String mats = args.has("materials_json") ? args.get("materials_json").getAsString() : "[]";
                String steps = args.has("steps_json") ? args.get("steps_json").getAsString() : "[]";
                TaskTracker.TaskDocument doc = TaskTracker.fromAgentJson(title, mats, steps);
                TaskTracker.getInstance().setActiveTask(doc);
                StorageAggregator.StorageSnapshot snap = StorageAggregator.collect(playerSupplier.get(), storageScanRadius);
                return "Pinned task to top-right HUD!\n" + TaskTracker.formatProgressSummary(doc, snap);
            }
        });

        // 14. Type into JEI / screen text bar / chat bar
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("type_in_text_bar",
                        "Types text into JEI's search bar, active screen text box, or prefills Minecraft chat (never auto-sends).",
                        Arrays.asList(
                                new LlmModels.ToolParameter("text", "string", "Text to type", true),
                                new LlmModels.ToolParameter("target", "string", "'auto' (default), 'jei', 'screen', or 'chat'", false),
                                new LlmModels.ToolParameter("append", "boolean", "Append instead of replace", false)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                String text = args.has("text") ? args.get("text").getAsString() : "";
                String target = args.has("target") ? args.get("target").getAsString() : "auto";
                boolean append = args.has("append") && args.get("append").getAsBoolean();
                try {
                    Class<?> ctrl = Class.forName("com.justenoughagents.client.compat.TextBarController");
                    return String.valueOf(ctrl.getMethod("typeIntoBar", String.class, String.class, boolean.class)
                            .invoke(null, text, target, append));
                } catch (Throwable t) {
                    return "Text bar typing is only available on the Minecraft client.";
                }
            }
        });

        // 15. Propose .mcfunction (with 3-tier ActionExecutionMode!)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("propose_mcfunction",
                        "Stages or auto-executes a Minecraft 1.12.2 .mcfunction script according to the player's Action Mode (Ask/Auto/Turbo).",
                        Arrays.asList(
                                new LlmModels.ToolParameter("file_name", "string", "Function file name", true),
                                new LlmModels.ToolParameter("description", "string", "Short description", true),
                                new LlmModels.ToolParameter("commands", "string", "Newline-separated 1.12.2 commands", true)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                String fn = args.has("file_name") ? args.get("file_name").getAsString() : "agent_script.mcfunction";
                String desc = args.has("description") ? args.get("description").getAsString() : "Generated .mcfunction";
                String cmds = args.has("commands") ? args.get("commands").getAsString() : "";
                return stageOrAutoExecute(PendingActionManager.ActionType.EXPORT_MCFUNCTION, ".mcfunction",
                        desc, fn, cmds, ScriptSafetyClassifier.classifyMinecraftCommands(cmds, maxCommandBatch),
                        playerSupplier != null ? playerSupplier.get() : null);
            }
        });

        // 16. Propose command batch
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("propose_command",
                        "Stages or auto-executes Minecraft 1.12.2 commands according to the player's Action Mode (Ask/Auto/Turbo).",
                        Arrays.asList(
                                new LlmModels.ToolParameter("description", "string", "Short description", true),
                                new LlmModels.ToolParameter("commands", "string", "Newline-separated commands", true)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                String desc = args.has("description") ? args.get("description").getAsString() : "Generated commands";
                String cmds = args.has("commands") ? args.get("commands").getAsString() : "";
                return stageOrAutoExecute(PendingActionManager.ActionType.EXECUTE_COMMANDS, "command batch",
                        desc, "commands", cmds, ScriptSafetyClassifier.classifyMinecraftCommands(cmds, maxCommandBatch),
                        playerSupplier != null ? playerSupplier.get() : null);
            }
        });

        // 17. Propose ComputerCraft Lua script
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("propose_cc_lua",
                        "Stages or auto-executes a ComputerCraft Lua script according to the player's Action Mode (Ask/Auto/Turbo).",
                        Arrays.asList(
                                new LlmModels.ToolParameter("computer_id", "string", "Computer ID (default '0')", false),
                                new LlmModels.ToolParameter("file_name", "string", "Lua filename", true),
                                new LlmModels.ToolParameter("description", "string", "Short description", true),
                                new LlmModels.ToolParameter("lua_code", "string", "Lua source code", true)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                String cid = args.has("computer_id") ? args.get("computer_id").getAsString().trim() : "0";
                String fn = args.has("file_name") ? args.get("file_name").getAsString().trim() : "jea_script.lua";
                String desc = args.has("description") ? args.get("description").getAsString() : "Generated CC Lua";
                String code = args.has("lua_code") ? args.get("lua_code").getAsString() : "";
                return stageOrAutoExecute(PendingActionManager.ActionType.EXPORT_CC_LUA, "ComputerCraft Lua",
                        desc, cid + ":" + fn, code, ScriptSafetyClassifier.classifyComputerCraftLua(code),
                        playerSupplier != null ? playerSupplier.get() : null);
            }
        });

        // 17b. Read other saved chats from dedicated per-chat context storage
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("read_other_chats",
                        "Lists saved chat sessions or reads bounded context (max 20 recent messages / 4000 chars) from another chat's dedicated context file.",
                        Arrays.asList(
                                new LlmModels.ToolParameter("action", "string", "'list' (default when chat_id and query are blank) or 'read'", false),
                                new LlmModels.ToolParameter("chat_id", "string", "Exact chat session ID to read", false),
                                new LlmModels.ToolParameter("query", "string", "Keyword to match another chat's title or messages", false),
                                new LlmModels.ToolParameter("max_messages", "integer", "Max recent messages to return (default 20, hard max 20)", false)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                String action = args != null && args.has("action") ? args.get("action").getAsString().trim().toLowerCase(Locale.ROOT) : "";
                String chatId = args != null && args.has("chat_id") ? args.get("chat_id").getAsString().trim() : "";
                String query = args != null && args.has("query") ? args.get("query").getAsString().trim() : "";
                int maxMsgs = args != null && args.has("max_messages") ? args.get("max_messages").getAsInt() : ClientSessionState.MAX_CROSS_CHAT_MESSAGES;
                Path gameDir = JeaApiKeyStore.resolveGameDir();
                String activeId = ClientSessionState.getInstance().getActiveSessionId();
                if ("list".equals(action) || (action.isEmpty() && chatId.isEmpty() && query.isEmpty())) {
                    return ClientSessionState.listSavedChatsSummary(gameDir, activeId);
                }
                return ClientSessionState.readOtherChatContext(gameDir, activeId, chatId, query, maxMsgs);
            }
        });

        // 18+. Third-party Addon tools
        for (final JeaAddonTool addon : JeaApi.getRegisteredTools()) {
            final LlmModels.ToolDefinition def = new LlmModels.ToolDefinition(addon.name(), addon.description(), addon.parameters());
            tools.add(new AgentTool() {
                @Override
                public LlmModels.ToolDefinition definition() { return def; }
                @Override
                public String execute(JsonObject args) {
                    try {
                        EntityPlayer p = playerSupplier != null ? playerSupplier.get() : null;
                        return addon.execute(args != null ? args : new JsonObject(), p,
                                JeaApiKeyStore.resolveGameDir(), p != null && !FairPlayGuard.hasPrivilegedWorldVision(p));
                    } catch (Throwable t) {
                        return "Addon tool '" + addon.name() + "' error: " + t.getMessage();
                    }
                }
            });
        }

        // Filter disabled tools from modpack config and guarantee zero duplicate tool names
        List<AgentTool> filtered = new ArrayList<AgentTool>();
        java.util.Set<String> seenNames = new java.util.HashSet<String>();
        for (AgentTool t : tools) {
            if (t == null || t.definition() == null || t.definition().name() == null) continue;
            String nameKey = t.definition().name().trim().toLowerCase(Locale.ROOT);
            if (nameKey.isEmpty() || seenNames.contains(nameKey)) continue;
            if (!JeaConfig.isToolDisabled(t.definition().name())) {
                seenNames.add(nameKey);
                filtered.add(t);
            }
        }
        return filtered;
    }

    private static String stageOrAutoExecute(
            PendingActionManager.ActionType type, String kindLabel, String desc, String target,
            String content, ScriptSafetyClassifier.SafetyReport report, EntityPlayer player) {
        ActionExecutionMode mode = JeaConfig.actionMode != null ? JeaConfig.actionMode : ActionExecutionMode.ASK;
        if (mode.shouldAutoExecute(report.riskLevel())) {
            String autoId = "auto-" + Long.toHexString(System.currentTimeMillis() & 0xFFFFFL);
            PendingActionManager.PendingAction action = new PendingActionManager.PendingAction(
                    autoId, type, desc, target, content, report, Instant.now());
            if (player != null && !player.world.isRemote && player.getServer() != null) {
                String res = ActionExecutor.executeOnServer(action, player.getServer(), player);
                return "Auto-executed " + kindLabel + " (" + mode.getShortLabel() + " mode) | " + res;
            }
            if (FMLCommonHandler.instance().getSide() == Side.CLIENT) {
                JeaNetwork.sendApproveToServer(action);
                return "Auto-executed " + kindLabel + " (" + mode.getShortLabel() + " mode) | Sent to server.";
            }
        }
        PendingActionManager.PendingAction staged = PendingActionManager.getInstance().stage(type, desc, target, content, report);
        return "Staged " + kindLabel + " for approval (Mode: " + mode.getShortLabel() + ")! ID=" + staged.id()
                + " | Safety: " + report.formatSummary();
    }
}
