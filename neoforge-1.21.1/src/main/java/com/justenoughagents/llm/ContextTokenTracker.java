package com.justenoughagents.llm;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Tracks chat context window limits, token usage (real API prompt tokens or chars/4 estimate),
 * UI color coding, and automatic context handover compression when usage reaches 80%.
 */
public final class ContextTokenTracker {
    public static final int DEFAULT_FALLBACK_CONTEXT_TOKENS = 128_000;
    public static final double AUTO_COMPRESS_THRESHOLD = 0.80;
    public static final int KEEP_RECENT_MESSAGES = 4;
    public static final String HANDOVER_HEADER = "[Context Handover Summary]";

    public static final int COLOR_GREEN = 0xFF34D399;
    public static final int COLOR_AMBER = 0xFFFBBF24;
    public static final int COLOR_RED = 0xFFF87171;

    private static final int MAX_SUMMARY_INPUT_CHARS = 24_000;
    private static final int MAX_EXTRACTIVE_SUMMARY_CHARS = 1_800;

    private ContextTokenTracker() {
    }

    public record HandoverResult(
            boolean compressed,
            List<LlmModels.ChatMessage> messages,
            int compressedMessageCount,
            boolean usedLlmSummary,
            String notice
    ) {
    }

    /**
     * Returns the context window limit for the given provider and model ID.
     * - Gemini 4 / DeepSeek Flash / Grok 4.3 / Kimi K3.1 = 1,000,000
     * - Grok 4.7 = 500,000
     * - GPT-6 = 256,000
     * - Claude 5.5 = 200,000
     * - Ollama / local Custom OpenAI = 32,768
     * - Fallback = 128,000
     */
    public static int maxContextTokens(LlmProviderType providerType, String model) {
        String m = model == null ? "" : model.trim().toLowerCase(Locale.ROOT);

        if (m.contains("gemini-4") || m.contains("gemini 4")
                || m.contains("deepseek-flash") || m.contains("deepseek-v4.1-flash")
                || m.contains("grok-4.3") || m.contains("grok 4.3")
                || m.contains("k3.1") || m.contains("kimi-k3.1")) {
            return 1_000_000;
        }
        if (m.contains("grok-4.7") || m.contains("grok 4.7")) {
            return 500_000;
        }
        if (m.contains("gpt-6") || m.contains("gpt 6")) {
            return 256_000;
        }
        if (m.contains("claude") && (m.contains("5-5") || m.contains("5.5"))) {
            return 200_000;
        }
        if (m.contains("ollama") || providerType == LlmProviderType.CUSTOM_OPENAI) {
            return 32_768;
        }
        return DEFAULT_FALLBACK_CONTEXT_TOKENS;
    }

    /**
     * Estimates token count using the chars/4 heuristic (minimum 1 for non-empty text).
     */
    public static int estimateTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return (text.length() + 3) / 4;
    }

    public static int estimateMessageTokens(LlmModels.ChatMessage message) {
        if (message == null) {
            return 0;
        }
        int total = estimateTokens(message.content());
        if (message.toolCalls() != null) {
            for (LlmModels.ToolCall tc : message.toolCalls()) {
                if (tc == null) continue;
                total += estimateTokens(tc.name());
                if (tc.arguments() != null) {
                    total += estimateTokens(tc.arguments().toString());
                }
            }
        }
        return total;
    }

    public static int estimateMessagesTokens(List<LlmModels.ChatMessage> messages) {
        if (messages == null || messages.isEmpty()) {
            return 0;
        }
        int total = 0;
        for (LlmModels.ChatMessage msg : messages) {
            total += estimateMessageTokens(msg);
        }
        return total;
    }

    /**
     * Estimates total prompt tokens across the system prompt and active chat history using chars/4.
     */
    public static int estimateHistoryTokens(String systemPrompt, List<LlmModels.ChatMessage> history) {
        return estimateTokens(systemPrompt) + estimateMessagesTokens(history);
    }

    /**
     * Extracts real API prompt/input token count from an {@link LlmModels.LlmResponse}'s metadata
     * (`prompt_tokens`, `promptTokenCount`, or `input_tokens`). Returns -1 if unavailable.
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
        for (String key : List.of("prompt_tokens", "promptTokenCount", "input_tokens")) {
            Object raw = metadata.get(key);
            int parsed = parsePositiveInt(raw);
            if (parsed > 0) {
                return parsed;
            }
        }
        return -1;
    }

    private static int parsePositiveInt(Object raw) {
        if (raw instanceof Number n) {
            int val = n.intValue();
            return val > 0 ? val : -1;
        }
        if (raw instanceof String s && !s.isBlank()) {
            try {
                int val = Integer.parseInt(s.trim());
                return val > 0 ? val : -1;
            } catch (NumberFormatException ignored) {
            }
        }
        return -1;
    }

    /**
     * Resolves used context tokens: prefers real API reported prompt tokens when valid (> 0),
     * falling back to chars/4 across system prompt + active chat history.
     */
    public static int resolveUsedTokens(
            int reportedPromptTokens,
            String systemPrompt,
            List<LlmModels.ChatMessage> history
    ) {
        if (reportedPromptTokens > 0) {
            return reportedPromptTokens;
        }
        return estimateHistoryTokens(systemPrompt, history);
    }

    /**
     * Resolves used context tokens when we know how many messages were present at the time
     * {@code reportedPromptTokens} was captured, adding chars/4 for any newer messages appended since.
     */
    public static int resolveSessionUsedTokens(
            int reportedPromptTokens,
            int reportedMessageCount,
            String systemPrompt,
            List<LlmModels.ChatMessage> history
    ) {
        if (history == null) {
            return estimateTokens(systemPrompt);
        }
        if (reportedPromptTokens > 0 && reportedMessageCount >= 0 && reportedMessageCount <= history.size()) {
            if (reportedMessageCount == history.size()) {
                return reportedPromptTokens;
            }
            return reportedPromptTokens + estimateMessagesTokens(history.subList(reportedMessageCount, history.size()));
        }
        return estimateHistoryTokens(systemPrompt, history);
    }

    public static double usageRatio(int usedTokens, int maxContextTokens) {
        if (maxContextTokens <= 0) {
            return 0.0;
        }
        return (double) Math.max(0, usedTokens) / (double) maxContextTokens;
    }

    /**
     * Color-coded indicator:
     * - green: < 65%
     * - amber: 65% to < 85% (65-84%)
     * - red: >= 85%
     */
    public static int usageColorArgb(int usedTokens, int maxContextTokens) {
        double pct = usageRatio(usedTokens, maxContextTokens) * 100.0;
        if (pct >= 85.0) {
            return COLOR_RED;
        }
        if (pct >= 65.0) {
            return COLOR_AMBER;
        }
        return COLOR_GREEN;
    }

    public static String formatCompactCount(int tokens) {
        int safe = Math.max(0, tokens);
        if (safe >= 1_000_000) {
            if (safe % 1_000_000 == 0) {
                return (safe / 1_000_000) + "M";
            }
            return String.format(Locale.ROOT, "%.1fM", safe / 1_000_000.0);
        }
        if (safe >= 1_000) {
            if (safe >= 100_000 && safe % 1_000 == 0) {
                return (safe / 1_000) + "k";
            }
            double k = safe / 1_000.0;
            if (Math.abs(k - Math.rint(k)) < 0.05) {
                return ((int) Math.rint(k)) + "k";
            }
            return String.format(Locale.ROOT, "%.1fk", k);
        }
        return Integer.toString(safe);
    }

    public static String formatTokenIndicator(int usedTokens, int maxContextTokens) {
        return "Tokens: " + formatCompactCount(usedTokens) + " / " + formatCompactCount(maxContextTokens);
    }

    public static boolean shouldAutoCompress(
            boolean autoCompressEnabled,
            int usedTokens,
            int maxContextTokens,
            int historySize
    ) {
        if (!autoCompressEnabled || maxContextTokens <= 0 || historySize <= KEEP_RECENT_MESSAGES) {
            return false;
        }
        return usageRatio(usedTokens, maxContextTokens) >= AUTO_COMPRESS_THRESHOLD;
    }

    /**
     * Automatically compresses older messages into a structured {@code [Context Handover Summary]}
     * when {@code autoCompressEnabled} is true and used tokens >= 80% of {@code maxContextTokens},
     * keeping the latest 4 messages verbatim.
     *
     * @param llmSummarizer optional LLM summarization function taking a prompt and returning summary text;
     *                      if null, blank, or throwing, falls back to fast deterministic extractive summary.
     */
    public static HandoverResult compressHistoryIfNeeded(
            List<LlmModels.ChatMessage> history,
            String systemPrompt,
            int reportedPromptTokens,
            int maxContextTokens,
            boolean autoCompressEnabled,
            Function<String, String> llmSummarizer
    ) {
        List<LlmModels.ChatMessage> safeHistory = history == null ? List.of() : List.copyOf(history);
        int usedTokens = resolveUsedTokens(reportedPromptTokens, systemPrompt, safeHistory);
        if (!shouldAutoCompress(autoCompressEnabled, usedTokens, maxContextTokens, safeHistory.size())) {
            return new HandoverResult(false, safeHistory, 0, false, "");
        }

        int splitIndex = safeHistory.size() - KEEP_RECENT_MESSAGES;
        List<LlmModels.ChatMessage> older = safeHistory.subList(0, splitIndex);
        List<LlmModels.ChatMessage> recent = safeHistory.subList(splitIndex, safeHistory.size());

        String summary = null;
        boolean usedLlm = false;
        if (llmSummarizer != null) {
            try {
                String prompt = buildSummarizationPrompt(older);
                String candidate = llmSummarizer.apply(prompt);
                if (candidate != null && !candidate.isBlank()) {
                    String trimmed = candidate.trim();
                    summary = trimmed.startsWith(HANDOVER_HEADER)
                            ? trimmed
                            : HANDOVER_HEADER + "\n" + trimmed;
                    usedLlm = true;
                }
            } catch (Exception ignored) {
                summary = null;
            }
        }

        if (summary == null || summary.isBlank()) {
            summary = buildExtractiveHandoverSummary(older);
            usedLlm = false;
        }

        List<LlmModels.ChatMessage> compacted = new ArrayList<>(1 + recent.size());
        compacted.add(LlmModels.ChatMessage.user(summary));
        compacted.addAll(recent);

        String notice = "Auto-compressed " + older.size() + " older message(s) into handover summary (kept latest "
                + KEEP_RECENT_MESSAGES + ").";
        return new HandoverResult(true, compacted, older.size(), usedLlm, notice);
    }

    public static String buildSummarizationPrompt(List<LlmModels.ChatMessage> olderMessages) {
        StringBuilder sb = new StringBuilder();
        sb.append("Create a concise, structured context handover summary of this earlier Minecraft JEA conversation.\n");
        sb.append("Start with the exact header: ").append(HANDOVER_HEADER).append("\n");
        sb.append("Include brief sections for: Goals, Key Facts/Items/Coordinates, Decisions & Actions Taken, and Open Next Steps.\n");
        sb.append("Keep exact Minecraft item IDs, coordinates, and constraints. Stay under 350 words.\n\n");
        sb.append("Earlier transcript:\n");

        int remaining = MAX_SUMMARY_INPUT_CHARS;
        for (LlmModels.ChatMessage msg : olderMessages) {
            if (msg == null) continue;
            String role = msg.role() == LlmModels.Role.USER ? "User" : "Assistant";
            String content = msg.content() == null ? "" : msg.content().trim();
            if (content.isEmpty()) continue;
            String entry = role + ": " + content + "\n";
            if (entry.length() > remaining) {
                if (remaining > 32) {
                    sb.append(entry, 0, remaining - 3).append("...\n");
                }
                break;
            }
            sb.append(entry);
            remaining -= entry.length();
        }
        return sb.toString();
    }

    /**
     * Fast deterministic extractive fallback summary when LLM summarization is unavailable or fails.
     */
    public static String buildExtractiveHandoverSummary(List<LlmModels.ChatMessage> olderMessages) {
        List<String> userPoints = new ArrayList<>();
        List<String> assistantPoints = new ArrayList<>();
        int userCount = 0;
        int assistantCount = 0;

        if (olderMessages != null) {
            for (LlmModels.ChatMessage msg : olderMessages) {
                if (msg == null || msg.content() == null || msg.content().isBlank()) continue;
                String snippet = compactSnippet(msg.content(), 150);
                if (msg.role() == LlmModels.Role.USER) {
                    userCount++;
                    if (userPoints.size() < 6) {
                        userPoints.add("- " + snippet);
                    }
                } else {
                    assistantCount++;
                    if (assistantPoints.size() < 6) {
                        assistantPoints.add("- " + snippet);
                    }
                }
            }
        }

        int total = olderMessages == null ? 0 : olderMessages.size();
        StringBuilder sb = new StringBuilder();
        sb.append(HANDOVER_HEADER).append("\n");
        sb.append("Compressed ").append(total).append(" earlier message(s) (")
                .append(userCount).append(" user, ").append(assistantCount).append(" assistant).\n");

        if (!userPoints.isEmpty()) {
            sb.append("Goals & Requests:\n");
            for (String p : userPoints) {
                sb.append(p).append("\n");
            }
        }
        if (!assistantPoints.isEmpty()) {
            sb.append("Key Findings & Decisions:\n");
            for (String p : assistantPoints) {
                sb.append(p).append("\n");
            }
        }

        String out = sb.toString().trim();
        if (out.length() > MAX_EXTRACTIVE_SUMMARY_CHARS) {
            return out.substring(0, MAX_EXTRACTIVE_SUMMARY_CHARS - 3) + "...";
        }
        return out;
    }

    private static String compactSnippet(String raw, int maxLen) {
        String single = raw.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
        if (single.length() <= maxLen) {
            return single;
        }
        return single.substring(0, Math.max(1, maxLen - 3)) + "...";
    }
}
