package com.justenoughagents.config;

import com.justenoughagents.llm.LlmModels;
import com.justenoughagents.llm.LlmProviderType;
import com.justenoughagents.safety.ActionExecutionMode;
import net.minecraftforge.common.config.Configuration;

import java.io.File;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Forge 1.12.2 configuration manager:
 * - config/justenoughagents-client.cfg (personal client settings — zero API keys!)
 * - config/justenoughagents-modpack.cfg (modpack creator settings, safe to distribute!)
 */
public final class JeaConfig {
    private static Configuration clientCfg;
    private static Configuration modpackCfg;
    private static boolean shutdownHookRegistered = false;

    // Client LLM settings
    public static LlmProviderType activeProvider = LlmProviderType.OPENAI;
    public static String modelOverride = "";
    public static String customBaseUrl = "";
    public static double temperature = 0.3;
    public static int maxTokens = 2048;
    public static int maxAgentSteps = 20;
    public static int requestTimeoutSeconds = 60;
    public static LlmModels.ThinkingDepth thinkingDepth = LlmModels.ThinkingDepth.MEDIUM;
    public static boolean showThinking = true;
    public static boolean autoCompressChat = true;
    public static ActionExecutionMode actionMode = ActionExecutionMode.ASK;

    // Client Sight HUD & Corner Windows
    public static boolean hudEnabled = true;
    public static boolean hudShowTaskWindow = true;
    public static boolean hudShowGraphWindow = true;
    public static int hudOffsetX = 18;
    public static int hudOffsetY = -12;
    public static double inspectReach = 20.0;
    public static int hudResponseTtlSeconds = 30;

    // Client Local MCP
    public static boolean mcpAutoStart = false;
    public static int mcpPort = 25580;
    public static String externalMcpUrl = "http://127.0.0.1:3000/mcp";

    // Modpack creator settings (config/justenoughagents-modpack.cfg)
    public static String modpackName = "";
    public static String modpackVersion = "";
    public static String customSystemInstructions = "";
    public static String jeapackGuidePath = "jeapack.md";
    public static boolean enforceStrictFairPlay = false;
    public static boolean allowCommandProposals = true;
    public static boolean allowComputerCraftLua = true;
    public static boolean allowLocalMcpServer = true;
    public static boolean showInventoryJeaButton = true;
    public static boolean showItemTooltipHints = true;
    public static List<String> disabledTools = Collections.emptyList();
    public static List<String> starterPrompts = Arrays.asList(
            "Explain looked-at block|Explain what the block/entity I'm looking at is and how to use it.",
            "Craft Tree: Piston x4|Calculate the crafting tree for 4 minecraft:piston using my storage.",
            "Write CC Lua Monitor|Write a ComputerCraft Lua script that displays status on an attached monitor and call propose_cc_lua.",
            "Write .mcfunction|Write a safe Minecraft 1.12.2 .mcfunction that announces a welcome title and call propose_mcfunction."
    );

    private JeaConfig() {
    }

    public static synchronized void registerShutdownHook() {
        if (shutdownHookRegistered) {
            return;
        }
        shutdownHookRegistered = true;
        try {
            Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        saveClient();
                    } catch (Throwable ignored) {
                    }
                }
            }, "JEA-Config-Shutdown-Save"));
        } catch (IllegalStateException ignored) {
            // JVM is already shutting down
        }
    }

    public static synchronized void load(File configDir) {
        if (configDir == null) return;
        clientCfg = new Configuration(new File(configDir, "justenoughagents-client.cfg"));
        clientCfg.load();

        String provStr = clientCfg.getString("activeProvider", "llm", "OPENAI", "Active LLM provider");
        try { activeProvider = LlmProviderType.valueOf(provStr); } catch (Exception e) { activeProvider = LlmProviderType.OPENAI; }
        modelOverride = clientCfg.getString("modelOverride", "llm", "", "Model override");
        customBaseUrl = clientCfg.getString("customBaseUrl", "llm", "", "Custom OpenAI-compatible base URL");
        temperature = clientCfg.getFloat("temperature", "llm", 0.3f, 0.0f, 2.0f, "Sampling temperature");
        maxTokens = clientCfg.getInt("maxTokens", "llm", 2048, 128, 32768, "Max completion tokens");
        maxAgentSteps = clientCfg.getInt("maxAgentSteps", "llm", 20, 1, 20, "Max ReAct tool-calling steps (up to 20)");
        requestTimeoutSeconds = clientCfg.getInt("requestTimeoutSeconds", "llm", 60, 5, 300, "HTTP timeout in seconds");
        String tdStr = clientCfg.getString("thinkingDepth", "llm", "MEDIUM", "Thinking depth: OFF, LOW, MEDIUM, HIGH");
        try { thinkingDepth = LlmModels.ThinkingDepth.valueOf(tdStr); } catch (Exception e) { thinkingDepth = LlmModels.ThinkingDepth.MEDIUM; }
        showThinking = clientCfg.getBoolean("showThinking", "llm", true, "Display model thinking/reasoning blocks in chat");
        autoCompressChat = clientCfg.getBoolean("autoCompressChat", "llm", true, "Automatically compress/hand over older chat messages at 80% context usage");
        String amStr = clientCfg.getString("actionMode", "llm", "ASK", "Action execution mode: ASK, AUTO_SAFE, TURBO");
        try { actionMode = ActionExecutionMode.valueOf(amStr); } catch (Exception e) { actionMode = ActionExecutionMode.ASK; }

        hudEnabled = clientCfg.getBoolean("hudEnabled", "sightHud", true, "Show floating Sight HUD");
        hudShowTaskWindow = clientCfg.getBoolean("hudShowTaskWindow", "sightHud", true, "Show top-right Task HUD window");
        hudShowGraphWindow = clientCfg.getBoolean("hudShowGraphWindow", "sightHud", true, "Show bottom-right Mini Graph HUD window");
        hudOffsetX = clientCfg.getInt("hudOffsetX", "sightHud", 18, -500, 500, "HUD X offset");
        hudOffsetY = clientCfg.getInt("hudOffsetY", "sightHud", -12, -500, 500, "HUD Y offset");
        inspectReach = clientCfg.getFloat("inspectReach", "sightHud", 20.0f, 4.0f, 64.0f, "Look-at raycast reach");
        hudResponseTtlSeconds = clientCfg.getInt("hudResponseTtlSeconds", "sightHud", 30, 5, 300, "Quick-ask HUD TTL seconds");

        mcpAutoStart = clientCfg.getBoolean("mcpEnabled", "localMcp", false, "Remember Local MCP Server ON/OFF state");
        mcpPort = clientCfg.getInt("mcpPort", "localMcp", 25580, 1024, 65535, "Localhost MCP port");
        externalMcpUrl = clientCfg.getString("externalMcpUrl", "localMcp", "http://127.0.0.1:3000/mcp", "External MCP URL");

        if (clientCfg.hasChanged()) clientCfg.save();

        // Modpack Creator config
        modpackCfg = new Configuration(new File(configDir, "justenoughagents-modpack.cfg"));
        modpackCfg.load();
        modpackName = modpackCfg.getString("modpackName", "modpack", "", "Modpack display name");
        modpackVersion = modpackCfg.getString("modpackVersion", "modpack", "", "Modpack version");
        customSystemInstructions = modpackCfg.getString("customSystemInstructions", "modpack", "", "Extra pack-wide AI instructions");
        jeapackGuidePath = modpackCfg.getString("jeapackGuidePath", "modpack", "jeapack.md", "Relative path to jeapack.md");
        String[] startersArr = modpackCfg.getStringList("starterPrompts", "modpack",
                starterPrompts.toArray(new String[0]), "Starter prompt chips (Label|Prompt)");
        if (startersArr != null && startersArr.length > 0) {
            starterPrompts = Arrays.asList(startersArr);
        }
        enforceStrictFairPlay = modpackCfg.getBoolean("enforceStrictFairPlay", "gameplay", false, "Enforce anti-X-Ray/ESP even with cheats");
        allowCommandProposals = modpackCfg.getBoolean("allowCommandProposals", "gameplay", true, "Allow propose_command / propose_mcfunction");
        allowComputerCraftLua = modpackCfg.getBoolean("allowComputerCraftLua", "gameplay", true, "Allow propose_cc_lua");
        allowLocalMcpServer = modpackCfg.getBoolean("allowLocalMcpServer", "gameplay", true, "Allow Local MCP Server");
        String[] disabledArr = modpackCfg.getStringList("disabledTools", "gameplay", new String[0], "Disabled tool names");
        disabledTools = disabledArr != null ? Arrays.asList(disabledArr) : Collections.<String>emptyList();
        showInventoryJeaButton = modpackCfg.getBoolean("showInventoryJeaButton", "ui", true, "Show JEA AI button on Inventory/JEI");
        showItemTooltipHints = modpackCfg.getBoolean("showItemTooltipHints", "ui", true, "Show [K]/[C] tooltip hints");
        if (modpackCfg.hasChanged()) modpackCfg.save();
    }

    public static synchronized void saveClient() {
        if (clientCfg == null) return;
        LlmProviderType prov = activeProvider != null ? activeProvider : LlmProviderType.OPENAI;
        LlmModels.ThinkingDepth td = thinkingDepth != null ? thinkingDepth : LlmModels.ThinkingDepth.MEDIUM;
        ActionExecutionMode mode = actionMode != null ? actionMode : ActionExecutionMode.ASK;
        clientCfg.get("llm", "activeProvider", "OPENAI").set(prov.name());
        clientCfg.get("llm", "modelOverride", "").set(modelOverride == null ? "" : modelOverride);
        clientCfg.get("llm", "customBaseUrl", "").set(customBaseUrl == null ? "" : customBaseUrl);
        clientCfg.get("llm", "thinkingDepth", "MEDIUM").set(td.name());
        clientCfg.get("llm", "showThinking", true).set(showThinking);
        clientCfg.get("llm", "autoCompressChat", true).set(autoCompressChat);
        clientCfg.get("llm", "actionMode", "ASK").set(mode.name());
        maxAgentSteps = Math.max(1, Math.min(20, maxAgentSteps));
        clientCfg.get("llm", "maxAgentSteps", 20).set(maxAgentSteps);
        clientCfg.get("sightHud", "hudEnabled", true).set(hudEnabled);
        clientCfg.get("sightHud", "hudShowTaskWindow", true).set(hudShowTaskWindow);
        clientCfg.get("sightHud", "hudShowGraphWindow", true).set(hudShowGraphWindow);
        clientCfg.get("localMcp", "mcpEnabled", false).set(mcpAutoStart);
        mcpPort = Math.max(1024, Math.min(65535, mcpPort));
        clientCfg.get("localMcp", "mcpPort", 25580).set(mcpPort);
        clientCfg.get("localMcp", "externalMcpUrl", "http://127.0.0.1:3000/mcp").set(externalMcpUrl == null ? "" : externalMcpUrl);
        clientCfg.save();
    }

    public static int nextMaxAgentSteps(int current) {
        if (current < 6) return 6;
        if (current < 10) return 10;
        if (current < 15) return 15;
        if (current < 20) return 20;
        return 6;
    }

    public static String resolveBaseUrl(LlmProviderType type) {
        if (type == LlmProviderType.MCP_AGENT) {
            return (externalMcpUrl != null && !externalMcpUrl.trim().isEmpty()) ? externalMcpUrl.trim() : type.getDefaultBaseUrl();
        }
        if (customBaseUrl != null && !customBaseUrl.trim().isEmpty()) {
            return customBaseUrl.trim();
        }
        return type.getDefaultBaseUrl();
    }

    public static String resolveModel(LlmProviderType type) {
        if (modelOverride != null && !modelOverride.trim().isEmpty()) {
            return modelOverride.trim();
        }
        return type.getDefaultModel();
    }

    public static boolean isToolDisabled(String toolName) {
        if (toolName == null || toolName.trim().isEmpty()) return false;
        String lower = toolName.trim().toLowerCase(Locale.ROOT);
        if (!allowCommandProposals && ("propose_command".equals(lower) || "propose_mcfunction".equals(lower))) return true;
        if (!allowComputerCraftLua && "propose_cc_lua".equals(lower)) return true;
        for (String s : disabledTools) {
            if (s != null && s.trim().toLowerCase(Locale.ROOT).equals(lower)) return true;
        }
        return false;
    }

    public static String buildModpackPromptHeader() {
        StringBuilder sb = new StringBuilder();
        if (modpackName != null && !modpackName.trim().isEmpty()) {
            sb.append("Active Modpack: ").append(modpackName.trim());
            if (modpackVersion != null && !modpackVersion.trim().isEmpty()) {
                sb.append(" (v").append(modpackVersion.trim()).append(")");
            }
            sb.append("\n");
        }
        if (customSystemInstructions != null && !customSystemInstructions.trim().isEmpty()) {
            sb.append("Modpack Creator Instructions: ").append(customSystemInstructions.trim()).append("\n");
        }
        if (sb.length() == 0) return "";
        return "\n\n=== Modpack Configuration ===\n" + sb.toString().trim();
    }
}
