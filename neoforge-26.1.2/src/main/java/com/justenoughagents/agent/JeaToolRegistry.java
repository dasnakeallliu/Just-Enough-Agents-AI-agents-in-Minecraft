package com.justenoughagents.agent;

import com.google.gson.JsonObject;
import com.justenoughagents.crafting.CraftingTreeResult;
import com.justenoughagents.crafting.CraftingTreeSolver;
import com.justenoughagents.crafting.MinecraftRecipeSource;
import com.justenoughagents.crafting.ModpackScriptInspector;
import com.justenoughagents.crafting.QuestAndPackInspector;
import com.justenoughagents.crafting.WorldAndTagInspector;
import com.justenoughagents.graph.GraphModel;
import com.justenoughagents.llm.LlmModels;
import com.justenoughagents.safety.FairPlayGuard;
import com.justenoughagents.safety.PathSandbox;
import com.justenoughagents.safety.PendingActionManager;
import com.justenoughagents.safety.ScriptSafetyClassifier;
import com.justenoughagents.storage.StorageAggregator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;
import net.minecraft.core.registries.BuiltInRegistries;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Registers the full modern Minecraft Agent tool suite (13 tools) working on both client and server.
 */
public final class JeaToolRegistry {
    private JeaToolRegistry() {
    }

    public static List<AgentTool> buildDefaultTools(
            Supplier<TargetInspector.TargetInfo> targetSupplier,
            Supplier<RecipeManager> recipeManagerSupplier,
            Supplier<RegistryAccess> registryAccessSupplier,
            Supplier<Player> playerSupplier,
            int storageScanRadius,
            int maxCommandBatch
    ) {
        return buildDefaultTools(targetSupplier, recipeManagerSupplier, registryAccessSupplier, playerSupplier, null, storageScanRadius, maxCommandBatch);
    }

    public static List<AgentTool> buildDefaultTools(
            Supplier<TargetInspector.TargetInfo> targetSupplier,
            Supplier<RecipeManager> recipeManagerSupplier,
            Supplier<RegistryAccess> registryAccessSupplier,
            Supplier<Player> playerSupplier,
            Supplier<java.nio.file.Path> worldDirSupplier,
            int storageScanRadius,
            int maxCommandBatch
    ) {
        List<AgentTool> tools = new ArrayList<>();

        // 1. Inspect looked-at block/entity
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "inspect_target",
                        "Inspects the Minecraft block or entity the player is currently looking at (registry ID, mod, blockstate properties, tags, NBT).",
                        List.of()
                );
            }

            @Override
            public String execute(JsonObject args) {
                TargetInspector.TargetInfo info = targetSupplier != null ? targetSupplier.get() : null;
                if (info == null) {
                    return "Player is not currently looking at any block or entity within reach.";
                }
                return info.toPromptContext();
            }
        });

        // 2. Player status (HP, hunger, coords, dimension, biome, time, weather, held items, effects)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "get_player_status",
                        "Gets the player's live status: coordinates (x,y,z), dimension, biome, time of day, weather, health, hunger, XP level, held items, and active status effects.",
                        List.of()
                );
            }

            @Override
            public String execute(JsonObject args) {
                Player p = playerSupplier.get();
                if (p == null) return "No player available in current context.";
                Level level = p.level();
                BlockPos pos = p.blockPosition();
                String dim = level.dimension().identifier().toString();
                String biome = level.getBiome(pos).unwrapKey().map(k -> k.identifier().toString()).orElse("unknown");
                long dayTime = level.getDefaultClockTime() % 24000L;
                String timeLabel = dayTime < 12000L ? "Day" : (dayTime < 13800L ? "Sunset" : (dayTime < 22200L ? "Night" : "Sunrise"));
                String weather = level.isThundering() ? "Thunderstorm" : (level.isRaining() ? "Raining" : "Clear");

                StringBuilder sb = new StringBuilder();
                sb.append("Player: ").append(p.getName().getString()).append("\n");
                sb.append(String.format("Position: [%d, %d, %d] in %s (biome: %s)\n", pos.getX(), pos.getY(), pos.getZ(), dim, biome));
                sb.append(String.format("Time: %d (%s) | Weather: %s\n", dayTime, timeLabel, weather));
                sb.append(String.format("Health: %.1f / %.1f | Food: %d/20 | XP Level: %d | Creative: %b\n",
                        p.getHealth(), p.getMaxHealth(), p.getFoodData().getFoodLevel(), p.experienceLevel, p.isCreative()));

                ItemStack main = p.getMainHandItem();
                ItemStack off = p.getOffhandItem();
                sb.append("Mainhand: ").append(main.isEmpty() ? "Empty" : main.getHoverName().getString() + " (" + BuiltInRegistries.ITEM.getKey(main.getItem()) + " x" + main.getCount() + ")\n");
                sb.append("Offhand: ").append(off.isEmpty() ? "Empty" : off.getHoverName().getString() + " (" + BuiltInRegistries.ITEM.getKey(off.getItem()) + " x" + off.getCount() + ")\n");

                if (!p.getActiveEffects().isEmpty()) {
                    sb.append("Active Effects: ");
                    List<String> effs = new ArrayList<>();
                    for (MobEffectInstance eff : p.getActiveEffects()) {
                        effs.add(eff.getEffect().value().getDisplayName().getString() + " " + (eff.getAmplifier() + 1) + " (" + (eff.getDuration() / 20) + "s)");
                    }
                    sb.append(String.join(", ", effs)).append("\n");
                }
                return sb.toString();
            }
        });

        // 3. Scan nearby entities (hostile monsters, passive mobs, players, items)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "scan_nearby_entities",
                        "Scans nearby entities around the player (hostile monsters, passive mobs, players, items) with registry IDs, counts, distances, and coordinates.",
                        List.of(
                                new LlmModels.ToolParameter("radius", "integer", "Search radius in blocks (default 32, max 64)", false),
                                new LlmModels.ToolParameter("filter", "string", "Optional filter: 'hostile', 'passive', 'all', or mob name/ID substring (default 'all')", false)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                Player p = playerSupplier.get();
                if (p == null) return "No player available.";
                int radius = args.has("radius") ? Math.min(64, Math.max(4, args.get("radius").getAsInt())) : 32;
                String filter = args.has("filter") ? args.get("filter").getAsString().trim().toLowerCase(Locale.ROOT) : "all";

                AABB box = p.getBoundingBox().inflate(radius);
                boolean privileged = FairPlayGuard.hasPrivilegedWorldVision(p);
                List<Entity> entities = p.level().getEntities(p, box, e ->
                        e.isAlive() && !e.isSpectator() && (privileged || FairPlayGuard.canPlayerSeeEntity(p, e)));
                entities.sort(Comparator.comparingDouble(e -> e.distanceToSqr(p)));

                Map<String, Integer> countsByType = new LinkedHashMap<>();
                List<String> details = new ArrayList<>();

                for (Entity e : entities) {
                    boolean isHostile = e instanceof Enemy;
                    Identifier key = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType());
                    String id = key != null ? key.toString() : "unknown";
                    String name = e.getDisplayName().getString();

                    if ("hostile".equals(filter) && !isHostile) continue;
                    if ("passive".equals(filter) && isHostile) continue;
                    if (!"all".equals(filter) && !"hostile".equals(filter) && !"passive".equals(filter)) {
                        if (!id.toLowerCase(Locale.ROOT).contains(filter) && !name.toLowerCase(Locale.ROOT).contains(filter)) {
                            continue;
                        }
                    }

                    countsByType.merge(id, 1, Integer::sum);
                    if (details.size() < 25) {
                        double dist = Math.sqrt(e.distanceToSqr(p));
                        BlockPos ep = e.blockPosition();
                        String hp = (e instanceof LivingEntity le) ? String.format(" HP:%.0f/%.0f", le.getHealth(), le.getMaxHealth()) : "";
                        details.add(String.format(" - %s (%s)%s [%s] dist=%.1fm at [%d,%d,%d]",
                                name, id, hp, isHostile ? "HOSTILE" : "neutral/passive", dist, ep.getX(), ep.getY(), ep.getZ()));
                    }
                }

                if (countsByType.isEmpty()) {
                    return "No visible matching entities found within " + radius + " blocks (filter=" + filter + ")."
                            + (privileged ? "" : " [Fair-Play Mode: hidden/occluded mobs & players are concealed.]");
                }
                StringBuilder sb = new StringBuilder();
                if (!privileged) {
                    sb.append("[Fair-Play Mode: showing ONLY entities in direct line-of-sight; hidden mobs/players behind walls are concealed.]\n");
                }
                sb.append("Nearby entities within ").append(radius).append("m (summary by type):\n");
                countsByType.forEach((k, v) -> sb.append(" - ").append(k).append(": ").append(v).append("\n"));
                sb.append("Closest entities:\n").append(String.join("\n", details));
                return sb.toString();
            }
        });

        // 4. Scan nearby blocks (find chests, ores, spawners, machines, CC computers, etc.)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "scan_nearby_blocks",
                        "Searches nearby blocks around the player by keyword or registry ID (e.g. 'chest', 'diamond_ore', 'spawner', 'computer', 'controller') and returns coordinates.",
                        List.of(
                                new LlmModels.ToolParameter("query", "string", "Block ID or keyword to search for (e.g. 'chest', 'furnace', 'iron_ore')", true),
                                new LlmModels.ToolParameter("radius", "integer", "Search radius in blocks (default 12, max 16)", false)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                Player p = playerSupplier.get();
                if (p == null) return "No player available.";
                String query = args.has("query") ? args.get("query").getAsString().trim().toLowerCase(Locale.ROOT) : "";
                if (query.isEmpty()) return "Error: query is required.";
                int r = args.has("radius") ? Math.min(16, Math.max(2, args.get("radius").getAsInt())) : 12;

                Level level = p.level();
                BlockPos origin = p.blockPosition();
                boolean privileged = FairPlayGuard.hasPrivilegedWorldVision(p);
                List<String> found = new ArrayList<>();

                for (int dx = -r; dx <= r && found.size() < 25; dx++) {
                    for (int dy = -Math.min(r, 8); dy <= Math.min(r, 8) && found.size() < 25; dy++) {
                        for (int dz = -r; dz <= r && found.size() < 25; dz++) {
                            BlockPos pos = origin.offset(dx, dy, dz);
                            BlockState state = level.getBlockState(pos);
                            if (state.isAir()) continue;
                            Identifier key = BuiltInRegistries.BLOCK.getKey(state.getBlock());
                            String id = key != null ? key.toString() : "";
                            if (id.toLowerCase(Locale.ROOT).contains(query)) {
                                if (!privileged && !FairPlayGuard.canPlayerSeeBlock(p, pos)) {
                                    continue;
                                }
                                double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
                                found.add(String.format(" - %s at [%d, %d, %d] (%.1fm)", id, pos.getX(), pos.getY(), pos.getZ(), dist));
                            }
                        }
                    }
                }
                String fairNote = privileged ? "" : "\n[Fair-Play Mode: only blocks in direct line-of-sight are shown; underground/hidden blocks are concealed.]";
                return found.isEmpty()
                        ? "No visible blocks matching '" + query + "' found within " + r + " blocks." + fairNote
                        : "Found " + found.size() + " visible block(s) matching '" + query + "':\n" + String.join("\n", found) + fairNote;
            }
        });

        // 5. List installed Forge mods
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "list_installed_mods",
                        "Lists loaded Minecraft Forge mods in the current modpack (optionally filtered by keyword).",
                        List.of(
                                new LlmModels.ToolParameter("filter", "string", "Optional keyword filter", false)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                String filter = args.has("filter") ? args.get("filter").getAsString().trim().toLowerCase(Locale.ROOT) : "";
                List<String> mods = new ArrayList<>();
                ModList.get().forEachModFile(mf -> mf.getModInfos().forEach(info -> {
                    String line = info.getDisplayName() + " (" + info.getModId() + " " + info.getVersion() + ")";
                    if (filter.isEmpty() || line.toLowerCase(Locale.ROOT).contains(filter)) {
                        mods.add(line);
                    }
                }));
                mods.sort(String::compareToIgnoreCase);
                if (mods.isEmpty()) return "No mods matched '" + filter + "'.";
                int cap = Math.min(mods.size(), 60);
                return "Installed mods (" + mods.size() + " total):\n - " + String.join("\n - ", mods.subList(0, cap));
            }
        });

        // 6. Sandboxed read of existing JEA scripts (.mcfunction / .lua)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "read_sandbox_script",
                        "Reads an existing script file from the safe jea_scripts/ folder so the agent can inspect or modify it.",
                        List.of(
                                new LlmModels.ToolParameter("file_name", "string", "Relative filename inside jea_scripts/ (e.g. 'bridge.mcfunction' or 'monitor.lua')", true)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                String name = args.has("file_name") ? args.get("file_name").getAsString().trim() : "";
                if (name.isEmpty()) return "Error: file_name is required.";
                try {
                    Path root = FMLPaths.GAMEDIR.get().resolve("jea_scripts");
                    Path target = PathSandbox.resolveSafePath(root, name, "");
                    if (!Files.isRegularFile(target)) {
                        return "File not found in jea_scripts/: " + name;
                    }
                    String content = Files.readString(target, StandardCharsets.UTF_8);
                    return content.length() > 4000 ? content.substring(0, 4000) + "\n...(truncated)" : content;
                } catch (Exception e) {
                    return "Cannot read file: " + e.getMessage();
                }
            }
        });

        // 7. Post waypoint / highlight note to player chat
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "post_waypoint",
                        "Posts a labeled coordinate waypoint or highlighted reminder directly into the player's chat.",
                        List.of(
                                new LlmModels.ToolParameter("label", "string", "Short waypoint label (e.g. 'Zombie Spawner')", true),
                                new LlmModels.ToolParameter("x", "integer", "X coordinate", true),
                                new LlmModels.ToolParameter("y", "integer", "Y coordinate", true),
                                new LlmModels.ToolParameter("z", "integer", "Z coordinate", true)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                Player p = playerSupplier.get();
                String label = args.has("label") ? args.get("label").getAsString() : "Waypoint";
                int x = args.has("x") ? args.get("x").getAsInt() : 0;
                int y = args.has("y") ? args.get("y").getAsInt() : 64;
                int z = args.has("z") ? args.get("z").getAsInt() : 0;
                String msg = String.format("[JEA Waypoint] %s -> [%d, %d, %d]", label, x, y, z);
                if (p != null) {
                    p.sendSystemMessage(Component.literal(msg));
                }
                return "Posted waypoint to chat: " + msg;
            }
        });

        // 8. Calculate crafting tree
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "calculate_crafting_tree",
                        "Calculates the full crafting tree and raw material breakdown for a Minecraft item ID using live vanilla+modded recipes, subtracting items available in Inventory, AE2, Refined Storage, Occultism, and Mekanism QIO.",
                        List.of(
                                new LlmModels.ToolParameter("item_id", "string", "Full item registry ID, e.g. 'minecraft:piston' or 'ae2:drive'", true),
                                new LlmModels.ToolParameter("quantity", "integer", "Number of items to craft (default 1)", false),
                                new LlmModels.ToolParameter("use_storage", "boolean", "Whether to subtract items from player inventory and modded storage (default true)", false)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                String itemId = args.has("item_id") ? args.get("item_id").getAsString().trim() : "";
                if (itemId.isEmpty()) return "Error: item_id is required.";
                if (!itemId.contains(":")) itemId = "minecraft:" + itemId;
                long qty = args.has("quantity") ? Math.max(1L, args.get("quantity").getAsLong()) : 1L;
                boolean useStorage = !args.has("use_storage") || args.get("use_storage").getAsBoolean();

                RecipeManager rm = recipeManagerSupplier.get();
                RegistryAccess ra = registryAccessSupplier.get();
                if (rm == null || ra == null) {
                    return "Error: RecipeManager not available in current context.";
                }

                MinecraftRecipeSource source = MinecraftRecipeSource.getCached(rm, ra);
                CraftingTreeSolver solver = new CraftingTreeSolver(source);
                StorageAggregator.StorageSnapshot snap = useStorage
                        ? StorageAggregator.collect(playerSupplier.get(), storageScanRadius)
                        : StorageAggregator.StorageSnapshot.empty();

                CraftingTreeResult result = solver.solve(itemId, qty, snap.totals(), snap.byItemAndSource());
                GraphModel.GraphStore.getInstance().addGraph(GraphModel.fromCraftingTree(result));
                return result.toAsciiSummary();
            }
        });

        // 9. Search recipes / item IDs
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "search_items",
                        "Searches loaded Minecraft and modded item registry IDs by keyword.",
                        List.of(
                                new LlmModels.ToolParameter("query", "string", "Keyword to search in item IDs or names", true)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                String q = args.has("query") ? args.get("query").getAsString() : "";
                MinecraftRecipeSource source = MinecraftRecipeSource.getCached(recipeManagerSupplier.get(), registryAccessSupplier.get());
                List<String> matches = source.searchItemIds(q, 25);
                return matches.isEmpty() ? "No items matched '" + q + "'." : "Matching items:\n - " + String.join("\n - ", matches);
            }
        });

        // 10. Check storage
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "check_storage",
                        "Checks available item counts across Player Inventory, nearby containers, AE2, Refined Storage, Occultism, and Mekanism QIO.",
                        List.of(
                                new LlmModels.ToolParameter("filter", "string", "Optional item ID or substring filter", false)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                String filter = args.has("filter") ? args.get("filter").getAsString().toLowerCase(Locale.ROOT) : "";
                StorageAggregator.StorageSnapshot snap = StorageAggregator.collect(playerSupplier.get(), storageScanRadius);
                StringBuilder sb = new StringBuilder();
                sb.append("Active storage sources: ").append(snap.activeSources().isEmpty() ? "None" : String.join(", ", snap.activeSources())).append("\n");
                int count = 0;
                for (Map.Entry<String, Long> e : snap.totals().entrySet()) {
                    if (!filter.isEmpty() && !e.getKey().toLowerCase(Locale.ROOT).contains(filter)) continue;
                    sb.append(" - ").append(e.getKey()).append(": ").append(e.getValue()).append("\n");
                    if (++count >= 40) {
                        sb.append("... (truncated)\n");
                        break;
                    }
                }
                return count == 0 ? sb + "No matching items found in accessible storage." : sb.toString();
            }
        });

        // 10b. Stock summary (bounded overview: Player Inventory -> Modded Storage -> Nearby Chests, ignoring Lootr)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "stock_summary",
                        "Concludes a bounded summary of available stock across Player Inventory, Modded Storage (AE2, Refined Storage, Occultism, Mekanism QIO — prioritized over chests), and Nearby Chests (ignoring Lootr). Strict upper limit: default 30, hard max 60.",
                        List.of(
                                new LlmModels.ToolParameter("filter", "string", "Optional item ID or keyword filter (e.g. 'ingot', 'ore', 'ae2')", false),
                                new LlmModels.ToolParameter("limit", "integer", "Max item entries to return across all sections (default 30, hard max 60)", false)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                String filter = args.has("filter") ? args.get("filter").getAsString() : "";
                int limit = args.has("limit")
                        ? args.get("limit").getAsInt()
                        : StorageAggregator.DEFAULT_STOCK_SUMMARY_LIMIT;
                StorageAggregator.StorageSnapshot snap = StorageAggregator.collect(playerSupplier.get(), storageScanRadius);
                return StorageAggregator.formatStockSummary(snap, filter, limit);
            }
        });

        // 11. Propose .mcfunction script (staged for safety approval)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "propose_mcfunction",
                        "Stages a Minecraft 1.20.1 .mcfunction datapack script for player safety review and 1-click approval before writing to disk.",
                        List.of(
                                new LlmModels.ToolParameter("file_name", "string", "Relative function file name, e.g. 'build_bridge.mcfunction'", true),
                                new LlmModels.ToolParameter("description", "string", "Short description of what this function does", true),
                                new LlmModels.ToolParameter("commands", "string", "Newline-separated Minecraft 1.20.1 commands (no leading slash required)", true)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                String fileName = args.has("file_name") ? args.get("file_name").getAsString() : "agent_script.mcfunction";
                String desc = args.has("description") ? args.get("description").getAsString() : "Generated .mcfunction";
                String content = args.has("commands") ? args.get("commands").getAsString() : "";
                ScriptSafetyClassifier.SafetyReport report = ScriptSafetyClassifier.classifyMinecraftCommands(content, maxCommandBatch);
                return stageOrAutoExecute(
                        PendingActionManager.ActionType.EXPORT_MCFUNCTION,
                        ".mcfunction",
                        desc,
                        fileName,
                        content,
                        report,
                        playerSupplier != null ? playerSupplier.get() : null
                );
            }
        });

        // 12. Propose direct MC command execution (staged for safety approval)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "propose_command",
                        "Stages one or more Minecraft 1.20.1 commands for player safety review and 1-click OP-gated approval before execution.",
                        List.of(
                                new LlmModels.ToolParameter("description", "string", "Short description of what these commands do", true),
                                new LlmModels.ToolParameter("commands", "string", "Newline-separated Minecraft commands", true)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                String desc = args.has("description") ? args.get("description").getAsString() : "Generated Minecraft command(s)";
                String content = args.has("commands") ? args.get("commands").getAsString() : "";
                ScriptSafetyClassifier.SafetyReport report = ScriptSafetyClassifier.classifyMinecraftCommands(content, maxCommandBatch);
                return stageOrAutoExecute(
                        PendingActionManager.ActionType.EXECUTE_COMMANDS,
                        "command batch",
                        desc,
                        "commands",
                        content,
                        report,
                        playerSupplier != null ? playerSupplier.get() : null
                );
            }
        });

        // 13. Propose ComputerCraft (CC: Tweaked) Lua script (staged for safety approval)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "propose_cc_lua",
                        "Stages a ComputerCraft (CC: Tweaked) Lua script for player safety review and 1-click approval before writing to a computer folder.",
                        List.of(
                                new LlmModels.ToolParameter("computer_id", "string", "ComputerCraft computer ID number (default '0')", false),
                                new LlmModels.ToolParameter("file_name", "string", "Lua filename, e.g. 'reactor_monitor.lua' or 'startup.lua'", true),
                                new LlmModels.ToolParameter("description", "string", "Short description of what the Lua script does", true),
                                new LlmModels.ToolParameter("lua_code", "string", "Complete ComputerCraft Lua source code", true)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                String compId = args.has("computer_id") ? args.get("computer_id").getAsString().trim() : "0";
                String fileName = args.has("file_name") ? args.get("file_name").getAsString().trim() : "jea_script.lua";
                String desc = args.has("description") ? args.get("description").getAsString() : "Generated CC Lua script";
                String code = args.has("lua_code") ? args.get("lua_code").getAsString() : "";
                ScriptSafetyClassifier.SafetyReport report = ScriptSafetyClassifier.classifyComputerCraftLua(code);
                return stageOrAutoExecute(
                        PendingActionManager.ActionType.EXPORT_CC_LUA,
                        "ComputerCraft Lua (Computer #" + compId + ", " + fileName + ")",
                        desc,
                        compId + ":" + fileName,
                        code,
                        report,
                        playerSupplier != null ? playerSupplier.get() : null
                );
            }
        });

        // 14. Inspect live RecipeManager recipes (outputs AND reverse uses, like JEI R/U)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "inspect_recipes",
                        "Reads live Minecraft RecipeManager recipes (vanilla + all modded machine recipes) to see exact recipes that produce an item ('output'), recipes that use an item as an ingredient ('uses'), or 'both'.",
                        List.of(
                                new LlmModels.ToolParameter("item_id", "string", "Full item registry ID, e.g. 'minecraft:piston' or 'mekanism:ingot_steel'", true),
                                new LlmModels.ToolParameter("mode", "string", "'output' (how to make it), 'uses' (what it is used in), or 'both' (default 'both')", false),
                                new LlmModels.ToolParameter("limit", "integer", "Max recipes per section (default 10, max 25)", false)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                String itemId = args.has("item_id") ? args.get("item_id").getAsString().trim() : "";
                if (itemId.isEmpty()) return "Error: item_id is required.";
                if (!itemId.contains(":")) itemId = "minecraft:" + itemId;
                String mode = args.has("mode") ? args.get("mode").getAsString().trim().toLowerCase(Locale.ROOT) : "both";
                int limit = args.has("limit") ? Math.min(25, Math.max(1, args.get("limit").getAsInt())) : 10;

                RecipeManager rm = recipeManagerSupplier.get();
                RegistryAccess ra = registryAccessSupplier.get();
                if (rm == null || ra == null) {
                    return "Error: RecipeManager not available in current context.";
                }

                MinecraftRecipeSource source = MinecraftRecipeSource.getCached(rm, ra);
                StringBuilder sb = new StringBuilder();
                if ("output".equals(mode) || "both".equals(mode)) {
                    sb.append(source.describeRecipesForOutput(itemId, limit));
                }
                if ("uses".equals(mode) || "both".equals(mode)) {
                    if (!sb.isEmpty()) sb.append("\n");
                    sb.append(source.describeRecipesUsingIngredient(itemId, limit));
                }
                return sb.toString();
            }
        });

        // 15. Search KubeJS & CraftTweaker modpack scripts
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "search_modpack_scripts",
                        "Searches across all KubeJS (kubejs/**/*.js) and CraftTweaker (scripts/**/*.zs) files in the modpack for custom recipes, removals, or item IDs.",
                        List.of(
                                new LlmModels.ToolParameter("query", "string", "Item ID, recipe ID, tag, or keyword to search for in KubeJS/CraftTweaker scripts", true)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                String query = args.has("query") ? args.get("query").getAsString().trim() : "";
                return ModpackScriptInspector.searchScripts(FMLPaths.GAMEDIR.get(), query, 30);
            }
        });

        // 16. List or read a KubeJS / CraftTweaker script file (read-only sandboxed)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "read_modpack_script",
                        "Lists all KubeJS/CraftTweaker scripts (when relative_path is omitted) or reads lines from a specific kubejs/**/*.js or scripts/**/*.zs file.",
                        List.of(
                                new LlmModels.ToolParameter("relative_path", "string", "Optional relative path like 'kubejs/server_scripts/recipes.js' or 'scripts/tweaks.zs'. Omit to list all scripts.", false),
                                new LlmModels.ToolParameter("start_line", "integer", "1-based starting line number (default 1)", false),
                                new LlmModels.ToolParameter("max_lines", "integer", "Number of lines to read (default 80, max 120)", false)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                Path gameDir = FMLPaths.GAMEDIR.get();
                String rel = args.has("relative_path") ? args.get("relative_path").getAsString().trim() : "";
                if (rel.isEmpty()) {
                    List<ModpackScriptInspector.ScriptFileInfo> files = ModpackScriptInspector.listScripts(gameDir, "");
                    if (files.isEmpty()) {
                        return "No KubeJS (kubejs/**/*.js) or CraftTweaker (scripts/**/*.zs) files found in this instance.";
                    }
                    StringBuilder sb = new StringBuilder("Modpack scripts (" + files.size() + " files):\n");
                    int cap = Math.min(files.size(), 50);
                    for (int i = 0; i < cap; i++) {
                        ModpackScriptInspector.ScriptFileInfo f = files.get(i);
                        sb.append(" - [").append(f.kind()).append("] ").append(f.relativePath())
                                .append(" (").append(f.sizeBytes()).append(" B)\n");
                    }
                    return sb.toString();
                }
                int start = args.has("start_line") ? args.get("start_line").getAsInt() : 1;
                int max = args.has("max_lines") ? args.get("max_lines").getAsInt() : 80;
                return ModpackScriptInspector.readScript(gameDir, rel, start, max);
            }
        });

        // 17. Inspect Ore Dictionary / Forge Tags (Item & Block tags + OreDict equivalents)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "inspect_ore_dictionary",
                        "Queries Minecraft 1.20.1 Forge Ore Dictionary (Item & Block Tags like #forge:ores/osmium, #forge:ingots/steel, #minecraft:planks) by item ID or tag keyword, showing all OreDict equivalents.",
                        List.of(
                                new LlmModels.ToolParameter("query", "string", "Item ID (e.g. 'minecraft:iron_ingot') or tag keyword (e.g. 'forge:ores/uranium', 'ingots/copper')", true),
                                new LlmModels.ToolParameter("limit", "integer", "Max matching tags to return (default 15, max 30)", false)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                String query = args.has("query") ? args.get("query").getAsString().trim() : "";
                int limit = args.has("limit") ? args.get("limit").getAsInt() : 15;
                return WorldAndTagInspector.inspectOreDictionary(query, limit);
            }
        });

        // 18. Inspect World Generation (Ore Y-levels, vein size, frequency, biomes, structures)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "inspect_worldgen",
                        "Queries live Minecraft 1.20.1 world generation registries (PlacedFeatures, OreConfiguration, Biomes, Structures) for vanilla and modded ore Y-levels, vein sizes, chunk counts, biomes, and structures.",
                        List.of(
                                new LlmModels.ToolParameter("query", "string", "Ore, block, feature, or structure keyword (e.g. 'diamond', 'osmium', 'uranium', 'ancient_debris', 'village')", true),
                                new LlmModels.ToolParameter("limit", "integer", "Max features to return (default 10, max 15)", false)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                String query = args.has("query") ? args.get("query").getAsString().trim() : "";
                int limit = args.has("limit") ? args.get("limit").getAsInt() : 10;
                return WorldAndTagInspector.inspectWorldgen(registryAccessSupplier.get(), query, limit);
            }
        });

        // 19. Create interactive visual node graph (crafting trees, factory automation plans, tech trees, base planning)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "create_graph",
                        "Creates an interactive visual node-and-edge flowchart/graph displayed in the player's JEA Graph tab (for crafting trees, factory automation plans, base planning, or modpack tech progression).",
                        List.of(
                                new LlmModels.ToolParameter("title", "string", "Short graph title (e.g. 'Mekanism 5x Ore Processing' or 'Base Build Plan')", true),
                                new LlmModels.ToolParameter("nodes_json", "string", "JSON array of nodes: [{\"id\":\"n1\",\"label\":\"Iron Ore\",\"subtitle\":\"Y:-64..72\",\"category\":\"resource\"}, ...] Categories: goal, step, machine, resource, done, warning, missing", true),
                                new LlmModels.ToolParameter("edges_json", "string", "JSON array of directed edges: [{\"from\":\"n1\",\"to\":\"n2\",\"label\":\"smelt\"}, ...]", true)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                String title = args.has("title") ? args.get("title").getAsString() : "Agent Plan";
                String nodesJson = args.has("nodes_json") ? args.get("nodes_json").getAsString() : "[]";
                String edgesJson = args.has("edges_json") ? args.get("edges_json").getAsString() : "[]";
                try {
                    GraphModel.GraphDocument doc = GraphModel.fromAgentJson(title, nodesJson, edgesJson);
                    if (doc.nodes().isEmpty()) {
                        return "Error: nodes_json must contain at least one node.";
                    }
                    GraphModel.GraphStore.getInstance().addGraph(doc);
                    return "Created visual graph '" + doc.title() + "' (" + doc.nodes().size() + " nodes, "
                            + doc.edges().size() + " edges). Tell the player they can open the 'Graph' tab to pan & zoom it!";
                } catch (Exception e) {
                    return "Failed to parse graph JSON: " + e.getMessage();
                }
            }
        });

        // 20. Inspect Quest Books (FTB Quests .snbt & Better Questing .json)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "inspect_quests",
                        "Reads FTB Quests (config/ftbquests/quests/chapters/*.snbt) and Better Questing (config/betterquesting/DefaultQuests.json) quest books. Leave query blank to list all chapters, or provide a keyword/item ID/chapter name to search quests.",
                        List.of(
                                new LlmModels.ToolParameter("query", "string", "Optional keyword, chapter name, or item ID (leave blank to list all quest chapters)", false),
                                new LlmModels.ToolParameter("limit", "integer", "Max matching quests to return (default 12, max 20)", false)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                String query = args.has("query") ? args.get("query").getAsString().trim() : "";
                int limit = args.has("limit") ? args.get("limit").getAsInt() : 12;
                return QuestAndPackInspector.inspectQuests(FMLPaths.GAMEDIR.get(), query, limit);
            }
        });

        // 20b. Inspect Completed Quests (player progress in FTB Quests & Better Questing)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "inspect_completed_quests",
                        "Checks which quests a player (or FTB Teams party) has completed or started in the active world (FTB Quests progress SNBT & Better Questing QuestProgress.json), enriched with quest titles and chapters. Defaults to the asking player.",
                        List.of(
                                new LlmModels.ToolParameter("player", "string", "Optional player name or UUID (defaults to asking player; blank on console summarizes all players)", false),
                                new LlmModels.ToolParameter("query", "string", "Optional filter by quest title, chapter, quest ID, or item ID", false),
                                new LlmModels.ToolParameter("status", "string", "Filter mode: 'completed' (default), 'in_progress', or 'all'", false),
                                new LlmModels.ToolParameter("limit", "integer", "Max quests to list per section (default 25, max 60)", false)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                Player p = playerSupplier != null ? playerSupplier.get() : null;
                String requested = args != null && args.has("player") && !args.get("player").isJsonNull()
                        ? args.get("player").getAsString().trim() : "";
                String livePlayerName = "";
                if (p != null) {
                    String pName = p.getName() != null ? p.getName().getString() : "";
                    String pUuid = p.getUUID() != null ? p.getUUID().toString() : "";
                    if (requested.isEmpty()) {
                        requested = pUuid;
                        livePlayerName = pName;
                    } else if (matchesPlayer(requested, pUuid, pName)) {
                        if (!pUuid.isEmpty()) requested = pUuid;
                        livePlayerName = pName;
                    }
                }
                String query = args != null && args.has("query") && !args.get("query").isJsonNull()
                        ? args.get("query").getAsString().trim() : "";
                String status = args != null && args.has("status") && !args.get("status").isJsonNull()
                        ? args.get("status").getAsString().trim() : "completed";
                int limit = args != null && args.has("limit") && !args.get("limit").isJsonNull()
                        ? args.get("limit").getAsInt() : 25;
                java.nio.file.Path worldDir = worldDirSupplier != null ? worldDirSupplier.get() : null;
                if (worldDir == null && p != null && p.level() != null && p.level().getServer() != null) {
                    worldDir = p.level().getServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT);
                }
                return QuestAndPackInspector.inspectCompletedQuests(
                        FMLPaths.GAMEDIR.get(), worldDir, requested, query, status, limit, livePlayerName);
            }
        });

        // 21. Read Modpack Creator Guide (jeapack.md)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "read_modpack_guide",
                        "Reads the modpack creator's `jeapack.md` notice/guide file (checked in <gameDir>/jeapack.md, config/jeapack.md, and kubejs/jeapack.md) containing pack-specific tips, progression rules, and author notes.",
                        List.of()
                );
            }

            @Override
            public String execute(JsonObject args) {
                String guide = QuestAndPackInspector.readJeapackGuide(FMLPaths.GAMEDIR.get(), 8000);
                return guide.isBlank()
                        ? "No `jeapack.md` file found in this modpack (checked <gameDir>/jeapack.md, config/jeapack.md, kubejs/jeapack.md)."
                        : "=== Modpack Creator Guide (jeapack.md) ===\n" + guide;
            }
        });

        // 22. Inspect Loot Tables & Drops (mob drops, block drops, chest loot, fishing/bartering, reverse item drop lookup, KubeJS/LootJS)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "inspect_loot_tables",
                        "Inspects Minecraft 1.20.1 vanilla, modded, and datapack loot tables & drops (mob drops, block drops, chest loot, fishing, piglin bartering, and KubeJS/LootJS scripts). Supports both forward lookup (what does a mob/block/chest drop?) and reverse lookup (which mobs/blocks/chests drop an item?).",
                        List.of(
                                new LlmModels.ToolParameter("query", "string", "Mob, block, chest, loot table ID, or item keyword (e.g. 'wither_skeleton', 'diamond_ore', 'end_city_treasure', 'blaze_rod', 'nether_star')", true),
                                new LlmModels.ToolParameter("mode", "string", "Search mode: 'auto' (default, searches both table IDs and dropped items), 'table' (by mob/block/chest name), or 'item' (reverse lookup: what drops this item?)", false),
                                new LlmModels.ToolParameter("limit", "integer", "Max matching loot tables to return (default 10, max 20)", false)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                String query = args.has("query") ? args.get("query").getAsString().trim() : "";
                String mode = args.has("mode") ? args.get("mode").getAsString().trim() : "auto";
                int limit = args.has("limit") ? args.get("limit").getAsInt() : 10;
                Player p = playerSupplier.get();
                net.minecraft.server.MinecraftServer server = p != null ? p.level().getServer() : null;
                if (server == null) {
                    try {
                        server = net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();
                    } catch (Throwable ignored) {
                    }
                }
                return LootTableInspector.inspectLootTables(server, FMLPaths.GAMEDIR.get(), query, mode, limit);
            }
        });

        // 23. Inspect Multiblocks & KubeJS Custom Multiblocks (GTCEu, Patchouli, Custom/Masterful Machinery, KubeJS startup/server scripts)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "inspect_multiblocks",
                        "Inspects modded multiblocks (GregTech CEu Modern, Patchouli, Custom/Masterful/Modular Machinery) and KubeJS custom multiblock scripts (FactoryBlockPattern, aisle, Patchouli/CustomMachinery JSONs). Returns dimensions, required blocks/counts, key legends, and layer-by-layer build patterns.",
                        List.of(
                                new LlmModels.ToolParameter("query", "string", "Multiblock name or keyword (e.g. 'electric_blast_furnace', 'distillation', 'altar', 'turbine', or leave blank to list available multiblocks)", false),
                                new LlmModels.ToolParameter("limit", "integer", "Max multiblocks to return (default 6, max 12)", false)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                String query = args.has("query") ? args.get("query").getAsString().trim() : "";
                int limit = args.has("limit") ? args.get("limit").getAsInt() : 6;
                return MultiblockInspector.inspectMultiblocks(FMLPaths.GAMEDIR.get(), query, limit);
            }
        });

        // 24. Type into JEI / EMI / active screen text bar or prefill chat bar to assist the player
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "type_in_text_bar",
                        "Types text into an in-game search/text bar to assist the player (JEI search bar e.g. '@create kinetic', EMI search bar, active screen EditBox like Creative/AE2/RS search, or prefills Minecraft chat without auto-sending).",
                        List.of(
                                new LlmModels.ToolParameter("text", "string", "The text to type into the bar (e.g. '@mekanism cable', 'diamond_pickaxe', or a chat draft)", true),
                                new LlmModels.ToolParameter("target", "string", "Target bar: 'auto' (default), 'jei', 'emi', 'screen', or 'chat'", false),
                                new LlmModels.ToolParameter("append", "boolean", "If true, appends to existing text instead of replacing it (default false)", false)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                String text = args.has("text") ? args.get("text").getAsString() : "";
                String target = args.has("target") ? args.get("target").getAsString().trim() : "auto";
                boolean append = args.has("append") && args.get("append").getAsBoolean();
                try {
                    Class<?> ctrl = Class.forName("com.justenoughagents.client.compat.TextBarController");
                    var method = ctrl.getMethod("typeIntoBar", String.class, String.class, boolean.class);
                    Object res = method.invoke(null, text, target, append);
                    return res != null ? res.toString() : "Done.";
                } catch (Throwable t) {
                    return "Text bar typing is only available on the Minecraft client.";
                }
            }
        });

        // 25. Set / Update / Clear Live HUD Task Tracker (pinned to top-right HUD window with live material counting)
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "set_task",
                        "Sets, updates, or clears the player's live HUD Task window (top-right corner). Automatically counts required materials across Player Inventory, Modded Storage Systems (AE2, RS, Occultism, Mekanism QIO — higher priority than chests), and Nearby Chests (ignoring Lootr chests).",
                        List.of(
                                new LlmModels.ToolParameter("action", "string", "Action: 'set' (default), 'complete_step', or 'clear'", false),
                                new LlmModels.ToolParameter("title", "string", "Short task title (e.g. 'Build Electric Blast Furnace')", false),
                                new LlmModels.ToolParameter("materials_json", "string", "JSON array of required items: [{\"item\":\"minecraft:iron_ingot\",\"label\":\"Iron Ingot\",\"required\":64}, ...]", false),
                                new LlmModels.ToolParameter("steps_json", "string", "Optional JSON array of checklist steps: [{\"text\":\"Place controller\",\"done\":false}, ...]", false),
                                new LlmModels.ToolParameter("step_number", "integer", "1-based step index when action='complete_step'", false)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                String action = args.has("action") ? args.get("action").getAsString().trim().toLowerCase() : "set";
                if ("clear".equals(action)) {
                    TaskTracker.getInstance().clearTask();
                    return "Cleared active HUD task.";
                }
                if ("complete_step".equals(action)) {
                    int idx = args.has("step_number") ? args.get("step_number").getAsInt() : 1;
                    boolean ok = TaskTracker.getInstance().markStepDone(idx, true);
                    return ok ? "Marked step #" + idx + " as done." : "No active task or invalid step_number " + idx + ".";
                }
                String title = args.has("title") ? args.get("title").getAsString() : "Active Task";
                String matsJson = args.has("materials_json") ? args.get("materials_json").getAsString() : "[]";
                String stepsJson = args.has("steps_json") ? args.get("steps_json").getAsString() : "[]";
                try {
                    TaskTracker.TaskDocument doc = TaskTracker.fromAgentJson(title, matsJson, stepsJson);
                    TaskTracker.getInstance().setActiveTask(doc);
                    Player p = playerSupplier != null ? playerSupplier.get() : null;
                    StorageAggregator.StorageSnapshot snap = p != null
                            ? StorageAggregator.collect(p, storageScanRadius)
                            : StorageAggregator.StorageSnapshot.empty();
                    return "Pinned task to top-right HUD window!\n" + TaskTracker.formatProgressSummary(doc, snap);
                } catch (Exception e) {
                    return "Failed to parse task JSON: " + e.getMessage();
                }
            }
        });

        // 26. Read other saved chat sessions from dedicated per-chat context storage
        tools.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "read_other_chats",
                        "Lists all saved chat sessions (action='list', default when chat_id and query are blank) or reads another saved chat's dedicated context storage (action='read' with chat_id or query, bounded to max 20 recent messages / 4000 chars).",
                        List.of(
                                new LlmModels.ToolParameter("action", "string", "Action: 'list' (default when chat_id and query are blank) or 'read'", false),
                                new LlmModels.ToolParameter("chat_id", "string", "Exact chat session ID to read (alphanumeric, '_' or '-' only)", false),
                                new LlmModels.ToolParameter("query", "string", "Optional chat title or ID keyword to find and read a saved chat", false),
                                new LlmModels.ToolParameter("max_messages", "integer", "Max recent messages to read (default 20, hard max 20)", false)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                String action = args != null && args.has("action") && !args.get("action").isJsonNull()
                        ? args.get("action").getAsString().trim() : "";
                String chatId = args != null && args.has("chat_id") && !args.get("chat_id").isJsonNull()
                        ? args.get("chat_id").getAsString().trim() : "";
                String query = args != null && args.has("query") && !args.get("query").isJsonNull()
                        ? args.get("query").getAsString().trim() : "";
                int maxMessages = args != null && args.has("max_messages") && !args.get("max_messages").isJsonNull()
                        ? args.get("max_messages").getAsInt() : 20;
                try {
                    return com.justenoughagents.network.ClientSessionState.getInstance()
                            .readOtherChats(action, chatId, query, maxMessages);
                } catch (Throwable t) {
                    return "Reading other chats is only available on the Minecraft client.";
                }
            }
        });

        // 27+. Third-party Addon Tools registered via JeaApi / JeaRegisterEvent
        for (com.justenoughagents.api.JeaAddonTool addonTool : com.justenoughagents.api.JeaApi.getRegisteredTools()) {
            List<LlmModels.ToolParameter> mappedParams = new ArrayList<>();
            if (addonTool.parameters() != null) {
                for (com.justenoughagents.api.JeaToolParameter p : addonTool.parameters()) {
                    mappedParams.add(new LlmModels.ToolParameter(p.name(), p.type(), p.description(), p.required()));
                }
            }
            LlmModels.ToolDefinition def = new LlmModels.ToolDefinition(
                    addonTool.name(),
                    addonTool.description() != null ? addonTool.description() : "Custom addon tool",
                    mappedParams
            );
            tools.add(new AgentTool() {
                @Override
                public LlmModels.ToolDefinition definition() {
                    return def;
                }

                @Override
                public String execute(JsonObject args) {
                    try {
                        Player p = playerSupplier != null ? playerSupplier.get() : null;
                        java.nio.file.Path gameDir = null;
                        try {
                            gameDir = FMLPaths.GAMEDIR.get();
                        } catch (Throwable ignored) {
                        }
                        com.justenoughagents.api.JeaToolContext ctx = new com.justenoughagents.api.JeaToolContext(
                                p,
                                recipeManagerSupplier != null ? recipeManagerSupplier.get() : null,
                                registryAccessSupplier != null ? registryAccessSupplier.get() : null,
                                gameDir,
                                p != null && !FairPlayGuard.hasPrivilegedWorldVision(p)
                        );
                        String res = addonTool.execute(args != null ? args : new JsonObject(), ctx);
                        return res != null ? res : "";
                    } catch (Throwable t) {
                        return "Addon tool '" + addonTool.name() + "' error: " + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
                    }
                }
            });
        }

        // Filter out disabled tools and guarantee zero duplicate tool registrations
        java.util.Set<String> seenNames = new java.util.HashSet<>();
        tools.removeIf(t -> t == null || t.definition() == null || t.definition().name() == null
                || com.justenoughagents.config.JeaModpackConfig.isToolDisabled(t.definition().name())
                || !seenNames.add(t.definition().name()));

        return tools;
    }

    private static String stageOrAutoExecute(
            PendingActionManager.ActionType type,
            String kindLabel,
            String desc,
            String target,
            String content,
            ScriptSafetyClassifier.SafetyReport report,
            Player player
    ) {
        com.justenoughagents.safety.ActionExecutionMode mode = com.justenoughagents.config.JeaClientConfig.getActionExecutionMode();
        if (mode.shouldAutoExecute(report.riskLevel())) {
            String autoId = "auto-" + Long.toHexString(System.currentTimeMillis() & 0xFFFFFL);
            PendingActionManager.PendingAction action = new PendingActionManager.PendingAction(
                    autoId, type, desc, target, content, report, java.time.Instant.now()
            );
            if (player instanceof net.minecraft.server.level.ServerPlayer sp && sp.level().getServer() != null) {
                String result = com.justenoughagents.safety.ActionExecutor.executeOnServer(
                        action, sp.level().getServer(), sp.createCommandSourceStack());
                return "Auto-executed " + kindLabel + " (" + mode.getShortLabel() + " mode) | Safety: "
                        + report.formatSummary() + " | Result: " + result;
            }
            String clientResult = "Dispatched to server for auto-execution.";
            try {
                if (net.neoforged.fml.loading.FMLEnvironment.getDist().isClient()) {
                    net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
                    if (mc != null && (mc.hasSingleplayerServer() || mc.getConnection() != null)) {
                        com.justenoughagents.network.JeaNetwork.sendToServer(
                                new com.justenoughagents.network.JeaNetwork.ApproveActionPacket(
                                        action.id(), action.type().name(), action.title(), action.targetPathOrComputerId(), action.content()
                                ));
                        clientResult = "Sent to server for immediate execution (" + mode.getShortLabel() + " mode).";
                    } else {
                        clientResult = com.justenoughagents.safety.ActionExecutor.exportToClientSandbox(action);
                    }
                }
            } catch (Throwable ignored) {
            }
            return "Auto-executed " + kindLabel + " (" + mode.getShortLabel() + " mode) | Safety: "
                    + report.formatSummary() + " | " + clientResult;
        }

        PendingActionManager.PendingAction staged = PendingActionManager.getInstance().stage(
                type, desc, target, content, report
        );
        return "Staged " + kindLabel + " for approval (Mode: " + mode.getShortLabel() + ")! ID=" + staged.id()
                + " | Safety: " + report.formatSummary()
                + " | Player can click Approve right in the Chat bar or run `/jea approve " + staged.id() + "`.";
    }

    private static boolean matchesPlayer(String requested, String playerUuid, String playerName) {
        if (requested == null || requested.isBlank()) return false;
        String reqTrim = requested.trim();
        if (playerName != null && !playerName.isBlank() && reqTrim.equalsIgnoreCase(playerName.trim())) {
            return true;
        }
        if (playerUuid != null && !playerUuid.isBlank()) {
            String normReq = reqTrim.toLowerCase(java.util.Locale.ROOT).replace("-", "");
            String normUuid = playerUuid.trim().toLowerCase(java.util.Locale.ROOT).replace("-", "");
            return !normReq.isEmpty() && normReq.equals(normUuid);
        }
        return false;
    }
}
