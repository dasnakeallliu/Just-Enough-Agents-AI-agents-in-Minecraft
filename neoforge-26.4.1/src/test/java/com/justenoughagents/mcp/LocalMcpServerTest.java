package com.justenoughagents.mcp;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.justenoughagents.agent.AgentTool;
import com.justenoughagents.agent.SkillManager;
import com.justenoughagents.llm.LlmModels;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LocalMcpServerTest {

    @TempDir
    Path gameDir;

    private static AgentTool echoTool() {
        return new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "echo_world",
                        "Echoes a test message",
                        List.of(new LlmModels.ToolParameter("msg", "string", "Message", true))
                );
            }

            @Override
            public String execute(JsonObject args) {
                return "Echo: " + (args.has("msg") ? args.get("msg").getAsString() : "");
            }
        };
    }

    @Test
    void handlesInitializeToolsListAndToolsCall() {
        List<AgentTool> tools = List.of(echoTool());

        String initResp = LocalMcpServer.handleJsonRpc("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}", tools, null, gameDir);
        JsonObject initJson = JsonParser.parseString(initResp).getAsJsonObject();
        assertEquals("just-enough-agents", initJson.getAsJsonObject("result").getAsJsonObject("serverInfo").get("name").getAsString());
        assertTrue(initJson.getAsJsonObject("result").get("instructions").getAsString().contains("get_player_messages"));

        String promptsList = LocalMcpServer.handleJsonRpc("{\"jsonrpc\":\"2.0\",\"id\":10,\"method\":\"prompts/list\"}", tools, null, gameDir);
        assertTrue(promptsList.contains("minecraft_companion_loop"));

        String promptGet = LocalMcpServer.handleJsonRpc(
                "{\"jsonrpc\":\"2.0\",\"id\":11,\"method\":\"prompts/get\",\"params\":{\"name\":\"minecraft_companion_loop\"}}",
                tools, null, gameDir
        );
        assertTrue(promptGet.contains("reply_to_player"));

        String listResp = LocalMcpServer.handleJsonRpc("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}", tools, null, gameDir);
        assertTrue(listResp.contains("echo_world"));

        String callResp = LocalMcpServer.handleJsonRpc(
                "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"echo_world\",\"arguments\":{\"msg\":\"hello grokbot\"}}}",
                tools, null, gameDir
        );
        assertTrue(callResp.contains("Echo: hello grokbot"));
    }

    @Test
    void exposesSkillMdFilesAsMcpResources() throws Exception {
        SkillManager.saveSkill(gameDir, "grokbot-rules", "# GrokBot Rules\nAlways scan nearby entities first.");

        String resList = LocalMcpServer.handleJsonRpc("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"resources/list\"}", List.of(), null, gameDir);
        assertTrue(resList.contains("jea://skills/grokbot-rules"));

        String resRead = LocalMcpServer.handleJsonRpc(
                "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"resources/read\",\"params\":{\"uri\":\"jea://skills/grokbot-rules\"}}",
                List.of(), null, gameDir
        );
        assertTrue(resRead.contains("Always scan nearby entities first."));
    }
}
