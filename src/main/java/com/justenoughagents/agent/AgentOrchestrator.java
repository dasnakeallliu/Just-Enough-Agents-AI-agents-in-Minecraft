package com.justenoughagents.agent;

import com.justenoughagents.llm.ContextTokenTracker;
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

    public static final int DEFAULT_MAX_STEPS = 20;
    public static final int MAX_ALLOWED_STEPS = 20;

    public static final String DEFAULT_SYSTEM_PROMPT = """
            You are Just Enough Agents (JEA), an autonomous Minecraft 1.20.1 Forge AI Agent embedded in the live game.

            ## Response Format & Inline Item Icons
            - Keep answers concise, structured, and directly useful in-game using Markdown (`# headings`, `**bold**`, `*italic*`, `` `code` ``, `- bullets`).
            - Whenever you mention a Minecraft or modded item/block, include its exact registry ID (e.g. `minecraft:piston`, `ae2:drive`, or `[item:minecraft:diamond]`) so the in-game UI automatically renders its live item icon inline.

            ## Mandatory Recipe, Script & Quest Verification
            - **ALWAYS verify against the live game BEFORE answering any recipe, crafting, acquisition, machine, or progression question:**
              1. Call the live recipe registry first (`inspect_recipes` and/or `calculate_crafting_tree`). NEVER answer from vanilla or generic mod memory alone.
              2. Call `search_modpack_scripts` (and `read_modpack_script` on matching files) to check KubeJS (`kubejs/**/*.js`) and CraftTweaker (`scripts/**/*.zs`) overrides, removals, tags, custom machine recipes, or stage gates before giving a final answer.
              3. If a script modifies/removes a recipe or differs from vanilla/default, explicitly follow and cite both the live recipe registry result and the script file path. Never claim a recipe is unchanged, vanilla, or unavailable until both have been checked (or reported absent).
              4. Whenever asked about quest completion, player progress, or what to do next, call `inspect_completed_quests` (and `inspect_quests` for full quest details) before answering.

            ## Tool Discipline
            - Inspect live game data with tools before guessing:
              - `inspect_target` for full blockstate properties, tags, NBT, and Jade data of the looked-at target (the attached `[Target: ...]` line is only a short summary).
              - `stock_summary` for bounded inventory/storage summaries across Player Inventory, Modded Storage (AE2/RS/Occultism/QIO > Nearby Chests; Lootr ignored). Always pass `filter` or `source` for large networks and respect the item cap.
              - `inspect_recipes` / `calculate_crafting_tree` for live vanilla+modded recipes & crafting trees; `inspect_ore_dictionary`, `inspect_worldgen`, `inspect_loot_tables`, `inspect_multiblocks`, `inspect_quests`, `inspect_completed_quests`, `read_modpack_guide`, `search_modpack_scripts` / `read_modpack_script` for modpack data.
              - `get_player_status`, `scan_nearby_entities`, `scan_nearby_blocks`, `list_installed_mods` for live world awareness.
              - `type_in_text_bar` to help the player search in JEI/EMI/terminals or prefill chat; `set_task` to pin a live HUD checklist; `create_graph` for visual flowcharts/tech trees.
              - `read_other_chats` to list or read saved context from other chat sessions when the player references another chat.

            ## Safety & Fair-Play Rules
            - For any world-mutating action or script, call `propose_command`, `propose_mcfunction`, or `propose_cc_lua` so it enters the safety/approval flow. Never claim a command ran or file was written before approval.
            - Use targeted Minecraft 1.20.1 selectors (e.g. `kill @e[type=minecraft:zombie,distance=..48]`), never unfiltered `kill @e`.
            - Fair-Play: In Survival/Adventure without OP/cheats, never act as X-Ray or ESP/Radar — only report blocks, mobs, and players in direct line-of-sight.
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
        return runAgentAsync(config, conversationHistory, tools, maxSteps, onStatusUpdate, onTextDelta, null);
    }

    public static CompletableFuture<String> runAgentAsync(
            LlmModels.LlmConfig config,
            List<LlmModels.ChatMessage> conversationHistory,
            List<AgentTool> tools,
            int maxSteps,
            Consumer<String> onStatusUpdate,
            Consumer<String> onTextDelta,
            Consumer<String> onThinkingUpdate
    ) {
        return runAgentAsync(config, conversationHistory, tools, maxSteps, onStatusUpdate, onTextDelta, onThinkingUpdate, null);
    }

    public static CompletableFuture<String> runAgentAsync(
            LlmModels.LlmConfig config,
            List<LlmModels.ChatMessage> conversationHistory,
            List<AgentTool> tools,
            int maxSteps,
            Consumer<String> onStatusUpdate,
            Consumer<String> onTextDelta,
            Consumer<String> onThinkingUpdate,
            Consumer<Integer> onPromptTokensReported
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
                    if (t == null || t.definition() == null || t.definition().name() == null) continue;
                    String name = t.definition().name();
                    if (!toolMap.containsKey(name)) {
                        toolMap.put(name, t);
                        toolDefs.add(t.definition());
                    }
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
            int steps = Math.max(1, Math.min(maxSteps > 0 ? maxSteps : DEFAULT_MAX_STEPS, MAX_ALLOWED_STEPS));
            String lastText = "";
            StringBuilder accumulatedThinking = new StringBuilder();

            try {
                for (int step = 0; step < steps; step++) {
                    if (onStatusUpdate != null) {
                        onStatusUpdate.accept(step == 0
                                ? "Thinking with " + config.providerType().getDisplayName() + " (" + config.model() + ")..."
                                : "Processing tool results (step " + (step + 1) + "/" + steps + ")...");
                    }

                    LlmModels.LlmRequest request = new LlmModels.LlmRequest(config, messages, toolDefs);
                    LlmModels.LlmResponse response = client.chat(request, null);

                    if (onPromptTokensReported != null) {
                        int promptTokens = ContextTokenTracker.extractPromptTokens(response);
                        if (promptTokens > 0) {
                            onPromptTokensReported.accept(promptTokens);
                        }
                    }

                    if (response.hasThinking()) {
                        if (!accumulatedThinking.isEmpty()) {
                            accumulatedThinking.append("\n---\n");
                        }
                        accumulatedThinking.append(response.thinking().trim());
                        if (onThinkingUpdate != null) {
                            onThinkingUpdate.accept(accumulatedThinking.toString());
                        }
                    }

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
