package com.justenoughagents.agent;

import com.google.gson.JsonObject;
import com.justenoughagents.api.JeaAddonTool;
import com.justenoughagents.api.JeaApi;
import com.justenoughagents.compat.GregTech5MetaItemSupport;
import com.justenoughagents.config.JeaApiKeyStore;
import com.justenoughagents.config.JeaConfig;
import com.justenoughagents.crafting.CraftingTreeResult;
import com.justenoughagents.crafting.CraftingTreeSolver;
import com.justenoughagents.crafting.Minecraft1710RecipeSource;
import com.justenoughagents.graph.GraphModel;
import com.justenoughagents.llm.LlmModels;
import com.justenoughagents.network.ClientSessionState;
import com.justenoughagents.network.JeaNetwork;
import com.justenoughagents.safety.ActionExecutionMode;
import com.justenoughagents.safety.ActionExecutor;
import com.justenoughagents.safety.FairPlayGuard;
import com.justenoughagents.safety.PathSandbox;
import com.justenoughagents.safety.PendingActionManager;
import com.justenoughagents.safety.ScriptSafetyClassifier;
import com.justenoughagents.storage.StorageAggregator;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.ModContainer;
import cpw.mods.fml.relauncher.Side;
import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.EnumChatFormatting;
import net.minecraftforge.oredict.OreDictionary;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Full 25-tool AI Agent registry for Minecraft 1.7.10 Forge (pure Java 8).
 * Optimized for 1.7.10 modded environments (GT5/GTNH, MineTweaker3, Better Questing, HQM, CoFH, NEI).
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

        // 1. inspect_target
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("inspect_target",
                        "Inspects the block or entity the player is currently looking at (ID, mod, GT5 MetaTileEntity/MetaItem, OreDict, NBT).",
                        Collections.<LlmModels.ToolParameter>emptyList());
            }
            @Override
            public String execute(JsonObject args) {
                TargetInspector.TargetInfo t = targetSupplier != null ? targetSupplier.get() : null;
                return t == null ? "Player is not looking at any block or entity." : t.toPromptContext();
            }
        });

        // 2. get_player_status
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("get_player_status",
                        "Returns the player's coordinates, dimension, biome, health, food, and held item.",
                        Collections.<LlmModels.ToolParameter>emptyList());
            }
            @Override
            public String execute(JsonObject args) {
                EntityPlayer p = playerSupplier != null ? playerSupplier.get() : null;
                if (p == null || p.worldObj == null) return "Player unavailable.";
                int x = (int) Math.floor(p.posX), y = (int) Math.floor(p.posY), z = (int) Math.floor(p.posZ);
                String biome = p.worldObj.getBiomeGenForCoords(x, z).biomeName;
                ItemStack held = p.getCurrentEquippedItem();
                String heldStr = GregTech5MetaItemSupport.isEmpty(held) ? "Empty"
                        : held.getDisplayName() + " (" + GregTech5MetaItemSupport.itemKey(held) + ") x" + held.stackSize;
                return String.format(Locale.ROOT,
                        "Player: %s | Pos: [%d, %d, %d] | Dim: %d | Biome: %s | HP: %.1f/%.1f | Food: %d | Held: %s",
                        p.getCommandSenderName(), x, y, z, p.dimension, biome,
                        p.getHealth(), p.getMaxHealth(), p.getFoodStats().getFoodLevel(), heldStr);
            }
        });

        // 3. scan_nearby_entities
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("scan_nearby_entities",
                        "Scans nearby visible entities within radius (respects Survival/non-OP line-of-sight rules).",
                        Collections.singletonList(new LlmModels.ToolParameter("radius", "integer", "Radius in blocks (default 24, max 48)", false)));
            }
            @Override
            @SuppressWarnings("unchecked")
            public String execute(JsonObject args) {
                EntityPlayer p = playerSupplier != null ? playerSupplier.get() : null;
                if (p == null || p.worldObj == null) return "Player unavailable.";
                int r = args.has("radius") ? Math.min(48, Math.max(4, args.get("radius").getAsInt())) : 24;
                boolean priv = FairPlayGuard.hasPrivilegedWorldVision(p);
                AxisAlignedBB box = p.boundingBox.expand(r, r, r);
                List<Entity> list = p.worldObj.getEntitiesWithinAABBExcludingEntity(p, box);
                StringBuilder sb = new StringBuilder();
                int count = 0;
                for (Entity e : list) {
                    if (!e.isEntityAlive() || !(e instanceof EntityLivingBase)) continue;
                    if (!priv && !FairPlayGuard.canPlayerSeeEntity(p, e)) continue;
                    sb.append(" - ").append(e.getCommandSenderName())
                            .append(" at [").append((int) e.posX).append(", ").append((int) e.posY).append(", ").append((int) e.posZ).append("]\n");
                    if (++count >= 25) break;
                }
                return count == 0 ? "No visible entities found within " + r + " blocks." : sb.toString().trim();
            }
        });

        // 4. scan_nearby_blocks
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("scan_nearby_blocks",
                        "Scans nearby visible blocks matching a keyword within radius (respects Survival/non-OP anti-X-Ray).",
                        Arrays.asList(
                                new LlmModels.ToolParameter("keyword", "string", "Block ID substring (e.g. 'chest', 'furnace', 'casing')", true),
                                new LlmModels.ToolParameter("radius", "integer", "Radius (default 12, max 20)", false)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                EntityPlayer p = playerSupplier != null ? playerSupplier.get() : null;
                if (p == null || p.worldObj == null) return "Player unavailable.";
                String kw = args.has("keyword") ? args.get("keyword").getAsString().trim().toLowerCase(Locale.ROOT) : "";
                int r = args.has("radius") ? Math.min(20, Math.max(2, args.get("radius").getAsInt())) : 12;
                boolean priv = FairPlayGuard.hasPrivilegedWorldVision(p);
                int ox = (int) Math.floor(p.posX), oy = (int) Math.floor(p.posY), oz = (int) Math.floor(p.posZ);
                StringBuilder sb = new StringBuilder();
                int found = 0;
                for (int dx = -r; dx <= r && found < 25; dx++) {
                    for (int dy = -6; dy <= 6 && found < 25; dy++) {
                        for (int dz = -r; dz <= r && found < 25; dz++) {
                            int x = ox + dx, y = oy + dy, z = oz + dz;
                            if (y < 0 || y > 255 || !p.worldObj.blockExists(x, y, z)) continue;
                            Block b = p.worldObj.getBlock(x, y, z);
                            String id = GregTech5MetaItemSupport.registryNameOf(b);
                            if (id.isEmpty()) continue;
                            String label = id;
                            String searchable = id.toLowerCase(Locale.ROOT);
                            TileEntity te = p.worldObj.getTileEntity(x, y, z);
                            if (te != null) {
                                GregTech5MetaItemSupport.GtOreTileInfo gtOre = GregTech5MetaItemSupport.inspectGregTechOreTile(te, b);
                                if (gtOre != null) {
                                    label = gtOre.displayName() + " (" + gtOre.itemKey() + ")"
                                            + (gtOre.oreDictTags().isEmpty() ? "" : " [" + String.join(", ", gtOre.oreDictTags()) + "]");
                                    searchable = label.toLowerCase(Locale.ROOT);
                                }
                            }
                            if (!kw.isEmpty() && !searchable.contains(kw)) continue;
                            if (!priv && !FairPlayGuard.canPlayerSeeBlock(p, x, y, z)) continue;
                            sb.append(" - ").append(label).append(" at [").append(x).append(", ").append(y).append(", ").append(z).append("]\n");
                            found++;
                        }
                    }
                }
                return found == 0 ? "No visible blocks matching '" + kw + "' found." : sb.toString().trim();
            }
        });

        // 5. list_installed_mods
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("list_installed_mods",
                        "Lists installed Minecraft 1.7.10 Forge mods.",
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

        // 6. inspect_recipes
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("inspect_recipes",
                        "Reads live 1.7.10 CraftingManager, Furnace, and GT5 machine recipes (supports modid:item@meta{nbt} & OreDict; GT/GT-addons match strictly by NBT/meta).",
                        Arrays.asList(
                                new LlmModels.ToolParameter("item_id", "string", "Item ID e.g. 'minecraft:piston', 'gregtech:gt.metaitem.01@17305', or 'gregtech:gt.metatool.01@22{GT.ToolStats.PrimaryMaterial=DamascusSteel}'", true),
                                new LlmModels.ToolParameter("mode", "string", "'output', 'uses', or 'both'", false),
                                new LlmModels.ToolParameter("limit", "integer", "Max results (default 10)", false)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                String id = args.has("item_id") ? args.get("item_id").getAsString().trim() : "";
                if (id.isEmpty()) return "Error: item_id required.";
                String mode = args.has("mode") ? args.get("mode").getAsString().trim().toLowerCase(Locale.ROOT) : "both";
                int limit = args.has("limit") ? args.get("limit").getAsInt() : 10;
                return Minecraft1710RecipeSource.getCached().describeRecipes(id, mode, limit);
            }
        });

        // 7. calculate_crafting_tree
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("calculate_crafting_tree",
                        "Computes a full crafting tree and missing raw materials subtracting Player Inventory, Modded Storage, and Nearby Chests (NBT+meta exact for GT/GT-addons).",
                        Arrays.asList(
                                new LlmModels.ToolParameter("item_id", "string", "Target item ID (supports @meta, {nbt}, & OreDict)", true),
                                new LlmModels.ToolParameter("quantity", "integer", "Quantity (default 1)", false)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                String id = args.has("item_id") ? args.get("item_id").getAsString().trim() : "";
                if (id.isEmpty()) return "Error: item_id required.";
                String norm = GregTech5MetaItemSupport.normalizeQueryToItemKey(id);
                long qty = args.has("quantity") ? Math.max(1L, args.get("quantity").getAsLong()) : 1L;
                StorageAggregator.StorageSnapshot snap = StorageAggregator.collect(playerSupplier.get(), storageScanRadius);
                CraftingTreeSolver solver = new CraftingTreeSolver(Minecraft1710RecipeSource.getCached());
                CraftingTreeResult res = solver.solve(norm, qty, snap.totals(), snap.byItemAndSource());
                return res.toAsciiSummary();
            }
        });

        // 8. check_storage
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("check_storage",
                        "Checks available item counts across Player Inventory, Modded Storage, and Nearby IInventory Chests.",
                        Collections.singletonList(new LlmModels.ToolParameter("filter", "string", "Optional item filter", false)));
            }
            @Override
            public String execute(JsonObject args) {
                String filter = args.has("filter") ? args.get("filter").getAsString().trim().toLowerCase(Locale.ROOT) : "";
                StorageAggregator.StorageSnapshot snap = StorageAggregator.collect(playerSupplier.get(), storageScanRadius);
                StringBuilder sb = new StringBuilder("Sources: ").append(snap.activeSources()).append("\n");
                int c = 0;
                for (Map.Entry<String, Long> e : snap.totals().entrySet()) {
                    if (!filter.isEmpty() && !e.getKey().toLowerCase(Locale.ROOT).contains(filter)) continue;
                    sb.append(" - ").append(e.getKey()).append(": ").append(e.getValue()).append("\n");
                    if (++c >= 40) break;
                }
                return c == 0 ? sb + "No matching items." : sb.toString().trim();
            }
        });

        // 8b. stock_summary (Stock Conclude: Player Inventory, Modded Storage > Chests, strict cap default 30 / max 60)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("stock_summary",
                        "Concludes and summarizes stock across Player Inventory, Modded Storage (AE2/storage > chests), and Nearby Chests with a strict item limit (default 30, max 60).",
                        Arrays.asList(
                                new LlmModels.ToolParameter("filter", "string", "Optional item ID/keyword filter", false),
                                new LlmModels.ToolParameter("limit", "integer", "Max items to return (default 30, hard max 60)", false)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                String filter = args.has("filter") && !args.get("filter").isJsonNull() ? args.get("filter").getAsString() : "";
                int limit = args.has("limit") && !args.get("limit").isJsonNull()
                        ? args.get("limit").getAsInt() : StorageAggregator.DEFAULT_STOCK_SUMMARY_LIMIT;
                StorageAggregator.StorageSnapshot snap = StorageAggregator.collect(
                        playerSupplier != null ? playerSupplier.get() : null, storageScanRadius);
                return StorageAggregator.summarizeStock(snap, filter, limit);
            }
        });

        // 9. inspect_ore_dictionary
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("inspect_ore_dictionary",
                        "Queries Minecraft 1.7.10 Forge OreDictionary entries (e.g. 'plateSteel', 'circuitBasic', 'ingotCopper').",
                        Collections.singletonList(new LlmModels.ToolParameter("query", "string", "OreDict name or keyword", true)));
            }
            @Override
            public String execute(JsonObject args) {
                String q = args.has("query") ? args.get("query").getAsString().trim().toLowerCase(Locale.ROOT) : "";
                StringBuilder sb = new StringBuilder();
                int found = 0;
                for (String name : OreDictionary.getOreNames()) {
                    if (!name.toLowerCase(Locale.ROOT).contains(q)) continue;
                    List<ItemStack> ores = OreDictionary.getOres(name);
                    sb.append("• ").append(name).append(" (").append(ores.size()).append(" items): ");
                    for (int i = 0; i < Math.min(6, ores.size()); i++) {
                        if (i > 0) sb.append(", ");
                        ItemStack s = ores.get(i);
                        sb.append(GregTech5MetaItemSupport.itemKey(s));
                    }
                    sb.append("\n");
                    if (++found >= 15) break;
                }
                return found == 0 ? "No OreDictionary entries matching '" + q + "'." : sb.toString().trim();
            }
        });

        // 10. inspect_crafttweaker_scripts (MineTweaker3 scripts/*.zs)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("inspect_crafttweaker_scripts",
                        "Searches MineTweaker3 / ZenScript modpack recipe files under scripts/*.zs.",
                        Collections.singletonList(new LlmModels.ToolParameter("query", "string", "Keyword or item ID to search in scripts/*.zs", true)));
            }
            @Override
            public String execute(JsonObject args) {
                String q = args.has("query") ? args.get("query").getAsString().trim().toLowerCase(Locale.ROOT) : "";
                Path scriptsDir = JeaApiKeyStore.resolveGameDir().resolve("scripts");
                if (!Files.isDirectory(scriptsDir)) return "No MineTweaker3 scripts/ folder found.";
                StringBuilder sb = new StringBuilder();
                int hits = 0;
                try (Stream<Path> walk = Files.walk(scriptsDir, 5)) {
                    List<Path> files = walk.filter(Files::isRegularFile)
                            .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zs"))
                            .collect(Collectors.<Path>toList());
                    for (Path f : files) {
                        if (hits >= 8) break;
                        String content = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
                        if (!q.isEmpty() && !content.toLowerCase(Locale.ROOT).contains(q)) continue;
                        sb.append("• scripts/").append(scriptsDir.relativize(f).toString().replace('\\', '/')).append(":\n");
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
                return hits == 0 ? "No MineTweaker3 .zs matches for '" + q + "'." : sb.toString().trim();
            }
        });

        // 11. read_modpack_script
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("read_modpack_script",
                        "Reads lines from a 1.7.10 modpack script/config under scripts/, config/GregTech/, or config/cofh/world/.",
                        Arrays.asList(
                                new LlmModels.ToolParameter("relative_path", "string", "Path relative to gameDir e.g. 'scripts/gt.zs'", true),
                                new LlmModels.ToolParameter("start_line", "integer", "1-based start line (default 1)", false),
                                new LlmModels.ToolParameter("max_lines", "integer", "Max lines (default 80)", false)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                String rel = args.has("relative_path") ? args.get("relative_path").getAsString() : "";
                int start = args.has("start_line") ? args.get("start_line").getAsInt() : 1;
                int max = args.has("max_lines") ? args.get("max_lines").getAsInt() : 80;
                return Modpack1710Inspector.readModpackScript(JeaApiKeyStore.resolveGameDir(), rel, start, max);
            }
        });

        // 12. search_items
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("search_items",
                        "Searches registered 1.7.10 items, GregTech 5 MetaItems (with @meta), and OreDictionary entries.",
                        Arrays.asList(
                                new LlmModels.ToolParameter("query", "string", "Item name, registry ID, or OreDict keyword", true),
                                new LlmModels.ToolParameter("limit", "integer", "Max results (default 20)", false)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                String q = args.has("query") ? args.get("query").getAsString() : "";
                int lim = args.has("limit") ? args.get("limit").getAsInt() : 20;
                return Modpack1710Inspector.searchItems(q, lim);
            }
        });

        // 13. inspect_worldgen
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("inspect_worldgen",
                        "Inspects 1.7.10 ore generation & veins: GregTech 5 WorldGeneration.cfg, CoFH World, and vanilla 1.7.10 Y-levels.",
                        Arrays.asList(
                                new LlmModels.ToolParameter("query", "string", "Ore, mineral, or vein name", false),
                                new LlmModels.ToolParameter("limit", "integer", "Max results (default 12)", false)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                String q = args.has("query") ? args.get("query").getAsString() : "";
                int lim = args.has("limit") ? args.get("limit").getAsInt() : 12;
                return Modpack1710Inspector.inspectWorldgen(JeaApiKeyStore.resolveGameDir(), q, lim);
            }
        });

        // 14. inspect_loot_tables
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("inspect_loot_tables",
                        "Inspects 1.7.10 custom chest loot, MobProperties, and MineTweaker drop scripts.",
                        Arrays.asList(
                                new LlmModels.ToolParameter("query", "string", "Mob, chest, or item keyword", false),
                                new LlmModels.ToolParameter("limit", "integer", "Max results (default 15)", false)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                String q = args.has("query") ? args.get("query").getAsString() : "";
                int lim = args.has("limit") ? args.get("limit").getAsInt() : 15;
                return Modpack1710Inspector.inspectLootTables(JeaApiKeyStore.resolveGameDir(), q, lim);
            }
        });

        // 15. read_sandbox_script
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("read_sandbox_script",
                        "Reads an existing script file from the safe jea_scripts/ sandbox folder.",
                        Collections.singletonList(new LlmModels.ToolParameter("relative_path", "string", "Relative path inside jea_scripts/", true)));
            }
            @Override
            public String execute(JsonObject args) {
                String rel = args.has("relative_path") ? args.get("relative_path").getAsString().trim() : "";
                try {
                    Path root = JeaApiKeyStore.resolveGameDir().resolve("jea_scripts");
                    Path target = PathSandbox.resolveSafePath(root, rel, "");
                    if (!Files.isRegularFile(target)) return "Sandbox script not found: " + rel;
                    String content = new String(Files.readAllBytes(target), StandardCharsets.UTF_8);
                    return content.length() > 6000 ? content.substring(0, 6000) + "\n...(truncated)" : content;
                } catch (Exception e) {
                    return "Cannot read sandbox script: " + e.getMessage();
                }
            }
        });

        // 16. post_waypoint
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("post_waypoint",
                        "Posts a labeled coordinate waypoint directly into the player's chat (JourneyMap / VoxelMap 1.7.10 compatible).",
                        Arrays.asList(
                                new LlmModels.ToolParameter("label", "string", "Waypoint label", true),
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
                int x = args.has("x") ? args.get("x").getAsInt() : (int) Math.floor(p.posX);
                int y = args.has("y") ? args.get("y").getAsInt() : (int) Math.floor(p.posY);
                int z = args.has("z") ? args.get("z").getAsInt() : (int) Math.floor(p.posZ);
                String msg = String.format(Locale.ROOT, "[name:\"%s\", x:%d, y:%d, z:%d, dim:%d]", label, x, y, z, p.dimension);
                p.addChatMessage(new ChatComponentText(EnumChatFormatting.AQUA + "[JEA Waypoint] " + EnumChatFormatting.WHITE + msg));
                return "Posted waypoint to chat: " + msg;
            }
        });

        // 17. read_modpack_guide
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

        // 18. read_quest_books (Better Questing, FTB Quests, HQM)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("read_quest_books",
                        "Searches Better Questing / GTNH BQU (DefaultQuests.json, QuestDatabase.json, split DefaultQuests/Quests/ & QuestLines/, .lang files), FTB Quests, and HQM quests for titles, chapters, descriptions, and required items.",
                        Arrays.asList(
                                new LlmModels.ToolParameter("query", "string", "Quest title, chapter, item ID, or keyword", false),
                                new LlmModels.ToolParameter("limit", "integer", "Max results (default 12)", false)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                String q = args != null && args.has("query") && !args.get("query").isJsonNull() ? args.get("query").getAsString().trim() : "";
                int lim = args != null && args.has("limit") && !args.get("limit").isJsonNull() ? args.get("limit").getAsInt() : 12;
                return QuestBookReader.searchQuests(JeaApiKeyStore.resolveGameDir(), q, lim);
            }
        });

        // 18b. inspect_completed_quests (Better Questing, FTB Quests, HQM player completion progress)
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
                String requested = args != null && args.has("player") && !args.get("player").isJsonNull()
                        ? args.get("player").getAsString().trim() : "";
                String liveName = (p != null && p.getCommandSenderName() != null) ? p.getCommandSenderName().trim() : "";
                String liveUuid = (p != null && p.getUniqueID() != null) ? p.getUniqueID().toString() : "";
                String nameHint = "";
                String uuidHint = "";
                if (requested.isEmpty()) {
                    requested = !liveUuid.isEmpty() ? liveUuid : liveName;
                    nameHint = liveName;
                    uuidHint = liveUuid;
                } else if ((!liveName.isEmpty() && requested.equalsIgnoreCase(liveName))
                        || (!liveUuid.isEmpty() && QuestBookReader.normalizeUuid(requested).equals(QuestBookReader.normalizeUuid(liveUuid)))) {
                    nameHint = liveName;
                    uuidHint = liveUuid;
                }
                String query = args != null && args.has("query") && !args.get("query").isJsonNull()
                        ? args.get("query").getAsString().trim() : "";
                String status = args != null && args.has("status") && !args.get("status").isJsonNull()
                        ? args.get("status").getAsString().trim() : "completed";
                int limit = args != null && args.has("limit") && !args.get("limit").isJsonNull()
                        ? args.get("limit").getAsInt() : 25;
                java.nio.file.Path worldDir = worldDirSupplier != null ? worldDirSupplier.get() : null;
                return QuestBookReader.inspectCompletedQuests(
                        JeaApiKeyStore.resolveGameDir(), worldDir, requested, nameHint, uuidHint, query, status, limit);
            }
        });

        // 19. inspect_multiblock
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("inspect_multiblock",
                        "Inspects the multiblock controller the player is looking at (GT5 MetaTileEntity formed status/tier + visible surrounding casings/coils/hatches).",
                        Collections.singletonList(new LlmModels.ToolParameter("radius", "integer", "Scan radius (default 4, max 7)", false)));
            }
            @Override
            public String execute(JsonObject args) {
                EntityPlayer p = playerSupplier != null ? playerSupplier.get() : null;
                TargetInspector.TargetInfo t = targetSupplier != null ? targetSupplier.get() : null;
                if (p == null || p.worldObj == null || t == null || t.isEntity() || !t.hasPos()) {
                    return "Player is not looking at a multiblock block.";
                }
                int r = args.has("radius") ? Math.min(7, Math.max(2, args.get("radius").getAsInt())) : 4;
                boolean priv = FairPlayGuard.hasPrivilegedWorldVision(p);
                int cx = t.blockX(), cy = t.blockY(), cz = t.blockZ();
                StringBuilder sb = new StringBuilder();
                sb.append("Multiblock Core: ").append(t.displayName()).append(" (").append(t.registryId()).append(")")
                        .append(" at [").append(cx).append(", ").append(cy).append(", ").append(cz).append("]\n");
                TileEntity te = p.worldObj.getTileEntity(cx, cy, cz);
                if (te != null) {
                    GregTech5MetaItemSupport.MetaTileEntityInfo mte = GregTech5MetaItemSupport.inspectMetaTileEntity(te);
                    if (mte != null) sb.append(mte.extraSummary()).append("\n");
                }
                Map<String, Integer> counts = new LinkedHashMap<String, Integer>();
                for (int dx = -r; dx <= r; dx++) {
                    for (int dy = -r; dy <= r; dy++) {
                        for (int dz = -r; dz <= r; dz++) {
                            if (dx == 0 && dy == 0 && dz == 0) continue;
                            int x = cx + dx, y = cy + dy, z = cz + dz;
                            if (y < 0 || y > 255 || p.worldObj.isAirBlock(x, y, z)) continue;
                            if (!priv && !FairPlayGuard.canPlayerSeeBlock(p, x, y, z)) continue;
                            TileEntity subTe = p.worldObj.getTileEntity(x, y, z);
                            String label = null;
                            if (subTe != null) {
                                GregTech5MetaItemSupport.MetaTileEntityInfo subMte = GregTech5MetaItemSupport.inspectMetaTileEntity(subTe);
                                if (subMte != null) label = subMte.displayName() + " (" + subMte.metaTileId() + ")";
                            }
                            if (label == null) {
                                Block b = p.worldObj.getBlock(x, y, z);
                                int meta = p.worldObj.getBlockMetadata(x, y, z);
                                ItemStack stack = new ItemStack(b, 1, meta);
                                String k = !GregTech5MetaItemSupport.isEmpty(stack) ? GregTech5MetaItemSupport.itemKey(stack)
                                        : GregTech5MetaItemSupport.registryNameOf(b);
                                String dn = !GregTech5MetaItemSupport.isEmpty(stack) ? stack.getDisplayName() : k;
                                label = dn + " (" + k + ")";
                            }
                            Integer prev = counts.get(label);
                            counts.put(label, prev == null ? 1 : prev + 1);
                        }
                    }
                }
                sb.append("Visible nearby blocks within r=").append(r).append(":\n");
                int shown = 0;
                for (Map.Entry<String, Integer> e : counts.entrySet()) {
                    sb.append(" - ").append(e.getKey()).append(" x").append(e.getValue()).append("\n");
                    if (++shown >= 25) break;
                }
                return sb.toString().trim();
            }
        });

        // 20. create_graph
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

        // 21. set_task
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

        // 22. type_in_text_bar (NEI search bar / active GuiTextField / GuiChat prefill — never auto-sends)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("type_in_text_bar",
                        "Types text into NEI's search bar, an active GuiTextField, or prefills Minecraft 1.7.10 GuiChat (never auto-sends).",
                        Arrays.asList(
                                new LlmModels.ToolParameter("text", "string", "Text to type", true),
                                new LlmModels.ToolParameter("target", "string", "'auto' (default), 'nei', 'field', or 'chat'", false),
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

        // 23. propose_mcfunction
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("propose_mcfunction",
                        "Stages or auto-executes a Minecraft 1.7.10 command script according to Action Mode (Ask/Auto/Turbo).",
                        Arrays.asList(
                                new LlmModels.ToolParameter("file_name", "string", "Script file name", true),
                                new LlmModels.ToolParameter("description", "string", "Short description", true),
                                new LlmModels.ToolParameter("commands", "string", "Newline-separated 1.7.10 commands", true)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                String fn = args.has("file_name") ? args.get("file_name").getAsString() : "agent_script.mcfunction";
                String desc = args.has("description") ? args.get("description").getAsString() : "Generated command script";
                String cmds = args.has("commands") ? args.get("commands").getAsString() : "";
                return stageOrAutoExecute(PendingActionManager.ActionType.EXPORT_MCFUNCTION, "command script",
                        desc, fn, cmds, ScriptSafetyClassifier.classifyMinecraftCommands(cmds, maxCommandBatch),
                        playerSupplier != null ? playerSupplier.get() : null);
            }
        });

        // 24. propose_command
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("propose_command",
                        "Stages or auto-executes Minecraft 1.7.10 commands according to Action Mode (Ask/Auto/Turbo).",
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

        // 25. propose_cc_lua
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("propose_cc_lua",
                        "Stages or auto-executes a ComputerCraft Lua script according to Action Mode (Ask/Auto/Turbo).",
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

        // 25b. read_other_chats (cross-chat dedicated context storage)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("read_other_chats",
                        "Lists all saved chat sessions or reads recent messages from another chat's dedicated context storage (bounded to 20 messages / 4000 chars).",
                        Arrays.asList(
                                new LlmModels.ToolParameter("action", "string", "'list' (default when chat_id & query are blank) or 'read'", false),
                                new LlmModels.ToolParameter("chat_id", "string", "Saved chat session ID to read (from 'list')", false),
                                new LlmModels.ToolParameter("query", "string", "Keyword to match another chat's title or messages", false),
                                new LlmModels.ToolParameter("max_messages", "integer", "Max recent messages to return (default 20, max 20)", false)
                        ));
            }
            @Override
            public String execute(JsonObject args) {
                JsonObject safeArgs = args != null ? args : new JsonObject();
                String action = safeArgs.has("action") && !safeArgs.get("action").isJsonNull() ? safeArgs.get("action").getAsString() : "";
                String chatId = safeArgs.has("chat_id") && !safeArgs.get("chat_id").isJsonNull() ? safeArgs.get("chat_id").getAsString() : "";
                String query = safeArgs.has("query") && !safeArgs.get("query").isJsonNull() ? safeArgs.get("query").getAsString() : "";
                int maxMsgs = safeArgs.has("max_messages") && !safeArgs.get("max_messages").isJsonNull()
                        ? safeArgs.get("max_messages").getAsInt() : ClientSessionState.MAX_OTHER_CHAT_MESSAGES;
                String activeId = null;
                try {
                    activeId = ClientSessionState.getInstance().getActiveSessionId();
                } catch (Throwable ignored) {
                }
                return ClientSessionState.readOtherChats(JeaApiKeyStore.resolveGameDir(), activeId, action, chatId, query, maxMsgs);
            }
        });

        // 26+. Third-party Addon tools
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

        Map<String, AgentTool> deduped = new LinkedHashMap<String, AgentTool>();
        for (AgentTool t : tools) {
            if (t == null || t.definition() == null || t.definition().name() == null) continue;
            String name = t.definition().name().trim();
            if (name.isEmpty() || JeaConfig.isToolDisabled(name)) continue;
            String key = name.toLowerCase(Locale.ROOT);
            if (!deduped.containsKey(key)) {
                deduped.put(key, t);
            }
        }
        return new ArrayList<AgentTool>(deduped.values());
    }

    private static String stageOrAutoExecute(
            PendingActionManager.ActionType type, String kindLabel, String desc, String target,
            String content, ScriptSafetyClassifier.SafetyReport report, EntityPlayer player) {
        ActionExecutionMode mode = JeaConfig.actionMode != null ? JeaConfig.actionMode : ActionExecutionMode.ASK;
        if (mode.shouldAutoExecute(report.riskLevel())) {
            String autoId = "auto-" + Long.toHexString(System.currentTimeMillis() & 0xFFFFFL);
            PendingActionManager.PendingAction action = new PendingActionManager.PendingAction(
                    autoId, type, desc, target, content, report, Instant.now());
            if (player instanceof EntityPlayerMP && !player.worldObj.isRemote) {
                MinecraftServer server = MinecraftServer.getServer();
                if (server != null) {
                    String res = ActionExecutor.executeOnServer(action, server, (EntityPlayerMP) player);
                    return "Auto-executed " + kindLabel + " (" + mode.getShortLabel() + " mode) | " + res;
                }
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
