package com.justenoughagents.safety;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Classifies AI-generated Minecraft commands (.mcfunction / command batches) and ComputerCraft Lua scripts
 * into SAFE, MODERATE, or HIGH_RISK tiers to protect worlds from small/hallucinating models.
 */
public final class ScriptSafetyClassifier {
    public enum RiskLevel {
        SAFE("SAFE", 0x55FF55),
        MODERATE("MODERATE", 0xFFAA00),
        HIGH_RISK("HIGH RISK", 0xFF5555);

        private final String label;
        private final int colorRgb;

        RiskLevel(String label, int colorRgb) {
            this.label = label;
            this.colorRgb = colorRgb;
        }

        public String getLabel() {
            return label;
        }

        public int getColorRgb() {
            return colorRgb;
        }
    }

    public record SafetyReport(
            RiskLevel riskLevel,
            List<String> warnings
    ) {
        public String formatSummary() {
            if (warnings.isEmpty()) {
                return "[" + riskLevel.getLabel() + "] No dangerous patterns detected.";
            }
            return "[" + riskLevel.getLabel() + "] " + String.join("; ", warnings);
        }
    }

    private static final Pattern HIGH_RISK_MC = Pattern.compile(
            "(?i)(^|\\s|run\\s+)/?(stop|op|deop|ban|ban-ip|pardon|kick|whitelist|save-off|worldborder|forceload|fill|clone|kill\\s+@[ea]|data\\s+remove|gamerule\\s+randomTickSpeed)\\b"
    );
    private static final Pattern MODERATE_MC = Pattern.compile(
            "(?i)(^|\\s|run\\s+)/?(setblock|summon|give|clear|tp|teleport|kill|gamemode|difficulty|time\\s+set|weather|effect|enchant|execute|scoreboard\\s+objectives\\s+remove|function)\\b"
    );

    private static final Pattern HIGH_RISK_LUA = Pattern.compile(
            "(?i)(fs\\.delete|fs\\.move|shell\\.run\\s*\\([^)]*\\b(rm|delete|format)\\b|os\\.shutdown|os\\.reboot|http\\.post)"
    );
    private static final Pattern MODERATE_LUA = Pattern.compile(
            "(?i)(fs\\.open|io\\.open|redstone\\.setOutput|rs\\.setOutput|turtle\\.dig|turtle\\.place|turtle\\.attack|http\\.get|peripheral\\.call)"
    );
    private static final Pattern WHILE_TRUE_LUA = Pattern.compile("(?i)while\\s+true\\s+do");
    private static final Pattern YIELD_LUA = Pattern.compile("(?i)(sleep\\s*\\(|os\\.sleep|os\\.pullEvent)");

    private ScriptSafetyClassifier() {
    }

    public static SafetyReport classifyMinecraftCommands(String script, int maxBatchSize) {
        List<String> warnings = new ArrayList<>();
        RiskLevel level = RiskLevel.SAFE;

        if (script == null || script.isBlank()) {
            return new SafetyReport(RiskLevel.SAFE, List.of());
        }

        String[] lines = script.split("\\r?\\n");
        int commandCount = 0;

        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            commandCount++;

            if (HIGH_RISK_MC.matcher(trimmed).find()) {
                level = RiskLevel.HIGH_RISK;
                warnings.add("Line " + (i + 1) + " contains high-risk/destructive command: " + truncate(trimmed, 60));
            } else if (MODERATE_MC.matcher(trimmed).find()) {
                if (level == RiskLevel.SAFE) {
                    level = RiskLevel.MODERATE;
                }
                warnings.add("Line " + (i + 1) + " mutates world/player state: " + truncate(trimmed, 60));
            }

            // Detect broad @e selectors without type/distance filter
            String lower = trimmed.toLowerCase(Locale.ROOT);
            if (lower.contains("@e") && !lower.contains("@e[")) {
                level = RiskLevel.HIGH_RISK;
                warnings.add("Line " + (i + 1) + " uses unfiltered @e selector (affects all loaded entities)");
            }
        }

        if (commandCount > maxBatchSize) {
            level = RiskLevel.HIGH_RISK;
            warnings.add("Script has " + commandCount + " commands (exceeds safety batch limit of " + maxBatchSize + ")");
        }

        return new SafetyReport(level, warnings);
    }

    public static SafetyReport classifyComputerCraftLua(String luaCode) {
        List<String> warnings = new ArrayList<>();
        RiskLevel level = RiskLevel.SAFE;

        if (luaCode == null || luaCode.isBlank()) {
            return new SafetyReport(RiskLevel.SAFE, List.of());
        }

        String[] lines = luaCode.split("\\r?\\n");
        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if (trimmed.isEmpty() || trimmed.startsWith("--")) {
                continue;
            }
            if (HIGH_RISK_LUA.matcher(trimmed).find()) {
                level = RiskLevel.HIGH_RISK;
                warnings.add("Line " + (i + 1) + " uses destructive/system Lua API: " + truncate(trimmed, 60));
            } else if (MODERATE_LUA.matcher(trimmed).find()) {
                if (level == RiskLevel.SAFE) {
                    level = RiskLevel.MODERATE;
                }
            }
        }

        if (WHILE_TRUE_LUA.matcher(luaCode).find() && !YIELD_LUA.matcher(luaCode).find()) {
            if (level == RiskLevel.SAFE) {
                level = RiskLevel.MODERATE;
            }
            warnings.add("Infinite 'while true do' loop without sleep()/os.pullEvent() may hit CC too-long-without-yielding error");
        }

        return new SafetyReport(level, warnings);
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
}
