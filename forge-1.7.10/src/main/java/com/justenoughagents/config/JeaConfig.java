package com.justenoughagents.config;

import com.justenoughagents.llm.LlmModels;
import com.justenoughagents.llm.LlmProviderType;
import com.justenoughagents.safety.ActionExecutionMode;
import net.minecraftforge.common.config.Configuration;

import java.io.File;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Minecraft 1.7.10 Forge Configuration for client settings & modpack creator controls (pure Java 8).
 * API keys are NEVER written here; they live exclusively in <instance>/jeaApi_PRIVITE_DO_NOT_SHARE.
 */
public final class JeaConfig {
    private static Configuration clientCfg;
    private static Configuration modpackCfg;

    public static LlmProviderType activeProvider = LlmProviderType.OPENAI;
    public static String modelOverride = "";
    public static String customBaseUrl = "http://127.0.0.1:11434/v1";
    public static String externalMcpUrl = "http://127.0.0.1:3000/mcp";
    public static double temperature = 0.25;
    public static int maxTokens = 2048;
    public static int requestTimeoutSeconds = 90;
    public static LlmModels.ThinkingDepth thinkingDepth = LlmModels.ThinkingDepth.MEDIUM;
    public static boolean showThinking = true;
    public static boolean autoCompressChat = true;
    public static ActionExecutionMode actionMode = ActionExecutionMode.ASK;

    public static boolean hudEnabled = true;
    public static int hudOffsetX = 18;
    public static int hudOffsetY = -12;
    public static int hudResponseTtlSeconds = 18;
    public static boolean hudShowTaskWindow = true;
    public static boolean hudShowGraphWindow = true;
    public static double inspectReach = 6.0;
    public static boolean showInventoryJeaButton = true;
    public static boolean showItemTooltipHints = true;

    public static boolean mcpAutoStart = false;
    public static int mcpPort = 25580;

    // Modpack creator config
    public static String modpackName = "";
    public static String modpackSystemPromptAppend = "";
    public static String jeapackGuidePath = "";
    public static int storageScanRadius = 16;
    public static int maxCommandBatch = 25;
    public static int maxAgentSteps = 20;
    public static Set<String> disabledTools = Collections.emptySet();

    private JeaConfig() {
    }

    public static synchronized void load(File configDir) {
        if (configDir == null) return;
        clientCfg = new Configuration(new File(configDir, "justenoughagents-client.cfg"));
        clientCfg.load();
        activeProvider = parseProvider(clientCfg.getString("activeProvider", "llm", "OPENAI",
                "Active AI provider (OPENAI, GEMINI, ANTHROPIC, DEEPSEEK, GROK, KIMI, CUSTOM_OPENAI, MCP_AGENT)"));
        modelOverride = clientCfg.getString("modelOverride", "llm", "", "Optional model override");
        customBaseUrl = clientCfg.getString("customBaseUrl", "llm", "http://127.0.0.1:11434/v1", "Ollama / Custom OpenAI base URL");
        externalMcpUrl = clientCfg.getString("externalMcpUrl", "llm", "http://127.0.0.1:3000/mcp", "External MCP endpoint URL");
        temperature = clientCfg.getFloat("temperature", "llm", 0.25f, 0.0f, 1.5f, "Sampling temperature");
        maxTokens = clientCfg.getInt("maxTokens", "llm", 2048, 256, 32768, "Max output tokens");
        requestTimeoutSeconds = clientCfg.getInt("requestTimeoutSeconds", "llm", 90, 10, 300, "HTTP timeout in seconds");
        thinkingDepth = parseThinking(clientCfg.getString("thinkingDepth", "llm", "MEDIUM", "Thinking depth: OFF, LOW, MEDIUM, HIGH"));
        showThinking = clientCfg.getBoolean("showThinking", "llm", true, "Show model reasoning/thinking blocks in chat");
        autoCompressChat = clientCfg.getBoolean("autoCompressChat", "llm", true, "Automatically compress older chat history into a handover summary at 80% context usage");
        actionMode = parseActionMode(clientCfg.getString("actionMode", "safety", "ASK", "Action execution mode: ASK, AUTO_SAFE, TURBO"));

        hudEnabled = clientCfg.getBoolean("hudEnabled", "hud", true, "Show crosshair Sight HUD");
        hudOffsetX = clientCfg.getInt("hudOffsetX", "hud", 18, -400, 400, "Sight HUD X offset");
        hudOffsetY = clientCfg.getInt("hudOffsetY", "hud", -12, -300, 300, "Sight HUD Y offset");
        hudResponseTtlSeconds = clientCfg.getInt("hudResponseTtlSeconds", "hud", 18, 3, 120, "HUD answer toast duration");
        hudShowTaskWindow = clientCfg.getBoolean("hudShowTaskWindow", "hud", true, "Show top-right Task HUD");
        hudShowGraphWindow = clientCfg.getBoolean("hudShowGraphWindow", "hud", true, "Show bottom-right Mini Graph HUD");
        inspectReach = clientCfg.getFloat("inspectReach", "hud", 6.0f, 3.0f, 16.0f, "Block/entity inspect reach");
        showInventoryJeaButton = clientCfg.getBoolean("showInventoryJeaButton", "hud", true, "Show JEA button on inventory/NEI screens");
        showItemTooltipHints = clientCfg.getBoolean("showItemTooltipHints", "hud", true, "Show Ask/Craft hints on item tooltips");

        mcpAutoStart = clientCfg.getBoolean("mcpAutoStart", "mcp", false, "Remember & auto-start Local MCP server on world join");
        mcpPort = clientCfg.getInt("mcpPort", "mcp", 25580, 1024, 65535, "Local MCP loopback port");
        if (clientCfg.hasChanged()) clientCfg.save();

        modpackCfg = new Configuration(new File(configDir, "justenoughagents-modpack.cfg"));
        modpackCfg.load();
        modpackName = modpackCfg.getString("modpackName", "modpack", "", "Optional modpack display name");
        modpackSystemPromptAppend = modpackCfg.getString("modpackSystemPromptAppend", "modpack", "", "Extra instructions appended to AI system prompt");
        jeapackGuidePath = modpackCfg.getString("jeapackGuidePath", "modpack", "", "Custom relative path to jeapack.md");
        storageScanRadius = modpackCfg.getInt("storageScanRadius", "modpack", 16, 4, 32, "Radius in blocks for nearby chest scanning");
        maxCommandBatch = modpackCfg.getInt("maxCommandBatch", "modpack", 25, 1, 100, "Max commands per batch");
        maxAgentSteps = modpackCfg.getInt("maxAgentSteps", "modpack", 20, 1, 20, "Max tool-calling agent steps per turn (up to 20)");
        String[] disabled = modpackCfg.getStringList("disabledTools", "modpack", new String[0], "Tool names disabled by modpack author");
        disabledTools = new HashSet<String>(Arrays.asList(disabled));
        if (modpackCfg.hasChanged()) modpackCfg.save();
    }

    public static synchronized void saveClient() {
        if (clientCfg != null) {
            LlmProviderType safeProvider = activeProvider != null ? activeProvider : LlmProviderType.OPENAI;
            LlmModels.ThinkingDepth safeThinking = thinkingDepth != null ? thinkingDepth : LlmModels.ThinkingDepth.MEDIUM;
            ActionExecutionMode safeActionMode = actionMode != null ? actionMode : ActionExecutionMode.ASK;
            int clampedPort = Math.min(65535, Math.max(1024, mcpPort));
            mcpPort = clampedPort;

            clientCfg.get("llm", "activeProvider", "OPENAI").set(safeProvider.name());
            clientCfg.get("llm", "modelOverride", "").set(modelOverride == null ? "" : modelOverride);
            clientCfg.get("llm", "customBaseUrl", "http://127.0.0.1:11434/v1").set(customBaseUrl == null ? "" : customBaseUrl);
            clientCfg.get("llm", "externalMcpUrl", "http://127.0.0.1:3000/mcp").set(externalMcpUrl == null ? "" : externalMcpUrl);
            clientCfg.get("llm", "thinkingDepth", "MEDIUM").set(safeThinking.name());
            clientCfg.get("llm", "showThinking", true).set(showThinking);
            clientCfg.get("llm", "autoCompressChat", true).set(autoCompressChat);
            clientCfg.get("safety", "actionMode", "ASK").set(safeActionMode.name());
            clientCfg.get("hud", "hudEnabled", true).set(hudEnabled);
            clientCfg.get("hud", "hudShowTaskWindow", true).set(hudShowTaskWindow);
            clientCfg.get("hud", "hudShowGraphWindow", true).set(hudShowGraphWindow);
            clientCfg.get("mcp", "mcpAutoStart", false).set(mcpAutoStart);
            clientCfg.get("mcp", "mcpPort", 25580).set(clampedPort);
            clientCfg.save();
        }
        if (modpackCfg != null) {
            int clamped = Math.min(20, Math.max(1, maxAgentSteps));
            maxAgentSteps = clamped;
            modpackCfg.get("modpack", "maxAgentSteps", 20).set(clamped);
            modpackCfg.save();
        }
    }

    /**
     * Cycles maxAgentSteps through 6 -> 10 -> 15 -> 20 -> 6.
     */
    public static int nextMaxAgentSteps(int current) {
        if (current < 6) return 6;
        if (current < 10) return 10;
        if (current < 15) return 15;
        if (current < 20) return 20;
        return 6;
    }

    public static int cycleMaxAgentSteps() {
        maxAgentSteps = nextMaxAgentSteps(maxAgentSteps);
        return maxAgentSteps;
    }

    public static String resolveModel(LlmProviderType provider) {
        if (modelOverride != null && !modelOverride.trim().isEmpty()) return modelOverride.trim();
        return provider.getDefaultModel();
    }

    public static String resolveBaseUrl(LlmProviderType provider) {
        if (provider == LlmProviderType.CUSTOM_OPENAI) {
            return (customBaseUrl != null && !customBaseUrl.trim().isEmpty()) ? customBaseUrl.trim() : provider.getDefaultBaseUrl();
        }
        if (provider == LlmProviderType.MCP_AGENT) {
            return (externalMcpUrl != null && !externalMcpUrl.trim().isEmpty()) ? externalMcpUrl.trim() : provider.getDefaultBaseUrl();
        }
        return provider.getDefaultBaseUrl();
    }

    public static boolean isToolDisabled(String name) {
        return name != null && disabledTools.contains(name);
    }

    public static String buildModpackPromptHeader() {
        StringBuilder sb = new StringBuilder();
        if (modpackName != null && !modpackName.trim().isEmpty()) {
            sb.append("Modpack: ").append(modpackName.trim()).append("\n");
        }
        if (modpackSystemPromptAppend != null && !modpackSystemPromptAppend.trim().isEmpty()) {
            sb.append(modpackSystemPromptAppend.trim());
        }
        return sb.toString().trim();
    }

    private static LlmProviderType parseProvider(String raw) {
        try { return LlmProviderType.valueOf(raw.trim().toUpperCase()); } catch (Exception e) { return LlmProviderType.OPENAI; }
    }

    private static LlmModels.ThinkingDepth parseThinking(String raw) {
        try { return LlmModels.ThinkingDepth.valueOf(raw.trim().toUpperCase()); } catch (Exception e) { return LlmModels.ThinkingDepth.MEDIUM; }
    }

    private static ActionExecutionMode parseActionMode(String raw) {
        try { return ActionExecutionMode.valueOf(raw.trim().toUpperCase()); } catch (Exception e) { return ActionExecutionMode.ASK; }
    }
}
