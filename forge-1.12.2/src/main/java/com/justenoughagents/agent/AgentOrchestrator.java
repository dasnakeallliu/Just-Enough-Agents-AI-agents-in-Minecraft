package com.justenoughagents.agent;

import com.justenoughagents.api.JeaApi;
import com.justenoughagents.config.JeaApiKeyStore;
import com.justenoughagents.config.JeaConfig;
import com.justenoughagents.llm.LlmClient;
import com.justenoughagents.llm.LlmClientFactory;
import com.justenoughagents.llm.LlmErrorTranslator;
import com.justenoughagents.llm.LlmModels;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.function.Consumer;

/**
 * Asynchronous ReAct / tool-calling AI Agent orchestrator (pure Java 8).
 */
public final class AgentOrchestrator {
    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "JEA-Agent-Worker");
            t.setDaemon(true);
            return t;
        }
    });

    public static final int DEFAULT_MAX_STEPS = 20;
    public static final int MAX_ALLOWED_STEPS = 20;

    public static final String DEFAULT_SYSTEM_PROMPT =
            "You are Just Enough Agents (JEA), an autonomous Minecraft 1.12.2 Forge AI Agent embedded in the live game.\n\n"
                    + "Formatting:\n"
                    + "- Use concise, structured Markdown (`**bold**`, `` `code` ``, `# headings`, `- bullets`).\n"
                    + "- Cite exact 1.12.2 item IDs (e.g. `minecraft:piston`, or GregTech MetaItems with `@meta` like `gregtech:meta_item_1@127`) so inline item icons render in chat and HUD.\n\n"
                    + "Mandatory Recipe, Script & Quest Verification:\n"
                    + "- Before answering ANY recipe, crafting, acquisition, machine, or progression question:\n"
                    + "  1. ALWAYS call the live recipe registry first (`inspect_recipes` and/or `calculate_crafting_tree`). NEVER answer from vanilla or generic mod memory alone.\n"
                    + "  2. ALWAYS check CraftTweaker scripts via `inspect_crafttweaker_scripts` (and `read_modpack_script` on matching files) for overrides, removals, or custom progression changes before answering.\n"
                    + "  3. Cite both the live recipe registry result and any matching script path. Never claim a recipe is vanilla, unchanged, or unavailable until both have been checked (or reported absent).\n"
                    + "  4. Whenever asked about completed quests, player progress, or what to do next, ALWAYS call `inspect_completed_quests` (and `read_quest_books` for quest details) first.\n\n"
                    + "Tool Discipline:\n"
                    + "- Call tools before guessing. Keep tool calls focused and avoid redundant scans.\n"
                    + "- Use `inspect_target` for deep NBT/OreDict/TileEntity details on the player's looked-at block or entity.\n"
                    + "- Use `stock_summary` for bounded storage overviews (default 30, hard max 60; prioritizes Modded Storage AE2/RS > Nearby Chests, ignoring Lootr) and `check_storage` with a `filter` for specific item counts.\n"
                    + "- Use `inspect_recipes`, `calculate_crafting_tree`, `search_items`, `inspect_ore_dictionary`, `inspect_crafttweaker_scripts`, `read_modpack_script`, `inspect_worldgen`, `inspect_loot_tables`, `read_quest_books`, `inspect_completed_quests`, `inspect_multiblock`, `read_modpack_guide`, `set_task`, `create_graph`, `type_in_text_bar`, `post_waypoint`, `get_player_status`, `scan_nearby_entities`, `scan_nearby_blocks`, `list_installed_mods`, and `propose_command`/`propose_mcfunction`/`propose_cc_lua` as needed.\n"
                    + "- Use `read_other_chats` to list or read saved context from other chat sessions when the user references earlier conversations.\n\n"
                    + "Fair-Play Rule:\n"
                    + "- In Survival/Adventure mode without OP/cheats, never act as X-Ray or ESP/Radar — only report blocks, mobs, and players visible in direct line-of-sight.";

    private AgentOrchestrator() {
    }

    public static String modelNotPluggedMessage() {
        return LlmErrorTranslator.notPluggedMessage();
    }

    public static int clampMaxSteps(int requested) {
        if (requested <= 0) return DEFAULT_MAX_STEPS;
        return Math.max(1, Math.min(MAX_ALLOWED_STEPS, requested));
    }

    public static CompletableFuture<String> runAgentAsync(
            final LlmModels.LlmConfig config,
            final List<LlmModels.ChatMessage> conversationHistory,
            final List<AgentTool> tools,
            final int maxSteps,
            final Consumer<String> onStatusUpdate,
            final Consumer<String> onTextDelta
    ) {
        return runAgentAsync(config, conversationHistory, tools, maxSteps, onStatusUpdate, onTextDelta, null);
    }

    public static String buildEffectiveSystemPrompt() {
        Path gameDir = JeaApiKeyStore.resolveGameDir();
        String modpackSection = JeaConfig.buildModpackPromptHeader();
        String packGuide = SkillManager.readJeapackGuide(gameDir, 4000);
        String packGuideSection = packGuide.isEmpty() ? "" : "\n\n=== Modpack Creator Guide (jeapack.md) ===\n" + packGuide;
        String addonSection = JeaApi.buildAddonContextPromptSection(gameDir, 4000);
        String skillsSection = SkillManager.buildActiveSkillsPromptSection(gameDir, 6000);
        return DEFAULT_SYSTEM_PROMPT + modpackSection + packGuideSection + addonSection + skillsSection;
    }

    public static CompletableFuture<String> runAgentAsync(
            final LlmModels.LlmConfig config,
            final List<LlmModels.ChatMessage> conversationHistory,
            final List<AgentTool> tools,
            final int maxSteps,
            final Consumer<String> onStatusUpdate,
            final Consumer<String> onTextDelta,
            final Consumer<String> onThinking
    ) {
        return runAgentAsync(config, conversationHistory, tools, maxSteps, onStatusUpdate, onTextDelta, onThinking, null);
    }

    public static CompletableFuture<String> runAgentAsync(
            final LlmModels.LlmConfig config,
            final List<LlmModels.ChatMessage> conversationHistory,
            final List<AgentTool> tools,
            final int maxSteps,
            final Consumer<String> onStatusUpdate,
            final Consumer<String> onTextDelta,
            final Consumer<String> onThinking,
            final Consumer<Integer> onPromptTokens
    ) {
        return CompletableFuture.supplyAsync(() -> {
            if (config == null || config.providerType() == null
                    || (config.providerType().requiresApiKey()
                    && (config.apiKey() == null || config.apiKey().trim().isEmpty()))) {
                String msg = modelNotPluggedMessage();
                if (onTextDelta != null) onTextDelta.accept(msg);
                return msg;
            }

            Map<String, AgentTool> toolMap = new LinkedHashMap<String, AgentTool>();
            List<LlmModels.ToolDefinition> toolDefs = new ArrayList<LlmModels.ToolDefinition>();
            if (tools != null) {
                for (AgentTool t : tools) {
                    String tName = t.definition().name();
                    if (!toolMap.containsKey(tName)) {
                        toolMap.put(tName, t);
                        toolDefs.add(t.definition());
                    }
                }
            }

            List<LlmModels.ChatMessage> messages = new ArrayList<LlmModels.ChatMessage>();
            messages.add(LlmModels.ChatMessage.system(buildEffectiveSystemPrompt()));
            messages.addAll(conversationHistory);

            LlmClient client = LlmClientFactory.create(config.providerType());
            int steps = clampMaxSteps(maxSteps);
            String lastText = "";
            StringBuilder thinkingBuf = new StringBuilder();

            try {
                for (int step = 0; step < steps; step++) {
                    if (onStatusUpdate != null) {
                        onStatusUpdate.accept(step == 0
                                ? "Thinking with " + config.providerType().getDisplayName() + " (" + config.model() + ")..."
                                : "Processing tool results (step " + (step + 1) + "/" + steps + ")...");
                    }
                    LlmModels.LlmRequest request = new LlmModels.LlmRequest(config, messages, toolDefs);
                    LlmModels.LlmResponse response = client.chat(request, null);

                    int reportedPromptTokens = response.promptTokens();
                    if (reportedPromptTokens > 0 && onPromptTokens != null) {
                        onPromptTokens.accept(Integer.valueOf(reportedPromptTokens));
                    }

                    if (response.hasThinking()) {
                        if (thinkingBuf.length() > 0) thinkingBuf.append("\n");
                        thinkingBuf.append(response.thinking().trim());
                        if (onThinking != null) onThinking.accept(thinkingBuf.toString());
                    }
                    if (response.text() != null && !response.text().trim().isEmpty()) {
                        lastText = response.text();
                    }
                    if (!response.hasToolCalls()) {
                        String clean = (lastText == null || lastText.trim().isEmpty() || "null".equalsIgnoreCase(lastText.trim()))
                                ? modelNotPluggedMessage() : lastText;
                        if (onTextDelta != null) onTextDelta.accept(clean);
                        return clean;
                    }

                    messages.add(LlmModels.ChatMessage.assistantWithTools(response.text(), response.toolCalls()));
                    for (LlmModels.ToolCall call : response.toolCalls()) {
                        AgentTool tool = toolMap.get(call.name());
                        String result;
                        if (tool == null) {
                            result = "Error: Unknown tool '" + call.name() + "'";
                        } else {
                            if (onStatusUpdate != null) onStatusUpdate.accept("Running tool: " + call.name() + "...");
                            try {
                                result = tool.execute(call.arguments());
                            } catch (Exception ex) {
                                result = "Tool '" + call.name() + "' failed: " + ex.getMessage();
                            }
                        }
                        messages.add(LlmModels.ChatMessage.toolResult(call.id(), call.name(), result));
                    }
                }
                String fallback = lastText.trim().isEmpty()
                        ? "Agent reached max tool-calling steps (" + steps + ")." : lastText;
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
