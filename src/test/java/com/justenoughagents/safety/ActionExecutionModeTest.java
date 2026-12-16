package com.justenoughagents.safety;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ActionExecutionModeTest {

    @Test
    void enforcesThreeTierAutoExecutionPolicy() {
        // ASK: never auto-executes
        assertFalse(ActionExecutionMode.ASK.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.SAFE));
        assertFalse(ActionExecutionMode.ASK.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.MODERATE));
        assertFalse(ActionExecutionMode.ASK.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.HIGH_RISK));

        // AUTO_SAFE: auto-executes SAFE only; pauses on MODERATE & HIGH_RISK
        assertTrue(ActionExecutionMode.AUTO_SAFE.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.SAFE));
        assertFalse(ActionExecutionMode.AUTO_SAFE.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.MODERATE));
        assertFalse(ActionExecutionMode.AUTO_SAFE.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.HIGH_RISK));

        // TURBO: auto-executes all non-null risk tiers (PathSandbox & OP checks still enforced at execution)
        assertTrue(ActionExecutionMode.TURBO.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.SAFE));
        assertTrue(ActionExecutionMode.TURBO.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.MODERATE));
        assertTrue(ActionExecutionMode.TURBO.shouldAutoExecute(ScriptSafetyClassifier.RiskLevel.HIGH_RISK));

        // Cycle order: ASK -> AUTO_SAFE -> TURBO -> ASK
        assertEquals(ActionExecutionMode.AUTO_SAFE, ActionExecutionMode.ASK.next());
        assertEquals(ActionExecutionMode.TURBO, ActionExecutionMode.AUTO_SAFE.next());
        assertEquals(ActionExecutionMode.ASK, ActionExecutionMode.TURBO.next());
    }
}
