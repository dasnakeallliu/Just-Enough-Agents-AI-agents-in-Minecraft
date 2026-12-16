package com.justenoughagents.agent;

import com.google.gson.JsonObject;
import com.justenoughagents.api.JeaAddonTool;
import com.justenoughagents.api.JeaApi;
import com.justenoughagents.api.JeaToolContext;
import com.justenoughagents.api.JeaToolParameter;
import com.justenoughagents.config.JeaClientConfig;
import com.justenoughagents.config.JeaModpackConfig;
import com.justenoughagents.crafting.CraftingTreeResult;
import com.justenoughagents.crafting.CraftingTreeSolver;
import com.justenoughagents.crafting.MinecraftRecipeSource;
import com.justenoughagents.crafting.ModpackScriptInspector;
import com.justenoughagents.crafting.QuestAndPackInspector;
import com.justenoughagents.graph.GraphModel;
import com.justenoughagents.llm.LlmModels;
import com.justenoughagents.network.JeaNetwork;
import com.justenoughagents.safety.ActionExecutionMode;
import com.justenoughagents.safety.ActionExecutor;
import com.justenoughagents.safety.FairPlayGuard;
import com.justenoughagents.safety.PendingActionManager;
import com.justenoughagents.safety.ScriptSafetyClassifier;
import com.justenoughagents.storage.StorageAggregator;
import com.justenoughagents.util.Java8Compat;
import net.minecraft.block.BlockState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.crafting.RecipeManager;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.fml.server.ServerLifecycleHooks;
import net.minecraftforge.registries.ForgeRegistries;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

public final class JeaToolRegistry {
    private JeaToolRegistry() {
    }

    public static List<AgentTool> buildDefaultTools(
            final Supplier<TargetInspector.TargetInfo> lookTargetSupplier,
            final Supplier<RecipeManager> recipeManagerSupplier,
            final Supplier<PlayerEntity> playerSupplier,
            final int storageScanRadius,
            final int maxCommandBatch) {
        List<AgentTool> tools = new ArrayList<AgentTool>();

        // 1. Inspect looked-at target
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("inspect_target",
                        "Inspects the block or entity the player is currently looking at.",
                        Collections.<LlmModels.ToolParameter>emptyList());
            }

            @Override
            public String execute(JsonObject args) {
                TargetInspector.TargetInfo t = lookTargetSupplier != null ? lookTargetSupplier.get() : null;
                return t == null ? "Player is not looking at any block or entity within reach." : t.toPromptContext();
            }
        });

        // 2. Get player status
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("get_player_status",
                        "Gets player coordinates, health, hunger, dimension, and game mode.",
                        Collections.<LlmModels.ToolParameter>emptyList());
            }

            @Override
            public String execute(JsonObject args) {
                PlayerEntity p = playerSupplier != null ? playerSupplier.get() : null;
                if (p == null) return "Player unavailable.";
                BlockPos pos = p.blockPosition();
                return "Player: " + p.getName().getString()
                        + " | Pos: [" + pos.getX() + ", " + pos.getY() + ", " + pos.getZ() + "]"
                        + " | Dim: " + p.level.dimension().location()
                        + " | HP: " + String.format(Locale.ROOT, "%.1f/%.1f", p.getHealth(), p.getMaxHealth())
                        + " | Creative: " + p.isCreative();
            }
        });

        // 3. Scan nearby entities (Fair-Play protected)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("scan_nearby_entities",
                        "Lists nearby living entities within radius (respects Survival/non-OP line-of-sight).",
                        Java8Compat.listOf(new LlmModels.ToolParameter("radius", "integer", "Radius in blocks (default 24, max 48)", false)));
            }

            @Override
            public String execute(JsonObject args) {
                PlayerEntity p = playerSupplier != null ? playerSupplier.get() : null;
                if (p == null) return "Player unavailable.";
                int r = args.has("radius") ? Math.min(48, Math.max(4, args.get("radius").getAsInt())) : 24;
                boolean privileged = FairPlayGuard.hasPrivilegedWorldVision(p);
                AxisAlignedBB box = p.getBoundingBox().inflate(r);
                List<Entity> list = p.level.getEntities(p, box, e -> e.isAlive() && !e.isSpectator() && (privileged || FairPlayGuard.canPlayerSeeEntity(p, e)));
                if (list.isEmpty()) return "No visible entities within " + r + " blocks.";
                StringBuilder sb = new StringBuilder("Nearby visible entities (").append(list.size()).append("):\n");
                int shown = 0;
                for (Entity e : list) {
                    if (++shown > 25) break;
                    ResourceLocation id = ForgeRegistries.ENTITIES.getKey(e.getType());
                    BlockPos ep = e.blockPosition();
                    sb.append("- ").append(id).append(" at [").append(ep.getX()).append(",").append(ep.getY()).append(",").append(ep.getZ()).append("]\n");
                }
                return sb.toString().trim();
            }
        });

        // 4. Scan nearby blocks (Fair-Play protected)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("scan_nearby_blocks",
                        "Finds nearby blocks matching a keyword within radius (respects Survival/non-OP line-of-sight).",
                        Java8Compat.listOf(
                                new LlmModels.ToolParameter("query", "string", "Block ID substring (e.g. 'chest', 'furnace', 'ore')", true),
                                new LlmModels.ToolParameter("radius", "integer", "Radius (default 12, max 20)", false)));
            }

            @Override
            public String execute(JsonObject args) {
                PlayerEntity p = playerSupplier != null ? playerSupplier.get() : null;
                if (p == null) return "Player unavailable.";
                String q = args.has("query") ? args.get("query").getAsString().trim().toLowerCase(Locale.ROOT) : "";
                int r = args.has("radius") ? Math.min(20, Math.max(2, args.get("radius").getAsInt())) : 12;
                boolean privileged = FairPlayGuard.hasPrivilegedWorldVision(p);
                World level = p.level;
                BlockPos origin = p.blockPosition();
                StringBuilder sb = new StringBuilder();
                int found = 0;
                for (int dx = -r; dx <= r && found < 25; dx++) {
                    for (int dy = -Math.min(r, 8); dy <= Math.min(r, 8) && found < 25; dy++) {
                        for (int dz = -r; dz <= r && found < 25; dz++) {
                            BlockPos pos = origin.offset(dx, dy, dz);
                            BlockState st = level.getBlockState(pos);
                            if (st.isAir()) continue;
                            ResourceLocation key = ForgeRegistries.BLOCKS.getKey(st.getBlock());
                            if (key == null) continue;
                            if (!q.isEmpty() && !key.toString().toLowerCase(Locale.ROOT).contains(q)) continue;
                            if (!privileged && !FairPlayGuard.canPlayerSeeBlock(p, pos)) continue;
                            sb.append("- ").append(key).append(" at [").append(pos.getX()).append(",").append(pos.getY()).append(",").append(pos.getZ()).append("]\n");
                            found++;
                        }
                    }
                }
                return found == 0 ? "No visible blocks matching '" + q + "' within " + r + " blocks." : sb.toString().trim();
            }
        });

        // 5. Inspect live recipes
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("inspect_recipes",
                        "Reads live Minecraft 1.16.5 RecipeManager recipes producing or using an item.",
                        Java8Compat.listOf(
                                new LlmModels.ToolParameter("item_id", "string", "Full item ID e.g. 'minecraft:piston'", true),
                                new LlmModels.ToolParameter("mode", "string", "'output', 'uses', or 'both'", false)));
            }

            @Override
            public String execute(JsonObject args) {
                String id = args.has("item_id") ? args.get("item_id").getAsString().trim() : "";
                if (id.isEmpty()) return "item_id is required.";
                if (!id.contains(":")) id = "minecraft:" + id;
                String mode = args.has("mode") ? args.get("mode").getAsString().trim().toLowerCase(Locale.ROOT) : "both";
                MinecraftRecipeSource src = MinecraftRecipeSource.getCached(recipeManagerSupplier != null ? recipeManagerSupplier.get() : null);
                StringBuilder sb = new StringBuilder();
                if (!"uses".equals(mode)) sb.append(src.describeRecipesForOutput(id, 10)).append("\n");
                if (!"output".equals(mode)) sb.append(src.describeRecipesUsingIngredient(id, 10));
                return sb.toString().trim();
            }
        });

        // 6. Calculate crafting tree
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("calculate_crafting_tree",
                        "Calculates raw materials and crafting steps for an item, subtracting player inventory & storage.",
                        Java8Compat.listOf(
                                new LlmModels.ToolParameter("item_id", "string", "Target item ID e.g. 'minecraft:piston'", true),
                                new LlmModels.ToolParameter("quantity", "integer", "Quantity (default 1)", false)));
            }

            @Override
            public String execute(JsonObject args) {
                String id = args.has("item_id") ? args.get("item_id").getAsString().trim() : "";
                if (id.isEmpty()) return "item_id is required.";
                if (!id.contains(":")) id = "minecraft:" + id;
                long qty = args.has("quantity") ? Math.max(1L, args.get("quantity").getAsLong()) : 1L;
                MinecraftRecipeSource src = MinecraftRecipeSource.getCached(recipeManagerSupplier != null ? recipeManagerSupplier.get() : null);
                StorageAggregator.StorageSnapshot snap = StorageAggregator.collect(playerSupplier != null ? playerSupplier.get() : null, storageScanRadius);
                CraftingTreeResult res = new CraftingTreeSolver(src).solve(id, qty, snap.totals(), snap.byItemAndSource());
                return res.toAsciiSummary();
            }
        });

        // 7. Check storage
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("check_storage",
                        "Checks available item counts across Player Inventory, Modded Storage Adapters, and Nearby Chests (Lootr ignored).",
                        Java8Compat.listOf(new LlmModels.ToolParameter("filter", "string", "Optional item filter", false)));
            }

            @Override
            public String execute(JsonObject args) {
                String filter = args.has("filter") ? args.get("filter").getAsString().toLowerCase(Locale.ROOT) : "";
                StorageAggregator.StorageSnapshot snap = StorageAggregator.collect(playerSupplier != null ? playerSupplier.get() : null, storageScanRadius);
                StringBuilder sb = new StringBuilder("Sources: ").append(snap.activeSources()).append("\n");
                int c = 0;
                for (java.util.Map.Entry<String, Long> e : snap.totals().entrySet()) {
                    if (!filter.isEmpty() && !e.getKey().toLowerCase(Locale.ROOT).contains(filter)) continue;
                    sb.append("- ").append(e.getKey()).append(": ").append(e.getValue()).append("\n");
                    if (++c >= 40) break;
                }
                return c == 0 ? "No matching items in storage." : sb.toString().trim();
            }
        });

        // 8-10. Propose .mcfunction / command / CC Lua (supports 3-tier ActionExecutionMode!)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("propose_mcfunction",
                        "Creates a Minecraft 1.16.5 .mcfunction datapack script (respects Ask/Auto/Turbo mode).",
                        Java8Compat.listOf(
                                new LlmModels.ToolParameter("file_name", "string", "Relative file name e.g. 'welcome.mcfunction'", true),
                                new LlmModels.ToolParameter("description", "string", "Short description", true),
                                new LlmModels.ToolParameter("commands", "string", "Newline-separated commands", true)));
            }

            @Override
            public String execute(JsonObject args) {
                String fileName = args.has("file_name") ? args.get("file_name").getAsString() : "agent_script.mcfunction";
                String desc = args.has("description") ? args.get("description").getAsString() : "Generated .mcfunction";
                String content = args.has("commands") ? args.get("commands").getAsString() : "";
                ScriptSafetyClassifier.SafetyReport report = ScriptSafetyClassifier.classifyMinecraftCommands(content, maxCommandBatch);
                return stageOrAutoExecute(PendingActionManager.ActionType.EXPORT_MCFUNCTION, ".mcfunction", desc, fileName, content, report,
                        playerSupplier != null ? playerSupplier.get() : null);
            }
        });

        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("propose_command",
                        "Proposes Minecraft 1.16.5 commands (respects Ask/Auto/Turbo mode).",
                        Java8Compat.listOf(
                                new LlmModels.ToolParameter("description", "string", "Short description", true),
                                new LlmModels.ToolParameter("commands", "string", "Newline-separated commands", true)));
            }

            @Override
            public String execute(JsonObject args) {
                String desc = args.has("description") ? args.get("description").getAsString() : "Generated command(s)";
                String content = args.has("commands") ? args.get("commands").getAsString() : "";
                ScriptSafetyClassifier.SafetyReport report = ScriptSafetyClassifier.classifyMinecraftCommands(content, maxCommandBatch);
                return stageOrAutoExecute(PendingActionManager.ActionType.EXECUTE_COMMANDS, "command batch", desc, "commands", content, report,
                        playerSupplier != null ? playerSupplier.get() : null);
            }
        });

        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("propose_cc_lua",
                        "Proposes a ComputerCraft Lua script (respects Ask/Auto/Turbo mode).",
                        Java8Compat.listOf(
                                new LlmModels.ToolParameter("computer_id", "string", "Computer ID (default '0')", false),
                                new LlmModels.ToolParameter("file_name", "string", "Lua filename", true),
                                new LlmModels.ToolParameter("description", "string", "Short description", true),
                                new LlmModels.ToolParameter("lua_code", "string", "Lua source code", true)));
            }

            @Override
            public String execute(JsonObject args) {
                String compId = args.has("computer_id") ? args.get("computer_id").getAsString().trim() : "0";
                String fileName = args.has("file_name") ? args.get("file_name").getAsString().trim() : "jea_script.lua";
                String desc = args.has("description") ? args.get("description").getAsString() : "Generated CC Lua";
                String code = args.has("lua_code") ? args.get("lua_code").getAsString() : "";
                ScriptSafetyClassifier.SafetyReport report = ScriptSafetyClassifier.classifyComputerCraftLua(code);
                return stageOrAutoExecute(PendingActionManager.ActionType.EXPORT_CC_LUA, "CC Lua", desc, compId + ":" + fileName, code, report,
                        playerSupplier != null ? playerSupplier.get() : null);
            }
        });

        // 11. Loot tables, Multiblocks, Quests, Pack Guide, Modpack Scripts
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("inspect_loot_tables",
                        "Inspects loaded Minecraft 1.16.5 loot tables & KubeJS loot scripts.",
                        Java8Compat.listOf(new LlmModels.ToolParameter("query", "string", "Mob, block, chest, or item keyword", true)));
            }

            @Override
            public String execute(JsonObject args) {
                String q = args.has("query") ? args.get("query").getAsString().trim() : "";
                PlayerEntity p = playerSupplier != null ? playerSupplier.get() : null;
                MinecraftServer srv = p != null ? p.getServer() : ServerLifecycleHooks.getCurrentServer();
                return LootTableInspector.inspectLootTables(srv, FMLPaths.GAMEDIR.get(), q, 12);
            }
        });

        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("inspect_multiblocks",
                        "Inspects KubeJS / Custom Machinery / Masterful Machinery multiblock scripts and JSONs.",
                        Java8Compat.listOf(new LlmModels.ToolParameter("query", "string", "Multiblock keyword", false)));
            }

            @Override
            public String execute(JsonObject args) {
                String q = args.has("query") ? args.get("query").getAsString().trim() : "";
                return MultiblockInspector.inspectMultiblocks(FMLPaths.GAMEDIR.get(), q, 6);
            }
        });

        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("search_modpack_scripts",
                        "Searches KubeJS and CraftTweaker scripts in kubejs/ and scripts/.",
                        Java8Compat.listOf(new LlmModels.ToolParameter("query", "string", "Search keyword", true)));
            }

            @Override
            public String execute(JsonObject args) {
                String q = args.has("query") ? args.get("query").getAsString().trim() : "";
                return ModpackScriptInspector.searchScripts(FMLPaths.GAMEDIR.get(), q, 8);
            }
        });

        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("inspect_quests",
                        "Reads FTB Quests and Better Questing quest files.",
                        Java8Compat.listOf(new LlmModels.ToolParameter("query", "string", "Optional keyword", false)));
            }

            @Override
            public String execute(JsonObject args) {
                String q = args.has("query") ? args.get("query").getAsString().trim() : "";
                return QuestAndPackInspector.inspectQuests(FMLPaths.GAMEDIR.get(), q, 12);
            }
        });

        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("read_modpack_guide",
                        "Reads the modpack creator's jeapack.md guide.",
                        Collections.<LlmModels.ToolParameter>emptyList());
            }

            @Override
            public String execute(JsonObject args) {
                String g = QuestAndPackInspector.readJeapackGuide(FMLPaths.GAMEDIR.get(), 8000);
                return Java8Compat.isBlank(g) ? "No jeapack.md found." : g;
            }
        });

        // 16. Visual Graph & Live Task Tracker
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("create_graph",
                        "Creates an interactive visual node graph in the Graph tab & bottom-right Mini Graph HUD.",
                        Java8Compat.listOf(
                                new LlmModels.ToolParameter("title", "string", "Graph title", true),
                                new LlmModels.ToolParameter("nodes_json", "string", "JSON array of nodes", true),
                                new LlmModels.ToolParameter("edges_json", "string", "JSON array of edges", true)));
            }

            @Override
            public String execute(JsonObject args) {
                String title = args.has("title") ? args.get("title").getAsString() : "Agent Plan";
                String nodes = args.has("nodes_json") ? args.get("nodes_json").getAsString() : "[]";
                String edges = args.has("edges_json") ? args.get("edges_json").getAsString() : "[]";
                try {
                    GraphModel.GraphDocument doc = GraphModel.fromAgentJson(title, nodes, edges);
                    if (doc.nodes().isEmpty()) return "Error: nodes_json must have at least 1 node.";
                    GraphModel.GraphStore.getInstance().addGraph(doc);
                    return "Created visual graph '" + doc.title() + "' (" + doc.nodes().size() + " nodes).";
                } catch (Exception e) {
                    return "Failed to parse graph JSON: " + e.getMessage();
                }
            }
        });

        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("set_task",
                        "Sets, updates, or clears the live top-right Task Tracker HUD with prioritized material counting.",
                        Java8Compat.listOf(
                                new LlmModels.ToolParameter("action", "string", "'set', 'complete_step', or 'clear'", false),
                                new LlmModels.ToolParameter("title", "string", "Task title", false),
                                new LlmModels.ToolParameter("materials_json", "string", "JSON array of required items", false),
                                new LlmModels.ToolParameter("steps_json", "string", "JSON array of steps", false),
                                new LlmModels.ToolParameter("step_number", "integer", "1-based step index", false)));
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
                try {
                    TaskTracker.TaskDocument doc = TaskTracker.fromAgentJson(title, mats, steps);
                    TaskTracker.getInstance().setActiveTask(doc);
                    StorageAggregator.StorageSnapshot snap = StorageAggregator.collect(playerSupplier != null ? playerSupplier.get() : null, storageScanRadius);
                    return "Pinned task to top-right HUD!\n" + TaskTracker.formatProgressSummary(doc, snap);
                } catch (Exception e) {
                    return "Failed to parse task JSON: " + e.getMessage();
                }
            }
        });

        // 18. Type into JEI / screen / chat bar
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("type_in_text_bar",
                        "Types text into JEI search bar, active screen text box, or prefills Minecraft chat.",
                        Java8Compat.listOf(
                                new LlmModels.ToolParameter("text", "string", "Text to type", true),
                                new LlmModels.ToolParameter("target", "string", "'auto', 'jei', 'screen', or 'chat'", false),
                                new LlmModels.ToolParameter("append", "boolean", "Append instead of replace", false)));
            }

            @Override
            public String execute(JsonObject args) {
                String text = args.has("text") ? args.get("text").getAsString() : "";
                String target = args.has("target") ? args.get("target").getAsString().trim() : "auto";
                boolean append = args.has("append") && args.get("append").getAsBoolean();
                try {
                    Class<?> ctrl = Class.forName("com.justenoughagents.client.compat.TextBarController");
                    Object res = ctrl.getMethod("typeIntoBar", String.class, String.class, boolean.class).invoke(null, text, target, append);
                    return res != null ? res.toString() : "Done.";
                } catch (Throwable t) {
                    return "Text bar typing is only available on the Minecraft client.";
                }
            }
        });

        // Third-party Addon tools
        for (final JeaAddonTool addonTool : JeaApi.getRegisteredTools()) {
            List<LlmModels.ToolParameter> mapped = new ArrayList<LlmModels.ToolParameter>();
            if (addonTool.parameters() != null) {
                for (JeaToolParameter p : addonTool.parameters()) {
                    mapped.add(new LlmModels.ToolParameter(p.name(), p.type(), p.description(), p.required()));
                }
            }
            final LlmModels.ToolDefinition def = new LlmModels.ToolDefinition(
                    addonTool.name(), addonTool.description() != null ? addonTool.description() : "Custom addon tool", mapped);
            tools.add(new AgentTool() {
                @Override public LlmModels.ToolDefinition definition() { return def; }
                @Override
                public String execute(JsonObject args) {
                    try {
                        PlayerEntity p = playerSupplier != null ? playerSupplier.get() : null;
                        Path gd = null;
                        try { gd = FMLPaths.GAMEDIR.get(); } catch (Throwable ignored) {}
                        JeaToolContext ctx = new JeaToolContext(p, recipeManagerSupplier != null ? recipeManagerSupplier.get() : null, gd,
                                p != null && !FairPlayGuard.hasPrivilegedWorldVision(p));
                        String r = addonTool.execute(args != null ? args : new JsonObject(), ctx);
                        return r != null ? r : "";
                    } catch (Throwable t) {
                        return "Addon tool '" + addonTool.name() + "' error: " + t.getMessage();
                    }
                }
            });
        }

        tools.removeIf(t -> t != null && t.definition() != null && JeaModpackConfig.isToolDisabled(t.definition().name()));
        return tools;
    }

    private static String stageOrAutoExecute(PendingActionManager.ActionType type, String kindLabel, String desc,
                                             String target, String content, ScriptSafetyClassifier.SafetyReport report,
                                             PlayerEntity player) {
        final ActionExecutionMode mode = JeaClientConfig.getActionExecutionMode();
        if (mode.shouldAutoExecute(report.riskLevel())) {
            String autoId = "auto-" + Long.toHexString(System.currentTimeMillis() & 0xFFFFFL);
            final PendingActionManager.PendingAction action = new PendingActionManager.PendingAction(
                    autoId, type, desc, target, content, report, Instant.now());
            if (player != null && player.getServer() != null) {
                String result = ActionExecutor.executeOnServer(action, player.getServer(), player.createCommandSourceStack());
                return "Auto-executed " + kindLabel + " (" + mode.getShortLabel() + " mode) | Safety: " + report.formatSummary() + " | Result: " + result;
            }
            final String[] clientRes = new String[]{"Dispatched for auto-execution."};
            try {
                DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> {
                    net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
                    if (mc != null && (mc.hasSingleplayerServer() || mc.getConnection() != null)) {
                        JeaNetwork.sendToServer(new JeaNetwork.ApproveActionPacket(
                                action.id(), action.type().name(), action.title(), action.targetPathOrComputerId(), action.content()));
                        clientRes[0] = "Sent to server for immediate execution (" + mode.getShortLabel() + " mode).";
                    } else {
                        clientRes[0] = ActionExecutor.exportToClientSandbox(action);
                    }
                });
            } catch (Throwable ignored) {
            }
            return "Auto-executed " + kindLabel + " (" + mode.getShortLabel() + " mode) | Safety: " + report.formatSummary() + " | " + clientRes[0];
        }
        PendingActionManager.PendingAction staged = PendingActionManager.getInstance().stage(type, desc, target, content, report);
        return "Staged " + kindLabel + " for approval (Mode: " + mode.getShortLabel() + ")! ID=" + staged.id()
                + " | Safety: " + report.formatSummary();
    }
}
