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
        assertEquals(32_768, ContextTokenTracker.maxContextTokens(null, "ollama-llama3"));

        assertEquals(128_000, ContextTokenTracker.maxContextTokens(LlmProviderType.OPENAI, "unknown-future-model"));
        assertEquals(128_000, ContextTokenTracker.maxContextTokens(LlmProviderType.MCP_AGENT, "bridge"));
    }

    @Test
    void estimatesTokensByCharsOverFourAndPrefersReportedPromptTokens() {
        String systemPrompt = "12345678"; // 8 chars -> 2 tokens
        List<LlmModels.ChatMessage> history = List.of(
                LlmModels.ChatMessage.user("123456789012"), // 12 chars -> 3 tokens
                LlmModels.ChatMessage.assistant("12345678") // 8 chars -> 2 tokens
        );

        assertEquals(7, ContextTokenTracker.estimateHistoryTokens(systemPrompt, history));
        assertEquals(7, ContextTokenTracker.resolveUsedTokens(-1, systemPrompt, history));
        assertEquals(4200, ContextTokenTracker.resolveUsedTokens(4200, systemPrompt, history));

        // Session delta adds estimated tokens for messages appended after last API usage report
        List<LlmModels.ChatMessage> extended = new ArrayList<>(history);
        extended.add(LlmModels.ChatMessage.user("12345678")); // +2 tokens
        assertEquals(4202, ContextTokenTracker.resolveSessionUsedTokens(4200, 2, systemPrompt, extended));
    }

    @Test
    void extractsRealApiPromptTokensFromAllThreeProviderClients() throws Exception {
        OpenAiCompatibleClient openAi = new OpenAiCompatibleClient(LlmClientFactory.sharedHttpClient());
        LlmModels.LlmResponse openAiResp = openAi.parseResponseBody("""
                {
                  "choices": [{
                    "finish_reason": "stop",
                    "message": { "role": "assistant", "content": "OK" }
                  }],
                  "usage": { "prompt_tokens": 1234, "completion_tokens": 56, "total_tokens": 1290 }
                }
                """);
        assertEquals(1234, ContextTokenTracker.extractPromptTokens(openAiResp));

        GeminiClient gemini = new GeminiClient(LlmClientFactory.sharedHttpClient());
        LlmModels.LlmResponse geminiResp = gemini.parseResponseBody("""
                {
                  "candidates": [{
                    "finishReason": "STOP",
                    "content": { "role": "model", "parts": [{ "text": "OK" }] }
                  }],
                  "usageMetadata": { "promptTokenCount": 5678, "candidatesTokenCount": 12, "totalTokenCount": 5690 }
                }
                """);
        assertEquals(5678, ContextTokenTracker.extractPromptTokens(geminiResp));

        AnthropicClient anthropic = new AnthropicClient(LlmClientFactory.sharedHttpClient());
        LlmModels.LlmResponse anthropicResp = anthropic.parseResponseBody("""
                {
                  "stop_reason": "end_turn",
                  "content": [{ "type": "text", "text": "OK" }],
                  "usage": { "input_tokens": 9012, "output_tokens": 34 }
                }
                """);
        assertEquals(9012, ContextTokenTracker.extractPromptTokens(anthropicResp));

        // Missing metadata returns -1
        LlmModels.LlmResponse emptyResp = new LlmModels.LlmResponse("hi", List.of(), "stop", Map.of());
        assertEquals(-1, ContextTokenTracker.extractPromptTokens(emptyResp));
    }

    @Test
    void colorCodesUsageThresholdsAndFormatsIndicator() {
        assertEquals(ContextTokenTracker.COLOR_GREEN, ContextTokenTracker.usageColorArgb(64_000, 100_000));
        assertEquals(ContextTokenTracker.COLOR_AMBER, ContextTokenTracker.usageColorArgb(65_000, 100_000));
        assertEquals(ContextTokenTracker.COLOR_AMBER, ContextTokenTracker.usageColorArgb(84_900, 100_000));
        assertEquals(ContextTokenTracker.COLOR_RED, ContextTokenTracker.usageColorArgb(85_000, 100_000));

        assertEquals("Tokens: 1.5k / 1M", ContextTokenTracker.formatTokenIndicator(1_500, 1_000_000));
        assertEquals("Tokens: 500 / 256k", ContextTokenTracker.formatTokenIndicator(500, 256_000));
    }

    @Test
    void autoCompressRespectsSwitchThresholdAndKeepsLatestFourMessages() {
        List<LlmModels.ChatMessage> history = List.of(
                LlmModels.ChatMessage.user("Old goal 1: build an AE2 autocrafting setup"),
                LlmModels.ChatMessage.assistant("Old reply 1: start with ME Controller and drives"),
                LlmModels.ChatMessage.user("Old goal 2: automate minecraft:piston"),
                LlmModels.ChatMessage.assistant("Old reply 2: encode a crafting pattern"),
                LlmModels.ChatMessage.user("Recent 1"),
                LlmModels.ChatMessage.assistant("Recent 2"),
                LlmModels.ChatMessage.user("Recent 3"),
                LlmModels.ChatMessage.assistant("Recent 4")
        );

        // Disabled -> never compresses even at 90%
        ContextTokenTracker.HandoverResult disabled = ContextTokenTracker.compressHistoryIfNeeded(
                history, "", 90_000, 100_000, false, prompt -> "should not run"
        );
        assertFalse(disabled.compressed());
        assertEquals(8, disabled.messages().size());

        // Below 80% -> does not compress
        ContextTokenTracker.HandoverResult below = ContextTokenTracker.compressHistoryIfNeeded(
                history, "", 79_999, 100_000, true, prompt -> "should not run"
        );
        assertFalse(below.compressed());
        assertEquals(8, below.messages().size());

        // At >= 80% with working LLM summarizer -> compresses older 4, keeps latest 4 verbatim
        ContextTokenTracker.HandoverResult withLlm = ContextTokenTracker.compressHistoryIfNeeded(
                history, "", 80_000, 100_000, true,
                prompt -> "Goals: AE2 autocrafting & minecraft:piston."
        );
        assertTrue(withLlm.compressed());
        assertTrue(withLlm.usedLlmSummary());
        assertEquals(4, withLlm.compressedMessageCount());
        assertEquals(5, withLlm.messages().size());
        assertTrue(withLlm.messages().get(0).content().startsWith(ContextTokenTracker.HANDOVER_HEADER));
        assertTrue(withLlm.messages().get(0).content().contains("AE2 autocrafting"));
        assertEquals("Recent 1", withLlm.messages().get(1).content());
        assertEquals("Recent 2", withLlm.messages().get(2).content());
        assertEquals("Recent 3", withLlm.messages().get(3).content());
        assertEquals("Recent 4", withLlm.messages().get(4).content());
        assertFalse(withLlm.notice().isBlank());

        // When LLM summarizer throws -> fast deterministic extractive fallback kicks in
        ContextTokenTracker.HandoverResult fallback = ContextTokenTracker.compressHistoryIfNeeded(
                history, "", 85_000, 100_000, true,
                prompt -> {
                    throw new RuntimeException("timeout");
                }
        );
        assertTrue(fallback.compressed());
        assertFalse(fallback.usedLlmSummary());
        assertEquals(5, fallback.messages().size());
        String summary = fallback.messages().get(0).content();
        assertTrue(summary.startsWith(ContextTokenTracker.HANDOVER_HEADER));
        assertTrue(summary.contains("Goals & Requests:"));
        assertTrue(summary.contains("AE2 autocrafting"));
        assertEquals("Recent 1", fallback.messages().get(1).content());
        assertEquals("Recent 4", fallback.messages().get(4).content());
    }
}
