package com.justenoughagents.llm;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ContextTokenTrackerTest {

    @Test
    void resolvesPerModelContextLimits() {
        // 1,000,000 context window models
        assertEquals(1_000_000, ContextTokenTracker.maxContextTokens(LlmProviderType.GEMINI, "gemini-4-hydrogen"));
        assertEquals(1_000_000, ContextTokenTracker.maxContextTokens(LlmProviderType.GEMINI, "gemini-4-neon"));
        assertEquals(1_000_000, ContextTokenTracker.maxContextTokens(LlmProviderType.GEMINI, "gemini-4-carbon"));
        assertEquals(1_000_000, ContextTokenTracker.maxContextTokens(LlmProviderType.DEEPSEEK, "deepseek-flash"));
        assertEquals(1_000_000, ContextTokenTracker.maxContextTokens(LlmProviderType.GROK, "grok-4.3"));
        assertEquals(1_000_000, ContextTokenTracker.maxContextTokens(LlmProviderType.KIMI, "k3.1-pro-highspeed"));
        assertEquals(1_000_000, ContextTokenTracker.maxContextTokens(LlmProviderType.KIMI, "k3.1-pro"));

        // 500,000 context window models
        assertEquals(500_000, ContextTokenTracker.maxContextTokens(LlmProviderType.GROK, "grok-4.7"));

        // 256,000 context window models
        assertEquals(256_000, ContextTokenTracker.maxContextTokens(LlmProviderType.OPENAI, "gpt-6-luna"));
        assertEquals(256_000, ContextTokenTracker.maxContextTokens(LlmProviderType.OPENAI, "gpt-6.2-sol"));
        assertEquals(256_000, ContextTokenTracker.maxContextTokens(LlmProviderType.OPENAI, "gpt-6.3-astra"));

        // 200,000 context window models
        assertEquals(200_000, ContextTokenTracker.maxContextTokens(LlmProviderType.ANTHROPIC, "claude-sonnet-5-5"));
        assertEquals(200_000, ContextTokenTracker.maxContextTokens(LlmProviderType.ANTHROPIC, "claude-opus-5-5"));
        assertEquals(200_000, ContextTokenTracker.maxContextTokens(LlmProviderType.ANTHROPIC, "claude-haiku-5-5"));

        // 32,768 Ollama / Custom local
        assertEquals(32_768, ContextTokenTracker.maxContextTokens(LlmProviderType.CUSTOM_OPENAI, "qwen3:8b"));
        assertEquals(32_768, ContextTokenTracker.maxContextTokens(LlmProviderType.CUSTOM_OPENAI, "deepseek-r1:8b"));

        // Fallback 128,000
        assertEquals(128_000, ContextTokenTracker.maxContextTokens(LlmProviderType.MCP_AGENT, "bridge"));
        assertEquals(128_000, ContextTokenTracker.maxContextTokens(null, "unknown-model-v1"));
    }

    @Test
    void estimatesTokensAndPrefersApiUsageMetadata() throws Exception {
        // chars/4 fallback across system prompt + active chat history
        String systemPrompt = "a".repeat(400); // 100 tokens
        List<LlmModels.ChatMessage> history = List.of(
                LlmModels.ChatMessage.user("b".repeat(200)),      // 50 tokens
                LlmModels.ChatMessage.assistant("c".repeat(200))  // 50 tokens
        );
        assertEquals(200, ContextTokenTracker.estimateTokens(systemPrompt, history));
        assertEquals(200, ContextTokenTracker.computeUsedTokens(-1, 0, systemPrompt, history));

        // Prefer real API reported prompt tokens + delta for any newly appended messages
        assertEquals(1540, ContextTokenTracker.computeUsedTokens(1540, 2, systemPrompt, history));
        List<LlmModels.ChatMessage> extended = List.of(
                history.get(0),
                history.get(1),
                LlmModels.ChatMessage.user("d".repeat(40)) // +10 tokens
        );
        assertEquals(1550, ContextTokenTracker.computeUsedTokens(1540, 2, systemPrompt, extended));

        // Verify all 3 native clients parse prompt token usage into LlmResponse.metadata
        OpenAiCompatibleClient openAi = new OpenAiCompatibleClient(LlmClientFactory.sharedHttpClient());
        LlmModels.LlmResponse openAiResp = openAi.parseResponseBody("""
                {
                  "choices": [{"finish_reason": "stop", "message": {"role": "assistant", "content": "OK"}}],
                  "usage": {"prompt_tokens": 3210, "completion_tokens": 12, "total_tokens": 3222}
                }
                """);
        assertEquals(3210, ContextTokenTracker.extractPromptTokens(openAiResp));

        GeminiClient gemini = new GeminiClient(LlmClientFactory.sharedHttpClient());
        LlmModels.LlmResponse gemResp = gemini.parseResponseBody("""
                {
                  "candidates": [{"finishReason": "STOP", "content": {"role": "model", "parts": [{"text": "OK"}]}}],
                  "usageMetadata": {"promptTokenCount": 4321, "candidatesTokenCount": 15, "totalTokenCount": 4336}
                }
                """);
        assertEquals(4321, ContextTokenTracker.extractPromptTokens(gemResp));

        AnthropicClient anthropic = new AnthropicClient(LlmClientFactory.sharedHttpClient());
        LlmModels.LlmResponse anthResp = anthropic.parseResponseBody("""
                {
                  "stop_reason": "end_turn",
                  "content": [{"type": "text", "text": "OK"}],
                  "usage": {"input_tokens": 5432, "output_tokens": 20}
                }
                """);
        assertEquals(5432, ContextTokenTracker.extractPromptTokens(anthResp));
    }

    @Test
    void colorCodesAndFormatsCompactTokenIndicator() {
        assertEquals(ContextTokenTracker.COLOR_GREEN, ContextTokenTracker.indicatorColor(64_000, 100_000));
        assertEquals(ContextTokenTracker.COLOR_AMBER, ContextTokenTracker.indicatorColor(65_000, 100_000));
        assertEquals(ContextTokenTracker.COLOR_AMBER, ContextTokenTracker.indicatorColor(84_999, 100_000));
        assertEquals(ContextTokenTracker.COLOR_RED, ContextTokenTracker.indicatorColor(85_000, 100_000));

        assertEquals("Tokens: 540 / 256k", ContextTokenTracker.formatIndicator(540, 256_000));
        assertEquals("Tokens: 12.5k / 1M", ContextTokenTracker.formatIndicator(12_500, 1_000_000));
    }

    @Test
    void autoCompressTriggersAt80PercentAndKeepsLatest4MessagesVerbatim() {
        assertFalse(ContextTokenTracker.shouldAutoCompress(79_999, 100_000, 8));
        assertFalse(ContextTokenTracker.shouldAutoCompress(90_000, 100_000, 4));
        assertTrue(ContextTokenTracker.shouldAutoCompress(80_000, 100_000, 5));

        List<LlmModels.ChatMessage> history = List.of(
                LlmModels.ChatMessage.user("How do I set up ae2:controller?"),
                LlmModels.ChatMessage.assistant("Place ae2:controller with ae2:energy_acceptor."),
                LlmModels.ChatMessage.user("What about ae2:drive?"),
                LlmModels.ChatMessage.assistant("Connect ae2:drive via fluix glass cable."),
                LlmModels.ChatMessage.user("Recent question 1"),
                LlmModels.ChatMessage.assistant("Recent answer 1"),
                LlmModels.ChatMessage.user("Recent question 2"),
                LlmModels.ChatMessage.assistant("Recent answer 2")
        );

        LlmModels.LlmConfig cfg = new LlmModels.LlmConfig(
                LlmProviderType.OPENAI, "https://api.openai.com/v1", "test-key", "gpt-6-luna", 0.2, 1024, 30
        );

        // 1. LLM summary path
        LlmClient mockSuccessClient = (req, delta) -> new LlmModels.LlmResponse(
                "Goals: AE2 setup\n- Items: ae2:controller, ae2:drive",
                List.of(),
                "stop",
                Map.of()
        );
        ContextTokenTracker.CompressionResult llmResult = ContextTokenTracker.compressHistory(history, cfg, mockSuccessClient);
        assertTrue(llmResult.compressed());
        assertTrue(llmResult.usedLlmSummary());
        assertEquals(4, llmResult.summarizedCount());
        assertEquals(5, llmResult.messages().size());
        assertTrue(llmResult.messages().get(0).content().startsWith(ContextTokenTracker.HANDOVER_HEADER));
        assertTrue(llmResult.messages().get(0).content().contains("ae2:controller"));
        // Verify latest 4 messages preserved verbatim
        assertEquals("Recent question 1", llmResult.messages().get(1).content());
        assertEquals("Recent answer 1", llmResult.messages().get(2).content());
        assertEquals("Recent question 2", llmResult.messages().get(3).content());
        assertEquals("Recent answer 2", llmResult.messages().get(4).content());

        // 2. Deterministic extractive fallback when LLM fails
        LlmClient failingClient = (req, delta) -> {
            throw new IOException("Simulated timeout");
        };
        ContextTokenTracker.CompressionResult fallbackResult = ContextTokenTracker.compressHistory(history, cfg, failingClient);
        assertTrue(fallbackResult.compressed());
        assertFalse(fallbackResult.usedLlmSummary());
        assertEquals(4, fallbackResult.summarizedCount());
        assertEquals(5, fallbackResult.messages().size());
        assertTrue(fallbackResult.messages().get(0).content().startsWith(ContextTokenTracker.HANDOVER_HEADER));
        assertTrue(fallbackResult.messages().get(0).content().contains("ae2:controller"));
        assertEquals("Recent question 1", fallbackResult.messages().get(1).content());
        assertEquals("Recent answer 2", fallbackResult.messages().get(4).content());
    }
}
