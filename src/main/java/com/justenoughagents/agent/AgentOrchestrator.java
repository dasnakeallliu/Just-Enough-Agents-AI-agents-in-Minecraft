package com.justenoughagents.agent;

import com.justenoughagents.llm.LlmClient;
import com.justenoughagents.llm.LlmClientFactory;
import com.justenoughagents.llm.LlmErrorTranslator;
import com.justenoughagents.llm.LlmModels;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Asynchronous ReAct / tool-calling AI Agent orchestrator.
 * Runs off the Minecraft main thread and streams status updates + final answer back via callbacks.
 */
public final class AgentOrchestrator {
    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "JEA-Agent-Worker");
        t.setDaemon(true);
        return t;
    });

    public static final String DEFAULT_SYSTEM_PROMPT = """
            You are Just Enough Agents (JEA), an autonomous Minecraft 1.20.1 Forge AI Agent embedded directly in the live game.
            You have real-time tools to sense the world, inspect blocks/entities/player status, scan nearby mobs & blocks, check installed mods, calculate live vanilla+modded crafting trees (subtracting Inventory, AE2, Refined Storage, Occultism, and Mekanism QIO), read existing scripts, post HUD waypoints, and propose Minecraft 1.20.1 commands (.mcfunction) or ComputerCraft (CC: Tweaked) Lua scripts.

            Rules:
            - Actively call your tools to inspect the real world before answering or acting (e.g. call `inspect_recipes` to verify exact live vanilla/modded recipes & item uses, `inspect_loot_tables` for mob drops, block drops, chest loot, and where to farm specific items, `inspect_multiblocks` for GregTech CEu / Patchouli / Custom Machinery / KubeJS custom multiblock build patterns & block counts, `type_in_text_bar` to type search queries directly into JEI/EMI/terminal search bars or prefill chat for the player, `set_task` to pin a live material & checklist tracker to the player's top-right HUD window, `inspect_ore_dictionary` for Forge tags & OreDict equivalents, `inspect_worldgen` for ore Y-levels, vein sizes, biomes & structures, `inspect_quests` to read FTB Quests / Better Questing progression & quest items, `read_modpack_guide` for the pack author's `jeapack.md`, `create_graph` whenever the player asks for a visual diagram, factory plan, tech tree, or crafting flowchart, `search_modpack_scripts` / `read_modpack_script` to check KubeJS & CraftTweaker modpack recipe tweaks, `scan_nearby_entities` before proposing monster-clearing commands, `get_player_status` for coords/biome/health, `scan_nearby_blocks` to locate chests/machines/ores, `list_installed_mods` for modpack-aware answers).
            - Keep final explanations concise, accurate, and directly useful in-game.
            - For any in-game action or script (like killing nearby monsters, teleporting, building, writing .mcfunction or CC Lua), call `propose_command`, `propose_mcfunction`, or `propose_cc_lua` so it passes the safety check and appears in the player's 1-click Approve bar.
            - Prefer targeted, safe Minecraft 1.20.1 selectors (e.g. `kill @e[type=minecraft:zombie,distance=..48]` or specific hostile mob types found via `scan_nearby_entities`) rather than unfiltered `kill @e` which would kill villagers, pets, item frames, and armor stands!
            - Never claim a command was already executed or a file was written until the player clicks Approve.
            - Fair-Play Rule: In Survival/Adventure mode without OP/cheats, never act as X-Ray or ESP/Radar — only report blocks, mobs, and players that the player can visibly see in direct line-of-sight.
            """;

    public static String modelNotPluggedMessage() {
        return LlmErrorTranslator.notPluggedMessage();
    }

    private AgentOrchestrator() {
    }

    public static CompletableFuture<String> runAgentAsync(
            LlmModels.LlmConfig config,
            List<LlmModels.ChatMessage> conversationHistory,
            List<AgentTool> tools,
            int maxSteps,
            Consumer<String> onStatusUpdate,
            Consumer<String> onTextDelta
    ) {
        return CompletableFuture.supplyAsync(() -> {
            if (config == null || config.providerType() == null
                    || (config.providerType().requiresApiKey() && (config.apiKey() == null || config.apiKey().isBlank()))) {
                String msg = modelNotPluggedMessage();
                if (onTextDelta != null) onTextDelta.accept(msg);
                return msg;
            }

            Map<String, AgentTool> toolMap = new LinkedHashMap<>();
            List<LlmModels.ToolDefinition> toolDefs = new ArrayList<>();
            if (tools != null) {
                for (AgentTool t : tools) {
                    toolMap.put(t.definition().name(), t);
                    toolDefs.add(t.definition());
                }
            }

            List<LlmModels.ChatMessage> messages = new ArrayList<>();
            String skillsSection = "";
            String packGuideSection = "";
            String modpackConfigSection = "";
            String addonContextSection = "";
            try {
                java.nio.file.Path gameDir = net.minecraftforge.fml.loading.FMLPaths.GAMEDIR.get();
                modpackConfigSection = com.justenoughagents.config.JeaModpackConfig.buildModpackPromptHeader();
                skillsSection = SkillManager.buildActiveSkillsPromptSection(gameDir, 6000);
                packGuideSection = com.justenoughagents.crafting.QuestAndPackInspector.buildJeapackPromptSection(gameDir, 4000);
                addonContextSection = com.justenoughagents.api.JeaApi.buildAddonContextPromptSection(gameDir, 4000);
            } catch (Throwable ignored) {
            }
            messages.add(LlmModels.ChatMessage.system(DEFAULT_SYSTEM_PROMPT + modpackConfigSection + packGuideSection + addonContextSection + skillsSection));
            messages.addAll(conversationHistory);

            LlmClient client = LlmClientFactory.create(config.providerType());
            int steps = Math.max(1, maxSteps);
            String lastText = "";

            try {
                for (int step = 0; step < steps; step++) {
                    if (onStatusUpdate != null) {
                        onStatusUpdate.accept(step == 0
                                ? "Thinking with " + config.providerType().getDisplayName() + " (" + config.model() + ")..."
                                : "Processing tool results (step " + (step + 1) + "/" + steps + ")...");
                    }

                    LlmModels.LlmRequest request = new LlmModels.LlmRequest(config, messages, toolDefs);
                    LlmModels.LlmResponse response = client.chat(request, null);

                    if (response.text() != null && !response.text().isBlank()) {
                        lastText = response.text();
                    }

                    if (!response.hasToolCalls()) {
                        String clean = (lastText == null || lastText.isBlank() || "null".equalsIgnoreCase(lastText.trim()))
                                ? modelNotPluggedMessage()
                                : lastText;
                        if (onTextDelta != null) {
                            onTextDelta.accept(clean);
                        }
                        return clean;
                    }

                    messages.add(LlmModels.ChatMessage.assistantWithTools(response.text(), response.toolCalls()));

                    for (LlmModels.ToolCall call : response.toolCalls()) {
                        AgentTool tool = toolMap.get(call.name());
                        String result;
                        if (tool == null) {
                            result = "Error: Unknown tool '" + call.name() + "'";
                        } else {
                            if (onStatusUpdate != null) {
                                onStatusUpdate.accept("Running tool: " + call.name() + "...");
                            }
                            try {
                                result = tool.execute(call.arguments());
                            } catch (Exception ex) {
                                result = "Tool '" + call.name() + "' failed: " + ex.getMessage();
                            }
                        }
                        messages.add(LlmModels.ChatMessage.toolResult(call.id(), call.name(), result));
                    }
                }

                String fallback = lastText.isBlank()
                        ? "Agent reached max tool-calling steps (" + steps + "). Check Pending Actions or refine your prompt."
                        : lastText;
                if (onTextDelta != null) onTextDelta.accept(fallback);
                return fallback;
            } catch (Exception e) {
                String err = LlmErrorTranslator.translate(config.providerType().getDisplayName(), e);
                if (onTextDelta != null) onTextDelta.accept(err);
                return err;
            }
        }, EXECUTOR);
    }
}
