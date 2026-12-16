package com.justenoughagents.llm;

import java.util.List;
import java.util.Locale;

/**
 * Built-in LLM provider presets with current 2026 model options for the Settings model selector.
 */
public enum LlmProviderType {
    OPENAI(
            "OpenAI",
            "https://api.openai.com/v1",
            "gpt-6-luna",
            "OPENAI_API_KEY",
            Protocol.OPENAI_COMPATIBLE,
            List.of(
                    new ModelOption("gpt-6-luna", "GPT-6 Luna (Fast)"),
                    new ModelOption("gpt-6.2-sol", "GPT-6.2 Sol (Balanced)"),
                    new ModelOption("gpt-6.3-astra", "GPT-6.3 Astra (Flagship)"),
                    new ModelOption("gpt-6.1-terra", "GPT-6.1 Terra"),
                    new ModelOption("gpt-5.2", "GPT-5.2 (Legacy)")
            )
    ),
    GEMINI(
            "Gemini",
            "https://generativelanguage.googleapis.com/v1beta",
            "gemini-3.8-flash",
            "GEMINI_API_KEY",
            Protocol.GEMINI_NATIVE,
            List.of(
                    new ModelOption("gemini-3.8-flash", "Gemini 3.8 Flash (Standard)"),
                    new ModelOption("gemini-4-argon", "Gemini 4 Argon (Flagship)"),
                    new ModelOption("gemini-3.5-flash-lite", "Gemini 3.5 Flash-Lite (Ultra Fast)"),
                    new ModelOption("gemini-3.5-flash", "Gemini 3.5 Flash"),
                    new ModelOption("gemini-flash-latest", "Gemini Flash Latest (Auto)")
            )
    ),
    ANTHROPIC(
            "Anthropic",
            "https://api.anthropic.com/v1",
            "claude-sonnet-5-5",
            "ANTHROPIC_API_KEY",
            Protocol.ANTHROPIC_NATIVE,
            List.of(
                    new ModelOption("claude-sonnet-5-5", "Claude Sonnet 5.5 (Balanced)"),
                    new ModelOption("claude-opus-5-5", "Claude Opus 5.5 (Coding)"),
                    new ModelOption("claude-haiku-5-5", "Claude Haiku 5.5 (Fast)"),
                    new ModelOption("claude-fable-5-2", "Claude Fable 5.2 (Frontier)"),
                    new ModelOption("claude-sonnet-4-6", "Claude Sonnet 4.6")
            )
    ),
    DEEPSEEK(
            "DeepSeek",
            "https://api.deepseek.com/v1",
            "deepseek-flash",
            "DEEPSEEK_API_KEY",
            Protocol.OPENAI_COMPATIBLE,
            List.of(
                    new ModelOption("deepseek-flash", "DeepSeek-V4.1-Flash (Fast / 1M)"),
                    new ModelOption("deepseek-v4-pro", "DeepSeek-V4-Pro (Reasoning)")
            )
    ),
    GROK(
            "Grok (xAI)",
            "https://api.x.ai/v1",
            "grok-4.7",
            "XAI_API_KEY",
            Protocol.OPENAI_COMPATIBLE,
            List.of(
                    new ModelOption("grok-4.7", "Grok 4.7 (Flagship)"),
                    new ModelOption("grok-420-reasoning", "Grok 420 (Heavy Reasoning)")
            )
    ),
    KIMI(
            "Kimi",
            "https://api.moonshot.cn/v1",
            "kimi-k3.1-pro-highspeed",
            "MOONSHOT_API_KEY",
            Protocol.OPENAI_COMPATIBLE,
            List.of(
                    new ModelOption("kimi-k3.1-pro-highspeed", "Kimi K3.1 Pro Highspeed"),
                    new ModelOption("kimi-k3.1-pro", "Kimi K3.1 Pro (1M)"),
                    new ModelOption("kimi-k3", "Kimi K3")
            )
    ),
    CUSTOM_OPENAI(
            "Custom / Ollama",
            "http://127.0.0.1:11434/v1",
            "qwen3:8b",
            "JEA_CUSTOM_API_KEY",
            Protocol.OPENAI_COMPATIBLE,
            List.of(
                    new ModelOption("qwen3:8b", "Ollama: qwen3:8b"),
                    new ModelOption("qwen3-coder:7b", "Ollama: qwen3-coder:7b"),
                    new ModelOption("deepseek-r1:8b", "Ollama: deepseek-r1:8b"),
                    new ModelOption("gemma3:4b", "Ollama: gemma3:4b")
            )
    ),
    MCP_AGENT(
            "MCP Agent",
            "http://127.0.0.1:3000/mcp",
            "bridge",
            "JEA_MCP_TOKEN",
            Protocol.MCP_JSONRPC,
            List.of(
                    new ModelOption("bridge", "Connected MCP Bridge (GrokBot / Inbox)"),
                    new ModelOption("auto", "Outbound MCP Server (Auto-Detect)"),
                    new ModelOption("chat", "Outbound MCP Tool: chat"),
                    new ModelOption("ask", "Outbound MCP Tool: ask"),
                    new ModelOption("sampling", "Outbound MCP Sampling")
            )
    );

    public record ModelOption(String id, String label) {
    }

    public enum Protocol {
        OPENAI_COMPATIBLE,
        GEMINI_NATIVE,
        ANTHROPIC_NATIVE,
        MCP_JSONRPC
    }

    private final String displayName;
    private final String defaultBaseUrl;
    private final String defaultModel;
    private final String envVarName;
    private final Protocol protocol;
    private final List<ModelOption> presetModels;

    LlmProviderType(String displayName, String defaultBaseUrl, String defaultModel, String envVarName, Protocol protocol, List<ModelOption> presetModels) {
        this.displayName = displayName;
        this.defaultBaseUrl = defaultBaseUrl;
        this.defaultModel = defaultModel;
        this.envVarName = envVarName;
        this.protocol = protocol;
        this.presetModels = presetModels;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getDefaultBaseUrl() {
        return defaultBaseUrl;
    }

    public String getDefaultModel() {
        return defaultModel;
    }

    public String getEnvVarName() {
        return envVarName;
    }

    public Protocol getProtocol() {
        return protocol;
    }

    public List<ModelOption> getPresetModels() {
        return presetModels;
    }

    public String getModelDisplayLabel(String modelId) {
        if (modelId == null || modelId.isBlank()) {
            return presetModels.isEmpty() ? defaultModel : presetModels.get(0).label();
        }
        for (ModelOption opt : presetModels) {
            if (opt.id().equals(modelId)) {
                return opt.label();
            }
        }
        return modelId + " (Custom)";
    }

    public boolean requiresApiKey() {
        return this != CUSTOM_OPENAI && this != MCP_AGENT;
    }

    public static LlmProviderType fromName(String raw) {
        if (raw == null || raw.isBlank()) {
            return OPENAI;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "openai", "gpt" -> OPENAI;
            case "gemini", "google" -> GEMINI;
            case "anthropic", "claude" -> ANTHROPIC;
            case "deepseek" -> DEEPSEEK;
            case "grok", "xai" -> GROK;
            case "kimi", "moonshot" -> KIMI;
            case "custom", "custom_openai", "ollama", "lmstudio", "local" -> CUSTOM_OPENAI;
            case "mcp", "mcp_agent", "grokbot" -> MCP_AGENT;
            default -> {
                for (LlmProviderType type : values()) {
                    if (type.name().equalsIgnoreCase(normalized)) {
                        yield type;
                    }
                }
                yield OPENAI;
            }
        };
    }
}
