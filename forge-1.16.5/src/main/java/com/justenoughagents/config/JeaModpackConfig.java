package com.justenoughagents.config;

import com.justenoughagents.util.Java8Compat;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

public final class JeaModpackConfig {
    public static final ForgeConfigSpec SPEC;

    public static final ForgeConfigSpec.ConfigValue<String> MODPACK_NAME;
    public static final ForgeConfigSpec.ConfigValue<String> MODPACK_VERSION;
    public static final ForgeConfigSpec.ConfigValue<String> CUSTOM_SYSTEM_INSTRUCTIONS;
    public static final ForgeConfigSpec.ConfigValue<String> JEAPACK_GUIDE_PATH;
    public static final ForgeConfigSpec.ConfigValue<List<? extends String>> STARTER_PROMPTS;

    public static final ForgeConfigSpec.BooleanValue ENFORCE_STRICT_FAIR_PLAY;
    public static final ForgeConfigSpec.BooleanValue ALLOW_COMMAND_PROPOSALS;
    public static final ForgeConfigSpec.BooleanValue ALLOW_COMPUTERCRAFT_LUA;
    public static final ForgeConfigSpec.BooleanValue ALLOW_LOCAL_MCP_SERVER;
    public static final ForgeConfigSpec.ConfigValue<List<? extends String>> DISABLED_TOOLS;

    public static final ForgeConfigSpec.BooleanValue SHOW_INVENTORY_JEA_BUTTON;
    public static final ForgeConfigSpec.BooleanValue SHOW_ITEM_TOOLTIP_HINTS;

    public static final List<String> DEFAULT_STARTER_PROMPTS = Java8Compat.listOf(
            "Explain looked-at block|Explain what the block/entity I'm looking at is and how to use it.",
            "Craft Tree: Piston x4|Calculate the crafting tree for 4 minecraft:piston using my storage.",
            "Write CC Lua Monitor|Write a ComputerCraft Lua script that displays status on an attached monitor and call propose_cc_lua.",
            "Write .mcfunction|Write a safe Minecraft 1.16.5 .mcfunction that announces a welcome title and call propose_mcfunction."
    );

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();

        b.push("modpack");
        MODPACK_NAME = b.comment("Display name of your modpack").define("modpackName", "");
        MODPACK_VERSION = b.comment("Optional modpack version").define("modpackVersion", "");
        CUSTOM_SYSTEM_INSTRUCTIONS = b.comment("Extra pack-wide instructions injected into every AI prompt").define("customSystemInstructions", "");
        JEAPACK_GUIDE_PATH = b.comment("Relative path from gameDir to jeapack.md").define("jeapackGuidePath", "jeapack.md");
        STARTER_PROMPTS = b.comment("Up to 4 starter prompt chips ('Label|Prompt')")
                .defineList("starterPrompts", DEFAULT_STARTER_PROMPTS, o -> o instanceof String && !Java8Compat.isBlank((String) o));
        b.pop();

        b.push("gameplay");
        ENFORCE_STRICT_FAIR_PLAY = b.comment("Enforce anti-X-Ray / anti-ESP even with cheats/OP").define("enforceStrictFairPlay", false);
        ALLOW_COMMAND_PROPOSALS = b.comment("Allow AI command & .mcfunction proposals").define("allowCommandProposals", true);
        ALLOW_COMPUTERCRAFT_LUA = b.comment("Allow AI ComputerCraft Lua proposals").define("allowComputerCraftLua", true);
        ALLOW_LOCAL_MCP_SERVER = b.comment("Allow Local MCP server").define("allowLocalMcpServer", true);
        DISABLED_TOOLS = b.comment("Optional list of JEA tool names to disable").defineList("disabledTools", Collections.<String>emptyList(), o -> o instanceof String);
        b.pop();

        b.push("ui");
        SHOW_INVENTORY_JEA_BUTTON = b.comment("Show JEA AI button on Inventory / JEI screens").define("showInventoryJeaButton", true);
        SHOW_ITEM_TOOLTIP_HINTS = b.comment("Show [K] Ask JEA / [C] Craft Tree on item tooltips").define("showItemTooltipHints", true);
        b.pop();

        SPEC = b.build();
    }

    private JeaModpackConfig() {
    }

    public static boolean isStrictFairPlayEnforced() {
        try { return ENFORCE_STRICT_FAIR_PLAY.get(); } catch (Throwable ignored) { return false; }
    }

    public static boolean isLocalMcpAllowed() {
        try { return ALLOW_LOCAL_MCP_SERVER.get(); } catch (Throwable ignored) { return true; }
    }

    public static boolean isInventoryButtonEnabled() {
        try { return SHOW_INVENTORY_JEA_BUTTON.get(); } catch (Throwable ignored) { return true; }
    }

    public static boolean isTooltipHintsEnabled() {
        try { return SHOW_ITEM_TOOLTIP_HINTS.get(); } catch (Throwable ignored) { return true; }
    }

    public static boolean isToolDisabled(String toolName) {
        if (Java8Compat.isBlank(toolName)) return false;
        String lower = toolName.trim().toLowerCase(Locale.ROOT);
        try {
            if (!ALLOW_COMMAND_PROPOSALS.get() && ("propose_command".equals(lower) || "propose_mcfunction".equals(lower))) return true;
            if (!ALLOW_COMPUTERCRAFT_LUA.get() && "propose_cc_lua".equals(lower)) return true;
            List<? extends String> disabled = DISABLED_TOOLS.get();
            if (disabled != null) {
                for (String s : disabled) {
                    if (s != null && s.trim().toLowerCase(Locale.ROOT).equals(lower)) return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static String getJeapackGuidePath() {
        try {
            String p = JEAPACK_GUIDE_PATH.get();
            return !Java8Compat.isBlank(p) ? p.trim() : "jeapack.md";
        } catch (Throwable ignored) {
            return "jeapack.md";
        }
    }

    public static List<String> getStarterPrompts() {
        try {
            List<? extends String> list = STARTER_PROMPTS.get();
            if (list != null && !list.isEmpty()) {
                List<String> out = new ArrayList<String>();
                for (String s : list) out.add(s);
                return out;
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
            StringBuilder sb = new StringBuilder();
            if (!Java8Compat.isBlank(name)) {
                sb.append("Active Modpack: ").append(name.trim());
                if (!Java8Compat.isBlank(ver)) sb.append(" (v").append(ver.trim()).append(")");
                sb.append("\n");
            }
            if (!Java8Compat.isBlank(custom)) {
                sb.append("Modpack Creator Instructions: ").append(custom.trim()).append("\n");
            }
            if (sb.length() == 0) return "";
            return "\n\n=== Modpack Configuration ===\n" + sb.toString().trim();
        } catch (Throwable ignored) {
            return "";
        }
    }
}
