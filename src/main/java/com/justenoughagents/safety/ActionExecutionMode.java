package com.justenoughagents.safety;

/**
 * Antigravity-style 3-tier execution policy for AI-proposed commands, .mcfunction scripts,
 * and ComputerCraft Lua scripts:
 * - ASK: Always pause for explicit 1-click Approve / Reject.
 * - AUTO_SAFE: Automatically run SAFE actions; ask approval for MODERATE and HIGH_RISK actions.
 * - TURBO: Automatically run all actions without prompting (still strictly enforces PathSandbox,
 *   server OP permissions, and JeaModpackConfig disables).
 */
public enum ActionExecutionMode {
    ASK("Ask", "jea.mode.ask"),
    AUTO_SAFE("Auto", "jea.mode.auto_safe"),
    TURBO("Turbo", "jea.mode.turbo");

    private final String shortLabel;
    private final String langKey;

    ActionExecutionMode(String shortLabel, String langKey) {
        this.shortLabel = shortLabel;
        this.langKey = langKey;
    }

    public String getShortLabel() {
        return shortLabel;
    }

    public String getLangKey() {
        return langKey;
    }

    public boolean shouldAutoExecute(ScriptSafetyClassifier.RiskLevel riskLevel) {
        if (riskLevel == null) {
            return false;
        }
        return switch (this) {
            case ASK -> false;
            case AUTO_SAFE -> riskLevel == ScriptSafetyClassifier.RiskLevel.SAFE;
            case TURBO -> true;
        };
    }

    public ActionExecutionMode next() {
        ActionExecutionMode[] vals = values();
        return vals[(ordinal() + 1) % vals.length];
    }
}
