package com.justenoughagents.safety;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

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
            "^(?:op|deop|ban|ban-ip|pardon|kick|stop|whitelist|save-off|forceload\\s+remove\\s+all|kill\\s+@e(?:\\s|$)|fill\\s+.*\\s+air|worldborder)\\b",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern MODERATE_CMD = Pattern.compile(
            "^(?:fill|clone|setblock|summon|kill|clear|tp|teleport|give|effect|gamerule|difficulty|weather|time|scoreboard|execute|data|function)\\b",
            Pattern.CASE_INSENSITIVE
    );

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
            if (line.startsWith("/")) line = line.substring(1).trim();
            cmdCount++;
            if (HIGH_RISK_CMD.matcher(line).find()) {
                level = RiskLevel.HIGH_RISK;
                warnings.add("High-risk command: " + line);
            } else if (MODERATE_CMD.matcher(line).find()) {
                if (level == RiskLevel.SAFE) level = RiskLevel.MODERATE;
                warnings.add("World/entity-modifying command: " + line.split("\\s+")[0]);
            }
        }
        if (maxBatch > 0 && cmdCount > maxBatch) {
            level = RiskLevel.HIGH_RISK;
            warnings.add("Exceeds max command batch (" + cmdCount + " > " + maxBatch + ")");
        }
        return new SafetyReport(level, warnings);
    }

    public static SafetyReport classifyComputerCraftLua(String luaCode) {
        List<String> warnings = new ArrayList<String>();
        RiskLevel level = RiskLevel.SAFE;
        if (luaCode == null || luaCode.trim().isEmpty()) {
            return new SafetyReport(RiskLevel.SAFE, warnings);
        }
        String lower = luaCode.toLowerCase(Locale.ROOT);
        if (lower.contains("fs.delete") || lower.contains("os.reboot") || lower.contains("os.shutdown")
                || lower.contains("shell.run(\"rm") || lower.contains("shell.run('rm")) {
            level = RiskLevel.HIGH_RISK;
            warnings.add("Destructive filesystem or system power call detected");
        } else if (lower.contains("http.") || lower.contains("redstone.") || lower.contains("turtle.")
                || lower.contains("commands.")) {
            level = RiskLevel.MODERATE;
            warnings.add("Interacts with world/network/redstone peripherals");
        }
        return new SafetyReport(level, warnings);
    }
}
