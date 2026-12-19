package com.justenoughagents.llm;

import com.google.gson.JsonObject;

import java.util.List;
import java.util.Map;

/**
 * Immutable data structures for multi-provider LLM requests, responses, and tool calls.
 */
public final class LlmModels {
    private LlmModels() {
    }

    public enum Role {
        SYSTEM,
        USER,
        ASSISTANT,
        TOOL
    }

    public record ToolCall(
            String id,
            String name,
            JsonObject arguments,
            String thoughtSignature
    ) {
        public ToolCall(String id, String name, JsonObject arguments) {
            this(id, name, arguments, null);
        }
    }

    public record ChatMessage(
            Role role,
            String content,
            List<ToolCall> toolCalls,
            String toolCallId,
            String toolName,
            String thinking
    ) {
        public ChatMessage(Role role, String content, List<ToolCall> toolCalls, String toolCallId, String toolName) {
            this(role, content, toolCalls, toolCallId, toolName, null);
        }

        public static ChatMessage system(String content) {
            return new ChatMessage(Role.SYSTEM, content, List.of(), null, null, null);
        }

        public static ChatMessage user(String content) {
            return new ChatMessage(Role.USER, content, List.of(), null, null, null);
        }

        public static ChatMessage assistant(String content) {
            return new ChatMessage(Role.ASSISTANT, content, List.of(), null, null, null);
        }

        public static ChatMessage assistant(String content, String thinking) {
            return new ChatMessage(Role.ASSISTANT, content, List.of(), null, null,
                    (thinking == null || thinking.isBlank()) ? null : thinking);
        }

        public static ChatMessage assistantWithTools(String content, List<ToolCall> calls) {
            return new ChatMessage(Role.ASSISTANT, content == null ? "" : content, calls == null ? List.of() : List.copyOf(calls), null, null, null);
        }

        public static ChatMessage assistantWithTools(String content, List<ToolCall> calls, String thinking) {
            return new ChatMessage(Role.ASSISTANT, content == null ? "" : content, calls == null ? List.of() : List.copyOf(calls), null, null,
                    (thinking == null || thinking.isBlank()) ? null : thinking);
        }

        public static ChatMessage toolResult(String toolCallId, String toolName, String content) {
            return new ChatMessage(Role.TOOL, content == null ? "" : content, List.of(), toolCallId, toolName, null);
        }
    }

    public record ToolParameter(
            String name,
            String type,
            String description,
            boolean required
    ) {
    }

    public record ToolDefinition(
            String name,
            String description,
            List<ToolParameter> parameters
    ) {
        public JsonObject toJsonSchema() {
            JsonObject schema = new JsonObject();
            schema.addProperty("type", "object");
            JsonObject props = new JsonObject();
            com.google.gson.JsonArray requiredArr = new com.google.gson.JsonArray();
            for (ToolParameter p : parameters) {
                JsonObject prop = new JsonObject();
                prop.addProperty("type", p.type());
                prop.addProperty("description", p.description());
                props.add(p.name(), prop);
                if (p.required()) {
                    requiredArr.add(p.name());
                }
            }
            schema.add("properties", props);
            if (!requiredArr.isEmpty()) {
                schema.add("required", requiredArr);
            }
            return schema;
        }
    }

    public enum ThinkingDepth {
        OFF("Off", "jea.thinking.off", null, 0, 0),
        LOW("Low", "jea.thinking.low", "low", 1024, 1024),
        MEDIUM("Med", "jea.thinking.medium", "medium", 8192, 4096),
        HIGH("High", "jea.thinking.high", "high", 24576, 10240);

        private final String shortLabel;
        private final String langKey;
        private final String openAiEffort;
        private final int geminiBudget;
        private final int anthropicBudget;

        ThinkingDepth(String shortLabel, String langKey, String openAiEffort, int geminiBudget, int anthropicBudget) {
            this.shortLabel = shortLabel;
            this.langKey = langKey;
            this.openAiEffort = openAiEffort;
            this.geminiBudget = geminiBudget;
            this.anthropicBudget = anthropicBudget;
        }

        public String getShortLabel() {
            return shortLabel;
        }

        public String getLangKey() {
            return langKey;
        }

        public String getOpenAiEffort() {
            return openAiEffort;
        }

        public int getGeminiBudget() {
            return geminiBudget;
        }

        public int getAnthropicBudget() {
            return anthropicBudget;
        }

        public ThinkingDepth next() {
            ThinkingDepth[] vals = values();
            return vals[(ordinal() + 1) % vals.length];
        }
    }

    public record LlmConfig(
            LlmProviderType providerType,
            String baseUrl,
            String apiKey,
            String model,
            double temperature,
            int maxTokens,
            int timeoutSeconds,
            ThinkingDepth thinkingDepth
    ) {
        public LlmConfig(
                LlmProviderType providerType,
                String baseUrl,
                String apiKey,
                String model,
                double temperature,
                int maxTokens,
                int timeoutSeconds
        ) {
            this(providerType, baseUrl, apiKey, model, temperature, maxTokens, timeoutSeconds, ThinkingDepth.MEDIUM);
        }
    }

    public record LlmRequest(
            LlmConfig config,
            List<ChatMessage> messages,
            List<ToolDefinition> tools
    ) {
    }

    public record LlmResponse(
            String text,
            List<ToolCall> toolCalls,
            String finishReason,
            Map<String, Object> metadata,
            String thinking
    ) {
        public LlmResponse(String text, List<ToolCall> toolCalls, String finishReason, Map<String, Object> metadata) {
            this(text, toolCalls, finishReason, metadata, "");
        }

        public boolean hasToolCalls() {
            return toolCalls != null && !toolCalls.isEmpty();
        }

        public boolean hasThinking() {
            return thinking != null && !thinking.isBlank();
        }

        public int promptTokens() {
            if (metadata == null || metadata.isEmpty()) {
                return -1;
            }
            for (String key : List.of("prompt_tokens", "promptTokenCount", "input_tokens")) {
                Object val = metadata.get(key);
                if (val instanceof Number num) {
                    int n = num.intValue();
                    if (n > 0) {
                        return n;
                    }
                }
            }
            return -1;
        }

        public int completionTokens() {
            if (metadata == null || metadata.isEmpty()) {
                return -1;
            }
            for (String key : List.of("completion_tokens", "candidatesTokenCount", "output_tokens")) {
                Object val = metadata.get(key);
                if (val instanceof Number num) {
                    int n = num.intValue();
                    if (n > 0) {
                        return n;
                    }
                }
            }
            return -1;
        }
    }
}
