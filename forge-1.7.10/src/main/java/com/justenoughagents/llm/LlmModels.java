package com.justenoughagents.llm;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Immutable data structures for multi-provider LLM requests, responses, and tool calls (pure Java 8).
 */
public final class LlmModels {
    private LlmModels() {
    }

    public enum Role {
        SYSTEM, USER, ASSISTANT, TOOL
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

        public String getShortLabel() { return shortLabel; }
        public String getLangKey() { return langKey; }
        public String getOpenAiEffort() { return openAiEffort; }
        public int getGeminiBudget() { return geminiBudget; }
        public int getAnthropicBudget() { return anthropicBudget; }

        public ThinkingDepth next() {
            ThinkingDepth[] vals = values();
            return vals[(ordinal() + 1) % vals.length];
        }
    }

    public static final class ToolCall {
        private final String id;
        private final String name;
        private final JsonObject arguments;
        private final String thoughtSignature;

        public ToolCall(String id, String name, JsonObject arguments) {
            this(id, name, arguments, null);
        }

        public ToolCall(String id, String name, JsonObject arguments, String thoughtSignature) {
            this.id = id;
            this.name = name;
            this.arguments = arguments;
            this.thoughtSignature = thoughtSignature;
        }

        public String id() { return id; }
        public String name() { return name; }
        public JsonObject arguments() { return arguments; }
        public String thoughtSignature() { return thoughtSignature; }
    }

    public static final class ChatMessage {
        private final Role role;
        private final String content;
        private final List<ToolCall> toolCalls;
        private final String toolCallId;
        private final String toolName;
        private final String thinking;

        public ChatMessage(Role role, String content, List<ToolCall> toolCalls, String toolCallId, String toolName) {
            this(role, content, toolCalls, toolCallId, toolName, null);
        }

        public ChatMessage(Role role, String content, List<ToolCall> toolCalls, String toolCallId, String toolName, String thinking) {
            this.role = role;
            this.content = content;
            this.toolCalls = toolCalls == null ? Collections.<ToolCall>emptyList() : Collections.unmodifiableList(new ArrayList<ToolCall>(toolCalls));
            this.toolCallId = toolCallId;
            this.toolName = toolName;
            this.thinking = thinking == null ? "" : thinking;
        }

        public Role role() { return role; }
        public String content() { return content; }
        public List<ToolCall> toolCalls() { return toolCalls; }
        public String toolCallId() { return toolCallId; }
        public String toolName() { return toolName; }
        public String thinking() { return thinking; }
        public boolean hasThinking() { return thinking != null && !thinking.trim().isEmpty(); }

        public static ChatMessage system(String content) {
            return new ChatMessage(Role.SYSTEM, content, null, null, null, null);
        }

        public static ChatMessage user(String content) {
            return new ChatMessage(Role.USER, content, null, null, null, null);
        }

        public static ChatMessage assistant(String content) {
            return new ChatMessage(Role.ASSISTANT, content, null, null, null, null);
        }

        public static ChatMessage assistant(String content, String thinking) {
            return new ChatMessage(Role.ASSISTANT, content, null, null, null, thinking);
        }

        public static ChatMessage assistantWithTools(String content, List<ToolCall> calls) {
            return new ChatMessage(Role.ASSISTANT, content == null ? "" : content, calls, null, null, null);
        }

        public static ChatMessage toolResult(String toolCallId, String toolName, String content) {
            return new ChatMessage(Role.TOOL, content == null ? "" : content, null, toolCallId, toolName, null);
        }
    }

    public static final class ToolParameter {
        private final String name;
        private final String type;
        private final String description;
        private final boolean required;

        public ToolParameter(String name, String type, String description, boolean required) {
            this.name = name;
            this.type = type;
            this.description = description;
            this.required = required;
        }

        public String name() { return name; }
        public String type() { return type; }
        public String description() { return description; }
        public boolean required() { return required; }
    }

    public static final class ToolDefinition {
        private final String name;
        private final String description;
        private final List<ToolParameter> parameters;

        public ToolDefinition(String name, String description, List<ToolParameter> parameters) {
            this.name = name;
            this.description = description;
            this.parameters = parameters == null ? Collections.<ToolParameter>emptyList() : Collections.unmodifiableList(new ArrayList<ToolParameter>(parameters));
        }

        public String name() { return name; }
        public String description() { return description; }
        public List<ToolParameter> parameters() { return parameters; }

        public JsonObject toJsonSchema() {
            JsonObject schema = new JsonObject();
            schema.addProperty("type", "object");
            JsonObject props = new JsonObject();
            JsonArray requiredArr = new JsonArray();
            for (ToolParameter p : parameters) {
                JsonObject prop = new JsonObject();
                prop.addProperty("type", p.type());
                prop.addProperty("description", p.description());
                props.add(p.name(), prop);
                if (p.required()) {
                    requiredArr.add(new com.google.gson.JsonPrimitive(p.name()));
                }
            }
            schema.add("properties", props);
            if (requiredArr.size() > 0) {
                schema.add("required", requiredArr);
            }
            return schema;
        }
    }

    public static final class LlmConfig {
        private final LlmProviderType providerType;
        private final String baseUrl;
        private final String apiKey;
        private final String model;
        private final double temperature;
        private final int maxTokens;
        private final int timeoutSeconds;
        private final ThinkingDepth thinkingDepth;

        public LlmConfig(LlmProviderType providerType, String baseUrl, String apiKey, String model,
                         double temperature, int maxTokens, int timeoutSeconds) {
            this(providerType, baseUrl, apiKey, model, temperature, maxTokens, timeoutSeconds, ThinkingDepth.MEDIUM);
        }

        public LlmConfig(LlmProviderType providerType, String baseUrl, String apiKey, String model,
                         double temperature, int maxTokens, int timeoutSeconds, ThinkingDepth thinkingDepth) {
            this.providerType = providerType;
            this.baseUrl = baseUrl;
            this.apiKey = apiKey;
            this.model = model;
            this.temperature = temperature;
            this.maxTokens = maxTokens;
            this.timeoutSeconds = timeoutSeconds;
            this.thinkingDepth = thinkingDepth == null ? ThinkingDepth.MEDIUM : thinkingDepth;
        }

        public LlmProviderType providerType() { return providerType; }
        public String baseUrl() { return baseUrl; }
        public String apiKey() { return apiKey; }
        public String model() { return model; }
        public double temperature() { return temperature; }
        public int maxTokens() { return maxTokens; }
        public int timeoutSeconds() { return timeoutSeconds; }
        public ThinkingDepth thinkingDepth() { return thinkingDepth; }
    }

    public static final class LlmRequest {
        private final LlmConfig config;
        private final List<ChatMessage> messages;
        private final List<ToolDefinition> tools;

        public LlmRequest(LlmConfig config, List<ChatMessage> messages, List<ToolDefinition> tools) {
            this.config = config;
            this.messages = messages == null ? Collections.<ChatMessage>emptyList() : messages;
            this.tools = tools == null ? Collections.<ToolDefinition>emptyList() : tools;
        }

        public LlmConfig config() { return config; }
        public List<ChatMessage> messages() { return messages; }
        public List<ToolDefinition> tools() { return tools; }
    }

    public static final class LlmResponse {
        private final String text;
        private final List<ToolCall> toolCalls;
        private final String finishReason;
        private final Map<String, Object> metadata;
        private final String thinking;

        public LlmResponse(String text, List<ToolCall> toolCalls, String finishReason, Map<String, Object> metadata) {
            this(text, toolCalls, finishReason, metadata, null);
        }

        public LlmResponse(String text, List<ToolCall> toolCalls, String finishReason, Map<String, Object> metadata, String thinking) {
            this.text = text == null ? "" : text;
            this.toolCalls = toolCalls == null ? Collections.<ToolCall>emptyList() : toolCalls;
            this.finishReason = finishReason;
            this.metadata = metadata == null ? Collections.<String, Object>emptyMap() : metadata;
            this.thinking = thinking == null ? "" : thinking;
        }

        public String text() { return text; }
        public List<ToolCall> toolCalls() { return toolCalls; }
        public String finishReason() { return finishReason; }
        public Map<String, Object> metadata() { return metadata; }
        public String thinking() { return thinking; }
        public boolean hasThinking() { return thinking != null && !thinking.trim().isEmpty(); }
        public boolean hasToolCalls() { return toolCalls != null && !toolCalls.isEmpty(); }

        public int promptTokens() {
            return readIntMeta("prompt_tokens", "promptTokenCount", "input_tokens");
        }

        public int completionTokens() {
            return readIntMeta("completion_tokens", "candidatesTokenCount", "output_tokens");
        }

        private int readIntMeta(String... keys) {
            if (metadata == null || metadata.isEmpty()) return -1;
            for (String k : keys) {
                Object v = metadata.get(k);
                if (v instanceof Number) {
                    int n = ((Number) v).intValue();
                    if (n > 0) return n;
                }
            }
            return -1;
        }
    }
}
