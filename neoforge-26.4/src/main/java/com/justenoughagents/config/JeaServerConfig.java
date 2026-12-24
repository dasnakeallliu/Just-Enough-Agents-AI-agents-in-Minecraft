package com.justenoughagents.config;

import com.justenoughagents.llm.LlmProviderType;
import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Server-side configuration for Just Enough Agents.
 * Controls dedicated/integrated server agent access, OP permissions, safety caps, and storage scan radius.
 * API keys are NEVER stored in this config (especially important when synced); they live exclusively in
 * <serverDir>/jeaServerApi_PRIVITE_DO_NOT_SHARE (or provider environment variables).
 */
public final class JeaServerConfig {
    public static final ModConfigSpec SPEC;

    public static final ModConfigSpec.BooleanValue ENABLE_SERVER_AGENT;
    public static final ModConfigSpec.EnumValue<LlmProviderType> SERVER_PROVIDER;
    public static final ModConfigSpec.ConfigValue<String> SERVER_MODEL;
    public static final ModConfigSpec.ConfigValue<String> SERVER_BASE_URL;
    public static final ModConfigSpec.IntValue MAX_AGENT_STEPS;

    public static final ModConfigSpec.BooleanValue ALLOW_SCRIPT_EXPORT;
    public static final ModConfigSpec.BooleanValue ALLOW_COMMAND_EXECUTION;
    public static final ModConfigSpec.IntValue REQUIRED_OP_LEVEL;
    public static final ModConfigSpec.IntValue STORAGE_SCAN_RADIUS;
    public static final ModConfigSpec.IntValue MAX_COMMANDS_PER_BATCH;

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();

        b.push("serverAgent");
        ENABLE_SERVER_AGENT = b.comment("Allow server-side /jea AI commands (console and authorized players)")
                .define("enableServerAgent", true);
        SERVER_PROVIDER = b.comment("LLM provider used by server-side /jea commands")
                .defineEnum("serverProvider", LlmProviderType.OPENAI);
        SERVER_MODEL = b.comment("Model override for server-side agent (blank uses provider default)")
                .define("serverModel", "");
        SERVER_BASE_URL = b.comment("Base URL override for server-side agent. API keys are NOT stored here — place them in <serverDir>/"
                        + JeaApiKeyStore.SERVER_FILE_NAME + " or set the provider environment variable.")
                .define("serverBaseUrl", "");
        MAX_AGENT_STEPS = b.comment("Maximum ReAct tool-calling iterations per server /jea request (up to 20)")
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
        return JeaApiKeyStore.getServerApiKey(type);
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
