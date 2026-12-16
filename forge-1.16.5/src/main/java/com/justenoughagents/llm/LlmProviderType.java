package com.justenoughagents.llm;

import com.justenoughagents.util.Java8Compat;

import java.util.List;

/**
 * Supported LLM providers and 2026 preset model lists (Java 8 compatible).
 */
public enum LlmProviderType {
    OPENAI(
            "OpenAI",
            "https://api.openai.com/v1",
            "gpt-5.4-mini",
            "OPENAI_API_KEY",
            true,
            Java8Compat.listOf(
                    new ModelOption("gpt-5.4-mini", "GPT-5.4 Mini (Fast)"),
                    new ModelOption("gpt-5.4", "GPT-5.4 (Flagship)"),
                    new ModelOption("o4-mini", "o4-mini (Reasoning)"),
                    new ModelOption("gpt-4.1-mini", "GPT-4.1 Mini")
            )
    ),
    GEMINI(
            "Gemini",
            "https://generativelanguage.googleapis.com/v1beta",
            "gemini-2.5-flash",
            "GEMINI_API_KEY",
            true,
            Java8Compat.listOf(
                    new ModelOption("gemini-2.5-flash", "Gemini 2.5 Flash (Fast)"),
                    new ModelOption("gemini-2.5-pro", "Gemini 2.5 Pro (Smart)"),
                    new ModelOption("gemini-3.0-flash", "Gemini 3.0 Flash")
            )
    ),
    ANTHROPIC(
            "Anthropic",
            "https://api.anthropic.com/v1",
            "claude-sonnet-4-5",
            "ANTHROPIC_API_KEY",
            true,
            Java8Compat.listOf(
                    new ModelOption("claude-sonnet-4-5", "Claude Sonnet 4.5"),
                    new ModelOption("claude-opus-4-5", "Claude Opus 4.5"),
                    new ModelOption("claude-haiku-4-5", "Claude Haiku 4.5 (Fast)")
            )
    ),
    DEEPSEEK(
            "DeepSeek",
            "https://api.deepseek.com/v1",
            "deepseek-chat",
            "DEEPSEEK_API_KEY",
            true,
            Java8Compat.listOf(
                    new ModelOption("deepseek-chat", "DeepSeek V3.2 Chat"),
                    new ModelOption("deepseek-reasoner", "DeepSeek R1 Reasoner")
            )
    ),
    GROK(
            "Grok (xAI)",
            "https://api.x.ai/v1",
            "grok-4.1-fast",
            "XAI_API_KEY",
            true,
            Java8Compat.listOf(
                    new ModelOption("grok-4.1-fast", "Grok 4.1 Fast"),
                    new ModelOption("grok-4.1", "Grok 4.1 (Flagship)")
            )
    ),
    KIMI(
            "Kimi",
            "https://api.moonshot.ai/v1",
            "kimi-k2-turbo-preview",
            "MOONSHOT_API_KEY",
            true,
            Java8Compat.listOf(
                    new ModelOption("kimi-k2-turbo-preview", "Kimi K2 Turbo"),
                    new ModelOption("kimi-k2-thinking", "Kimi K2 Thinking")
            )
    ),
    CUSTOM_OPENAI(
            "Custom / Ollama",
            "http://127.0.0.1:11434/v1",
            "qwen2.5:7b",
            "JEA_CUSTOM_API_KEY",
            false,
            Java8Compat.listOf(
                    new ModelOption("qwen2.5:7b", "Qwen 2.5 7B (Ollama)"),
                    new ModelOption("llama3.2:3b", "Llama 3.2 3B (Ollama)"),
                    new ModelOption("deepseek-r1:8b", "DeepSeek R1 8B (Ollama)")
            )
    ),
    MCP_AGENT(
            "MCP Agent",
            "http://127.0.0.1:3000/mcp",
            "mcp-bridge",
            "JEA_MCP_TOKEN",
            false,
            Java8Compat.listOf(
                    new ModelOption("mcp-bridge", "Local MCP Bridge (GrokBot/Claude)")
            )
    );

    public static final class ModelOption {
        private final String id;
        private final String label;

        public ModelOption(String id, String label) {
            this.id = id;
            this.label = label;
        }

        public String id() { return id; }
        public String label() { return label; }
    }

    private final String displayName;
    private final String defaultBaseUrl;
    private final String defaultModel;
    private final String envVarName;
    private final boolean requiresApiKey;
    private final List<ModelOption> presetModels;

    LlmProviderType(String displayName, String defaultBaseUrl, String defaultModel,
                    String envVarName, boolean requiresApiKey, List<ModelOption> presetModels) {
        this.displayName = displayName;
        this.defaultBaseUrl = defaultBaseUrl;
        this.defaultModel = defaultModel;
        this.envVarName = envVarName;
        this.requiresApiKey = requiresApiKey;
        this.presetModels = presetModels;
    }

    public String getDisplayName() { return displayName; }
    public String getDefaultBaseUrl() { return defaultBaseUrl; }
    public String getDefaultModel() { return defaultModel; }
    public String getEnvVarName() { return envVarName; }
    public boolean requiresApiKey() { return requiresApiKey; }
    public List<ModelOption> getPresetModels() { return presetModels; }

    public String getModelDisplayLabel(String modelId) {
        if (modelId == null) return defaultModel;
        for (ModelOption opt : presetModels) {
            if (opt.id().equals(modelId)) {
                return opt.label();
            }
        }
        return modelId;
    }
}
