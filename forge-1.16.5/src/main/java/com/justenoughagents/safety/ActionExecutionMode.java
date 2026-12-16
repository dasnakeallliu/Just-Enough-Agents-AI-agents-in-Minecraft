package com.justenoughagents.safety;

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

    public String getShortLabel() { return shortLabel; }
    public String getLangKey() { return langKey; }

    public boolean shouldAutoExecute(ScriptSafetyClassifier.RiskLevel riskLevel) {
        if (riskLevel == null) return false;
        switch (this) {
            case ASK:
                return false;
            case AUTO_SAFE:
                return riskLevel == ScriptSafetyClassifier.RiskLevel.SAFE;
            case TURBO:
                return true;
            default:
                return false;
        }
    }

    public ActionExecutionMode next() {
        ActionExecutionMode[] vals = values();
        return vals[(ordinal() + 1) % vals.length];
    }
}
