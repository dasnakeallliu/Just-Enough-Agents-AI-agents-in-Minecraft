package com.justenoughagents.safety;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ScriptSafetyClassifierTest {

    @Test
    void classifiesSafeMinecraftCommands() {
        var report = ScriptSafetyClassifier.classifyMinecraftCommands("say Hello world\ntellraw @s \"Hi\"", 25);
        assertEquals(ScriptSafetyClassifier.RiskLevel.SAFE, report.riskLevel());
        assertTrue(report.warnings().isEmpty());
    }

    @Test
    void flagsDestructiveMinecraftCommandsAsHighRisk() {
        var report = ScriptSafetyClassifier.classifyMinecraftCommands("kill @e\nfill 0 0 0 100 100 100 air", 25);
        assertEquals(ScriptSafetyClassifier.RiskLevel.HIGH_RISK, report.riskLevel());
        assertFalse(report.warnings().isEmpty());
    }

    @Test
    void flagsExcessiveCommandBatchAsHighRisk() {
        var report = ScriptSafetyClassifier.classifyMinecraftCommands("say 1\nsay 2\nsay 3\nsay 4", 3);
        assertEquals(ScriptSafetyClassifier.RiskLevel.HIGH_RISK, report.riskLevel());
    }

    @Test
    void flagsDangerousComputerCraftLuaAsHighRisk() {
        var report = ScriptSafetyClassifier.classifyComputerCraftLua("fs.delete(\"/\")\nos.reboot()");
        assertEquals(ScriptSafetyClassifier.RiskLevel.HIGH_RISK, report.riskLevel());
        assertFalse(report.warnings().isEmpty());
    }

    @Test
    void warnsOnUnyieldingLuaLoop() {
        var report = ScriptSafetyClassifier.classifyComputerCraftLua("while true do\n  print(\"hi\")\nend");
        assertEquals(ScriptSafetyClassifier.RiskLevel.MODERATE, report.riskLevel());
        assertTrue(report.warnings().stream().anyMatch(w -> w.contains("sleep")));
    }
}
