package com.justenoughagents.mcp;

import com.google.gson.JsonObject;
import com.justenoughagents.agent.AgentTool;
import com.justenoughagents.llm.LlmClientFactory;
import com.justenoughagents.llm.LlmModels;
import com.justenoughagents.llm.LlmProviderType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class McpClientTest {

    @TempDir
    Path tempDir;

    @Test
    void endToEndHttpMcpClientTalksToLocalMcpServer() throws Exception {
        int port;
        try (ServerSocket ss = new ServerSocket(0)) {
            port = ss.getLocalPort();
        }

        AgentTool chatTool = new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "chat",
                        "Chat with GrokBot",
                        List.of(new LlmModels.ToolParameter("message", "string", "User message", true))
                );
            }

            @Override
            public String execute(JsonObject args) {
                return "GrokBot says: " + args.get("message").getAsString();
            }
        };

        LocalMcpServer server = LocalMcpServer.getInstance();
        String startMsg = server.start(port, "secret-tok", () -> List.of(chatTool), null, () -> tempDir);
        assertTrue(startMsg.contains("started"), startMsg);

        try {
            String url = "http://127.0.0.1:" + port + "/mcp";
            McpClient client = new McpClient(LlmClientFactory.sharedHttpClient());

            String info = client.initialize(url, "secret-tok");
            assertTrue(info.contains("just-enough-agents"));

            var bridged = client.buildBridgedAgentTools(url, "secret-tok");
            // 1 custom tool + 2 built-in bridge tools (get_player_messages, reply_to_player)
            assertEquals(3, bridged.size());
            assertTrue(bridged.stream().anyMatch(t -> t.definition().name().equals("mcp_chat")));
            assertTrue(bridged.stream().anyMatch(t -> t.definition().name().equals("mcp_get_player_messages")));
            assertTrue(bridged.stream().anyMatch(t -> t.definition().name().equals("mcp_reply_to_player")));

            LlmModels.LlmConfig cfg = new LlmModels.LlmConfig(
                    LlmProviderType.MCP_AGENT, url, "secret-tok", "auto", 0.3, 256, 15
            );
            LlmModels.LlmRequest req = new LlmModels.LlmRequest(
                    cfg,
                    List.of(LlmModels.ChatMessage.user("Hello from Minecraft!")),
                    List.of()
            );
            LlmModels.LlmResponse resp = client.chat(req, null);
            assertEquals("GrokBot says: Hello from Minecraft!", resp.text());

            // Also verify inbound Connected MCP Bridge mode (player types -> GrokBot polls get_player_messages -> replies via reply_to_player)
            var playerTurn = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                try {
                    return server.sendPlayerMessageAndAwaitReply("Hey GrokBot!", 10);
                } catch (InterruptedException e) {
                    return "interrupted";
                }
            });
            JsonObject pollArgs = new JsonObject();
            pollArgs.addProperty("wait_seconds", 5);
            String polled = client.callRemoteTool(url, "secret-tok", "get_player_messages", pollArgs, 10);
            assertTrue(polled.contains("Hey GrokBot!"));

            JsonObject replyArgs = new JsonObject();
            replyArgs.addProperty("message", "Hello player, GrokBot is connected!");
            client.callRemoteTool(url, "secret-tok", "reply_to_player", replyArgs, 10);
            assertEquals("Hello player, GrokBot is connected!", playerTurn.get());
        } finally {
            server.stop();
        }
    }
}
