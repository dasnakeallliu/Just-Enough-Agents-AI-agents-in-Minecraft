package com.justenoughagents.llm;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ContextTokenTrackerTest {

    @Test
    void resolvesPerModelContextWindowLimits() {
        // 1,000,000 context window models
        assertEquals(1_000_000, ContextTokenTracker.maxContextTokens(LlmProviderType.GEMINI, "gemini-4-hydrogen"));
        assertEquals(1_000_000, ContextTokenTracker.maxContextTokens(LlmProviderType.GEMINI, "gemini-4-neon"));
        assertEquals(1_000_000, ContextTokenTracker.maxContextTokens(LlmProviderType.GEMINI, "gemini-4-carbon"));
        assertEquals(1_000_000, ContextTokenTracker.maxContextTokens(LlmProviderType.DEEPSEEK, "deepseek-flash"));
        assertEquals(1_000_000, ContextTokenTracker.maxContextTokens(LlmProviderType.GROK, "grok-4.3"));
        assertEquals(1_000_000, ContextTokenTracker.maxContextTokens(LlmProviderType.KIMI, "k3.1-pro-highspeed"));
        assertEquals(1_000_000, ContextTokenTracker.maxContextTokens(LlmProviderType.KIMI, "k3.1-pro"));

        // 500,000 context window
        assertEquals(500_000, ContextTokenTracker.maxContextTokens(LlmProviderType.GROK, "grok-4.7"));

        // 256,000 context window
        assertEquals(256_000, ContextTokenTracker.maxContextTokens(LlmProviderType.OPENAI, "gpt-6-luna"));
        assertEquals(256_000, ContextTokenTracker.maxContextTokens(LlmProviderType.OPENAI, "gpt-6.2-sol"));
        assertEquals(256_000, ContextTokenTracker.maxContextTokens(LlmProviderType.OPENAI, "gpt-6.3-astra"));

        // 200,000 context window
        assertEquals(200_000, ContextTokenTracker.maxContextTokens(LlmProviderType.ANTHROPIC, "claude-sonnet-5-5"));
        assertEquals(200_000, ContextTokenTracker.maxContextTokens(LlmProviderType.ANTHROPIC, "claude-opus-5-5"));
        assertEquals(200_000, ContextTokenTracker.maxContextTokens(LlmProviderType.ANTHROPIC, "claude-haiku-5-5"));

        // 32,768 Ollama / local models
        assertEquals(32_768, ContextTokenTracker.maxContextTokens(LlmProviderType.CUSTOM_OPENAI, "qwen3:8b"));
        assertEquals(32_768, ContextTokenTracker.maxContextTokens(LlmProviderType.CUSTOM_OPENAI, "deepseek-r1:8b"));
        assertEquals(32_768, ContextTokenTracker.maxContextTokens(null, "llama3:8b"));

        // 128,000 fallback
        assertEquals(128_000, ContextTokenTracker.maxContextTokens(LlmProviderType.OPENAI, "unknown-future-model"));
        assertEquals(128_000, ContextTokenTracker.maxContextTokens(LlmProviderType.MCP_AGENT, "bridge"));
    }

    @Test
    void estimatesTokensAndPrefersApiUsageOverFallback() throws Exception {
        String systemPrompt = "a".repeat(400); // 100 tokens
        List<LlmModels.ChatMessage> history = List.of(
                LlmModels.ChatMessage.user("b".repeat(200)),      // 50 tokens
                LlmModels.ChatMessage.assistant("c".repeat(600))  // 150 tokens
        );

        int estimated = ContextTokenTracker.estimateConversationTokens(systemPrompt, history);
        assertEquals(300, estimated);
        assertEquals(300, ContextTokenTracker.resolveUsedTokens(-1, systemPrompt, history));
        assertEquals(4242, ContextTokenTracker.resolveUsedTokens(4242, systemPrompt, history));

        // Verify OpenAI-compatible client captures prompt_tokens
        OpenAiCompatibleClient openAi = new OpenAiCompatibleClient(LlmClientFactory.sharedHttpClient());
        LlmModels.LlmResponse openAiResp = openAi.parseResponseBody("""
                {
                  "choices": [{ "finish_reason": "stop", "message": { "role": "assistant", "content": "ok" } }],
                  "usage": { "prompt_tokens": 1234, "completion_tokens": 56, "total_tokens": 1290 }
                }
                """);
        assertEquals(1234, openAiResp.promptTokens());
        assertEquals(1234, ContextTokenTracker.resolveUsedTokens(openAiResp, systemPrompt, history));

        // Verify Gemini client captures promptTokenCount
        GeminiClient gemini = new GeminiClient(LlmClientFactory.sharedHttpClient());
        LlmModels.LlmResponse gemResp = gemini.parseResponseBody("""
                {
                  "candidates": [{ "finishReason": "STOP", "content": { "role": "model", "parts": [{ "text": "ok" }] } }],
                  "usageMetadata": { "promptTokenCount": 5678, "candidatesTokenCount": 42, "totalTokenCount": 5720 }
                }
                """);
        assertEquals(5678, gemResp.promptTokens());
        assertEquals(5678, ContextTokenTracker.resolveUsedTokens(gemResp, systemPrompt, history));

        // Verify Anthropic client captures input_tokens
        AnthropicClient anthropic = new AnthropicClient(LlmClientFactory.sharedHttpClient());
        LlmModels.LlmResponse claudeResp = anthropic.parseResponseBody("""
                {
                  "stop_reason": "end_turn",
                  "content": [{ "type": "text", "text": "ok" }],
                  "usage": { "input_tokens": 9101, "output_tokens": 20 }
                }
                """);
        assertEquals(9101, claudeResp.promptTokens());
        assertEquals(9101, ContextTokenTracker.resolveUsedTokens(claudeResp, systemPrompt, history));
    }

    @Test
    void computesColorThresholdsAndFormatting() {
        assertEquals(ContextTokenTracker.COLOR_GREEN, ContextTokenTracker.usageColorArgb(64, 100));
        assertEquals(ContextTokenTracker.COLOR_AMBER, ContextTokenTracker.usageColorArgb(65, 100));
        assertEquals(ContextTokenTracker.COLOR_AMBER, ContextTokenTracker.usageColorArgb(84, 100));
        assertEquals(ContextTokenTracker.COLOR_RED, ContextTokenTracker.usageColorArgb(85, 100));
        assertEquals(ContextTokenTracker.COLOR_RED, ContextTokenTracker.usageColorArgb(100, 100));

        assertEquals("512", ContextTokenTracker.formatTokenCount(512));
        assertEquals("1.5k", ContextTokenTracker.formatTokenCount(1_500));
        assertEquals("256k", ContextTokenTracker.formatTokenCount(256_000));
        assertEquals("1M", ContextTokenTracker.formatTokenCount(1_000_000));

        var snap = new ContextTokenTracker.TokenUsageSnapshot(12_000, 256_000, true);
        assertEquals("Tokens: 12k / 256k", snap.formattedLabel());
    }

    @Test
    void evaluatesAutoCompressTriggerThreshold() {
        assertFalse(ContextTokenTracker.shouldAutoCompress(false, 90_000, 100_000, 8));
        assertFalse(ContextTokenTracker.shouldAutoCompress(true, 79_999, 100_000, 8));
        assertFalse(ContextTokenTracker.shouldAutoCompress(true, 85_000, 100_000, 4));
        assertTrue(ContextTokenTracker.shouldAutoCompress(true, 80_000, 100_000, 5));
    }

    @Test
    void autoCompressUsesLlmSummaryAndKeepsLatestFourVerbatim() {
        List<LlmModels.ChatMessage> history = List.of(
                LlmModels.ChatMessage.user("Turn 1: Help me plan an AE2 ME Controller."),
                LlmModels.ChatMessage.assistant("Turn 1 reply: You need fluix crystals and sky stone."),
                LlmModels.ChatMessage.user("Turn 2: Where do I find sky stone?"),
                LlmModels.ChatMessage.assistant("Turn 2 reply: Mine meteorites with a compass."),
                LlmModels.ChatMessage.user("Turn 3: Check my storage for certus quartz."),
                LlmModels.ChatMessage.assistant("Turn 3 reply: You have 32 certus quartz."),
                LlmModels.ChatMessage.user("Turn 4: Calculate crafting tree for ME Drive.")
        );

        LlmModels.LlmConfig cfg = new LlmModels.LlmConfig(
                LlmProviderType.OPENAI, "https://api.openai.com/v1", "sk-test", "gpt-6-luna", 0.3, 1024, 30
        );
        LlmClient stubClient = (req, delta) -> new LlmModels.LlmResponse(
                "[Context Handover Summary]\n- Goal: Build AE2 ME Controller\n- Fact: Needs fluix and sky stone",
                List.of(), "stop", Map.of(), ""
        );

        ChatContextCompressor.CompressionResult res = ChatContextCompressor.compressHistory(history, cfg, stubClient);
        assertTrue(res.compressed());
        assertEquals("llm", res.method());
        assertEquals(3, res.compressedCount());
        assertEquals(5, res.messages().size());
        assertTrue(res.messages().get(0).content().startsWith(ChatContextCompressor.HANDOVER_HEADER));
        assertTrue(res.messages().get(0).content().contains("AE2 ME Controller"));

        // Verify latest 4 messages are preserved verbatim
        assertEquals(history.subList(3, 7), res.messages().subList(1, 5));
    }

    @Test
    void autoCompressFallsBackToDeterministicExtractiveSummaryOnFailure() {
        List<LlmModels.ChatMessage> history = List.of(
                LlmModels.ChatMessage.user("Build a Mekanism fission reactor."),
                LlmModels.ChatMessage.assistant("You will need fissile fuel and sodium cooling."),
                LlmModels.ChatMessage.user("Recent 1"),
                LlmModels.ChatMessage.assistant("Recent 2"),
                LlmModels.ChatMessage.user("Recent 3"),
                LlmModels.ChatMessage.assistant("Recent 4")
        );

        LlmModels.LlmConfig cfg = new LlmModels.LlmConfig(
                LlmProviderType.OPENAI, "https://api.openai.com/v1", "sk-test", "gpt-6-luna", 0.3, 1024, 30
        );
        LlmClient failingClient = (req, delta) -> {
            throw new IOException("Simulated timeout");
        };

        ChatContextCompressor.CompressionResult res = ChatContextCompressor.compressHistory(history, cfg, failingClient);
        assertTrue(res.compressed());
        assertEquals("extractive", res.method());
        assertEquals(2, res.compressedCount());
        assertEquals(5, res.messages().size());
        assertTrue(res.messages().get(0).content().startsWith(ChatContextCompressor.HANDOVER_HEADER));
        assertTrue(res.messages().get(0).content().contains("Mekanism fission reactor"));
        assertEquals(history.subList(2, 6), res.messages().subList(1, 5));
    }

    @Test
    void autoCompressIsNoOpWhenFourOrFewerMessages() {
        List<LlmModels.ChatMessage> shortHistory = List.of(
                LlmModels.ChatMessage.user("M1"),
                LlmModels.ChatMessage.assistant("M2"),
                LlmModels.ChatMessage.user("M3"),
                LlmModels.ChatMessage.assistant("M4")
        );
        ChatContextCompressor.CompressionResult res = ChatContextCompressor.compressHistory(shortHistory, null, null);
        assertFalse(res.compressed());
        assertEquals(0, res.compressedCount());
        assertEquals(shortHistory, res.messages());
    }
}
