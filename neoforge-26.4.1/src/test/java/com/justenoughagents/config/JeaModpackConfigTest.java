package com.justenoughagents.config;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class JeaModpackConfigTest {

    @Test
    void formatsModpackPromptHeaderCleanly() {
        String header = JeaModpackConfig.formatModpackPromptHeader(
                "GregTech Skyfactory",
                "2.1.0",
                "Always suggest Ex Nihilo sieving instead of overworld mining."
        );
        assertTrue(header.contains("=== Modpack Configuration ==="));
        assertTrue(header.contains("Active Modpack: GregTech Skyfactory (v2.1.0)"));
        assertTrue(header.contains("Always suggest Ex Nihilo sieving instead of overworld mining."));

        assertEquals("", JeaModpackConfig.formatModpackPromptHeader("", "", ""));
    }

    @Test
    void buildsDisabledToolSetFromTogglesAndBlacklist() {
        Set<String> disabled = JeaModpackConfig.getDisabledToolSetForTest(
                false,
                false,
                List.of("scan_nearby_blocks", "INSPECT_WORLDGEN")
        );
        assertTrue(disabled.contains("propose_command"));
        assertTrue(disabled.contains("propose_mcfunction"));
        assertTrue(disabled.contains("propose_cc_lua"));
        assertTrue(disabled.contains("scan_nearby_blocks"));
        assertTrue(disabled.contains("inspect_worldgen"));
        assertFalse(disabled.contains("inspect_recipes"));
    }

    @Test
    void exposesFourDefaultStarterPromptsWithLabelAndPrompt() {
        List<String> defaults = JeaModpackConfig.DEFAULT_STARTER_PROMPTS;
        assertEquals(4, defaults.size());
        for (String entry : defaults) {
            assertTrue(entry.contains("|"), "Starter prompt entry should use 'Label|Prompt' format");
        }
    }
}
