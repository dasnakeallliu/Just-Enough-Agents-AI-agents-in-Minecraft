package com.justenoughagents.config;

import com.justenoughagents.llm.LlmProviderType;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Properties;

/**
 * Isolated secret storage at <gameDir>/jeaApi_PRIVITE_DO_NOT_SHARE (outside config/) in pure Java 8.
 */
public final class JeaApiKeyStore {
    public static final String FILE_NAME = "jeaApi_PRIVITE_DO_NOT_SHARE";
    private static final String HEADER =
            "Just Enough Agents - PRIVATE API KEYS\n"
                    + "WARNING: NEVER SHARE THIS FILE OR UPLOAD IT TO CURSEFORGE / MODRINTH / GITHUB!\n"
                    + "Stored outside config/ intentionally so modpack exports stay safe.";

    private static final String KEY_MCP_SERVER_TOKEN = "mcp_server_auth_token";
    private static final String KEY_MCP_EXTERNAL_TOKEN = "mcp_external_bearer_token";

    private static final Object LOCK = new Object();
    private static Properties cached;
    private static Path cachedPath;
    private static volatile Path gameDirOverride;

    private JeaApiKeyStore() {
    }

    public static void setGameDir(File dir) {
        if (dir != null) {
            gameDirOverride = dir.toPath();
        }
    }

    public static Path resolveGameDir() {
        if (gameDirOverride != null) {
            return gameDirOverride;
        }
        return Paths.get(".").toAbsolutePath().normalize();
    }

    public static Path resolveDefaultFile() {
        return resolveGameDir().resolve(FILE_NAME);
    }

    public static String getApiKey(LlmProviderType type) {
        return getApiKey(resolveDefaultFile(), type);
    }

    public static String getApiKey(Path file, LlmProviderType type) {
        if (type == null) return "";
        if (type == LlmProviderType.MCP_AGENT) {
            return getExternalMcpToken(file);
        }
        String stored = getProperty(file, keyNameFor(type));
        if (!stored.isEmpty()) return stored;
        if (type.getEnvVarName() != null && !type.getEnvVarName().isEmpty()) {
            String env = System.getenv(type.getEnvVarName());
            if (env != null && !env.trim().isEmpty()) return env.trim();
        }
        return "";
    }

    public static void setApiKey(LlmProviderType type, String value) {
        setApiKey(resolveDefaultFile(), type, value);
    }

    public static void setApiKey(Path file, LlmProviderType type, String value) {
        if (type == null) return;
        if (type == LlmProviderType.MCP_AGENT) {
            setExternalMcpToken(file, value);
            return;
        }
        setProperty(file, keyNameFor(type), value);
    }

    public static String getMcpServerAuthToken() {
        return getProperty(resolveDefaultFile(), KEY_MCP_SERVER_TOKEN);
    }

    public static String getExternalMcpToken() {
        return getExternalMcpToken(resolveDefaultFile());
    }

    public static String getExternalMcpToken(Path file) {
        String stored = getProperty(file, KEY_MCP_EXTERNAL_TOKEN);
        if (!stored.isEmpty()) return stored;
        String env = System.getenv("JEA_MCP_TOKEN");
        return env != null ? env.trim() : "";
    }

    public static void setExternalMcpToken(String token) {
        setExternalMcpToken(resolveDefaultFile(), token);
    }

    public static void setExternalMcpToken(Path file, String token) {
        setProperty(file, KEY_MCP_EXTERNAL_TOKEN, token);
    }

    private static String keyNameFor(LlmProviderType type) {
        switch (type) {
            case OPENAI: return "openai_api_key";
            case GEMINI: return "gemini_api_key";
            case ANTHROPIC: return "anthropic_api_key";
            case DEEPSEEK: return "deepseek_api_key";
            case GROK: return "grok_api_key";
            case KIMI: return "kimi_api_key";
            case CUSTOM_OPENAI: return "custom_api_key";
            case MCP_AGENT: return KEY_MCP_EXTERNAL_TOKEN;
            default: return "custom_api_key";
        }
    }

    private static String getProperty(Path file, String key) {
        synchronized (LOCK) {
            Properties props = loadLocked(file);
            String val = props.getProperty(key, "");
            return val == null ? "" : val.trim();
        }
    }

    private static void setProperty(Path file, String key, String value) {
        synchronized (LOCK) {
            Properties props = loadLocked(file);
            String cleaned = value == null ? "" : value.trim();
            if (cleaned.isEmpty()) {
                props.remove(key);
            } else {
                props.setProperty(key, cleaned);
            }
            saveLocked(file, props);
        }
    }

    private static Properties loadLocked(Path file) {
        Path norm = file.toAbsolutePath().normalize();
        if (cached != null && norm.equals(cachedPath)) {
            return cached;
        }
        Properties props = new Properties();
        if (Files.isRegularFile(norm)) {
            try (BufferedReader reader = Files.newBufferedReader(norm, StandardCharsets.UTF_8)) {
                props.load(reader);
            } catch (IOException ignored) {
            }
        }
        cached = props;
        cachedPath = norm;
        return props;
    }

    private static void saveLocked(Path file, Properties props) {
        Path norm = file.toAbsolutePath().normalize();
        try {
            if (norm.getParent() != null) {
                Files.createDirectories(norm.getParent());
            }
            try (BufferedWriter writer = Files.newBufferedWriter(norm, StandardCharsets.UTF_8)) {
                props.store(writer, HEADER);
            }
            cached = props;
            cachedPath = norm;
        } catch (IOException ignored) {
        }
    }
}
