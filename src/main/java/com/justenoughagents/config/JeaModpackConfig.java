package com.justenoughagents.config;

import net.minecraftforge.common.ForgeConfigSpec;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Modpack Creator configuration (`config/justenoughagents-modpack.toml`).
 * Designed to be shipped inside modpacks (CurseForge / Modrinth) safely without touching
 * personal API keys (`jeaApi_PRIVITE_DO_NOT_SHARE`) or user client preferences.
 */
public final class JeaModpackConfig {
    public static final ForgeConfigSpec SPEC;

    // [modpack]
    public static final ForgeConfigSpec.ConfigValue<String> MODPACK_NAME;
    public static final ForgeConfigSpec.ConfigValue<String> MODPACK_VERSION;
    public static final ForgeConfigSpec.ConfigValue<String> CUSTOM_SYSTEM_INSTRUCTIONS;
    public static final ForgeConfigSpec.ConfigValue<String> JEAPACK_GUIDE_PATH;
    public static final ForgeConfigSpec.ConfigValue<List<? extends String>> STARTER_PROMPTS;

    // [gameplay]
    public static final ForgeConfigSpec.BooleanValue ENFORCE_STRICT_FAIR_PLAY;
    public static final ForgeConfigSpec.BooleanValue ALLOW_COMMAND_PROPOSALS;
    public static final ForgeConfigSpec.BooleanValue ALLOW_COMPUTERCRAFT_LUA;
    public static final ForgeConfigSpec.BooleanValue ALLOW_LOCAL_MCP_SERVER;
    public static final ForgeConfigSpec.ConfigValue<List<? extends String>> DISABLED_TOOLS;

    // [ui]
    public static final ForgeConfigSpec.BooleanValue SHOW_INVENTORY_JEA_BUTTON;
    public static final ForgeConfigSpec.BooleanValue SHOW_ITEM_TOOLTIP_HINTS;

    public static final List<String> DEFAULT_STARTER_PROMPTS = List.of(
            "Explain looked-at block|Explain what the block/entity I'm looking at is and how to use it.",
            "Craft Tree: Piston x4|Calculate the crafting tree for 4 minecraft:piston using my storage.",
            "Write CC Lua Monitor|Write a ComputerCraft Lua script that displays status on an attached monitor and call propose_cc_lua.",
            "Write .mcfunction|Write a safe Minecraft 1.20.1 .mcfunction that announces a welcome title and call propose_mcfunction."
    );

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();

        b.comment("Modpack Creator Settings for Just Enough Agents.",
                        "Safe to include in CurseForge/Modrinth modpacks (no personal API keys are stored here).")
                .push("modpack");

        MODPACK_NAME = b.comment("Display name of your modpack (injected into the AI system prompt, e.g. 'All The Tech 9')")
                .define("modpackName", "");
        MODPACK_VERSION = b.comment("Optional modpack version string (e.g. '1.4.2')")
                .define("modpackVersion", "");
        CUSTOM_SYSTEM_INSTRUCTIONS = b.comment("Extra pack-wide instructions injected into every AI prompt (complements jeapack.md)")
                .define("customSystemInstructions", "");
        JEAPACK_GUIDE_PATH = b.comment("Relative path from gameDir to your modpack creator guide Markdown file (default: 'jeapack.md')")
                .define("jeapackGuidePath", "jeapack.md");
        STARTER_PROMPTS = b.comment("Up to 4 starter prompt chips shown in an empty Chat tab. Format: 'Button Label|Prompt sent to AI'")
                .defineList("starterPrompts", DEFAULT_STARTER_PROMPTS, o -> o instanceof String s && !s.isBlank());
        b.pop();

        b.comment("Gameplay balance, Fair-Play, and tool controls for modpack creators.")
                .push("gameplay");
        ENFORCE_STRICT_FAIR_PLAY = b.comment("If true, enforces anti-X-Ray / anti-ESP line-of-sight rules even when cheats/OP are enabled")
                .define("enforceStrictFairPlay", false);
        ALLOW_COMMAND_PROPOSALS = b.comment("Allow the AI to propose Minecraft commands and .mcfunction files (propose_command / propose_mcfunction)")
                .define("allowCommandProposals", true);
        ALLOW_COMPUTERCRAFT_LUA = b.comment("Allow the AI to propose ComputerCraft (CC: Tweaked) Lua scripts (propose_cc_lua)")
                .define("allowComputerCraftLua", true);
        ALLOW_LOCAL_MCP_SERVER = b.comment("Allow players to start the built-in Local MCP server (127.0.0.1)")
                .define("allowLocalMcpServer", true);
        DISABLED_TOOLS = b.comment("Optional list of JEA tool names to disable in this modpack (e.g. ['scan_nearby_blocks', 'inspect_worldgen'])")
                .defineList("disabledTools", Collections.emptyList(), o -> o instanceof String);
        b.pop();

        b.comment("Default UI integration toggles for modpack creators.")
                .push("ui");
        SHOW_INVENTORY_JEA_BUTTON = b.comment("Show the 'JEA AI' quick-open button at the top of Inventory / JEI / EMI screens")
                .define("showInventoryJeaButton", true);
        SHOW_ITEM_TOOLTIP_HINTS = b.comment("Show the '[K] Ask JEA · [C] Craft Tree' hint line on item tooltips")
                .define("showItemTooltipHints", true);
        b.pop();

        SPEC = b.build();
    }

    private JeaModpackConfig() {
    }

    public static boolean isStrictFairPlayEnforced() {
        try {
            return ENFORCE_STRICT_FAIR_PLAY.get();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isLocalMcpAllowed() {
        try {
            return ALLOW_LOCAL_MCP_SERVER.get();
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static boolean isInventoryButtonEnabled() {
        try {
            return SHOW_INVENTORY_JEA_BUTTON.get();
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static boolean isTooltipHintsEnabled() {
        try {
            return SHOW_ITEM_TOOLTIP_HINTS.get();
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static boolean isToolDisabled(String toolName) {
        if (toolName == null || toolName.isBlank()) return false;
        String lower = toolName.trim().toLowerCase(Locale.ROOT);
        try {
            if (!ALLOW_COMMAND_PROPOSALS.get() && ("propose_command".equals(lower) || "propose_mcfunction".equals(lower))) {
                return true;
            }
            if (!ALLOW_COMPUTERCRAFT_LUA.get() && "propose_cc_lua".equals(lower)) {
                return true;
            }
            List<? extends String> disabled = DISABLED_TOOLS.get();
            if (disabled != null) {
                for (String s : disabled) {
                    if (s != null && s.trim().toLowerCase(Locale.ROOT).equals(lower)) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static String getJeapackGuidePath() {
        try {
            String p = JEAPACK_GUIDE_PATH.get();
            return (p != null && !p.isBlank()) ? p.trim() : "jeapack.md";
        } catch (Throwable ignored) {
            return "jeapack.md";
        }
    }

    public static List<String> getStarterPrompts() {
        try {
            List<? extends String> list = STARTER_PROMPTS.get();
            if (list != null && !list.isEmpty()) {
                return list.stream().map(Object::toString).toList();
            }
        } catch (Throwable ignored) {
        }
        return DEFAULT_STARTER_PROMPTS;
    }

    public static String buildModpackPromptHeader() {
        try {
            String name = MODPACK_NAME.get();
            String ver = MODPACK_VERSION.get();
            String custom = CUSTOM_SYSTEM_INSTRUCTIONS.get();
            return formatModpackPromptHeader(name, ver, custom);
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static String formatModpackPromptHeader(String name, String version, String customInstructions) {
        StringBuilder sb = new StringBuilder();
        if (name != null && !name.isBlank()) {
            sb.append("Active Modpack: ").append(name.trim());
            if (version != null && !version.isBlank()) {
                sb.append(" (v").append(version.trim()).append(")");
            }
            sb.append("\n");
        }
        if (customInstructions != null && !customInstructions.isBlank()) {
            sb.append("Modpack Creator Instructions: ").append(customInstructions.trim()).append("\n");
        }
        if (sb.isEmpty()) {
            return "";
        }
        return "\n\n=== Modpack Configuration ===\n" + sb.toString().trim();
    }

    public static Set<String> getDisabledToolSetForTest(boolean allowCommands, boolean allowLua, List<String> blacklist) {
        Set<String> out = new HashSet<>();
        if (!allowCommands) {
            out.add("propose_command");
            out.add("propose_mcfunction");
        }
        if (!allowLua) {
            out.add("propose_cc_lua");
        }
        if (blacklist != null) {
            for (String s : blacklist) {
                if (s != null && !s.isBlank()) out.add(s.trim().toLowerCase(Locale.ROOT));
            }
        }
        return out;
    }
}
