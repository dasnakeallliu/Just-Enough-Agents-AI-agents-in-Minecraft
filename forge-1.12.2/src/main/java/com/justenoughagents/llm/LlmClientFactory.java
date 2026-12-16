package com.justenoughagents.llm;

public final class LlmClientFactory {
    private LlmClientFactory() {
    }

    public static LlmClient create(LlmProviderType type) {
        if (type == LlmProviderType.GEMINI) {
            return new GeminiClient();
        }
        if (type == LlmProviderType.ANTHROPIC) {
            return new AnthropicClient();
        }
        if (type == LlmProviderType.MCP_AGENT) {
            return new McpAgentLlmClient();
        }
        return new OpenAiCompatibleClient();
    }
}
