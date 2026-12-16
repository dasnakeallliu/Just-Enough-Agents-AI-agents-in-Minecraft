package com.justenoughagents.llm;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Supported LLM providers and 2026 curated model presets (pure Java 8).
 */
public enum LlmProviderType {
    OPENAI(
            "OpenAI",
            "https://api.openai.com/v1",
            "gpt-5.4-mini",
            "OPENAI_API_KEY",
            true,
            Arrays.asList(
                    new ModelOption("gpt-5.4", "GPT-5.4 (Flagship)"),
                    new ModelOption("gpt-5.4-mini", "GPT-5.4 Mini (Fast)"),
                    new ModelOption("gpt-5.4-nano", "GPT-5.4 Nano (Ultra-Fast)"),
                    new ModelOption("o4-mini", "o4-mini (Reasoning)")
            )
    ),
    GEMINI(
            "Gemini",
            "https://generativelanguage.googleapis.com/v1beta",
            "gemini-3.8-flash",
            "GEMINI_API_KEY",
            true,
            Arrays.asList(
                    new ModelOption("gemini-3.8-flash", "Gemini 3.8 Flash (Standard)"),
                    new ModelOption("gemini-3.8-pro", "Gemini 3.8 Pro (Flagship)"),
                    new ModelOption("gemini-2.5-flash", "Gemini 2.5 Flash"),
                    new ModelOption("gemini-2.5-pro", "Gemini 2.5 Pro")
            )
    ),
    ANTHROPIC(
            "Anthropic",
            "https://api.anthropic.com/v1",
            "claude-sonnet-4-6",
            "ANTHROPIC_API_KEY",
            true,
            Arrays.asList(
                    new ModelOption("claude-opus-4-6", "Claude Opus 4.6 (Flagship)"),
                    new ModelOption("claude-sonnet-4-6", "Claude Sonnet 4.6 (Balanced)"),
                    new ModelOption("claude-haiku-4-5", "Claude Haiku 4.5 (Fast)")
            )
    ),
    DEEPSEEK(
            "DeepSeek",
            "https://api.deepseek.com/v1",
            "deepseek-chat",
            "DEEPSEEK_API_KEY",
            true,
            Arrays.asList(
                    new ModelOption("deepseek-chat", "DeepSeek V3.2 (Chat)"),
                    new ModelOption("deepseek-reasoner", "DeepSeek R1/Reasoner")
            )
    ),
    GROK(
            "Grok (xAI)",
            "https://api.x.ai/v1",
            "grok-4.7",
            "XAI_API_KEY",
            true,
            Arrays.asList(
                    new ModelOption("grok-4.7", "Grok 4.7 (Flagship)"),
                    new ModelOption("grok-4-fast", "Grok 4 Fast"),
                    new ModelOption("grok-3-mini", "Grok 3 Mini")
            )
    ),
    KIMI(
            "Kimi",
            "https://api.moonshot.cn/v1",
            "kimi-k2.5",
            "MOONSHOT_API_KEY",
            true,
            Arrays.asList(
                    new ModelOption("kimi-k2.5", "Kimi K2.5 (Flagship)"),
                    new ModelOption("kimi-k2-thinking", "Kimi K2 Thinking")
            )
    ),
    CUSTOM_OPENAI(
            "Custom / Ollama",
            "http://127.0.0.1:11434/v1",
            "qwen3:8b",
            "JEA_CUSTOM_API_KEY",
            false,
            Arrays.asList(
                    new ModelOption("qwen3:8b", "Ollama: Qwen 3 8B"),
                    new ModelOption("llama3.2:3b", "Ollama: Llama 3.2 3B"),
                    new ModelOption("deepseek-r1:8b", "Ollama: DeepSeek R1 8B")
            )
    ),
    MCP_AGENT(
            "MCP Agent",
            "http://127.0.0.1:3000/mcp",
            "mcp-agent",
            "JEA_MCP_TOKEN",
            false,
            Collections.singletonList(
                    new ModelOption("mcp-agent", "Connected Local MCP Agent")
            )
    );

    public static final class ModelOption {
        private final String id;
        private final String label;

        public ModelOption(String id, String label) {
            this.id = id;
            this.label = label;
        }

        public String id() {
            return id;
        }

        public String label() {
            return label;
        }
    }

    private final String displayName;
    private final String defaultBaseUrl;
    private final String defaultModel;
    private final String envVarName;
    private final boolean requiresApiKey;
    private final List<ModelOption> presetModels;

    LlmProviderType(String displayName, String defaultBaseUrl, String defaultModel, String envVarName,
                    boolean requiresApiKey, List<ModelOption> presetModels) {
        this.displayName = displayName;
        this.defaultBaseUrl = defaultBaseUrl;
        this.defaultModel = defaultModel;
        this.envVarName = envVarName;
        this.requiresApiKey = requiresApiKey;
        this.presetModels = Collections.unmodifiableList(presetModels);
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

    public boolean requiresApiKey() {
        return requiresApiKey;
    }

    public List<ModelOption> getPresetModels() {
        return presetModels;
    }

    public String getModelDisplayLabel(String modelId) {
        if (modelId == null || modelId.trim().isEmpty()) {
            return presetModels.isEmpty() ? defaultModel : presetModels.get(0).label();
        }
        for (ModelOption opt : presetModels) {
            if (opt.id().equals(modelId)) {
                return opt.label();
            }
        }
        return modelId;
    }
}
