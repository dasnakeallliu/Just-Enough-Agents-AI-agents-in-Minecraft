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
            You are Just Enough Agents (JEA), an autonomous Minecraft 1.21.1 NeoForge AI Agent embedded in the live game.

            Core Rules:
            0. Mandatory Live Recipe, Script & Quest Verification:
               - Before answering ANY recipe, crafting, acquisition, machine, or progression question:
                 (a) ALWAYS call the live recipe registry first (`inspect_recipes` and/or `calculate_crafting_tree`). NEVER answer from vanilla or generic mod memory alone.
                 (b) ALWAYS call `search_modpack_scripts` (and `read_modpack_script` on matching files) to inspect KubeJS (`kubejs/**/*.js`) and CraftTweaker (`scripts/**/*.zs`) overrides, removals, tags, custom machine recipes, or stage gates before answering.
                 (c) If a script modifies or removes a recipe, explicitly cite both the live recipe registry output and the script file path. Never claim a recipe is vanilla, unchanged, or unavailable until both have been checked (or reported absent).
                 (d) Whenever asked about completed quests, player progress, or what to do next, ALWAYS call `inspect_completed_quests` (and `inspect_quests` for details) first.
            1. Tool Discipline:
               - Always inspect live game data before guessing: `inspect_target` (deep NBT/properties/Jade of looked-at target), `inspect_recipes`, `calculate_crafting_tree`, `inspect_loot_tables`, `inspect_multiblocks`, `inspect_ore_dictionary`, `inspect_worldgen`, `inspect_quests`, `inspect_completed_quests`, `read_modpack_guide`, `search_modpack_scripts`, `read_modpack_script`, `get_player_status`, `scan_nearby_entities`, `scan_nearby_blocks`, `list_installed_mods`.
               - Use `type_in_text_bar` to help the player search JEI/EMI/terminals or prefill chat. Use `set_task` for HUD checklists and `create_graph` for flowcharts/factory plans.
               - Use `read_other_chats` (`action="list"` or `chat_id`/`query`) when the player references another saved chat session's context.
               - For any world/file action, call `propose_command`, `propose_mcfunction`, or `propose_cc_lua` with targeted Minecraft 1.21.1 selectors (never unfiltered `kill @e`). Never claim an action ran until the player approves it.
            2. Bounded Stock Browsing:
               - Call `stock_summary` (default limit 30, hard max 60) to summarize Player Inventory, Modded Storage (AE2/RS/Occultism/QIO prioritized over chests), and Nearby Chests (Lootr ignored).
               - Use `check_storage` with a `filter` when checking specific items. Never request unbounded inventory dumps.
            3. Item ID Formatting & Markdown:
               - When naming specific Minecraft or modded items/blocks, include their exact registry ID (e.g. `minecraft:piston` or `[item:minecraft:diamond]`) so the in-game UI renders inline item icons.
               - Keep answers concise and structured using clean Markdown (`# headings`, `**bold**`, `*italic*`, `` `code` ``, `- bullets`).
            4. Fair-Play Rule:
               - In Survival/Adventure mode without OP/cheats, never act as X-Ray or ESP/Radar — only report blocks, mobs, and players in direct line-of-sight.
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
            Consumer<Integer> onPromptTokensUpdate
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
                    if (t == null || t.definition() == null) continue;
                    String key = t.definition().name();
                    if (!toolMap.containsKey(key)) {
                        toolMap.put(key, t);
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
                java.nio.file.Path gameDir = net.neoforged.fml.loading.FMLPaths.GAMEDIR.get();
                modpackConfigSection = com.justenoughagents.config.JeaModpackConfig.buildModpackPromptHeader();
                skillsSection = SkillManager.buildActiveSkillsPromptSection(gameDir, 6000);
                packGuideSection = com.justenoughagents.crafting.QuestAndPackInspector.buildJeapackPromptSection(gameDir, 4000);
                addonContextSection = com.justenoughagents.api.JeaApi.buildAddonContextPromptSection(gameDir, 4000);
            } catch (Throwable ignored) {
            }
            messages.add(LlmModels.ChatMessage.system(DEFAULT_SYSTEM_PROMPT + modpackConfigSection + packGuideSection + addonContextSection + skillsSection));
            messages.addAll(conversationHistory);

            LlmClient client = LlmClientFactory.create(config.providerType());
            int steps = Math.max(1, Math.min(MAX_ALLOWED_STEPS, maxSteps <= 0 ? DEFAULT_MAX_STEPS : maxSteps));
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

                    int promptTokens = ContextTokenTracker.extractPromptTokens(response);
                    if (promptTokens > 0 && onPromptTokensUpdate != null) {
                        onPromptTokensUpdate.accept(promptTokens);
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

                    messages.add(LlmModels.ChatMessage.assistantWithTools(response.text(), response.toolCalls(), response.thinking()));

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
