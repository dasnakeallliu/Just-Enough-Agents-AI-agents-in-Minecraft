package com.justenoughagents.llm;

import com.justenoughagents.mcp.LocalMcpServer;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/**
 * Bridges in-game JEA Chat messages to a connected Local MCP Agent (e.g. GrokBot / Claude) in pure Java 8.
 */
public class McpAgentLlmClient implements LlmClient {
    @Override
    public LlmModels.LlmResponse chat(LlmModels.LlmRequest request, Consumer<String> onTokenDelta) throws IOException {
        List<LlmModels.ChatMessage> msgs = request.messages();
        String lastUser = "";
        for (int i = msgs.size() - 1; i >= 0; i--) {
            if (msgs.get(i).role() == LlmModels.Role.USER) {
                lastUser = msgs.get(i).content();
                break;
            }
        }
        try {
            String reply = LocalMcpServer.getInstance().sendPlayerMessageAndAwaitReply(
                    lastUser, Math.max(15, request.config().timeoutSeconds()));
            if (onTokenDelta != null && reply != null && !reply.trim().isEmpty()) {
                onTokenDelta.accept(reply);
            }
            return new LlmModels.LlmResponse(reply, Collections.<LlmModels.ToolCall>emptyList(), "stop",
                    Collections.<String, Object>emptyMap());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while waiting for MCP agent reply", e);
        }
    }
}
