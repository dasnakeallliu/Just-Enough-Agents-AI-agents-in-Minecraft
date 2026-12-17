package com.justenoughagents.llm;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure Java 8 context-window token tracker and auto-compression handover helper.
 * Prefers real API prompt/input token counts when available and falls back to chars/4 estimation.
 */
public final class ContextTokenTracker {
    public static final int DEFAULT_FALLBACK_CONTEXT_TOKENS = 128000;
    public static final int OLLAMA_CONTEXT_TOKENS = 32768;
    public static final double AUTO_COMPRESS_THRESHOLD = 0.80;
    public static final int KEEP_RECENT_MESSAGES = 4;
    public static final String HANDOVER_HEADER = "[Context Handover Summary]";

    public static final int COLOR_GREEN = 0x34D399;
    public static final int COLOR_AMBER = 0xF59E0B;
    public static final int COLOR_RED = 0xF87171;

    private static final int MAX_TRANSCRIPT_CHARS = 24000;
    private static final int MAX_EXTRACTIVE_CHARS = 2400;

    private ContextTokenTracker() {
    }

    public static final class CompressionResult {
        private final boolean compressed;
        private final List<LlmModels.ChatMessage> messages;
        private final int compressedCount;
        private final boolean usedLlm;
        private final String summaryText;

        public CompressionResult(boolean compressed, List<LlmModels.ChatMessage> messages,
                                 int compressedCount, boolean usedLlm, String summaryText) {
            this.compressed = compressed;
            this.messages = messages == null
                    ? Collections.<LlmModels.ChatMessage>emptyList()
                    : Collections.unmodifiableList(new ArrayList<LlmModels.ChatMessage>(messages));
            this.compressedCount = compressedCount;
            this.usedLlm = usedLlm;
            this.summaryText = summaryText == null ? "" : summaryText;
        }

        public boolean compressed() { return compressed; }
        public List<LlmModels.ChatMessage> messages() { return messages; }
        public int compressedCount() { return compressedCount; }
        public boolean usedLlm() { return usedLlm; }
        public String summaryText() { return summaryText; }
    }

    /**
     * Resolves the context window size (in tokens) for the given provider and model ID.
     */
    public static int maxContextTokens(LlmProviderType provider, String modelId) {
        String m = modelId == null ? "" : modelId.trim().toLowerCase(Locale.ROOT);

        if (provider == LlmProviderType.CUSTOM_OPENAI || m.contains("ollama") || m.indexOf(':') >= 0) {
            return OLLAMA_CONTEXT_TOKENS;
        }

        if (!m.isEmpty()) {
            if (m.startsWith("gemini-4") || m.startsWith("gemini-3") || m.contains("gemini")) {
                return 1000000;
            }
            if (m.contains("deepseek-flash") || m.contains("deepseek-v4.1-flash")) {
                return 1000000;
            }
            if (m.contains("grok-4.3")) {
                return 1000000;
            }
            if (m.contains("grok-4.7")) {
                return 500000;
            }
            if (m.contains("k3.1") || m.contains("kimi-k3.1")) {
                return 1000000;
            }
            if (m.startsWith("gpt-6")) {
                return 256000;
            }
            if (m.startsWith("claude-")) {
                return 200000;
            }
        }

        if (provider != null) {
            switch (provider) {
                case GEMINI:
                    return 1000000;
                case GROK:
                    return 500000;
                case OPENAI:
                    return 256000;
                case ANTHROPIC:
                    return 200000;
                case CUSTOM_OPENAI:
                    return OLLAMA_CONTEXT_TOKENS;
                default:
                    return DEFAULT_FALLBACK_CONTEXT_TOKENS;
            }
        }
        return DEFAULT_FALLBACK_CONTEXT_TOKENS;
    }

    public static int estimateTokens(String text) {
        if (text == null || text.isEmpty()) return 0;
        return Math.max(1, (text.length() + 3) / 4);
    }

    public static int estimateTokensFromChars(int chars) {
        if (chars <= 0) return 0;
        return Math.max(1, (chars + 3) / 4);
    }

    public static int estimateMessageTokens(LlmModels.ChatMessage msg) {
        if (msg == null) return 0;
        int total = 4; // small per-message framing overhead
        total += estimateTokens(msg.content());
        if (msg.hasThinking()) {
            total += estimateTokens(msg.thinking());
        }
        if (msg.toolCalls() != null && !msg.toolCalls().isEmpty()) {
            for (LlmModels.ToolCall tc : msg.toolCalls()) {
                if (tc == null) continue;
                total += estimateTokens(tc.name());
                if (tc.arguments() != null) {
                    total += estimateTokens(tc.arguments().toString());
                }
            }
        }
        return total;
    }

    public static int estimateConversationTokens(String systemPrompt, List<LlmModels.ChatMessage> history) {
        int sysChars = systemPrompt == null ? 0 : systemPrompt.length();
        return estimateConversationTokensFromSystemChars(sysChars, history);
    }

    public static int estimateConversationTokensFromSystemChars(int systemPromptChars, List<LlmModels.ChatMessage> history) {
        int total = estimateTokensFromChars(systemPromptChars);
        if (history != null) {
            for (LlmModels.ChatMessage msg : history) {
                total += estimateMessageTokens(msg);
            }
        }
        return total;
    }

    /**
     * Extracts real prompt/input token count from an LlmResponse if the provider reported usage metadata.
     * Returns -1 if unavailable.
     */
    public static int extractPromptTokens(LlmModels.LlmResponse response) {
        if (response == null) return -1;
        int direct = response.promptTokens();
        if (direct > 0) return direct;
        Map<String, Object> meta = response.metadata();
        if (meta == null || meta.isEmpty()) return -1;
        String[] keys = { "prompt_tokens", "promptTokenCount", "input_tokens" };
        for (String key : keys) {
            Object val = meta.get(key);
            if (val instanceof Number) {
                int n = ((Number) val).intValue();
                if (n > 0) return n;
            }
        }
        return -1;
    }

    /**
     * Calculates current used tokens, preferring real API prompt tokens when captured for the
     * current conversation prefix, plus chars/4 estimation for any messages appended since then.
     */
    public static int calculateUsedTokens(int lastApiPromptTokens, int lastApiMessageCount,
                                          String systemPrompt, List<LlmModels.ChatMessage> history) {
        int sysChars = systemPrompt == null ? 0 : systemPrompt.length();
        return calculateUsedTokens(lastApiPromptTokens, lastApiMessageCount, sysChars, history);
    }

    public static int calculateUsedTokens(int lastApiPromptTokens, int lastApiMessageCount,
                                          int systemPromptChars, List<LlmModels.ChatMessage> history) {
        int size = history == null ? 0 : history.size();
        if (lastApiPromptTokens > 0 && lastApiMessageCount > 0 && size >= lastApiMessageCount) {
            int total = lastApiPromptTokens;
            for (int i = lastApiMessageCount; i < size; i++) {
                total += estimateMessageTokens(history.get(i));
            }
            return total;
        }
        return estimateConversationTokensFromSystemChars(systemPromptChars, history);
    }

    public static int usagePercent(int usedTokens, int maxTokens) {
        if (maxTokens <= 0 || usedTokens <= 0) return 0;
        return (int) Math.min(999L, (usedTokens * 100L) / maxTokens);
    }

    /**
     * Color-codes context usage: green (<65%), amber (65-84%), red (>=85%).
     */
    public static int usageColor(int usedTokens, int maxTokens) {
        int pct = usagePercent(usedTokens, maxTokens);
        if (pct >= 85) return COLOR_RED;
        if (pct >= 65) return COLOR_AMBER;
        return COLOR_GREEN;
    }

    public static String formatCompactCount(int tokens) {
        if (tokens < 0) tokens = 0;
        if (tokens >= 1000000) {
            double m = tokens / 1000000.0;
            if (Math.abs(m - Math.rint(m)) < 0.05) {
                return ((int) Math.rint(m)) + "M";
            }
            return String.format(Locale.ROOT, "%.1fM", m);
        }
        if (tokens >= 1000) {
            double k = tokens / 1000.0;
            if (tokens >= 100000 || Math.abs(k - Math.rint(k)) < 0.05) {
                return ((int) Math.rint(k)) + "k";
            }
            return String.format(Locale.ROOT, "%.1fk", k);
        }
        return Integer.toString(tokens);
    }

    public static String formatUsageLabel(int usedTokens, int maxTokens) {
        return "Tokens: " + formatCompactCount(usedTokens) + " / " + formatCompactCount(maxTokens);
    }

    public static boolean shouldAutoCompress(boolean autoCompressEnabled, int usedTokens, int maxTokens, int historySize) {
        if (!autoCompressEnabled || maxTokens <= 0 || historySize <= KEEP_RECENT_MESSAGES) {
            return false;
        }
        return ((double) usedTokens / (double) maxTokens) >= AUTO_COMPRESS_THRESHOLD;
    }

    /**
     * Compresses older messages into a structured [Context Handover Summary] while keeping the latest
     * keepRecent messages verbatim. Attempts an LLM summary first when client/config are available,
     * and always falls back cleanly to a fast deterministic extractive summary on any error.
     */
    public static CompressionResult compressHistory(
            List<LlmModels.ChatMessage> history,
            int keepRecent,
            LlmClient client,
            LlmModels.LlmConfig config
    ) {
        int keep = Math.max(1, keepRecent);
        if (history == null || history.size() <= keep) {
            return new CompressionResult(false, history, 0, false, "");
        }
        int splitIdx = history.size() - keep;
        List<LlmModels.ChatMessage> older = new ArrayList<LlmModels.ChatMessage>(history.subList(0, splitIdx));
        List<LlmModels.ChatMessage> recent = new ArrayList<LlmModels.ChatMessage>(history.subList(splitIdx, history.size()));

        String summary = null;
        boolean usedLlm = false;

        if (client != null && config != null && config.providerType() != null) {
            boolean hasAuth = !config.providerType().requiresApiKey()
                    || (config.apiKey() != null && !config.apiKey().trim().isEmpty());
            if (hasAuth) {
                try {
                    String llmText = tryLlmHandoverSummary(older, client, config);
                    if (llmText != null && !llmText.trim().isEmpty()) {
                        String trimmed = llmText.trim();
                        summary = trimmed.startsWith(HANDOVER_HEADER)
                                ? trimmed
                                : HANDOVER_HEADER + "\n" + trimmed;
                        usedLlm = true;
                    }
                } catch (Exception ignored) {
                    // Fall back cleanly to deterministic extractive handover
                }
            }
        }

        if (summary == null || summary.trim().isEmpty()) {
            summary = buildExtractiveHandoverSummary(older);
            usedLlm = false;
        }

        List<LlmModels.ChatMessage> compressed = new ArrayList<LlmModels.ChatMessage>(recent.size() + 1);
        compressed.add(LlmModels.ChatMessage.system(summary));
        compressed.addAll(recent);
        return new CompressionResult(true, compressed, older.size(), usedLlm, summary);
    }

    private static String tryLlmHandoverSummary(
            List<LlmModels.ChatMessage> older,
            LlmClient client,
            LlmModels.LlmConfig baseConfig
    ) throws Exception {
        StringBuilder transcript = new StringBuilder();
        for (int i = 0; i < older.size(); i++) {
            LlmModels.ChatMessage m = older.get(i);
            if (m == null || m.content() == null || m.content().trim().isEmpty()) continue;
            String roleTag = m.role() == LlmModels.Role.USER ? "User"
                    : (m.role() == LlmModels.Role.SYSTEM ? "PriorSummary" : "Assistant");
            String body = m.content().trim();
            if (body.length() > 1200) {
                body = body.substring(0, 1200) + "...";
            }
            if (transcript.length() + body.length() + 32 > MAX_TRANSCRIPT_CHARS) {
                transcript.append("\n[... earlier messages truncated ...]");
                break;
            }
            transcript.append(roleTag).append(": ").append(body).append("\n\n");
        }
        if (transcript.length() == 0) return null;

        LlmModels.LlmConfig summaryConfig = new LlmModels.LlmConfig(
                baseConfig.providerType(),
                baseConfig.baseUrl(),
                baseConfig.apiKey(),
                baseConfig.model(),
                0.1,
                Math.min(baseConfig.maxTokens(), 768),
                Math.min(baseConfig.timeoutSeconds(), 20),
                LlmModels.ThinkingDepth.OFF
        );
        List<LlmModels.ChatMessage> msgs = new ArrayList<LlmModels.ChatMessage>(2);
        msgs.add(LlmModels.ChatMessage.system(
                "Compress the following Minecraft 1.7.10 chat history into a concise structured handover starting with "
                        + HANDOVER_HEADER + ". Preserve exact item IDs, coordinates, mod names, crafting goals, decisions, and open next steps. Keep under 350 words."));
        msgs.add(LlmModels.ChatMessage.user(transcript.toString()));

        LlmModels.LlmRequest req = new LlmModels.LlmRequest(
                summaryConfig, msgs, Collections.<LlmModels.ToolDefinition>emptyList());
        LlmModels.LlmResponse resp = client.chat(req, null);
        return resp == null ? null : resp.text();
    }

    /**
     * Fast deterministic extractive handover summary that never blocks or throws.
     */
    public static String buildExtractiveHandoverSummary(List<LlmModels.ChatMessage> olderMessages) {
        StringBuilder sb = new StringBuilder();
        sb.append(HANDOVER_HEADER).append("\n");
        if (olderMessages == null || olderMessages.isEmpty()) {
            sb.append("Compressed Messages: 0");
            return sb.toString();
        }
        sb.append("Compressed Messages: ").append(olderMessages.size()).append("\n");

        List<String> priorSummaries = new ArrayList<String>();
        List<String> userPoints = new ArrayList<String>();
        List<String> assistantPoints = new ArrayList<String>();

        for (LlmModels.ChatMessage m : olderMessages) {
            if (m == null || m.content() == null) continue;
            String clean = m.content().replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
            if (clean.isEmpty()) continue;
            if (m.role() == LlmModels.Role.SYSTEM || clean.startsWith(HANDOVER_HEADER)) {
                String stripped = clean.startsWith(HANDOVER_HEADER)
                        ? clean.substring(HANDOVER_HEADER.length()).trim() : clean;
                if (!stripped.isEmpty()) {
                    priorSummaries.add(truncate(stripped, 260));
                }
            } else if (m.role() == LlmModels.Role.USER) {
                userPoints.add(truncate(clean, 140));
            } else if (m.role() == LlmModels.Role.ASSISTANT) {
                assistantPoints.add(truncate(clean, 160));
            }
        }

        if (!priorSummaries.isEmpty()) {
            sb.append("Earlier Handover:\n");
            sb.append("- ").append(priorSummaries.get(priorSummaries.size() - 1)).append("\n");
        }
        if (!userPoints.isEmpty()) {
            sb.append("Player Requests:\n");
            int start = Math.max(0, userPoints.size() - 6);
            for (int i = start; i < userPoints.size(); i++) {
                sb.append("- ").append(userPoints.get(i)).append("\n");
            }
        }
        if (!assistantPoints.isEmpty()) {
            sb.append("Key Findings & Actions:\n");
            int start = Math.max(0, assistantPoints.size() - 6);
            for (int i = start; i < assistantPoints.size(); i++) {
                sb.append("- ").append(assistantPoints.get(i)).append("\n");
            }
        }

        String out = sb.toString().trim();
        if (out.length() > MAX_EXTRACTIVE_CHARS) {
            out = out.substring(0, MAX_EXTRACTIVE_CHARS - 3) + "...";
        }
        return out;
    }

    private static String truncate(String s, int maxLen) {
        if (s == null || s.length() <= maxLen) return s == null ? "" : s;
        return s.substring(0, Math.max(0, maxLen - 3)).trim() + "...";
    }
}
