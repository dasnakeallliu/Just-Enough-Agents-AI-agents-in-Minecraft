package com.justenoughagents.config;

import com.justenoughagents.llm.LlmProviderType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class JeaApiKeyStoreTest {

    @Test
    void storesAndReadsApiKeysInDedicatedJeaApiFileOutsideConfig(@TempDir Path tempGameDir) throws Exception {
        Path apiFile = tempGameDir.resolve(JeaApiKeyStore.FILE_NAME);
        assertEquals("jeaApi_PRIVITE_DO_NOT_SHARE", JeaApiKeyStore.FILE_NAME);
        assertFalse(Files.exists(apiFile));

        JeaApiKeyStore.setApiKey(apiFile, LlmProviderType.GEMINI, "AIza-test-secret-123");
        JeaApiKeyStore.setApiKey(apiFile, LlmProviderType.OPENAI, "sk-test-secret-456");
        JeaApiKeyStore.setExternalMcpToken(apiFile, "mcp-bearer-789");

        assertTrue(Files.isRegularFile(apiFile));
        assertFalse(Files.exists(tempGameDir.resolve("config")));

        assertEquals("AIza-test-secret-123", JeaApiKeyStore.getApiKey(apiFile, LlmProviderType.GEMINI));
        assertEquals("sk-test-secret-456", JeaApiKeyStore.getApiKey(apiFile, LlmProviderType.OPENAI));
        assertEquals("mcp-bearer-789", JeaApiKeyStore.getExternalMcpToken(apiFile));
        assertEquals("mcp-bearer-789", JeaApiKeyStore.getApiKey(apiFile, LlmProviderType.MCP_AGENT));

        String raw = Files.readString(apiFile, StandardCharsets.UTF_8);
        assertTrue(raw.contains("NEVER SHARE THIS FILE"), "Should include CurseForge/sharing warning header");
        assertTrue(raw.contains("gemini_api_key=AIza-test-secret-123"));
        assertTrue(raw.contains("openai_api_key=sk-test-secret-456"));

        // Clearing a key removes it cleanly
        JeaApiKeyStore.setApiKey(apiFile, LlmProviderType.OPENAI, "");
        String rawAfterClear = Files.readString(apiFile, StandardCharsets.UTF_8);
        assertFalse(rawAfterClear.contains("openai_api_key"));
        assertTrue(rawAfterClear.contains("gemini_api_key=AIza-test-secret-123"));
    }
}
