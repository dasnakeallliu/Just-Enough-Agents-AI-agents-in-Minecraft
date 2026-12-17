package com.justenoughagents.llm;

import java.util.ArrayList;
import java.util.List;

/**
 * Compresses older chat turns into a structured {@code [Context Handover Summary]}
 * while preserving the latest {@link ContextTokenTracker#KEEP_RECENT_MESSAGES} messages verbatim.
 * Uses the active LLM when available, with a fast deterministic extractive fallback.
 */
public final class ChatContextCompressor {
    public static final String HANDOVER_HEADER = "[Context Handover Summary]";
    private static final int MAX_FALLBACK_CHARS = 2400;
    private static final int MAX_LINE_CHARS = 220;

    private ChatContextCompressor() {
    }

    public record CompressionResult(
            boolean compressed,
            List<LlmModels.ChatMessage> messages,
            int compressedCount,
            String method
    ) {
    }

    /**
     * Compresses {@code history} into a single {@code [Context Handover Summary]} message
     * followed by the latest 4 messages verbatim. If history has {@code <= 4} messages, returns unchanged.
     */
    public static CompressionResult compressHistory(
            List<LlmModels.ChatMessage> history,
            LlmModels.LlmConfig config,
            LlmClient client
    ) {
        if (history == null || history.size() <= ContextTokenTracker.KEEP_RECENT_MESSAGES) {
            return new CompressionResult(false, history == null ? List.of() : new ArrayList<>(history), 0, "none");
        }

        int splitIdx = history.size() - ContextTokenTracker.KEEP_RECENT_MESSAGES;
        List<LlmModels.ChatMessage> older = history.subList(0, splitIdx);
        List<LlmModels.ChatMessage> recent = history.subList(splitIdx, history.size());

        String summary = null;
        String method = "extractive";

        if (canUseLlmForSummary(config, client)) {
            summary = trySummarizeWithLlm(older, config, client);
            if (summary != null && !summary.isBlank()) {
                method = "llm";
            }
        }

        if (summary == null || summary.isBlank()) {
            summary = buildExtractiveFallback(older);
            method = "extractive";
        } else {
            summary = ensureHandoverHeader(summary);
        }

        List<LlmModels.ChatMessage> result = new ArrayList<>(ContextTokenTracker.KEEP_RECENT_MESSAGES + 1);
        result.add(LlmModels.ChatMessage.user(summary));
        result.addAll(recent);

        return new CompressionResult(true, result, older.size(), method);
    }

    private static boolean canUseLlmForSummary(LlmModels.LlmConfig config, LlmClient client) {
        if (config == null || client == null || config.providerType() == null) {
            return false;
        }
        if (config.providerType() == LlmProviderType.MCP_AGENT) {
            return false;
        }
        if (config.providerType().requiresApiKey() && (config.apiKey() == null || config.apiKey().isBlank())) {
            return false;
        }
        return true;
    }

    private static String trySummarizeWithLlm(
            List<LlmModels.ChatMessage> older,
            LlmModels.LlmConfig config,
            LlmClient client
    ) {
        try {
            StringBuilder transcript = new StringBuilder();
            for (LlmModels.ChatMessage msg : older) {
                if (msg == null || msg.content() == null || msg.content().isBlank()) continue;
                String roleLabel = switch (msg.role()) {
                    case USER -> "User";
                    case ASSISTANT -> "Assistant";
                    case SYSTEM -> "System";
                    case TOOL -> "Tool";
                };
                String content = msg.content().trim();
                if (content.length() > 1200) {
                    content = content.substring(0, 1200) + "...";
                }
                transcript.append(roleLabel).append(": ").append(content).append("\n\n");
                if (transcript.length() > 24_000) {
                    transcript.append("...(earlier turns truncated for summary)...");
                    break;
                }
            }

            String systemInstruction = """
                    You are compacting a Minecraft AI assistant conversation for context handover.
                    Return a concise structured summary starting with the exact line:
                    [Context Handover Summary]
                    Include short bullet sections for:
                    - Goals & Current Task
                    - Key Decisions & Facts (items, recipes, coordinates, mods)
                    - Open Items / Next Steps
                    Keep it compact and factual. Do not invent facts.
                    """;

            LlmModels.LlmConfig summaryCfg = new LlmModels.LlmConfig(
                    config.providerType(),
                    config.baseUrl(),
                    config.apiKey(),
                    config.model(),
                    0.2,
                    Math.min(Math.max(256, config.maxTokens()), 1024),
                    Math.min(Math.max(10, config.timeoutSeconds()), 25),
                    LlmModels.ThinkingDepth.OFF
            );

            LlmModels.LlmRequest req = new LlmModels.LlmRequest(
                    summaryCfg,
                    List.of(
                            LlmModels.ChatMessage.system(systemInstruction),
                            LlmModels.ChatMessage.user("Summarize these earlier messages for handover:\n\n" + transcript)
                    ),
                    List.of()
            );

            LlmModels.LlmResponse resp = client.chat(req, null);
            if (resp != null && resp.text() != null && !resp.text().isBlank()) {
                return resp.text().trim();
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /**
     * Fast, deterministic extractive fallback when LLM summarization is unavailable or fails.
     */
    public static String buildExtractiveFallback(List<LlmModels.ChatMessage> older) {
        StringBuilder sb = new StringBuilder();
        sb.append(HANDOVER_HEADER).append('\n');
        sb.append("Compressed ").append(older.size()).append(" earlier message(s):");

        for (LlmModels.ChatMessage msg : older) {
            if (msg == null || msg.content() == null || msg.content().isBlank()) {
                continue;
            }
            String roleLabel = msg.role() == LlmModels.Role.USER ? "User" : "Assistant";
            String singleLine = msg.content()
                    .replace(HANDOVER_HEADER, "")
                    .replaceAll("\\s+", " ")
                    .trim();
            if (singleLine.isEmpty()) {
                continue;
            }
            if (singleLine.length() > MAX_LINE_CHARS) {
                singleLine = singleLine.substring(0, MAX_LINE_CHARS - 3) + "...";
            }
            String bullet = "\n- " + roleLabel + ": " + singleLine;
            if (sb.length() + bullet.length() > MAX_FALLBACK_CHARS) {
                sb.append("\n- ...(additional earlier messages omitted)");
                break;
            }
            sb.append(bullet);
        }
        return sb.toString();
    }

    private static String ensureHandoverHeader(String raw) {
        String trimmed = raw.trim();
        if (trimmed.startsWith(HANDOVER_HEADER)) {
            return trimmed;
        }
        return HANDOVER_HEADER + "\n" + trimmed;
    }
}
