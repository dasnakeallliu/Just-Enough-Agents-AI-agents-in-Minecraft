package com.justenoughagents.llm;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Tracks per-model context window limits, estimates/resolves prompt token usage,
 * and performs automatic context handover compression when chat usage approaches capacity.
 */
public final class ContextTokenTracker {
    public static final int DEFAULT_FALLBACK_CONTEXT_TOKENS = 128_000;
    public static final int OLLAMA_CONTEXT_TOKENS = 32_768;
    public static final int CLAUDE_5_5_CONTEXT_TOKENS = 200_000;
    public static final int GPT_6_CONTEXT_TOKENS = 256_000;
    public static final int GROK_4_7_CONTEXT_TOKENS = 500_000;
    public static final int MILLION_CONTEXT_TOKENS = 1_000_000;

    public static final double AUTO_COMPRESS_THRESHOLD = 0.80;
    public static final int KEEP_RECENT_MESSAGES = 4;
    public static final String HANDOVER_HEADER = "[Context Handover Summary]";

    public static final int COLOR_GREEN = 0xFF34D399;
    public static final int COLOR_AMBER = 0xFFFBBF24;
    public static final int COLOR_RED = 0xFFF87171;

    private static final int MAX_EXTRACTIVE_SUMMARY_CHARS = 1800;
    private static final int MAX_SNIPPET_CHARS = 180;

    private ContextTokenTracker() {
    }

    public record CompressionResult(
            boolean compressed,
            List<LlmModels.ChatMessage> messages,
            int compressedMessageCount,
            String summary,
            boolean usedLlm
    ) {
    }

    /**
     * Returns the context window size (in tokens) for the given provider and model ID.
     */
    public static int maxContextTokens(LlmProviderType provider, String modelId) {
        String rawModel = (modelId != null && !modelId.isBlank())
                ? modelId.trim()
                : (provider != null ? provider.getDefaultModel() : "");
        String m = rawModel == null ? "" : rawModel.toLowerCase(Locale.ROOT);

        // Model-specific matches (checked first so custom overrides resolve accurately)
        if (m.contains("gemini-4") || m.startsWith("gemini-")) {
            return MILLION_CONTEXT_TOKENS;
        }
        if (m.contains("deepseek-flash") || (m.contains("deepseek") && m.contains("flash"))) {
            return MILLION_CONTEXT_TOKENS;
        }
        if (m.contains("grok-4.3")) {
            return MILLION_CONTEXT_TOKENS;
        }
        if (m.contains("k3.1") || m.contains("kimi-k3.1")) {
            return MILLION_CONTEXT_TOKENS;
        }
        if (m.contains("grok-4.7")) {
            return GROK_4_7_CONTEXT_TOKENS;
        }
        if (m.contains("gpt-6")) {
            return GPT_6_CONTEXT_TOKENS;
        }
        if (m.contains("claude-")) {
            return CLAUDE_5_5_CONTEXT_TOKENS;
        }
        if (m.contains("ollama")) {
            return OLLAMA_CONTEXT_TOKENS;
        }

        // Provider-level defaults when model ID is custom/unrecognized
        if (provider == LlmProviderType.GEMINI) {
            return MILLION_CONTEXT_TOKENS;
        }
        if (provider == LlmProviderType.ANTHROPIC) {
            return CLAUDE_5_5_CONTEXT_TOKENS;
        }
        if (provider == LlmProviderType.CUSTOM_OPENAI) {
            return OLLAMA_CONTEXT_TOKENS;
        }
        return DEFAULT_FALLBACK_CONTEXT_TOKENS;
    }

    /**
     * Extracts real prompt/input token count from an {@link LlmModels.LlmResponse}'s metadata
     * ({@code prompt_tokens}, {@code promptTokenCount}, or {@code input_tokens}).
     *
     * @return positive token count if reported by the API, or {@code -1} if unavailable.
     */
    public static int extractPromptTokens(LlmModels.LlmResponse response) {
        if (response == null || response.metadata() == null || response.metadata().isEmpty()) {
            return -1;
        }
        Map<String, Object> meta = response.metadata();
        for (String key : new String[]{"prompt_tokens", "promptTokenCount", "input_tokens"}) {
            Object val = meta.get(key);
            if (val instanceof Number n) {
                int tokens = n.intValue();
                if (tokens > 0) {
                    return tokens;
                }
            } else if (val instanceof String s) {
                try {
                    int tokens = Integer.parseInt(s.trim());
                    if (tokens > 0) {
                        return tokens;
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return -1;
    }

    /**
     * Estimates token count from text using the standard ~4 characters per token heuristic.
     */
    public static int estimateTextTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return (text.length() + 3) / 4;
    }

    /**
     * Estimates total token usage across the system prompt and active chat history using {@code chars/4}.
     */
    public static int estimateContextTokens(String systemPrompt, List<LlmModels.ChatMessage> history) {
        long totalChars = systemPrompt == null ? 0L : systemPrompt.length();
        if (history != null) {
            for (LlmModels.ChatMessage msg : history) {
                if (msg == null) continue;
                if (msg.content() != null) {
                    totalChars += msg.content().length();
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
     * Prefers real API-reported prompt tokens when available (> 0); otherwise falls back to {@code chars/4}.
     */
    public static int resolveUsedTokens(int reportedPromptTokens, String systemPrompt, List<LlmModels.ChatMessage> history) {
        if (reportedPromptTokens > 0) {
            return reportedPromptTokens;
        }
        return estimateContextTokens(systemPrompt, history);
    }

    public static double usageRatio(int usedTokens, int maxContextTokens) {
        if (maxContextTokens <= 0 || usedTokens <= 0) {
            return 0.0;
        }
        return (double) usedTokens / (double) maxContextTokens;
    }

    /**
     * Color-codes context usage: green (<65%), amber (65-84%), red (>=85%).
     */
    public static int usageColor(int usedTokens, int maxContextTokens) {
        double ratio = usageRatio(usedTokens, maxContextTokens);
        if (ratio >= 0.85) {
            return COLOR_RED;
        }
        if (ratio >= 0.65) {
            return COLOR_AMBER;
        }
        return COLOR_GREEN;
    }

    /**
     * Formats token counts compactly for the Chat UI indicator (e.g. {@code 1.2k}, {@code 256k}, {@code 1M}).
     */
    public static String formatCompactTokens(int tokens) {
        if (tokens < 0) tokens = 0;
        if (tokens >= 1_000_000) {
            if (tokens % 1_000_000 == 0) {
                return (tokens / 1_000_000) + "M";
            }
            return String.format(Locale.ROOT, "%.1fM", tokens / 1_000_000.0);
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
        return String.valueOf(tokens);
    }

    public static String formatIndicator(int usedTokens, int maxContextTokens) {
        return "Tokens: " + formatCompactTokens(usedTokens) + " / " + formatCompactTokens(maxContextTokens);
    }

    /**
     * Returns true when auto-compress is enabled, usage is >= 80% of max context, and there are
     * more than {@link #KEEP_RECENT_MESSAGES} messages to compress.
     */
    public static boolean shouldAutoCompress(boolean autoCompressEnabled, int usedTokens, int maxContextTokens, int historySize) {
        if (!autoCompressEnabled || maxContextTokens <= 0 || historySize <= KEEP_RECENT_MESSAGES) {
            return false;
        }
        return usageRatio(usedTokens, maxContextTokens) >= AUTO_COMPRESS_THRESHOLD;
    }

    /**
     * Compresses older messages into a structured {@code [Context Handover Summary]} while keeping
     * the latest {@link #KEEP_RECENT_MESSAGES} messages verbatim.
     * Uses {@code llmSummarizer} if provided and successful, falling back to deterministic extractive summarization.
     */
    public static CompressionResult compressHistory(
            List<LlmModels.ChatMessage> history,
            Function<List<LlmModels.ChatMessage>, String> llmSummarizer
    ) {
        if (history == null || history.size() <= KEEP_RECENT_MESSAGES) {
            return new CompressionResult(false, history == null ? List.of() : List.copyOf(history), 0, "", false);
        }

        int splitIdx = history.size() - KEEP_RECENT_MESSAGES;
        List<LlmModels.ChatMessage> older = history.subList(0, splitIdx);
        List<LlmModels.ChatMessage> recent = history.subList(splitIdx, history.size());

        String summary = null;
        boolean usedLlm = false;
        if (llmSummarizer != null) {
            try {
                String llmOut = llmSummarizer.apply(List.copyOf(older));
                if (llmOut != null && !llmOut.isBlank()) {
                    String trimmed = llmOut.trim();
                    summary = trimmed.startsWith(HANDOVER_HEADER)
                            ? trimmed
                            : HANDOVER_HEADER + "\n" + trimmed;
                    usedLlm = true;
                }
            } catch (Throwable ignored) {
            }
        }

        if (summary == null || summary.isBlank()) {
            summary = buildExtractiveHandoverSummary(older);
            usedLlm = false;
        }

        List<LlmModels.ChatMessage> compacted = new ArrayList<>(KEEP_RECENT_MESSAGES + 1);
        compacted.add(LlmModels.ChatMessage.user(summary));
        compacted.addAll(recent);

        return new CompressionResult(true, compacted, older.size(), summary, usedLlm);
    }

    /**
     * Fast deterministic extractive fallback summary of older conversation turns.
     */
    public static String buildExtractiveHandoverSummary(List<LlmModels.ChatMessage> olderMessages) {
        StringBuilder sb = new StringBuilder();
        sb.append(HANDOVER_HEADER).append("\n");
        if (olderMessages == null || olderMessages.isEmpty()) {
            sb.append("No prior messages.");
            return sb.toString();
        }
        sb.append("Compressed ").append(olderMessages.size()).append(" earlier message(s):\n");
        for (LlmModels.ChatMessage msg : olderMessages) {
            if (msg == null || msg.content() == null || msg.content().isBlank()) {
                continue;
            }
            String roleLabel = msg.role() == LlmModels.Role.USER ? "User" : "JEA";
            String normalized = msg.content().replaceAll("\\s+", " ").trim();
            if (normalized.length() > MAX_SNIPPET_CHARS) {
                normalized = normalized.substring(0, MAX_SNIPPET_CHARS - 3) + "...";
            }
            String line = "- " + roleLabel + ": " + normalized + "\n";
            if (sb.length() + line.length() > MAX_EXTRACTIVE_SUMMARY_CHARS) {
                sb.append("- (... additional earlier turns omitted)\n");
                break;
            }
            sb.append(line);
        }
        return sb.toString().trim();
    }

    /**
     * Builds the prompt messages sent to an LLM when generating a concise handover summary.
     */
    public static List<LlmModels.ChatMessage> buildSummarizationPrompt(List<LlmModels.ChatMessage> olderMessages) {
        StringBuilder transcript = new StringBuilder();
        int budget = 16_000;
        for (LlmModels.ChatMessage msg : olderMessages) {
            if (msg == null || msg.content() == null || msg.content().isBlank()) continue;
            String roleLabel = msg.role() == LlmModels.Role.USER ? "User" : "Assistant";
            String content = msg.content().trim();
            String entry = roleLabel + ": " + content + "\n\n";
            if (transcript.length() + entry.length() > budget) {
                transcript.append(entry, 0, Math.max(0, budget - transcript.length()));
                break;
            }
            transcript.append(entry);
        }
        return List.of(
                LlmModels.ChatMessage.system(
                        "Summarize the following Minecraft agent conversation into a concise, structured handover note starting with '"
                                + HANDOVER_HEADER + "'. Preserve player goals, item/mod IDs, crafting/storage facts, coordinates, and unresolved questions."
                ),
                LlmModels.ChatMessage.user(transcript.toString().trim())
        );
    }
}
