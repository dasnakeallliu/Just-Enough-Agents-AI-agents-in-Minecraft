package com.justenoughagents.llm;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Tracks per-model context window limits, calculates active chat token usage
 * (preferring real API usage metadata with a chars/4 fallback), and performs
 * automatic context compression / handover into a structured summary.
 */
public final class ContextTokenTracker {
    public static final double AUTO_COMPRESS_THRESHOLD = 0.80;
    public static final int KEEP_RECENT_MESSAGES = 4;
    public static final String HANDOVER_HEADER = "[Context Handover Summary]";

    public static final int COLOR_GREEN = 0xFF34D399;
    public static final int COLOR_AMBER = 0xFFFBBF24;
    public static final int COLOR_RED = 0xFFF87171;

    private static final int MAX_EXTRACTIVE_CHARS = 1800;
    private static final int MAX_LINE_SNIPPET_CHARS = 220;

    private ContextTokenTracker() {
    }

    public record TokenUsage(int usedTokens, int maxTokens) {
        public double ratio() {
            return usageRatio(usedTokens, maxTokens);
        }

        public int color() {
            return indicatorColor(usedTokens, maxTokens);
        }

        public String formattedIndicator() {
            return formatIndicator(usedTokens, maxTokens);
        }
    }

    public record CompressionResult(
            boolean compressed,
            List<LlmModels.ChatMessage> messages,
            int summarizedCount,
            boolean usedLlmSummary
    ) {
    }

    /**
     * Resolves the context window size (in tokens) for a given provider and model ID.
     */
    public static int maxContextTokens(LlmProviderType provider, String modelId) {
        String effectiveModel = (modelId == null || modelId.isBlank())
                ? (provider != null ? provider.getDefaultModel() : "")
                : modelId.trim();
        String m = effectiveModel.toLowerCase(Locale.ROOT);

        // 1,000,000 token models: Gemini 4, DeepSeek Flash, Grok 4.3, Kimi K3.1
        if (m.contains("gemini-4") || m.contains("gemini 4")) {
            return 1_000_000;
        }
        if (m.contains("deepseek-flash") || m.contains("deepseek-v4.1-flash")) {
            return 1_000_000;
        }
        if (m.contains("grok-4.3") || m.contains("grok 4.3")) {
            return 1_000_000;
        }
        if (m.contains("k3.1") || m.contains("kimi-k3.1") || m.contains("kimi k3.1")) {
            return 1_000_000;
        }

        // 500,000 token models: Grok 4.7
        if (m.contains("grok-4.7") || m.contains("grok 4.7")) {
            return 500_000;
        }

        // 256,000 token models: GPT-6
        if (m.startsWith("gpt-6") || m.contains("gpt-6") || m.contains("gpt 6")) {
            return 256_000;
        }

        // 200,000 token models: Claude 5.5
        if (m.contains("claude") && (m.contains("5-5") || m.contains("5.5"))) {
            return 200_000;
        }
        if (provider == LlmProviderType.ANTHROPIC && m.contains("claude")) {
            return 200_000;
        }

        // 32,768 token models: Ollama / Custom local
        if (provider == LlmProviderType.CUSTOM_OPENAI || m.contains("ollama")) {
            return 32_768;
        }

        return 128_000;
    }

    /**
     * Extracts real prompt/input token count from an {@link LlmModels.LlmResponse}'s metadata
     * (`prompt_tokens`, `promptTokenCount`, or `input_tokens`). Returns -1 if not present.
     */
    public static int extractPromptTokens(LlmModels.LlmResponse response) {
        if (response == null || response.metadata() == null || response.metadata().isEmpty()) {
            return -1;
        }
        return extractPromptTokens(response.metadata());
    }

    public static int extractPromptTokens(Map<String, Object> metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return -1;
        }
        String[] keys = {"prompt_tokens", "promptTokenCount", "input_tokens"};
        for (String key : keys) {
            Object val = metadata.get(key);
            if (val instanceof Number n) {
                int v = n.intValue();
                if (v > 0) return v;
            } else if (val instanceof String s) {
                try {
                    int v = Integer.parseInt(s.trim());
                    if (v > 0) return v;
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return -1;
    }

    /**
     * Estimates tokens using the standard chars/4 heuristic (rounded up for non-empty text).
     */
    public static int estimateTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return (text.length() + 3) / 4;
    }

    /**
     * Estimates total tokens across an optional system prompt and a list of chat messages using chars/4.
     */
    public static int estimateTokens(String systemPrompt, List<LlmModels.ChatMessage> messages) {
        long totalChars = 0L;
        if (systemPrompt != null) {
            totalChars += systemPrompt.length();
        }
        if (messages != null) {
            for (LlmModels.ChatMessage msg : messages) {
                if (msg != null && msg.content() != null) {
                    totalChars += msg.content().length();
                }
            }
        }
        if (totalChars <= 0L) {
            return 0;
        }
        return (int) Math.min(Integer.MAX_VALUE, (totalChars + 3L) / 4L);
    }

    /**
     * Computes active used tokens, preferring the last API-reported prompt token count
     * (plus estimated delta for any messages added since that report) and falling back
     * to chars/4 across system prompt + active chat history.
     */
    public static int computeUsedTokens(
            int lastReportedPromptTokens,
            int reportedMessageCount,
            String systemPrompt,
            List<LlmModels.ChatMessage> history
    ) {
        int historySize = history == null ? 0 : history.size();
        if (lastReportedPromptTokens > 0 && reportedMessageCount > 0 && historySize >= reportedMessageCount) {
            if (historySize == reportedMessageCount) {
                return lastReportedPromptTokens;
            }
            List<LlmModels.ChatMessage> delta = history.subList(reportedMessageCount, historySize);
            return lastReportedPromptTokens + estimateTokens(null, delta);
        }
        return estimateTokens(systemPrompt, history);
    }

    public static double usageRatio(int usedTokens, int maxTokens) {
        if (maxTokens <= 0 || usedTokens <= 0) {
            return 0.0;
        }
        return (double) usedTokens / (double) maxTokens;
    }

    /**
     * Color-codes token usage: green (<65%), amber (65-84%), red (>=85%).
     */
    public static int indicatorColor(int usedTokens, int maxTokens) {
        double ratio = usageRatio(usedTokens, maxTokens);
        if (ratio >= 0.85) {
            return COLOR_RED;
        }
        if (ratio >= 0.65) {
            return COLOR_AMBER;
        }
        return COLOR_GREEN;
    }

    public static String formatCompactCount(int tokens) {
        if (tokens < 0) {
            return "0";
        }
        if (tokens >= 1_000_000) {
            if (tokens % 1_000_000 == 0) {
                return (tokens / 1_000_000) + "M";
            }
            return String.format(Locale.ROOT, "%.1fM", tokens / 1_000_000.0);
        }
        if (tokens >= 1_000) {
            if (tokens % 1_000 == 0) {
                return (tokens / 1_000) + "k";
            }
            return String.format(Locale.ROOT, "%.1fk", tokens / 1_000.0);
        }
        return Integer.toString(tokens);
    }

    public static String formatIndicator(int usedTokens, int maxTokens) {
        return "Tokens: " + formatCompactCount(usedTokens) + " / " + formatCompactCount(maxTokens);
    }

    /**
     * Returns true when auto-compression should trigger (>= 80% of maxContextTokens
     * and there are older messages beyond the latest {@link #KEEP_RECENT_MESSAGES}).
     */
    public static boolean shouldAutoCompress(int usedTokens, int maxTokens, int messageCount) {
        return maxTokens > 0
                && messageCount > KEEP_RECENT_MESSAGES
                && usageRatio(usedTokens, maxTokens) >= AUTO_COMPRESS_THRESHOLD;
    }

    /**
     * Compresses older messages into a single structured {@link #HANDOVER_HEADER} message
     * while keeping the latest {@link #KEEP_RECENT_MESSAGES} messages verbatim.
     * Attempts an LLM summary first if a client & valid config are provided, falling back
     * deterministically to {@link #buildExtractiveHandover(List)}.
     */
    public static CompressionResult compressHistory(
            List<LlmModels.ChatMessage> history,
            LlmModels.LlmConfig config,
            LlmClient client
    ) {
        if (history == null || history.size() <= KEEP_RECENT_MESSAGES) {
            return new CompressionResult(false, history == null ? List.of() : new ArrayList<>(history), 0, false);
        }

        int splitIdx = history.size() - KEEP_RECENT_MESSAGES;
        List<LlmModels.ChatMessage> older = history.subList(0, splitIdx);
        List<LlmModels.ChatMessage> recent = history.subList(splitIdx, history.size());

        String summary = null;
        boolean usedLlm = false;

        if (client != null && config != null && config.providerType() != null
                && (!config.providerType().requiresApiKey()
                || (config.apiKey() != null && !config.apiKey().isBlank()))) {
            try {
                summary = summarizeWithLlm(older, config, client);
                if (summary != null && !summary.isBlank()) {
                    usedLlm = true;
                }
            } catch (Exception ignored) {
                summary = null;
            }
        }

        if (summary == null || summary.isBlank()) {
            summary = buildExtractiveHandover(older);
            usedLlm = false;
        } else if (!summary.startsWith(HANDOVER_HEADER)) {
            summary = HANDOVER_HEADER + "\n" + summary.trim();
        }

        List<LlmModels.ChatMessage> compacted = new ArrayList<>(KEEP_RECENT_MESSAGES + 1);
        compacted.add(LlmModels.ChatMessage.user(summary));
        compacted.addAll(recent);
        return new CompressionResult(true, compacted, older.size(), usedLlm);
    }

    private static String summarizeWithLlm(
            List<LlmModels.ChatMessage> older,
            LlmModels.LlmConfig config,
            LlmClient client
    ) throws Exception {
        StringBuilder transcript = new StringBuilder();
        int charBudget = 16_000;
        for (LlmModels.ChatMessage msg : older) {
            if (msg == null || msg.content() == null || msg.content().isBlank()) continue;
            String role = msg.role() == LlmModels.Role.USER ? "User" : "Assistant";
            String line = role + ": " + msg.content().trim() + "\n";
            if (transcript.length() + line.length() > charBudget) {
                int remaining = Math.max(0, charBudget - transcript.length());
                if (remaining > 32) {
                    transcript.append(line, 0, remaining).append("...\n");
                }
                break;
            }
            transcript.append(line);
        }

        LlmModels.LlmConfig summaryCfg = new LlmModels.LlmConfig(
                config.providerType(),
                config.baseUrl(),
                config.apiKey(),
                config.model(),
                0.1,
                Math.min(768, Math.max(256, config.maxTokens())),
                Math.min(25, Math.max(10, config.timeoutSeconds())),
                LlmModels.ThinkingDepth.OFF
        );

        String sysPrompt = "You compress earlier Minecraft AI assistant chat turns into a compact handover summary.\n"
                + "Start your reply with exactly: " + HANDOVER_HEADER + "\n"
                + "Include short bullet points for: Goals, Key Items/Blocks/IDs, Decisions & Findings, and Open Next Steps.\n"
                + "Keep it concise (under 250 words) and preserve exact Minecraft registry IDs.";

        LlmModels.LlmRequest req = new LlmModels.LlmRequest(
                summaryCfg,
                List.of(
                        LlmModels.ChatMessage.system(sysPrompt),
                        LlmModels.ChatMessage.user("Summarize these earlier conversation messages:\n\n" + transcript)
                ),
                List.of()
        );
        LlmModels.LlmResponse resp = client.chat(req, null);
        return resp != null && resp.text() != null ? resp.text().trim() : null;
    }

    /**
     * Fast, deterministic extractive handover fallback when LLM summarization is unavailable or fails.
     */
    public static String buildExtractiveHandover(List<LlmModels.ChatMessage> olderMessages) {
        StringBuilder sb = new StringBuilder();
        sb.append(HANDOVER_HEADER).append("\n");
        sb.append("Earlier conversation (" ).append(olderMessages == null ? 0 : olderMessages.size())
                .append(" messages condensed):\n");

        if (olderMessages == null || olderMessages.isEmpty()) {
            return sb.toString().trim();
        }

        for (LlmModels.ChatMessage msg : olderMessages) {
            if (msg == null || msg.content() == null || msg.content().isBlank()) continue;
            String raw = msg.content().trim();
            if (raw.startsWith(HANDOVER_HEADER)) {
                raw = raw.substring(HANDOVER_HEADER.length()).trim();
            }
            String singleLine = raw.replaceAll("\\s+", " ");
            if (singleLine.length() > MAX_LINE_SNIPPET_CHARS) {
                singleLine = singleLine.substring(0, MAX_LINE_SNIPPET_CHARS - 3) + "...";
            }
            String prefix = msg.role() == LlmModels.Role.USER ? "- User: " : "- JEA: ";
            if (sb.length() + prefix.length() + singleLine.length() + 1 > MAX_EXTRACTIVE_CHARS) {
                sb.append("- (...earlier details truncated)\n");
                break;
            }
            sb.append(prefix).append(singleLine).append("\n");
        }
        return sb.toString().trim();
    }
}
