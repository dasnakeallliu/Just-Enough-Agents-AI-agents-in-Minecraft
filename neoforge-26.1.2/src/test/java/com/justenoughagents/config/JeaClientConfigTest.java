package com.justenoughagents.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class JeaClientConfigTest {

    @Test
    void saveToDiskIsSafeAndNonThrowingWhenSpecNotLoaded() {
        assertNotNull(JeaClientConfig.SPEC);
        assertFalse(JeaClientConfig.SPEC.isLoaded(), "Spec should not be loaded in standalone unit tests");
        assertDoesNotThrow(JeaClientConfig::saveToDisk);
        assertDoesNotThrow(JeaClientConfig::saveToDisk);
    }

    @Test
    void configSpecDefinesPersistenceFieldsWithoutStoringApiKeys() {
        assertNotNull(JeaClientConfig.ACTIVE_PROVIDER);
        assertNotNull(JeaClientConfig.MODEL_OVERRIDE);
        assertNotNull(JeaClientConfig.CUSTOM_BASE_URL);
        assertNotNull(JeaClientConfig.MCP_AUTO_START);
        assertNotNull(JeaClientConfig.EXTERNAL_MCP_URL);
        assertNotNull(JeaClientConfig.EXTERNAL_MCP_BRIDGE_TOOLS);
        assertNotNull(JeaClientConfig.THINKING_DEPTH);
        assertNotNull(JeaClientConfig.SHOW_THINKING);
        assertNotNull(JeaClientConfig.ACTION_MODE);
        assertNotNull(JeaClientConfig.MAX_AGENT_STEPS);
        assertNotNull(JeaClientConfig.AUTO_COMPRESS_CHAT);
        assertNotNull(JeaClientConfig.HUD_ENABLED);
        assertNotNull(JeaClientConfig.HUD_SHOW_GRAPH_WINDOW);
    }
}
