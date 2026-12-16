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

    public static final String DEFAULT_SYSTEM_PROMPT =
            "You are Just Enough Agents (JEA), an autonomous Minecraft 1.12.2 Forge AI Agent embedded directly in the live game.\n"
                    + "Rules:\n"
                    + "- Actively call your tools (`inspect_recipes`, `calculate_crafting_tree`, `inspect_ore_dictionary`, `inspect_crafttweaker_scripts`, `inspect_quests`, `read_modpack_guide`, `set_task`, `create_graph`, `type_in_text_bar`, `scan_nearby_entities`, `get_player_status`, `scan_nearby_blocks`, `list_installed_mods`, `propose_command`, `propose_mcfunction`, `propose_cc_lua`) before answering.\n"
                    + "- Keep explanations concise and directly useful in-game.\n"
                    + "- Fair-Play Rule: In Survival/Adventure mode without OP/cheats, never act as X-Ray or ESP/Radar — only report blocks, mobs, and players visible in direct line-of-sight.";

    private AgentOrchestrator() {
    }

    public static String modelNotPluggedMessage() {
        return LlmErrorTranslator.notPluggedMessage();
    }

    public static CompletableFuture<String> runAgentAsync(
            final LlmModels.LlmConfig config,
            final List<LlmModels.ChatMessage> conversationHistory,
            final List<AgentTool> tools,
            final int maxSteps,
            final Consumer<String> onStatusUpdate,
            final Consumer<String> onTextDelta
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
                    toolMap.put(t.definition().name(), t);
                    toolDefs.add(t.definition());
                }
            }

            Path gameDir = JeaApiKeyStore.resolveGameDir();
            String modpackSection = JeaConfig.buildModpackPromptHeader();
            String packGuide = SkillManager.readJeapackGuide(gameDir, 4000);
            String packGuideSection = packGuide.isEmpty() ? "" : "\n\n=== Modpack Creator Guide (jeapack.md) ===\n" + packGuide;
            String addonSection = JeaApi.buildAddonContextPromptSection(gameDir, 4000);
            String skillsSection = SkillManager.buildActiveSkillsPromptSection(gameDir, 6000);

            List<LlmModels.ChatMessage> messages = new ArrayList<LlmModels.ChatMessage>();
            messages.add(LlmModels.ChatMessage.system(
                    DEFAULT_SYSTEM_PROMPT + modpackSection + packGuideSection + addonSection + skillsSection));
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
