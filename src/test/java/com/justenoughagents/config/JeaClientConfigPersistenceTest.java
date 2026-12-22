package com.justenoughagents.config;

import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import com.justenoughagents.llm.LlmModels;
import com.justenoughagents.llm.LlmProviderType;
import com.justenoughagents.safety.ActionExecutionMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class JeaClientConfigPersistenceTest {

    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        JeaClientConfig.SPEC.acceptConfig(null);
    }

    @Test
    void saveToDiskAndShutdownHookAreSafeWhenUnloaded() {
        JeaClientConfig.SPEC.acceptConfig(null);
        assertFalse(JeaClientConfig.SPEC.isLoaded());
        assertDoesNotThrow(JeaClientConfig::saveToDisk);
        assertDoesNotThrow(JeaClientConfig::registerShutdownHookOnce);
        assertDoesNotThrow(JeaClientConfig::registerShutdownHookOnce);
    }

    @Test
    void saveToDiskPersistsAllClientSettingsAcrossReloadWithoutStoringApiKeys() throws Exception {
        Path tomlPath = tempDir.resolve("justenoughagents-client.toml");

        try (CommentedFileConfig writeConfig = CommentedFileConfig.builder(tomlPath).sync().build()) {
            writeConfig.load();
            JeaClientConfig.SPEC.acceptConfig(writeConfig);
            assertTrue(JeaClientConfig.SPEC.isLoaded());

            JeaClientConfig.ACTIVE_PROVIDER.set(LlmProviderType.DEEPSEEK);
            JeaClientConfig.MODEL_OVERRIDE.set("deepseek-reasoner");
            JeaClientConfig.CUSTOM_BASE_URL.set("http://127.0.0.1:11434/v1");
            JeaClientConfig.EXTERNAL_MCP_URL.set("http://127.0.0.1:3001/mcp");
            JeaClientConfig.EXTERNAL_MCP_BRIDGE_TOOLS.set(true);
            JeaClientConfig.MCP_AUTO_START.set(true);
            JeaClientConfig.THINKING_DEPTH.set(LlmModels.ThinkingDepth.HIGH);
            JeaClientConfig.SHOW_THINKING.set(false);
            JeaClientConfig.ACTION_MODE.set(ActionExecutionMode.AUTO_SAFE);
            JeaClientConfig.MAX_AGENT_STEPS.set(15);
            JeaClientConfig.AUTO_COMPRESS_CHAT.set(false);
            JeaClientConfig.HUD_ENABLED.set(false);
            JeaClientConfig.HUD_SHOW_GRAPH_WINDOW.set(false);

            assertDoesNotThrow(JeaClientConfig::saveToDisk);
        }

        JeaClientConfig.SPEC.acceptConfig(null);
        assertTrue(Files.isRegularFile(tomlPath));
        String rawToml = Files.readString(tomlPath, StandardCharsets.UTF_8);
        assertFalse(rawToml.toLowerCase().contains("api_key"));
        assertFalse(rawToml.toLowerCase().contains("apikey"));

        try (CommentedFileConfig readConfig = CommentedFileConfig.builder(tomlPath).sync().build()) {
            readConfig.load();
            JeaClientConfig.SPEC.acceptConfig(readConfig);

            assertEquals(LlmProviderType.DEEPSEEK, JeaClientConfig.ACTIVE_PROVIDER.get());
            assertEquals("deepseek-reasoner", JeaClientConfig.MODEL_OVERRIDE.get());
            assertEquals("http://127.0.0.1:11434/v1", JeaClientConfig.CUSTOM_BASE_URL.get());
            assertEquals("http://127.0.0.1:3001/mcp", JeaClientConfig.EXTERNAL_MCP_URL.get());
            assertTrue(JeaClientConfig.EXTERNAL_MCP_BRIDGE_TOOLS.get());
            assertTrue(JeaClientConfig.MCP_AUTO_START.get());
            assertEquals(LlmModels.ThinkingDepth.HIGH, JeaClientConfig.THINKING_DEPTH.get());
            assertFalse(JeaClientConfig.SHOW_THINKING.get());
            assertEquals(ActionExecutionMode.AUTO_SAFE, JeaClientConfig.ACTION_MODE.get());
            assertEquals(15, JeaClientConfig.MAX_AGENT_STEPS.get());
            assertFalse(JeaClientConfig.AUTO_COMPRESS_CHAT.get());
            assertFalse(JeaClientConfig.HUD_ENABLED.get());
            assertFalse(JeaClientConfig.HUD_SHOW_GRAPH_WINDOW.get());
        }
    }
}
