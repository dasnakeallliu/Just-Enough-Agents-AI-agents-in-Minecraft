package com.justenoughagents.safety;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class ActionExecutionModeTest {
    @Test
    public void testCyclingAndAutoExecuteMatrix() {
        assertEquals(ActionExecutionMode.AUTO_SAFE, ActionExecutionMode.ASK.next());
        assertEquals(ActionExecutionMode.TURBO, ActionExecutionMode.AUTO_SAFE.next());
        assertEquals(ActionExecutionMode.ASK, ActionExecutionMode.TURBO.next());

        assertFalse(ActionExecutionMode.ASK.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.SAFE));
        assertFalse(ActionExecutionMode.ASK.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.MODERATE));
        assertFalse(ActionExecutionMode.ASK.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.HIGH_RISK));

        assertTrue(ActionExecutionMode.AUTO_SAFE.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.SAFE));
        assertFalse(ActionExecutionMode.AUTO_SAFE.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.MODERATE));
        assertFalse(ActionExecutionMode.AUTO_SAFE.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.HIGH_RISK));

        assertTrue(ActionExecutionMode.TURBO.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.SAFE));
        assertTrue(ActionExecutionMode.TURBO.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.MODERATE));
        assertTrue(ActionExecutionMode.TURBO.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.HIGH_RISK));
    }

    @Test
    public void testCommandClassifier() {
        ScriptSafetyClassifier.SafetyReport safe = ScriptSafetyClassifier.classifyMinecraftCommands("say hello", 25);
        assertEquals(ScriptSafetyClassifier.RiskLevel.SAFE, safe.riskLevel());

        ScriptSafetyClassifier.SafetyReport moderate = ScriptSafetyClassifier.classifyMinecraftCommands("time set day", 25);
        assertEquals(ScriptSafetyClassifier.RiskLevel.MODERATE, moderate.riskLevel());

        ScriptSafetyClassifier.SafetyReport dangerous = ScriptSafetyClassifier.classifyMinecraftCommands("op hacker", 25);
        assertEquals(ScriptSafetyClassifier.RiskLevel.HIGH_RISK, dangerous.riskLevel());
    }
}
