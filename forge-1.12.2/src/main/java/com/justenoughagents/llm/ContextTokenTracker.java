package com.justenoughagents.llm;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Pure Java 8 context-window token tracker and auto-compression handover helper for JEA 1.12.2.
 */
public final class ContextTokenTracker {
    public static final int CONTEXT_1M = 1_000_000;
    public static final int CONTEXT_500K = 500_000;
    public static final int CONTEXT_256K = 256_000;
    public static final int CONTEXT_200K = 200_000;
    public static final int CONTEXT_OLLAMA = 32_768;
    public static final int CONTEXT_FALLBACK = 128_000;

    public static final double AUTO_COMPRESS_THRESHOLD = 0.80;
    public static final int KEEP_RECENT_MESSAGES = 4;
    public static final String HANDOVER_HEADER = "[Context Handover Summary]";

    public static final int COLOR_GREEN = 0x34D399;
    public static final int COLOR_AMBER = 0xFBBF24;
    public static final int COLOR_RED = 0xF87171;

    private static final int MAX_LLM_SUMMARY_INPUT_CHARS = 24_000;
    private static final int MAX_FALLBACK_SUMMARY_CHARS = 2_400;

    private ContextTokenTracker() {
    }

    public static final class UsageSnapshot {
        private final int usedTokens;
        private final int maxTokens;
        private final double ratio;
        private final boolean fromApi;

        public UsageSnapshot(int usedTokens, int maxTokens, boolean fromApi) {
            this.usedTokens = Math.max(0, usedTokens);
            this.maxTokens = Math.max(1, maxTokens);
            this.ratio = (double) this.usedTokens / (double) this.maxTokens;
            this.fromApi = fromApi;
        }

        public int usedTokens() { return usedTokens; }
        public int maxTokens() { return maxTokens; }
        public double ratio() { return ratio; }
        public int percentInt() { return (int) Math.round(ratio * 100.0); }
        public boolean isFromApi() { return fromApi; }

        public int colorHex() {
            if (ratio >= 0.85) return COLOR_RED;
            if (ratio >= 0.65) return COLOR_AMBER;
            return COLOR_GREEN;
        }

        public String formatCompact() {
            return "Tokens: " + formatTokenCount(usedTokens) + " / " + formatTokenCount(maxTokens);
        }
    }

    public static final class CompressionResult {
        private final boolean compressed;
        private final List<LlmModels.ChatMessage> history;
        private final int compressedCount;
        private final int keptCount;
        private final boolean usedLlm;
        private final String notice;

        public CompressionResult(boolean compressed, List<LlmModels.ChatMessage> history,
                                 int compressedCount, int keptCount, boolean usedLlm, String notice) {
            this.compressed = compressed;
            this.history = history == null
                    ? Collections.<LlmModels.ChatMessage>emptyList()
                    : Collections.unmodifiableList(new ArrayList<LlmModels.ChatMessage>(history));
            this.compressedCount = compressedCount;
            this.keptCount = keptCount;
            this.usedLlm = usedLlm;
            this.notice = notice == null ? "" : notice;
        }

        public boolean compressed() { return compressed; }
        public List<LlmModels.ChatMessage> history() { return history; }
        public int compressedCount() { return compressedCount; }
        public int keptCount() { return keptCount; }
        public boolean usedLlm() { return usedLlm; }
        public String notice() { return notice; }
    }

    public static int maxContextTokens(String modelId) {
        return maxContextTokens(null, modelId);
    }

    public static int maxContextTokens(LlmProviderType provider, String modelId) {
        String m = modelId == null ? "" : modelId.trim().toLowerCase(Locale.ROOT);

        // Explicit 1M models: Gemini 4, DeepSeek Flash, Grok 4.3, Kimi K3.1
        if (m.contains("gemini-4") || m.contains("gemini-3")
                || m.contains("deepseek-flash") || m.contains("deepseek-v4.1-flash")
                || m.contains("grok-4.3")
                || m.contains("k3.1") || m.contains("kimi-k3.1")) {
            return CONTEXT_1M;
        }
        // Grok 4.7 = 500k
        if (m.contains("grok-4.7")) {
            return CONTEXT_500K;
        }
        // GPT-6 family = 256k
        if (m.contains("gpt-6")) {
            return CONTEXT_256K;
        }
        // Claude 5.5 family = 200k
        if (m.contains("claude-5.5") || m.contains("claude-sonnet-5-5")
                || m.contains("claude-opus-5-5") || m.contains("claude-haiku-5-5")
                || m.contains("claude-")) {
            return CONTEXT_200K;
        }
        // Ollama / Custom local models = 32,768
        if (provider == LlmProviderType.CUSTOM_OPENAI || m.contains("ollama") || m.contains(":")) {
            return CONTEXT_OLLAMA;
        }
        // Provider-level defaults when model string is blank or generic
        if (provider == LlmProviderType.GEMINI) return CONTEXT_1M;
        if (provider == LlmProviderType.OPENAI) return CONTEXT_256K;
        if (provider == LlmProviderType.ANTHROPIC) return CONTEXT_200K;

        return CONTEXT_FALLBACK;
    }

    public static int estimateTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return (text.length() + 3) / 4;
    }

    public static int estimateMessageTokens(LlmModels.ChatMessage msg) {
        if (msg == null) return 0;
        int tokens = 4; // role/message framing overhead
        tokens += estimateTokens(msg.content());
        if (msg.hasThinking()) {
            tokens += estimateTokens(msg.thinking());
        }
        if (msg.toolCalls() != null && !msg.toolCalls().isEmpty()) {
            for (LlmModels.ToolCall tc : msg.toolCalls()) {
                if (tc == null) continue;
                tokens += estimateTokens(tc.name());
                if (tc.arguments() != null) {
                    tokens += estimateTokens(tc.arguments().toString());
                }
            }
        }
        return tokens;
    }

    public static int estimateTokens(String systemPrompt, List<LlmModels.ChatMessage> history) {
        int total = estimateTokens(systemPrompt);
        if (history != null) {
            for (LlmModels.ChatMessage msg : history) {
                total += estimateMessageTokens(msg);
            }
        }
        return total;
    }

    public static UsageSnapshot computeUsage(
            LlmProviderType provider,
            String modelId,
            int lastReportedPromptTokens,
            int lastReportedMessageCount,
            String systemPrompt,
            List<LlmModels.ChatMessage> history
    ) {
        int maxTokens = maxContextTokens(provider, modelId);
        int histSize = history == null ? 0 : history.size();
        if (lastReportedPromptTokens > 0 && lastReportedMessageCount >= 0 && histSize >= lastReportedMessageCount) {
            int used = lastReportedPromptTokens;
            if (history != null && histSize > lastReportedMessageCount) {
                for (int i = lastReportedMessageCount; i < histSize; i++) {
                    used += estimateMessageTokens(history.get(i));
                }
            }
            return new UsageSnapshot(used, maxTokens, true);
        }
        int estimated = estimateTokens(systemPrompt, history);
        return new UsageSnapshot(estimated, maxTokens, false);
    }

    public static boolean shouldAutoCompress(boolean autoCompressEnabled, int usedTokens, int maxTokens, int messageCount) {
        if (!autoCompressEnabled) return false;
        if (messageCount <= KEEP_RECENT_MESSAGES) return false;
        if (maxTokens <= 0) return false;
        return ((double) usedTokens / (double) maxTokens) >= AUTO_COMPRESS_THRESHOLD;
    }

    public static String buildDeterministicHandoverSummary(List<LlmModels.ChatMessage> olderMessages) {
        if (olderMessages == null || olderMessages.isEmpty()) {
            return HANDOVER_HEADER + "\nNo earlier messages.";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(HANDOVER_HEADER).append("\n");
        sb.append("Compressed ").append(olderMessages.size()).append(" earlier messages.\n");

        List<String> userPoints = new ArrayList<String>();
        List<String> assistantPoints = new ArrayList<String>();
        String priorHandover = "";

        for (LlmModels.ChatMessage msg : olderMessages) {
            if (msg == null || msg.content() == null) continue;
            String content = msg.content().trim();
            if (content.isEmpty()) continue;

            if (content.startsWith(HANDOVER_HEADER)) {
                priorHandover = truncateClean(content.substring(HANDOVER_HEADER.length()).trim(), 500);
                continue;
            }
            String snippet = truncateClean(content.replaceAll("\\s+", " "), 180);
            if (msg.role() == LlmModels.Role.USER) {
                userPoints.add(snippet);
            } else if (msg.role() == LlmModels.Role.ASSISTANT) {
                assistantPoints.add(snippet);
            }
        }

        if (!priorHandover.isEmpty()) {
            sb.append("Prior handover: ").append(priorHandover).append("\n");
        }
        if (!userPoints.isEmpty()) {
            sb.append("User goals & requests:\n");
            int start = Math.max(0, userPoints.size() - 6);
            for (int i = start; i < userPoints.size(); i++) {
                sb.append("- ").append(userPoints.get(i)).append("\n");
            }
        }
        if (!assistantPoints.isEmpty()) {
            sb.append("Key findings & actions:\n");
            int start = Math.max(0, assistantPoints.size() - 6);
            for (int i = start; i < assistantPoints.size(); i++) {
                sb.append("- ").append(assistantPoints.get(i)).append("\n");
            }
        }
        return truncateClean(sb.toString().trim(), MAX_FALLBACK_SUMMARY_CHARS);
    }

    public static CompressionResult compressHistory(
            List<LlmModels.ChatMessage> history,
            LlmModels.LlmConfig config,
            LlmClient optionalClient
    ) {
        if (history == null || history.size() <= KEEP_RECENT_MESSAGES) {
            return new CompressionResult(false, history, 0, history == null ? 0 : history.size(), false, "");
        }

        int splitIdx = history.size() - KEEP_RECENT_MESSAGES;
        List<LlmModels.ChatMessage> older = new ArrayList<LlmModels.ChatMessage>(history.subList(0, splitIdx));
        List<LlmModels.ChatMessage> recent = new ArrayList<LlmModels.ChatMessage>(history.subList(splitIdx, history.size()));

        String summaryText = null;
        boolean usedLlm = false;

        if (optionalClient != null && config != null) {
            boolean hasAuth = !config.providerType().requiresApiKey()
                    || (config.apiKey() != null && !config.apiKey().trim().isEmpty());
            if (hasAuth) {
                try {
                    summaryText = summarizeWithLlm(older, config, optionalClient);
                    if (summaryText != null && !summaryText.trim().isEmpty()) {
                        usedLlm = true;
                    }
                } catch (Exception ignored) {
                    summaryText = null;
                }
            }
        }

        if (summaryText == null || summaryText.trim().isEmpty()) {
            summaryText = buildDeterministicHandoverSummary(older);
        } else {
            summaryText = summaryText.trim();
            if (!summaryText.startsWith(HANDOVER_HEADER)) {
                summaryText = HANDOVER_HEADER + "\n" + summaryText;
            }
        }

        List<LlmModels.ChatMessage> compressed = new ArrayList<LlmModels.ChatMessage>(1 + recent.size());
        compressed.add(LlmModels.ChatMessage.assistant(summaryText));
        compressed.addAll(recent);

        String notice = "Auto-compressed " + older.size() + " older messages into handover summary (kept latest "
                + recent.size() + ").";
        return new CompressionResult(true, compressed, older.size(), recent.size(), usedLlm, notice);
    }

    private static String summarizeWithLlm(
            List<LlmModels.ChatMessage> older,
            LlmModels.LlmConfig config,
            LlmClient client
    ) throws Exception {
        StringBuilder transcript = new StringBuilder();
        for (LlmModels.ChatMessage m : older) {
            if (m == null || m.content() == null || m.content().trim().isEmpty()) continue;
            transcript.append("[").append(m.role().name()).append("] ")
                    .append(m.content().trim()).append("\n\n");
            if (transcript.length() >= MAX_LLM_SUMMARY_INPUT_CHARS) {
                break;
            }
        }
        String clipped = truncateClean(transcript.toString(), MAX_LLM_SUMMARY_INPUT_CHARS);
        List<LlmModels.ChatMessage> reqMsgs = new ArrayList<LlmModels.ChatMessage>(2);
        reqMsgs.add(LlmModels.ChatMessage.system(
                "Compress the following earlier Minecraft 1.12.2 assistant conversation into a concise, structured "
                        + "context handover summary. Start with exactly '" + HANDOVER_HEADER + "' on the first line. "
                        + "Preserve exact item IDs, coordinates, crafting goals, modpack facts, and pending decisions."));
        reqMsgs.add(LlmModels.ChatMessage.user(clipped));

        LlmModels.LlmConfig summaryCfg = new LlmModels.LlmConfig(
                config.providerType(),
                config.baseUrl(),
                config.apiKey(),
                config.model(),
                0.2,
                Math.min(1024, Math.max(256, config.maxTokens())),
                Math.min(25, Math.max(10, config.timeoutSeconds())),
                LlmModels.ThinkingDepth.OFF
        );
        LlmModels.LlmRequest req = new LlmModels.LlmRequest(
                summaryCfg, reqMsgs, Collections.<LlmModels.ToolDefinition>emptyList());
        LlmModels.LlmResponse resp = client.chat(req, null);
        return resp != null ? resp.text() : null;
    }

    public static String formatTokenCount(int tokens) {
        if (tokens < 1000) {
            return String.valueOf(Math.max(0, tokens));
        }
        if (tokens < 1_000_000) {
            if (tokens % 1000 == 0) {
                return (tokens / 1000) + "k";
            }
            return String.format(Locale.ROOT, "%.1fk", tokens / 1000.0);
        }
        if (tokens % 1_000_000 == 0) {
            return (tokens / 1_000_000) + "M";
        }
        return String.format(Locale.ROOT, "%.1fM", tokens / 1_000_000.0);
    }

    private static String truncateClean(String s, int maxLen) {
        if (s == null) return "";
        if (s.length() <= maxLen) return s;
        if (maxLen <= 3) return s.substring(0, Math.max(0, maxLen));
        return s.substring(0, maxLen - 3) + "...";
    }
}
