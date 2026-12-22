package com.justenoughagents.config;

import com.justenoughagents.llm.LlmProviderType;
import net.minecraftforge.common.ForgeConfigSpec;

/**
 * Client-side configuration for Just Enough Agents.
 * Safe to share in modpacks: personal API keys and MCP tokens are NOT stored here;
 * they are isolated in <gameDir>/jeaApi_PRIVITE_DO_NOT_SHARE via {@link JeaApiKeyStore}.
 */
public final class JeaClientConfig {
    public static final ForgeConfigSpec SPEC;

    public static final ForgeConfigSpec.EnumValue<LlmProviderType> ACTIVE_PROVIDER;
    public static final ForgeConfigSpec.ConfigValue<String> MODEL_OVERRIDE;
    public static final ForgeConfigSpec.ConfigValue<String> CUSTOM_BASE_URL;
    public static final ForgeConfigSpec.DoubleValue TEMPERATURE;
    public static final ForgeConfigSpec.IntValue MAX_TOKENS;
    public static final ForgeConfigSpec.IntValue MAX_AGENT_STEPS;
    public static final ForgeConfigSpec.IntValue REQUEST_TIMEOUT_SECONDS;
    public static final ForgeConfigSpec.EnumValue<com.justenoughagents.llm.LlmModels.ThinkingDepth> THINKING_DEPTH;
    public static final ForgeConfigSpec.BooleanValue SHOW_THINKING;
    public static final ForgeConfigSpec.BooleanValue AUTO_COMPRESS_CHAT;
    public static final ForgeConfigSpec.EnumValue<com.justenoughagents.safety.ActionExecutionMode> ACTION_MODE;

    // Floating Sight HUD & Corner Windows
    public static final ForgeConfigSpec.BooleanValue HUD_ENABLED;
    public static final ForgeConfigSpec.BooleanValue HUD_JADE_INTEGRATION;
    public static final ForgeConfigSpec.BooleanValue HUD_SHOW_TASK_WINDOW;
    public static final ForgeConfigSpec.BooleanValue HUD_SHOW_GRAPH_WINDOW;
    public static final ForgeConfigSpec.IntValue HUD_OFFSET_X;
    public static final ForgeConfigSpec.IntValue HUD_OFFSET_Y;
    public static final ForgeConfigSpec.DoubleValue INSPECT_REACH;
    public static final ForgeConfigSpec.BooleanValue HUD_SHOW_MOD_NAME;
    public static final ForgeConfigSpec.IntValue HUD_RESPONSE_TTL_SECONDS;

    // Local MCP Server (127.0.0.1) & External MCP Agent Client
    public static final ForgeConfigSpec.BooleanValue MCP_AUTO_START;
    public static final ForgeConfigSpec.IntValue MCP_PORT;
    public static final ForgeConfigSpec.ConfigValue<String> EXTERNAL_MCP_URL;
    public static final ForgeConfigSpec.BooleanValue EXTERNAL_MCP_BRIDGE_TOOLS;

    private static volatile boolean shutdownHookRegistered = false;

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();

        b.push("llm");
        ACTIVE_PROVIDER = b.comment("Active LLM provider preset")
                .defineEnum("activeProvider", LlmProviderType.OPENAI);
        MODEL_OVERRIDE = b.comment("Model override (leave blank to use the provider's default model)")
                .define("modelOverride", "");
        CUSTOM_BASE_URL = b.comment("Custom OpenAI-compatible base URL (used for CUSTOM_OPENAI or overriding presets)")
                .define("customBaseUrl", "");
        TEMPERATURE = b.comment("Sampling temperature (0.0 - 2.0)")
                .defineInRange("temperature", 0.3, 0.0, 2.0);
        MAX_TOKENS = b.comment("Maximum completion tokens")
                .defineInRange("maxTokens", 2048, 128, 32768);
        MAX_AGENT_STEPS = b.comment("Maximum ReAct tool-calling iterations per request")
                .defineInRange("maxAgentSteps", 20, 1, 20);
        REQUEST_TIMEOUT_SECONDS = b.comment("HTTP request timeout in seconds")
                .defineInRange("requestTimeoutSeconds", 60, 5, 300);
        THINKING_DEPTH = b.comment("Reasoning / thinking depth for API providers that support it (OFF, LOW, MEDIUM, HIGH)")
                .defineEnum("thinkingDepth", com.justenoughagents.llm.LlmModels.ThinkingDepth.MEDIUM);
        SHOW_THINKING = b.comment("Show AI reasoning/thinking blocks above replies in the JEA chatbox")
                .define("showThinking", true);
        AUTO_COMPRESS_CHAT = b.comment("Automatically compress older chat messages into a structured handover summary when context usage reaches 80%")
                .define("autoCompressChat", true);
        ACTION_MODE = b.comment("Agent action approval mode: ASK (always review), AUTO_SAFE (auto-run SAFE actions), TURBO (auto-run all non-blocked actions)")
                .defineEnum("actionMode", com.justenoughagents.safety.ActionExecutionMode.ASK);
        b.pop();

        b.push("sightHud");
        HUD_ENABLED = b.comment("Show floating Sight HUD next to player crosshair (or inject JEA hint into Jade when Jade is installed)")
                .define("hudEnabled", true);
        HUD_JADE_INTEGRATION = b.comment("Integrate with Jade & Jade Addons: embed JEA hotkey hint into Jade's tooltip, hide duplicate JEA target card, and pass live Jade Addon info to the AI")
                .define("hudJadeIntegration", true);
        HUD_SHOW_TASK_WINDOW = b.comment("Show pinned Task Tracker window in the top-right corner when a task is active")
                .define("hudShowTaskWindow", true);
        HUD_SHOW_GRAPH_WINDOW = b.comment("Show Mini Graph window in the bottom-right corner when a graph is active")
                .define("hudShowGraphWindow", true);
        HUD_OFFSET_X = b.comment("Horizontal pixel offset from screen center crosshair")
                .defineInRange("hudOffsetX", 18, -500, 500);
        HUD_OFFSET_Y = b.comment("Vertical pixel offset from screen center crosshair")
                .defineInRange("hudOffsetY", -12, -500, 500);
        INSPECT_REACH = b.comment("Raycast reach distance in blocks for Sight HUD and Look-At tool")
                .defineInRange("inspectReach", 20.0, 4.0, 64.0);
        HUD_SHOW_MOD_NAME = b.comment("Display mod namespace/name in Sight HUD")
                .define("hudShowModName", true);
        HUD_RESPONSE_TTL_SECONDS = b.comment("Seconds to keep Quick-Ask answer card visible next to crosshair")
                .defineInRange("hudResponseTtlSeconds", 30, 5, 300);
        b.pop();

        b.push("localMcp");
        MCP_AUTO_START = b.comment("Remember Local MCP Server ON/OFF state across restarts")
                .define("mcpEnabled", false);
        MCP_PORT = b.comment("Localhost-only port for the built-in MCP server (http://127.0.0.1:<port>/mcp)")
                .defineInRange("mcpPort", 25580, 1024, 65535);
        EXTERNAL_MCP_URL = b.comment("External local MCP agent/server endpoint URL (e.g. GrokBot at http://127.0.0.1:3000/mcp)")
                .define("externalMcpUrl", "http://127.0.0.1:3000/mcp");
        EXTERNAL_MCP_BRIDGE_TOOLS = b.comment("Expose external MCP server tools to all in-game LLM providers")
                .define("externalMcpBridgeTools", false);
        b.pop();

        SPEC = b.build();
    }

    private JeaClientConfig() {
    }

    /**
     * Flushes in-memory client config changes to {@code config/justenoughagents-client.toml}.
     * Safe to call even when the ForgeConfigSpec is unloaded (e.g. headless unit tests) or during JVM shutdown.
     */
    public static synchronized void saveToDisk() {
        try {
            if (SPEC.isLoaded()) {
                SPEC.save();
            }
        } catch (Throwable ignored) {
            // Never crash UI, logout, shutdown hooks, or unit tests if the backing config is unloaded or read-only
        }
    }

    /**
     * Registers a JVM shutdown hook once to guarantee client settings are flushed when Minecraft exits.
     */
    public static synchronized void registerShutdownHookOnce() {
        if (shutdownHookRegistered) {
            return;
        }
        shutdownHookRegistered = true;
        Runtime.getRuntime().addShutdownHook(new Thread(JeaClientConfig::saveToDisk, "JEA-ClientConfig-Shutdown"));
    }

    public static String resolveApiKey(LlmProviderType type) {
        return JeaApiKeyStore.getApiKey(type);
    }

    public static void setApiKey(LlmProviderType type, String key) {
        JeaApiKeyStore.setApiKey(type, key);
    }

    public static com.justenoughagents.safety.ActionExecutionMode getActionExecutionMode() {
        try {
            return ACTION_MODE.get();
        } catch (Throwable ignored) {
            return com.justenoughagents.safety.ActionExecutionMode.ASK;
        }
    }

    public static boolean isAutoCompressChatEnabled() {
        try {
            return AUTO_COMPRESS_CHAT.get();
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static String resolveBaseUrl(LlmProviderType type) {
        if (type == LlmProviderType.MCP_AGENT) {
            String ext = EXTERNAL_MCP_URL.get();
            return (ext != null && !ext.isBlank()) ? ext.trim() : type.getDefaultBaseUrl();
        }
        String custom = CUSTOM_BASE_URL.get();
        if (custom != null && !custom.isBlank()) {
            return custom.trim();
        }
        return type.getDefaultBaseUrl();
    }

    public static String resolveModel(LlmProviderType type) {
        String override = MODEL_OVERRIDE.get();
        if (override != null && !override.isBlank()) {
            return override.trim();
        }
        return type.getDefaultModel();
    }
}
