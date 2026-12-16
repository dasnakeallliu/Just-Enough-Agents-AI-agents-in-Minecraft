package com.justenoughagents.llm;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.justenoughagents.util.Java8Compat;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * OpenAI-compatible Chat Completions client (Java 8 HttpURLConnection).
 * Supports OpenAI, DeepSeek, Grok (xAI), Kimi, and Custom / Ollama endpoints.
 */
public class OpenAiCompatibleClient implements LlmClient {
    private static final Gson GSON = new Gson();
    private static final JsonParser PARSER = new JsonParser();

    public JsonObject buildRequestBody(LlmModels.LlmRequest request) {
        JsonObject root = new JsonObject();
        root.addProperty("model", request.config().model());
        root.addProperty("temperature", request.config().temperature());
        root.addProperty("max_tokens", request.config().maxTokens());

        LlmModels.ThinkingDepth depth = request.config().thinkingDepth();
        if (depth != null && depth.getOpenAiEffort() != null) {
            String modelLower = request.config().model() != null ? request.config().model().toLowerCase(Locale.ROOT) : "";
            boolean supportsEffort = request.config().providerType() == LlmProviderType.OPENAI
                    || request.config().providerType() == LlmProviderType.GROK
                    || modelLower.contains("o1") || modelLower.contains("o3") || modelLower.contains("o4")
                    || modelLower.contains("gpt-5") || modelLower.contains("grok") || modelLower.contains("thinking");
            if (supportsEffort) {
                root.addProperty("reasoning_effort", depth.getOpenAiEffort());
            }
        }

        JsonArray messages = new JsonArray();
        for (LlmModels.ChatMessage msg : request.messages()) {
            JsonObject m = new JsonObject();
            switch (msg.role()) {
                case SYSTEM:
                    m.addProperty("role", "system");
                    m.addProperty("content", msg.content());
                    break;
                case USER:
                    m.addProperty("role", "user");
                    m.addProperty("content", msg.content());
                    break;
                case ASSISTANT:
                    m.addProperty("role", "assistant");
                    if (msg.content() != null && !msg.content().isEmpty()) {
                        m.addProperty("content", msg.content());
                    }
                    if (msg.toolCalls() != null && !msg.toolCalls().isEmpty()) {
                        JsonArray tcArr = new JsonArray();
                        for (LlmModels.ToolCall tc : msg.toolCalls()) {
                            JsonObject tcObj = new JsonObject();
                            tcObj.addProperty("id", tc.id());
                            tcObj.addProperty("type", "function");
                            JsonObject fn = new JsonObject();
                            fn.addProperty("name", tc.name());
                            fn.addProperty("arguments", tc.arguments() == null ? "{}" : GSON.toJson(tc.arguments()));
                            tcObj.add("function", fn);
                            tcArr.add(tcObj);
                        }
                        m.add("tool_calls", tcArr);
                    }
                    break;
                case TOOL:
                    m.addProperty("role", "tool");
                    m.addProperty("tool_call_id", msg.toolCallId() != null ? msg.toolCallId() : "call_0");
                    if (msg.toolName() != null) {
                        m.addProperty("name", msg.toolName());
                    }
                    m.addProperty("content", msg.content());
                    break;
            }
            messages.add(m);
        }
        root.add("messages", messages);

        if (request.tools() != null && !request.tools().isEmpty()) {
            JsonArray toolsArr = new JsonArray();
            for (LlmModels.ToolDefinition tool : request.tools()) {
                JsonObject tObj = new JsonObject();
                tObj.addProperty("type", "function");
                JsonObject fn = new JsonObject();
                fn.addProperty("name", tool.name());
                fn.addProperty("description", tool.description());
                fn.add("parameters", tool.toJsonSchema());
                tObj.add("function", fn);
                toolsArr.add(tObj);
            }
            root.add("tools", toolsArr);
            root.addProperty("tool_choice", "auto");
        }
        return root;
    }

    public LlmModels.LlmResponse parseResponseBody(String jsonBody) throws IOException {
        JsonObject root = PARSER.parse(jsonBody).getAsJsonObject();
        if (root.has("error") && !root.get("error").isJsonNull()) {
            JsonElement err = root.get("error");
            String errMsg = err.isJsonObject() && err.getAsJsonObject().has("message")
                    ? err.getAsJsonObject().get("message").getAsString()
                    : err.toString();
            throw new IOException("LLM API error: " + errMsg);
        }
        JsonArray choices = root.getAsJsonArray("choices");
        if (choices == null || choices.size() == 0) {
            throw new IOException("Empty choices array from OpenAI-compatible API");
        }
        JsonObject first = choices.get(0).getAsJsonObject();
        String finishReason = first.has("finish_reason") && !first.get("finish_reason").isJsonNull()
                ? first.get("finish_reason").getAsString() : "stop";
        JsonObject message = first.getAsJsonObject("message");
        String text = "";
        if (message.has("content") && !message.get("content").isJsonNull()) {
            text = message.get("content").getAsString();
        }
        List<LlmModels.ToolCall> toolCalls = new ArrayList<LlmModels.ToolCall>();
        if (message.has("tool_calls") && message.get("tool_calls").isJsonArray()) {
            for (JsonElement el : message.getAsJsonArray("tool_calls")) {
                JsonObject tc = el.getAsJsonObject();
                String id = tc.has("id") ? tc.get("id").getAsString() : "call_" + toolCalls.size();
                JsonObject fn = tc.getAsJsonObject("function");
                String name = fn.get("name").getAsString();
                JsonObject args = new JsonObject();
                if (fn.has("arguments") && !fn.get("arguments").isJsonNull()) {
                    String rawArgs = fn.get("arguments").getAsString();
                    try {
                        JsonElement parsed = PARSER.parse(rawArgs);
                        if (parsed.isJsonObject()) {
                            args = parsed.getAsJsonObject();
                        }
                    } catch (Exception ignored) {
                    }
                }
                toolCalls.add(new LlmModels.ToolCall(id, name, args));
            }
        }
        return new LlmModels.LlmResponse(text, toolCalls, finishReason, Collections.<String, Object>emptyMap());
    }

    @Override
    public LlmModels.LlmResponse chat(LlmModels.LlmRequest request, Consumer<String> onTextDelta) throws IOException {
        String base = request.config().baseUrl();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        String endpoint = base.endsWith("/chat/completions") ? base : base + "/chat/completions";
        Map<String, String> headers = new HashMap<String, String>();
        if (!Java8Compat.isBlank(request.config().apiKey())) {
            headers.put("Authorization", "Bearer " + request.config().apiKey().trim());
        }
        Java8Compat.HttpResult resp = Java8Compat.httpPostJson(
                endpoint, headers, GSON.toJson(buildRequestBody(request)), request.config().timeoutSeconds());
        if (resp.statusCode < 200 || resp.statusCode >= 300) {
            throw new IOException("HTTP " + resp.statusCode + " from " + request.config().providerType().getDisplayName() + ": " + resp.body);
        }
        LlmModels.LlmResponse parsed = parseResponseBody(resp.body);
        if (onTextDelta != null && !Java8Compat.isBlank(parsed.text())) {
            onTextDelta.accept(parsed.text());
        }
        return parsed;
    }
}
