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
            "gpt-6-luna",
            "OPENAI_API_KEY",
            true,
            Arrays.asList(
                    new ModelOption("gpt-6-luna", "GPT-6 Luna (Fast)"),
                    new ModelOption("gpt-6.2-sol", "GPT-6.2 Sol (Balanced)"),
                    new ModelOption("gpt-6.3-astra", "GPT-6.3 Astra (Flagship)"),
                    new ModelOption("gpt-6.1-terra", "GPT-6.1 Terra")
            )
    ),
    GEMINI(
            "Gemini",
            "https://generativelanguage.googleapis.com/v1beta",
            "gemini-4-hydrogen",
            "GEMINI_API_KEY",
            true,
            Arrays.asList(
                    new ModelOption("gemini-4-hydrogen", "Gemini 4 Hydrogen (Agentic)"),
                    new ModelOption("gemini-4-neon", "Gemini 4 Neon (Ultra Fast)"),
                    new ModelOption("gemini-4-carbon", "Gemini 4 Carbon (Flagship)"),
                    new ModelOption("gemini-3.8-flash", "Gemini 3.8 Flash"),
                    new ModelOption("gemini-3.5-flash-lite", "Gemini 3.5 Flash-Lite")
            )
    ),
    ANTHROPIC(
            "Anthropic",
            "https://api.anthropic.com/v1",
            "claude-sonnet-5-5",
            "ANTHROPIC_API_KEY",
            true,
            Arrays.asList(
                    new ModelOption("claude-sonnet-5-5", "Claude Sonnet 5.5 (Balanced)"),
                    new ModelOption("claude-opus-5-5", "Claude Opus 5.5 (Flagship)"),
                    new ModelOption("claude-haiku-5-5", "Claude Haiku 5.5 (Fast)"),
                    new ModelOption("claude-fable-5-2", "Claude Fable 5.2 (Frontier)")
            )
    ),
    DEEPSEEK(
            "DeepSeek",
            "https://api.deepseek.com/v1",
            "deepseek-flash",
            "DEEPSEEK_API_KEY",
            true,
            Arrays.asList(
                    new ModelOption("deepseek-flash", "DeepSeek-V4.1-Flash (Fast / 1M)"),
                    new ModelOption("deepseek-v4-pro", "DeepSeek-V4-Pro (Reasoning)")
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
                    new ModelOption("grok-4.3", "Grok 4.3 (1M Context)"),
                    new ModelOption("grok-4.20-beta", "Grok 4.20 Beta (Reasoning)")
            )
    ),
    KIMI(
            "Kimi",
            "https://api.moonshot.cn/v1",
            "k3.1-pro-highspeed",
            "MOONSHOT_API_KEY",
            true,
            Arrays.asList(
                    new ModelOption("k3.1-pro-highspeed", "Kimi K3.1 Pro Highspeed"),
                    new ModelOption("k3.1-pro", "Kimi K3.1 Pro (1M)"),
                    new ModelOption("kimi-for-coding", "Kimi for Coding")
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
