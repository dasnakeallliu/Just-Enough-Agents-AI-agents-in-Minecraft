package com.justenoughagents.agent;

import com.justenoughagents.api.JeaApi;
import com.justenoughagents.config.JeaModpackConfig;
import com.justenoughagents.crafting.QuestAndPackInspector;
import com.justenoughagents.llm.LlmClient;
import com.justenoughagents.llm.LlmClientFactory;
import com.justenoughagents.llm.LlmErrorTranslator;
import com.justenoughagents.llm.LlmModels;
import com.justenoughagents.util.Java8Compat;
import net.minecraftforge.fml.loading.FMLPaths;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

public final class AgentOrchestrator {
    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "JEA-Agent-Worker");
        t.setDaemon(true);
        return t;
    });

    public static final String DEFAULT_SYSTEM_PROMPT =
            "You are Just Enough Agents (JEA), an AI Agent embedded in Minecraft 1.16.5 Forge.\n"
            + "Use your live tools (`inspect_target`, `inspect_recipes`, `calculate_crafting_tree`, `inspect_loot_tables`, "
            + "`inspect_multiblocks`, `set_task`, `create_graph`, `type_in_text_bar`, `inspect_quests`, `read_modpack_guide`, "
            + "`search_modpack_scripts`, `check_storage`, `get_player_status`, `scan_nearby_entities`, `scan_nearby_blocks`, "
            + "`propose_command`, `propose_mcfunction`, `propose_cc_lua`) before answering or acting.\n"
            + "Fair-Play Rule: In Survival/Adventure without OP/cheats, never act as X-Ray or ESP/Radar — only report visibly seen blocks/mobs/players.";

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
            final Consumer<String> onTextDelta) {
        return CompletableFuture.supplyAsync(() -> {
            if (config == null || config.providerType() == null
                    || (config.providerType().requiresApiKey() && Java8Compat.isBlank(config.apiKey()))) {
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

            List<LlmModels.ChatMessage> messages = new ArrayList<LlmModels.ChatMessage>();
            String skillsSection = "";
            String packGuideSection = "";
            String modpackConfigSection = "";
            String addonContextSection = "";
            try {
                Path gameDir = FMLPaths.GAMEDIR.get();
                modpackConfigSection = JeaModpackConfig.buildModpackPromptHeader();
                skillsSection = SkillManager.buildActiveSkillsPromptSection(gameDir, 6000);
                packGuideSection = QuestAndPackInspector.buildJeapackPromptSection(gameDir, 4000);
                addonContextSection = JeaApi.buildAddonContextPromptSection(gameDir, 4000);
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

                    if (!Java8Compat.isBlank(response.text())) {
                        lastText = response.text();
                    }
                    if (!response.hasToolCalls()) {
                        String clean = (Java8Compat.isBlank(lastText) || "null".equalsIgnoreCase(lastText.trim()))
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
                String fallback = Java8Compat.isBlank(lastText)
                        ? "Agent reached max tool-calling steps (" + steps + ")."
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
