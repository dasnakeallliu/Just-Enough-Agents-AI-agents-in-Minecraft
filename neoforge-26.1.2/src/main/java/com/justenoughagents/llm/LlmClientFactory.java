package com.justenoughagents.llm;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * Factory creating the appropriate LlmClient adapter for a given LlmProviderType.
 */
public final class LlmClientFactory {
    private static final HttpClient SHARED_HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private LlmClientFactory() {
    }

    public static LlmClient create(LlmProviderType providerType) {
        return switch (providerType.getProtocol()) {
            case OPENAI_COMPATIBLE -> new OpenAiCompatibleClient(SHARED_HTTP_CLIENT);
            case GEMINI_NATIVE -> new GeminiClient(SHARED_HTTP_CLIENT);
            case ANTHROPIC_NATIVE -> new AnthropicClient(SHARED_HTTP_CLIENT);
            case MCP_JSONRPC -> new com.justenoughagents.mcp.McpClient(SHARED_HTTP_CLIENT);
        };
    }

    public static HttpClient sharedHttpClient() {
        return SHARED_HTTP_CLIENT;
    }
}
