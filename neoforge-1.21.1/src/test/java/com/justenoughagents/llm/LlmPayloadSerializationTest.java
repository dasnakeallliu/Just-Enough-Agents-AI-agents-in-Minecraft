package com.justenoughagents.llm;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LlmPayloadSerializationTest {

    private static LlmModels.LlmRequest sampleRequest(LlmProviderType type) {
        LlmModels.LlmConfig cfg = new LlmModels.LlmConfig(
                type, type.getDefaultBaseUrl(), "test-key", type.getDefaultModel(), 0.2, 512, 30
        );
        LlmModels.ToolDefinition tool = new LlmModels.ToolDefinition(
                "calculate_crafting_tree",
                "Calculate crafting tree",
                List.of(new LlmModels.ToolParameter("item_id", "string", "Item ID", true))
        );
        return new LlmModels.LlmRequest(
                cfg,
                List.of(LlmModels.ChatMessage.system("You are JEA."), LlmModels.ChatMessage.user("How to craft piston?")),
                List.of(tool)
        );
    }

    @Test
    void openAiCompatBuildsAndParsesToolCalls() throws Exception {
        OpenAiCompatibleClient client = new OpenAiCompatibleClient(LlmClientFactory.sharedHttpClient());
        JsonObject req = client.buildRequestBody(sampleRequest(LlmProviderType.DEEPSEEK));
        assertEquals("deepseek-flash", req.get("model").getAsString());
        assertTrue(req.has("tools"));

        String mockResponse = """
                {
                  "choices": [{
                    "finish_reason": "tool_calls",
                    "message": {
                      "role": "assistant",
                      "content": null,
                      "tool_calls": [{
                        "id": "call_123",
                        "type": "function",
                        "function": {
                          "name": "calculate_crafting_tree",
                          "arguments": "{\\"item_id\\":\\"minecraft:piston\\"}"
                        }
                      }]
                    }
                  }]
                }
                """;
        LlmModels.LlmResponse resp = client.parseResponseBody(mockResponse);
        assertTrue(resp.hasToolCalls());
        assertEquals("calculate_crafting_tree", resp.toolCalls().get(0).name());
        assertEquals("minecraft:piston", resp.toolCalls().get(0).arguments().get("item_id").getAsString());
    }

    @Test
    void geminiBuildsAndParsesFunctionCalls() throws Exception {
        GeminiClient client = new GeminiClient(LlmClientFactory.sharedHttpClient());
        JsonObject req = client.buildRequestBody(sampleRequest(LlmProviderType.GEMINI));
        assertTrue(req.has("systemInstruction"));
        assertTrue(req.has("tools"));

        String mockResponse = """
                {
                  "candidates": [{
                    "finishReason": "STOP",
                    "content": {
                      "role": "model",
                      "parts": [{
                        "thoughtSignature": "sig_abc_123",
                        "functionCall": {
                          "name": "calculate_crafting_tree",
                          "args": { "item_id": "minecraft:piston" }
                        }
                      }]
                    }
                  }]
                }
                """;
        LlmModels.LlmResponse resp = client.parseResponseBody(mockResponse);
        assertTrue(resp.hasToolCalls());
        assertEquals("calculate_crafting_tree", resp.toolCalls().get(0).name());
        assertEquals("sig_abc_123", resp.toolCalls().get(0).thoughtSignature());

        // Verify thoughtSignature is echoed back when building follow-up request
        LlmModels.LlmRequest followUp = new LlmModels.LlmRequest(
                sampleRequest(LlmProviderType.GEMINI).config(),
                List.of(
                        LlmModels.ChatMessage.user("How to craft piston?"),
                        LlmModels.ChatMessage.assistantWithTools("", resp.toolCalls()),
                        LlmModels.ChatMessage.toolResult(resp.toolCalls().get(0).id(), "calculate_crafting_tree", "Tree OK")
                ),
                sampleRequest(LlmProviderType.GEMINI).tools()
        );
        JsonObject followUpBody = client.buildRequestBody(followUp);
        String serialized = followUpBody.toString();
        assertTrue(serialized.contains("sig_abc_123"));
    }

    @Test
    void anthropicBuildsAndParsesToolUse() throws Exception {
        AnthropicClient client = new AnthropicClient(LlmClientFactory.sharedHttpClient());
        JsonObject req = client.buildRequestBody(sampleRequest(LlmProviderType.ANTHROPIC));
        assertTrue(req.has("system"));
        assertTrue(req.has("tools"));

        String mockResponse = """
                {
                  "stop_reason": "tool_use",
                  "content": [
                    { "type": "text", "text": "Let me calculate that." },
                    { "type": "tool_use", "id": "toolu_1", "name": "calculate_crafting_tree", "input": { "item_id": "minecraft:piston" } }
                  ]
                }
                """;
        LlmModels.LlmResponse resp = client.parseResponseBody(mockResponse);
        assertEquals("Let me calculate that.", resp.text());
        assertTrue(resp.hasToolCalls());
        assertEquals("minecraft:piston", resp.toolCalls().get(0).arguments().get("item_id").getAsString());
    }

    @Test
    void openAiCompatExtractsReasoningContentAndInlineThink() throws Exception {
        OpenAiCompatibleClient client = new OpenAiCompatibleClient(LlmClientFactory.sharedHttpClient());
        String mockResponse = """
                {
                  "choices": [{
                    "finish_reason": "stop",
                    "message": {
                      "role": "assistant",
                      "reasoning_content": "Check piston recipe first.",
                      "content": "You need minecraft:piston."
                    }
                  }]
                }
                """;
        LlmModels.LlmResponse resp = client.parseResponseBody(mockResponse);
        assertEquals("You need minecraft:piston.", resp.text());
        assertEquals("Check piston recipe first.", resp.thinking());
        assertTrue(resp.hasThinking());

        String inlineThinkResponse = """
                {
                  "choices": [{
                    "finish_reason": "stop",
                    "message": {
                      "role": "assistant",
                      "content": "<think>Step 1: inspect stock.</think>Here is your answer."
                    }
                  }]
                }
                """;
        LlmModels.LlmResponse inlineResp = client.parseResponseBody(inlineThinkResponse);
        assertEquals("Here is your answer.", inlineResp.text());
        assertEquals("Step 1: inspect stock.", inlineResp.thinking());
    }

    @Test
    void geminiExtractsThoughtPartsSeparatelyFromAnswerText() throws Exception {
        GeminiClient client = new GeminiClient(LlmClientFactory.sharedHttpClient());
        JsonObject req = client.buildRequestBody(sampleRequest(LlmProviderType.GEMINI));
        assertTrue(req.getAsJsonObject("generationConfig").getAsJsonObject("thinkingConfig").get("includeThoughts").getAsBoolean());

        String mockResponse = """
                {
                  "candidates": [{
                    "finishReason": "STOP",
                    "content": {
                      "role": "model",
                      "parts": [
                        { "thought": true, "text": "Analyzing crafting tree..." },
                        { "text": "Craft minecraft:piston with 1 iron." }
                      ]
                    }
                  }]
                }
                """;
        LlmModels.LlmResponse resp = client.parseResponseBody(mockResponse);
        assertEquals("Analyzing crafting tree...", resp.thinking());
        assertEquals("Craft minecraft:piston with 1 iron.", resp.text());
    }

    @Test
    void anthropicExtractsThinkingBlocks() throws Exception {
        AnthropicClient client = new AnthropicClient(LlmClientFactory.sharedHttpClient());
        String mockResponse = """
                {
                  "stop_reason": "end_turn",
                  "content": [
                    { "type": "thinking", "thinking": "Evaluating storage priorities." },
                    { "type": "text", "text": "AE2 has 64 minecraft:iron_ingot." }
                  ]
                }
                """;
        LlmModels.LlmResponse resp = client.parseResponseBody(mockResponse);
        assertEquals("Evaluating storage priorities.", resp.thinking());
        assertEquals("AE2 has 64 minecraft:iron_ingot.", resp.text());
    }
}
