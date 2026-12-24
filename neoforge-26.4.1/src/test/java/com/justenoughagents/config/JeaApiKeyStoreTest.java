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

    @Test
    void storesServerApiKeysInDedicatedFileSeparateFromClientAndDetectsLegacyToml(@TempDir Path tempGameDir) throws Exception {
        assertEquals("jeaServerApi_PRIVITE_DO_NOT_SHARE", JeaApiKeyStore.SERVER_FILE_NAME);
        Path clientFile = tempGameDir.resolve(JeaApiKeyStore.FILE_NAME);
        Path serverFile = tempGameDir.resolve(JeaApiKeyStore.SERVER_FILE_NAME);

        JeaApiKeyStore.ensureServerFileExists(serverFile);
        assertTrue(Files.isRegularFile(serverFile));
        assertTrue(Files.readString(serverFile, StandardCharsets.UTF_8).contains("PRIVATE SERVER API KEYS"));

        JeaApiKeyStore.setApiKey(clientFile, LlmProviderType.OPENAI, "sk-client-111");
        JeaApiKeyStore.setServerApiKey(serverFile, LlmProviderType.OPENAI, "sk-server-222");
        assertEquals("sk-client-111", JeaApiKeyStore.getApiKey(clientFile, LlmProviderType.OPENAI));
        assertEquals("sk-server-222", JeaApiKeyStore.getServerApiKey(serverFile, LlmProviderType.OPENAI));

        // Legacy server TOML detection
        Path legacyToml = tempGameDir.resolve("world/serverconfig/justenoughagents-server.toml");
        Files.createDirectories(legacyToml.getParent());
        Files.writeString(legacyToml, "[serverAgent]\nserverApiKey = \"sk-old-leaked\"\n");
        assertTrue(JeaApiKeyStore.legacyConfigContainsServerApiKey(legacyToml));

        Files.writeString(legacyToml, "[serverAgent]\nserverApiKey = \"\"\n");
        assertFalse(JeaApiKeyStore.legacyConfigContainsServerApiKey(legacyToml));

        // Verify JeaServerConfig no longer exposes a SERVER_API_KEY field in TOML spec
        assertThrows(NoSuchFieldException.class, () -> JeaServerConfig.class.getField("SERVER_API_KEY"));
    }
}
