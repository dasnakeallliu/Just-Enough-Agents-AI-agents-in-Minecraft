package com.justenoughagents.llm;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ContextTokenTrackerTest {

    @Test
    void resolvesPerModelContextWindowLimits() {
        assertEquals(1_000_000, ContextTokenTracker.maxContextTokens(LlmProviderType.GEMINI, "gemini-4-hydrogen"));
        assertEquals(1_000_000, ContextTokenTracker.maxContextTokens(LlmProviderType.GEMINI, "gemini-4-carbon"));
        assertEquals(1_000_000, ContextTokenTracker.maxContextTokens(LlmProviderType.DEEPSEEK, "deepseek-flash"));
        assertEquals(1_000_000, ContextTokenTracker.maxContextTokens(LlmProviderType.GROK, "grok-4.3"));
        assertEquals(1_000_000, ContextTokenTracker.maxContextTokens(LlmProviderType.KIMI, "k3.1-pro-highspeed"));
        assertEquals(1_000_000, ContextTokenTracker.maxContextTokens(LlmProviderType.KIMI, "k3.1-pro"));

        assertEquals(500_000, ContextTokenTracker.maxContextTokens(LlmProviderType.GROK, "grok-4.7"));
        assertEquals(256_000, ContextTokenTracker.maxContextTokens(LlmProviderType.OPENAI, "gpt-6-luna"));
        assertEquals(256_000, ContextTokenTracker.maxContextTokens(LlmProviderType.OPENAI, "gpt-6.3-astra"));
        assertEquals(200_000, ContextTokenTracker.maxContextTokens(LlmProviderType.ANTHROPIC, "claude-sonnet-5-5"));
        assertEquals(200_000, ContextTokenTracker.maxContextTokens(LlmProviderType.ANTHROPIC, "claude-opus-5-5"));

        assertEquals(32_768, ContextTokenTracker.maxContextTokens(LlmProviderType.CUSTOM_OPENAI, "qwen3:8b"));
        assertEquals(32_768, ContextTokenTracker.maxContextTokens(LlmProviderType.OPENAI, "ollama-local"));

        assertEquals(128_000, ContextTokenTracker.maxContextTokens(LlmProviderType.DEEPSEEK, "deepseek-v4-pro"));
        assertEquals(128_000, ContextTokenTracker.maxContextTokens(LlmProviderType.MCP_AGENT, "bridge"));
        assertEquals(128_000, ContextTokenTracker.maxContextTokens(null, "unknown-custom-model"));
    }

    @Test
    void estimatesTokensAndPrefersRealApiUsage() throws Exception {
        String sys = "A".repeat(400); // 100 tokens
        List<LlmModels.ChatMessage> history = List.of(
                LlmModels.ChatMessage.user("B".repeat(200)),      // 50 tokens
                LlmModels.ChatMessage.assistant("C".repeat(200))  // 50 tokens
        );

        int estimated = ContextTokenTracker.estimateContextTokens(sys, history);
        assertEquals(200, estimated);
        assertEquals(200, ContextTokenTracker.resolveUsedTokens(-1, sys, history));
        assertEquals(3456, ContextTokenTracker.resolveUsedTokens(3456, sys, history));

        // Verify real API usage extraction across OpenAI-compatible, Gemini, and Anthropic clients
        OpenAiCompatibleClient openAi = new OpenAiCompatibleClient(LlmClientFactory.sharedHttpClient());
        LlmModels.LlmResponse oaiResp = openAi.parseResponseBody("""
                {
                  "choices": [{"finish_reason": "stop", "message": {"role": "assistant", "content": "OK"}}],
                  "usage": {"prompt_tokens": 1234, "completion_tokens": 12, "total_tokens": 1246}
                }
                """);
        assertEquals(1234, ContextTokenTracker.extractPromptTokens(oaiResp));

        GeminiClient gemini = new GeminiClient(LlmClientFactory.sharedHttpClient());
        LlmModels.LlmResponse gemResp = gemini.parseResponseBody("""
                {
                  "candidates": [{"finishReason": "STOP", "content": {"role": "model", "parts": [{"text": "OK"}]}}],
                  "usageMetadata": {"promptTokenCount": 5678, "candidatesTokenCount": 9, "totalTokenCount": 5687}
                }
                """);
        assertEquals(5678, ContextTokenTracker.extractPromptTokens(gemResp));

        AnthropicClient anthropic = new AnthropicClient(LlmClientFactory.sharedHttpClient());
        LlmModels.LlmResponse claudeResp = anthropic.parseResponseBody("""
                {
                  "stop_reason": "end_turn",
                  "content": [{"type": "text", "text": "OK"}],
                  "usage": {"input_tokens": 9012, "output_tokens": 5}
                }
                """);
        assertEquals(9012, ContextTokenTracker.extractPromptTokens(claudeResp));

        // Missing usage returns -1
        LlmModels.LlmResponse noUsage = new LlmModels.LlmResponse("OK", List.of(), "stop", Map.of());
        assertEquals(-1, ContextTokenTracker.extractPromptTokens(noUsage));
    }

    @Test
    void colorCodesAndFormatsIndicator() {
        assertEquals(ContextTokenTracker.COLOR_GREEN, ContextTokenTracker.usageColor(64_999, 100_000));
        assertEquals(ContextTokenTracker.COLOR_AMBER, ContextTokenTracker.usageColor(65_000, 100_000));
        assertEquals(ContextTokenTracker.COLOR_AMBER, ContextTokenTracker.usageColor(84_999, 100_000));
        assertEquals(ContextTokenTracker.COLOR_RED, ContextTokenTracker.usageColor(85_000, 100_000));

        assertEquals("Tokens: 500 / 32.8k", ContextTokenTracker.formatIndicator(500, 32_768));
        assertEquals("Tokens: 12.5k / 1M", ContextTokenTracker.formatIndicator(12_500, 1_000_000));
    }

    @Test
    void shouldAutoCompressRespectsToggleThresholdAndMinMessages() {
        assertTrue(ContextTokenTracker.shouldAutoCompress(true, 80_000, 100_000, 6));
        assertFalse(ContextTokenTracker.shouldAutoCompress(false, 95_000, 100_000, 6));
        assertFalse(ContextTokenTracker.shouldAutoCompress(true, 79_999, 100_000, 6));
        assertFalse(ContextTokenTracker.shouldAutoCompress(true, 95_000, 100_000, 4));
    }

    @Test
    void autoCompressUsesLlmAndFallsBackToExtractiveKeepingLatestFourMessages() {
        List<LlmModels.ChatMessage> history = new ArrayList<>();
        for (int i = 1; i <= 8; i++) {
            if (i % 2 == 1) {
                history.add(LlmModels.ChatMessage.user("User turn " + i + ": " + "x".repeat(400)));
            } else {
                history.add(LlmModels.ChatMessage.assistant("Assistant turn " + i + ": " + "y".repeat(400)));
            }
        }

        // 1. LLM summarizer path
        ContextTokenTracker.CompressionResult llmRes = ContextTokenTracker.compressHistory(
                history,
                older -> "Player is building an AE2 autocrafting setup for minecraft:piston."
        );
        assertTrue(llmRes.compressed());
        assertTrue(llmRes.usedLlm());
        assertEquals(4, llmRes.compressedMessageCount());
        assertEquals(5, llmRes.messages().size());
        assertTrue(llmRes.messages().get(0).content().startsWith(ContextTokenTracker.HANDOVER_HEADER));
        // Latest 4 messages preserved verbatim
        for (int i = 0; i < 4; i++) {
            assertEquals(history.get(4 + i), llmRes.messages().get(1 + i));
        }

        // 2. Deterministic extractive fallback when LLM throws
        ContextTokenTracker.CompressionResult fallbackRes = ContextTokenTracker.compressHistory(
                history,
                older -> {
                    throw new RuntimeException("Simulated API timeout");
                }
        );
        assertTrue(fallbackRes.compressed());
        assertFalse(fallbackRes.usedLlm());
        assertEquals(4, fallbackRes.compressedMessageCount());
        assertEquals(5, fallbackRes.messages().size());
        assertTrue(fallbackRes.messages().get(0).content().startsWith(ContextTokenTracker.HANDOVER_HEADER));
        assertTrue(fallbackRes.messages().get(0).content().contains("User turn 1"));
        for (int i = 0; i < 4; i++) {
            assertEquals(history.get(4 + i), fallbackRes.messages().get(1 + i));
        }
        assertTrue(ContextTokenTracker.estimateContextTokens("", fallbackRes.messages())
                < ContextTokenTracker.estimateContextTokens("", history));
    }
}
