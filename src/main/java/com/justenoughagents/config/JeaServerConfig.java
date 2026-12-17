package com.justenoughagents.config;

import com.justenoughagents.llm.LlmProviderType;
import net.minecraftforge.common.ForgeConfigSpec;

/**
 * Server-side configuration for Just Enough Agents.
 * Controls dedicated/integrated server agent access, OP permissions, safety caps, and storage scan radius.
 */
public final class JeaServerConfig {
    public static final ForgeConfigSpec SPEC;

    public static final ForgeConfigSpec.BooleanValue ENABLE_SERVER_AGENT;
    public static final ForgeConfigSpec.EnumValue<LlmProviderType> SERVER_PROVIDER;
    public static final ForgeConfigSpec.ConfigValue<String> SERVER_MODEL;
    public static final ForgeConfigSpec.ConfigValue<String> SERVER_BASE_URL;
    public static final ForgeConfigSpec.ConfigValue<String> SERVER_API_KEY;
    public static final ForgeConfigSpec.IntValue MAX_AGENT_STEPS;

    public static final ForgeConfigSpec.BooleanValue ALLOW_SCRIPT_EXPORT;
    public static final ForgeConfigSpec.BooleanValue ALLOW_COMMAND_EXECUTION;
    public static final ForgeConfigSpec.IntValue REQUIRED_OP_LEVEL;
    public static final ForgeConfigSpec.IntValue STORAGE_SCAN_RADIUS;
    public static final ForgeConfigSpec.IntValue MAX_COMMANDS_PER_BATCH;

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();

        b.push("serverAgent");
        ENABLE_SERVER_AGENT = b.comment("Allow server-side /jea AI commands (console and authorized players)")
                .define("enableServerAgent", true);
        SERVER_PROVIDER = b.comment("LLM provider used by server-side /jea commands")
                .defineEnum("serverProvider", LlmProviderType.OPENAI);
        SERVER_MODEL = b.comment("Model override for server-side agent (blank uses provider default)")
                .define("serverModel", "");
        SERVER_BASE_URL = b.comment("Base URL override for server-side agent")
                .define("serverBaseUrl", "");
        SERVER_API_KEY = b.comment("API key for server-side agent (falls back to provider env var)")
                .define("serverApiKey", "");
        MAX_AGENT_STEPS = b.comment("Maximum ReAct tool-calling iterations per server-side /jea request")
                .defineInRange("maxAgentSteps", 20, 1, 20);
        b.pop();

        b.push("safety");
        ALLOW_SCRIPT_EXPORT = b.comment("Allow approved exports to world datapacks/jea_generated and computercraft/computer/<id>")
                .define("allowScriptExport", true);
        ALLOW_COMMAND_EXECUTION = b.comment("Allow approved execution of generated Minecraft commands on the server")
                .define("allowCommandExecution", true);
        REQUIRED_OP_LEVEL = b.comment("Minimum OP permission level required to approve script exports or execute commands")
                .defineInRange("requiredOpLevel", 2, 0, 4);
        STORAGE_SCAN_RADIUS = b.comment("Block radius for scanning nearby containers and modded storage networks")
                .defineInRange("storageScanRadius", 16, 4, 64);
        MAX_COMMANDS_PER_BATCH = b.comment("Maximum commands allowed in a single approved command batch")
                .defineInRange("maxCommandsPerBatch", 25, 1, 100);
        b.pop();

        SPEC = b.build();
    }

    private JeaServerConfig() {
    }

    public static String resolveServerApiKey(LlmProviderType type) {
        String configured = SERVER_API_KEY.get();
        if (configured != null && !configured.isBlank()) {
            return configured.trim();
        }
        if (!type.getEnvVarName().isBlank()) {
            String env = System.getenv(type.getEnvVarName());
            if (env != null && !env.isBlank()) {
                return env.trim();
            }
        }
        return "";
    }

    public static String resolveServerBaseUrl(LlmProviderType type) {
        String custom = SERVER_BASE_URL.get();
        if (custom != null && !custom.isBlank()) {
            return custom.trim();
        }
        return type.getDefaultBaseUrl();
    }

    public static String resolveServerModel(LlmProviderType type) {
        String override = SERVER_MODEL.get();
        if (override != null && !override.isBlank()) {
            return override.trim();
        }
        return type.getDefaultModel();
    }
}
