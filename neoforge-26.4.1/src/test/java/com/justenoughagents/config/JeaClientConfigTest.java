package com.justenoughagents.config;

import com.justenoughagents.safety.ActionExecutionMode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class JeaClientConfigTest {

    @Test
    void saveToDiskIsSafeAndNonThrowingBeforeLoad() {
        assertNotNull(JeaClientConfig.SPEC);
        assertFalse(JeaClientConfig.SPEC.isLoaded());
        assertDoesNotThrow(JeaClientConfig::saveToDisk);
        assertDoesNotThrow(JeaClientConfig::saveToDisk);
    }

    @Test
    void definesAllPersistentClientConfigEntries() {
        assertNotNull(JeaClientConfig.ACTIVE_PROVIDER);
        assertNotNull(JeaClientConfig.MODEL_OVERRIDE);
        assertNotNull(JeaClientConfig.CUSTOM_BASE_URL);
        assertNotNull(JeaClientConfig.EXTERNAL_MCP_URL);
        assertNotNull(JeaClientConfig.THINKING_DEPTH);
        assertNotNull(JeaClientConfig.SHOW_THINKING);
        assertNotNull(JeaClientConfig.ACTION_MODE);
        assertNotNull(JeaClientConfig.MAX_AGENT_STEPS);
        assertNotNull(JeaClientConfig.AUTO_COMPRESS_CHAT);
        assertNotNull(JeaClientConfig.HUD_ENABLED);
        assertNotNull(JeaClientConfig.HUD_SHOW_GRAPH_WINDOW);
        assertNotNull(JeaClientConfig.MCP_AUTO_START);
        assertNotNull(JeaClientConfig.EXTERNAL_MCP_BRIDGE_TOOLS);

        assertEquals(ActionExecutionMode.ASK, JeaClientConfig.getActionExecutionMode());
        assertTrue(JeaClientConfig.isAutoCompressEnabled());
    }
}
