package com.justenoughagents.llm;

import java.util.List;
import java.util.Locale;

/**
 * Tracks per-model context window sizes, estimates or resolves used tokens
 * (preferring API-reported prompt/input token counts over chars/4 fallback),
 * and computes UI color coding and auto-compression thresholds.
 */
public final class ContextTokenTracker {
    public static final int DEFAULT_FALLBACK_CONTEXT_TOKENS = 128_000;
    public static final double AUTO_COMPRESS_THRESHOLD = 0.80;
    public static final int KEEP_RECENT_MESSAGES = 4;

    public static final int COLOR_GREEN = 0xFF34D399;
    public static final int COLOR_AMBER = 0xFFFBBF24;
    public static final int COLOR_RED = 0xFFF87171;

    private ContextTokenTracker() {
    }

    public record TokenUsageSnapshot(int usedTokens, int maxTokens, boolean fromApi) {
        public double ratio() {
            return usageRatio(usedTokens, maxTokens);
        }

        public int colorArgb() {
            return usageColorArgb(usedTokens, maxTokens);
        }

        public String formattedLabel() {
            return "Tokens: " + formatTokenCount(usedTokens) + " / " + formatTokenCount(maxTokens);
        }
    }

    /**
     * Resolves the context window limit (in tokens) for the given provider and model ID.
     */
    public static int maxContextTokens(LlmProviderType provider, String modelId) {
        String id = modelId == null ? "" : modelId.trim().toLowerCase(Locale.ROOT);

        // 1,000,000 token models: Gemini 4 (and 3.x), DeepSeek Flash, Grok 4.3, Kimi K3.1
        if (id.contains("gemini-4") || id.contains("gemini-3") || id.startsWith("gemini")) {
            return 1_000_000;
        }
        if (id.contains("deepseek-flash") || id.contains("deepseek-v4.1-flash")) {
            return 1_000_000;
        }
        if (id.contains("grok-4.3")) {
            return 1_000_000;
        }
        if (id.contains("k3.1") || id.contains("kimi-k3.1")) {
            return 1_000_000;
        }

        // 500,000 token models: Grok 4.7
        if (id.contains("grok-4.7")) {
            return 500_000;
        }

        // 256,000 token models: GPT-6 family
        if (id.contains("gpt-6")) {
            return 256_000;
        }

        // 200,000 token models: Claude 5.5 family
        if (id.contains("claude") && (id.contains("5-5") || id.contains("5.5") || id.contains("5-2"))) {
            return 200_000;
        }
        if (provider == LlmProviderType.ANTHROPIC && id.contains("claude")) {
            return 200_000;
        }

        // 32,768 token models: Ollama / local models
        if (provider == LlmProviderType.CUSTOM_OPENAI || id.contains(":") || id.startsWith("ollama")) {
            return 32_768;
        }

        return DEFAULT_FALLBACK_CONTEXT_TOKENS;
    }

    /**
     * Estimates tokens using the standard chars/4 heuristic.
     */
    public static int estimateTextTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return (text.length() + 3) / 4;
    }

    /**
     * Estimates tokens across a system prompt and active chat history using chars/4.
     */
    public static int estimateConversationTokens(String systemPrompt, List<LlmModels.ChatMessage> history) {
        long totalChars = systemPrompt == null ? 0L : systemPrompt.length();
        if (history != null) {
            for (LlmModels.ChatMessage msg : history) {
                if (msg == null) continue;
                if (msg.content() != null) {
                    totalChars += msg.content().length();
                }
                if (msg.thinking() != null) {
                    totalChars += msg.thinking().length();
                }
                if (msg.toolCalls() != null) {
                    for (LlmModels.ToolCall tc : msg.toolCalls()) {
                        if (tc == null) continue;
                        if (tc.name() != null) totalChars += tc.name().length();
                        if (tc.arguments() != null) totalChars += tc.arguments().toString().length();
                    }
                }
            }
        }
        if (totalChars <= 0L) {
            return 0;
        }
        return (int) Math.min(Integer.MAX_VALUE, (totalChars + 3L) / 4L);
    }

    /**
     * Prefers API-reported prompt/input token count when available (> 0); otherwise falls back to chars/4.
     */
    public static int resolveUsedTokens(int reportedPromptTokens, String systemPrompt, List<LlmModels.ChatMessage> history) {
        if (reportedPromptTokens > 0) {
            return reportedPromptTokens;
        }
        return estimateConversationTokens(systemPrompt, history);
    }

    /**
     * Prefers API-reported prompt/input token count from an LlmResponse when present; otherwise falls back to chars/4.
     */
    public static int resolveUsedTokens(LlmModels.LlmResponse lastResponse, String systemPrompt, List<LlmModels.ChatMessage> history) {
        int reported = lastResponse != null ? lastResponse.promptTokens() : -1;
        return resolveUsedTokens(reported, systemPrompt, history);
    }

    public static double usageRatio(int usedTokens, int maxTokens) {
        if (maxTokens <= 0 || usedTokens <= 0) {
            return 0.0;
        }
        return (double) usedTokens / (double) maxTokens;
    }

    /**
     * Color-coded indicator: green < 65%, amber 65-84%, red >= 85%.
     */
    public static int usageColorArgb(int usedTokens, int maxTokens) {
        double pct = usageRatio(usedTokens, maxTokens) * 100.0;
        if (pct >= 85.0) {
            return COLOR_RED;
        }
        if (pct >= 65.0) {
            return COLOR_AMBER;
        }
        return COLOR_GREEN;
    }

    /**
     * Returns true when auto-compression should trigger before a new chat turn.
     */
    public static boolean shouldAutoCompress(boolean autoCompressEnabled, int usedTokens, int maxTokens, int historySize) {
        return autoCompressEnabled
                && maxTokens > 0
                && historySize > KEEP_RECENT_MESSAGES
                && usageRatio(usedTokens, maxTokens) >= AUTO_COMPRESS_THRESHOLD;
    }

    /**
     * Formats token counts compactly for the Chat UI (e.g. 512, 1.2k, 256k, 1M).
     */
    public static String formatTokenCount(int tokens) {
        if (tokens < 0) {
            return "0";
        }
        if (tokens >= 1_000_000) {
            double m = tokens / 1_000_000.0;
            return (tokens % 1_000_000 == 0)
                    ? (tokens / 1_000_000) + "M"
                    : String.format(Locale.ROOT, "%.1fM", m);
        }
        if (tokens >= 10_000) {
            if (tokens % 1_000 == 0) {
                return (tokens / 1_000) + "k";
            }
            return String.format(Locale.ROOT, "%.1fk", tokens / 1_000.0);
        }
        if (tokens >= 1_000) {
            return String.format(Locale.ROOT, "%.1fk", tokens / 1_000.0);
        }
        return Integer.toString(tokens);
    }
}
