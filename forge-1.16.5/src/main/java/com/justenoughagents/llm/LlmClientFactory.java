package com.justenoughagents.llm;

import com.justenoughagents.mcp.LocalMcpServer;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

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
            return new LlmClient() {
                @Override
                public LlmModels.LlmResponse chat(LlmModels.LlmRequest request, Consumer<String> onTextDelta) throws IOException {
                    List<LlmModels.ChatMessage> msgs = request.messages();
                    String lastUser = "";
                    for (int i = msgs.size() - 1; i >= 0; i--) {
                        if (msgs.get(i).role() == LlmModels.Role.USER) {
                            lastUser = msgs.get(i).content();
                            break;
                        }
                    }
                    try {
                        String reply = LocalMcpServer.getInstance().sendPlayerMessageAndAwaitReply(lastUser, request.config().timeoutSeconds());
                        if (onTextDelta != null && reply != null) onTextDelta.accept(reply);
                        return new LlmModels.LlmResponse(reply == null ? "" : reply, Collections.<LlmModels.ToolCall>emptyList(), "stop", Collections.<String, Object>emptyMap());
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException("Interrupted waiting for MCP agent reply", e);
                    }
                }
            };
        }
        return new OpenAiCompatibleClient();
    }
}
