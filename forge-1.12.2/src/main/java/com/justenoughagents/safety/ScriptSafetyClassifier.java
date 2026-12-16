package com.justenoughagents.safety;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Classifies AI-generated Minecraft 1.12.2 commands and ComputerCraft Lua scripts into
 * SAFE, MODERATE, or HIGH_RISK tiers (pure Java 8).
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

        public String getLabel() { return label; }
        public int getColorRgb() { return colorRgb; }
    }

    public static final class SafetyReport {
        private final RiskLevel riskLevel;
        private final List<String> warnings;

        public SafetyReport(RiskLevel riskLevel, List<String> warnings) {
            this.riskLevel = riskLevel;
            this.warnings = warnings == null ? Collections.<String>emptyList() : Collections.unmodifiableList(new ArrayList<String>(warnings));
        }

        public RiskLevel riskLevel() { return riskLevel; }
        public List<String> warnings() { return warnings; }

        public String formatSummary() {
            if (warnings.isEmpty()) {
                return "[" + riskLevel.getLabel() + "] No dangerous patterns detected.";
            }
            StringBuilder sb = new StringBuilder("[").append(riskLevel.getLabel()).append("] ");
            for (int i = 0; i < warnings.size(); i++) {
                if (i > 0) sb.append("; ");
                sb.append(warnings.get(i));
            }
            return sb.toString();
        }
    }

    private static final Pattern HIGH_RISK_CMD = Pattern.compile(
            "^/?(stop|ban|ban-ip|pardon|op|deop|whitelist|save-off|kill\\s+@e\\s*$|kill\\s+@a)", Pattern.CASE_INSENSITIVE);
    private static final Pattern MODERATE_CMD = Pattern.compile(
            "^/?(fill|clone|setblock|summon|kill|tp|teleport|give|clear|effect|gamerule|difficulty|worldborder|scoreboard|execute)", Pattern.CASE_INSENSITIVE);
    private static final Pattern LUA_FS_DELETE = Pattern.compile("\\bfs\\.(delete|move|open)\\s*\\(", Pattern.CASE_INSENSITIVE);
    private static final Pattern LUA_SHELL_RUN = Pattern.compile("\\b(shell\\.run|os\\.reboot|os\\.shutdown|http\\.)", Pattern.CASE_INSENSITIVE);

    private ScriptSafetyClassifier() {
    }

    public static SafetyReport classifyMinecraftCommands(String content, int maxBatch) {
        List<String> warnings = new ArrayList<String>();
        RiskLevel level = RiskLevel.SAFE;
        if (content == null || content.trim().isEmpty()) {
            return new SafetyReport(RiskLevel.SAFE, warnings);
        }
        String[] lines = content.split("\\r?\\n");
        int cmdCount = 0;
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            cmdCount++;
            String lower = line.toLowerCase(Locale.ROOT);
            if (HIGH_RISK_CMD.matcher(lower).find()) {
                level = RiskLevel.HIGH_RISK;
                warnings.add("High-risk command: " + line);
            } else if (MODERATE_CMD.matcher(lower).find()) {
                if (level == RiskLevel.SAFE) level = RiskLevel.MODERATE;
                warnings.add("World/entity-modifying command: " + line.split("\\s+")[0]);
            }
        }
        if (cmdCount > maxBatch) {
            level = RiskLevel.HIGH_RISK;
            warnings.add("Batch has " + cmdCount + " commands (limit: " + maxBatch + ")");
        }
        return new SafetyReport(level, warnings);
    }

    public static SafetyReport classifyComputerCraftLua(String code) {
        List<String> warnings = new ArrayList<String>();
        RiskLevel level = RiskLevel.SAFE;
        if (code == null || code.trim().isEmpty()) {
            return new SafetyReport(RiskLevel.SAFE, warnings);
        }
        if (LUA_FS_DELETE.matcher(code).find()) {
            level = RiskLevel.HIGH_RISK;
            warnings.add("Uses fs.delete/move/open");
        }
        if (LUA_SHELL_RUN.matcher(code).find()) {
            if (level == RiskLevel.SAFE) level = RiskLevel.MODERATE;
            warnings.add("Uses shell.run, os.reboot/shutdown, or http API");
        }
        return new SafetyReport(level, warnings);
    }
}
