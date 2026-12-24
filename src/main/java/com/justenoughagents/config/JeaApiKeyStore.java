package com.justenoughagents.config;

import com.justenoughagents.llm.LlmProviderType;
import net.minecraftforge.fml.loading.FMLPaths;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * Isolated secret storage for BYOK API keys and MCP Bearer tokens.
 * - Client keys: `<gameDir>/jeaApi_PRIVITE_DO_NOT_SHARE`
 * - Server keys: `<serverDir>/jeaServerApi_PRIVITE_DO_NOT_SHARE`
 * Stored strictly outside `config/` and `world/` so CurseForge modpack exports, synced configs,
 * and shared worlds never accidentally leak API keys.
 */
public final class JeaApiKeyStore {
    public static final String FILE_NAME = "jeaApi_PRIVITE_DO_NOT_SHARE";
    public static final String SERVER_FILE_NAME = "jeaServerApi_PRIVITE_DO_NOT_SHARE";
    private static final String HEADER =
            "Just Enough Agents - PRIVATE API KEYS\n"
                    + "WARNING: NEVER SHARE THIS FILE OR UPLOAD IT TO CURSEFORGE / MODRINTH / GITHUB!\n"
                    + "Stored outside config/ intentionally so modpack exports stay safe.";
    private static final String SERVER_HEADER =
            "Just Enough Agents - PRIVATE SERVER API KEYS\n"
                    + "WARNING: NEVER SHARE THIS FILE OR UPLOAD IT TO CURSEFORGE / MODRINTH / GITHUB!\n"
                    + "Stored outside config/ and world/ intentionally so serverconfig syncs and world backups stay safe.\n"
                    + "Supported keys: openai_api_key, gemini_api_key, anthropic_api_key, deepseek_api_key, grok_api_key, kimi_api_key, custom_api_key";

    private static final String KEY_MCP_SERVER_TOKEN = "mcp_server_auth_token";
    private static final String KEY_MCP_EXTERNAL_TOKEN = "mcp_external_bearer_token";
    private static final Pattern LEGACY_SERVER_KEY_LINE = Pattern.compile("(?m)^\\s*serverApiKey\\s*=\\s*\"?([^\"\\r\\n]+?)\"?\\s*$");

    private static final Object LOCK = new Object();
    private static final Map<Path, Properties> CACHE = new HashMap<>();

    private JeaApiKeyStore() {
    }

    public static Path resolveDefaultFile() {
        try {
            return FMLPaths.GAMEDIR.get().resolve(FILE_NAME);
        } catch (Throwable ignored) {
            return Path.of(FILE_NAME);
        }
    }

    public static Path resolveDefaultServerFile() {
        try {
            return FMLPaths.GAMEDIR.get().resolve(SERVER_FILE_NAME);
        } catch (Throwable ignored) {
            return Path.of(SERVER_FILE_NAME);
        }
    }

    /**
     * Creates a commented template `jeaServerApi_PRIVITE_DO_NOT_SHARE` file if missing,
     * never overwriting an existing file.
     */
    public static void ensureServerFileExists() {
        ensureServerFileExists(resolveDefaultServerFile());
    }

    public static void ensureServerFileExists(Path file) {
        if (file == null) return;
        Path norm = file.toAbsolutePath().normalize();
        synchronized (LOCK) {
            if (Files.isRegularFile(norm)) return;
            try {
                if (norm.getParent() != null) {
                    Files.createDirectories(norm.getParent());
                }
                String template = "# " + SERVER_HEADER.replace("\n", "\n# ") + "\n"
                        + "# openai_api_key=\n"
                        + "# gemini_api_key=\n"
                        + "# anthropic_api_key=\n"
                        + "# deepseek_api_key=\n"
                        + "# grok_api_key=\n"
                        + "# kimi_api_key=\n"
                        + "# custom_api_key=\n";
                Files.writeString(norm, template, StandardCharsets.UTF_8);
                CACHE.put(norm, new Properties());
            } catch (IOException ignored) {
            }
        }
    }

    /**
     * Returns true if a legacy server TOML config still contains a non-empty `serverApiKey` entry.
     * Never returns or logs the secret value itself.
     */
    public static boolean legacyConfigContainsServerApiKey(Path serverConfigFile) {
        if (serverConfigFile == null || !Files.isRegularFile(serverConfigFile)) return false;
        try {
            String raw = Files.readString(serverConfigFile, StandardCharsets.UTF_8);
            var m = LEGACY_SERVER_KEY_LINE.matcher(raw);
            return m.find() && !m.group(1).trim().isEmpty();
        } catch (IOException ignored) {
            return false;
        }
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
        if (!stored.isBlank()) {
            return stored;
        }
        if (!type.getEnvVarName().isBlank()) {
            String env = System.getenv(type.getEnvVarName());
            if (env != null && !env.isBlank()) {
                return env.trim();
            }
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
        setProperty(file, keyNameFor(type), value, HEADER);
    }

    public static String getServerApiKey(LlmProviderType type) {
        return getServerApiKey(resolveDefaultServerFile(), type);
    }

    public static String getServerApiKey(Path file, LlmProviderType type) {
        if (type == null) return "";
        if (type == LlmProviderType.MCP_AGENT) {
            return getExternalMcpToken(file);
        }
        String stored = getProperty(file, keyNameFor(type));
        if (!stored.isBlank()) {
            return stored;
        }
        if (!type.getEnvVarName().isBlank()) {
            String env = System.getenv(type.getEnvVarName());
            if (env != null && !env.isBlank()) {
                return env.trim();
            }
        }
        return "";
    }

    public static void setServerApiKey(LlmProviderType type, String value) {
        setServerApiKey(resolveDefaultServerFile(), type, value);
    }

    public static void setServerApiKey(Path file, LlmProviderType type, String value) {
        if (type == null) return;
        setProperty(file, keyNameFor(type), value, SERVER_HEADER);
    }

    public static String getMcpServerAuthToken() {
        return getProperty(resolveDefaultFile(), KEY_MCP_SERVER_TOKEN);
    }

    public static void setMcpServerAuthToken(String token) {
        setProperty(resolveDefaultFile(), KEY_MCP_SERVER_TOKEN, token, HEADER);
    }

    public static String getExternalMcpToken() {
        return getExternalMcpToken(resolveDefaultFile());
    }

    public static String getExternalMcpToken(Path file) {
        String stored = getProperty(file, KEY_MCP_EXTERNAL_TOKEN);
        if (!stored.isBlank()) return stored;
        String env = System.getenv("JEA_MCP_TOKEN");
        return env != null ? env.trim() : "";
    }

    public static void setExternalMcpToken(String token) {
        setExternalMcpToken(resolveDefaultFile(), token);
    }

    public static void setExternalMcpToken(Path file, String token) {
        setProperty(file, KEY_MCP_EXTERNAL_TOKEN, token, HEADER);
    }

    private static String keyNameFor(LlmProviderType type) {
        return switch (type) {
            case OPENAI -> "openai_api_key";
            case GEMINI -> "gemini_api_key";
            case ANTHROPIC -> "anthropic_api_key";
            case DEEPSEEK -> "deepseek_api_key";
            case GROK -> "grok_api_key";
            case KIMI -> "kimi_api_key";
            case CUSTOM_OPENAI -> "custom_api_key";
            case MCP_AGENT -> KEY_MCP_EXTERNAL_TOKEN;
        };
    }

    private static String getProperty(Path file, String key) {
        synchronized (LOCK) {
            Properties props = loadLocked(file);
            String val = props.getProperty(key, "");
            return val == null ? "" : val.trim();
        }
    }

    private static void setProperty(Path file, String key, String value, String header) {
        synchronized (LOCK) {
            Properties props = loadLocked(file);
            String cleaned = value == null ? "" : value.trim();
            if (cleaned.isEmpty()) {
                props.remove(key);
            } else {
                props.setProperty(key, cleaned);
            }
            saveLocked(file, props, header);
        }
    }

    private static Properties loadLocked(Path file) {
        Path norm = file.toAbsolutePath().normalize();
        Properties existing = CACHE.get(norm);
        if (existing != null) {
            return existing;
        }
        Properties props = new Properties();
        if (Files.isRegularFile(norm)) {
            try (Reader reader = Files.newBufferedReader(norm, StandardCharsets.UTF_8)) {
                props.load(reader);
            } catch (IOException ignored) {
            }
        }
        CACHE.put(norm, props);
        return props;
    }

    private static void saveLocked(Path file, Properties props, String header) {
        Path norm = file.toAbsolutePath().normalize();
        try {
            if (norm.getParent() != null) {
                Files.createDirectories(norm.getParent());
            }
            try (Writer writer = Files.newBufferedWriter(norm, StandardCharsets.UTF_8)) {
                props.store(writer, header);
            }
            CACHE.put(norm, props);
        } catch (IOException ignored) {
        }
    }
}
