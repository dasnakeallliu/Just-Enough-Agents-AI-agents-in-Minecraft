package com.justenoughagents.config;

import com.justenoughagents.llm.LlmModels;
import com.justenoughagents.llm.LlmProviderType;
import com.justenoughagents.safety.ActionExecutionMode;
import com.justenoughagents.util.Java8Compat;
import net.minecraftforge.common.ForgeConfigSpec;

public final class JeaClientConfig {
    public static final ForgeConfigSpec SPEC;

    public static final ForgeConfigSpec.EnumValue<LlmProviderType> ACTIVE_PROVIDER;
    public static final ForgeConfigSpec.ConfigValue<String> MODEL_OVERRIDE;
    public static final ForgeConfigSpec.ConfigValue<String> CUSTOM_BASE_URL;
    public static final ForgeConfigSpec.DoubleValue TEMPERATURE;
    public static final ForgeConfigSpec.IntValue MAX_TOKENS;
    public static final ForgeConfigSpec.IntValue MAX_AGENT_STEPS;
    public static final ForgeConfigSpec.IntValue REQUEST_TIMEOUT_SECONDS;
    public static final ForgeConfigSpec.EnumValue<LlmModels.ThinkingDepth> THINKING_DEPTH;
    public static final ForgeConfigSpec.EnumValue<ActionExecutionMode> ACTION_MODE;

    public static final ForgeConfigSpec.BooleanValue HUD_ENABLED;
    public static final ForgeConfigSpec.BooleanValue HUD_JADE_INTEGRATION;
    public static final ForgeConfigSpec.BooleanValue HUD_SHOW_TASK_WINDOW;
    public static final ForgeConfigSpec.BooleanValue HUD_SHOW_GRAPH_WINDOW;
    public static final ForgeConfigSpec.IntValue HUD_OFFSET_X;
    public static final ForgeConfigSpec.IntValue HUD_OFFSET_Y;
    public static final ForgeConfigSpec.DoubleValue INSPECT_REACH;
    public static final ForgeConfigSpec.BooleanValue HUD_SHOW_MOD_NAME;
    public static final ForgeConfigSpec.IntValue HUD_RESPONSE_TTL_SECONDS;

    public static final ForgeConfigSpec.BooleanValue MCP_AUTO_START;
    public static final ForgeConfigSpec.IntValue MCP_PORT;
    public static final ForgeConfigSpec.ConfigValue<String> EXTERNAL_MCP_URL;
    public static final ForgeConfigSpec.BooleanValue EXTERNAL_MCP_BRIDGE_TOOLS;

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();

        b.push("llm");
        ACTIVE_PROVIDER = b.comment("Active LLM provider preset").defineEnum("activeProvider", LlmProviderType.OPENAI);
        MODEL_OVERRIDE = b.comment("Model override (leave blank for provider default)").define("modelOverride", "");
        CUSTOM_BASE_URL = b.comment("Custom OpenAI-compatible base URL").define("customBaseUrl", "");
        TEMPERATURE = b.comment("Sampling temperature (0.0 - 2.0)").defineInRange("temperature", 0.3, 0.0, 2.0);
        MAX_TOKENS = b.comment("Maximum completion tokens").defineInRange("maxTokens", 2048, 128, 32768);
        MAX_AGENT_STEPS = b.comment("Maximum ReAct tool-calling iterations").defineInRange("maxAgentSteps", 6, 1, 20);
        REQUEST_TIMEOUT_SECONDS = b.comment("HTTP request timeout in seconds").defineInRange("requestTimeoutSeconds", 60, 5, 300);
        THINKING_DEPTH = b.comment("Reasoning / thinking depth (OFF, LOW, MEDIUM, HIGH)").defineEnum("thinkingDepth", LlmModels.ThinkingDepth.MEDIUM);
        ACTION_MODE = b.comment("Agent action approval mode (ASK, AUTO_SAFE, TURBO)").defineEnum("actionMode", ActionExecutionMode.ASK);
        b.pop();

        b.push("sightHud");
        HUD_ENABLED = b.comment("Show floating Sight HUD next to crosshair").define("hudEnabled", true);
        HUD_JADE_INTEGRATION = b.comment("Integrate with Jade/HWYLA/Waila if installed").define("hudJadeIntegration", true);
        HUD_SHOW_TASK_WINDOW = b.comment("Show pinned Task Tracker in top-right corner").define("hudShowTaskWindow", true);
        HUD_SHOW_GRAPH_WINDOW = b.comment("Show Mini Graph in bottom-right corner").define("hudShowGraphWindow", true);
        HUD_OFFSET_X = b.comment("Horizontal pixel offset from screen center").defineInRange("hudOffsetX", 18, -500, 500);
        HUD_OFFSET_Y = b.comment("Vertical pixel offset from screen center").defineInRange("hudOffsetY", -12, -500, 500);
        INSPECT_REACH = b.comment("Raycast reach distance in blocks").defineInRange("inspectReach", 20.0, 4.0, 64.0);
        HUD_SHOW_MOD_NAME = b.comment("Display mod namespace/name in Sight HUD").define("hudShowModName", true);
        HUD_RESPONSE_TTL_SECONDS = b.comment("Seconds to keep Quick-Ask answer card visible").defineInRange("hudResponseTtlSeconds", 30, 5, 300);
        b.pop();

        b.push("localMcp");
        MCP_AUTO_START = b.comment("Remember Local MCP Server ON/OFF state across restarts").define("mcpEnabled", false);
        MCP_PORT = b.comment("Localhost-only port for built-in MCP server").defineInRange("mcpPort", 25580, 1024, 65535);
        EXTERNAL_MCP_URL = b.comment("External local MCP agent URL").define("externalMcpUrl", "http://127.0.0.1:3000/mcp");
        EXTERNAL_MCP_BRIDGE_TOOLS = b.comment("Expose external MCP server tools to all in-game LLM providers").define("externalMcpBridgeTools", false);
        b.pop();

        SPEC = b.build();
    }

    private JeaClientConfig() {
    }

    public static String resolveApiKey(LlmProviderType type) {
        return JeaApiKeyStore.getApiKey(type);
    }

    public static void setApiKey(LlmProviderType type, String key) {
        JeaApiKeyStore.setApiKey(type, key);
    }

    public static ActionExecutionMode getActionExecutionMode() {
        try {
            return ACTION_MODE.get();
        } catch (Throwable ignored) {
            return ActionExecutionMode.ASK;
        }
    }

    public static String resolveBaseUrl(LlmProviderType type) {
        if (type == LlmProviderType.MCP_AGENT) {
            String ext = EXTERNAL_MCP_URL.get();
            return !Java8Compat.isBlank(ext) ? ext.trim() : type.getDefaultBaseUrl();
        }
        String custom = CUSTOM_BASE_URL.get();
        if (!Java8Compat.isBlank(custom)) {
            return custom.trim();
        }
        return type.getDefaultBaseUrl();
    }

    public static String resolveModel(LlmProviderType type) {
        String override = MODEL_OVERRIDE.get();
        if (!Java8Compat.isBlank(override)) {
            return override.trim();
        }
        return type.getDefaultModel();
    }
}
