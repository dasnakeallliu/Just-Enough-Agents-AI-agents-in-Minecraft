package com.justenoughagents.llm;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * OpenAI-compatible client (OpenAI, DeepSeek, Grok, Kimi, Ollama/Custom) in pure Java 8.
 */
public class OpenAiCompatibleClient implements LlmClient {
    private static final Gson GSON = new Gson();

    public JsonObject buildRequestBody(LlmModels.LlmRequest request) {
        JsonObject root = new JsonObject();
        LlmModels.LlmConfig cfg = request.config();
        root.addProperty("model", cfg.model());
        root.addProperty("temperature", cfg.temperature());
        root.addProperty("max_tokens", cfg.maxTokens());

        LlmModels.ThinkingDepth depth = cfg.thinkingDepth();
        if (depth != null && depth.getOpenAiEffort() != null) {
            String modelLower = cfg.model() != null ? cfg.model().toLowerCase() : "";
            boolean supportsEffort = cfg.providerType() == LlmProviderType.OPENAI
                    || cfg.providerType() == LlmProviderType.GROK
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
        JsonObject root = new JsonParser().parse(jsonBody).getAsJsonObject();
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
        String thinking = "";
        if (message.has("reasoning_content") && !message.get("reasoning_content").isJsonNull()) {
            thinking = message.get("reasoning_content").getAsString();
        } else if (message.has("reasoning") && !message.get("reasoning").isJsonNull()) {
            thinking = message.get("reasoning").getAsString();
        } else if (text != null && text.contains("<think>") && text.contains("</think>")) {
            int start = text.indexOf("<think>");
            int end = text.indexOf("</think>", start + 7);
            if (end > start) {
                thinking = text.substring(start + 7, end).trim();
                text = (text.substring(0, start) + text.substring(end + 8)).trim();
            }
        }
        List<LlmModels.ToolCall> toolCalls = new ArrayList<LlmModels.ToolCall>();
        if (message.has("tool_calls") && message.get("tool_calls").isJsonArray()) {
            JsonArray arr = message.getAsJsonArray("tool_calls");
            for (int i = 0; i < arr.size(); i++) {
                JsonObject tcObj = arr.get(i).getAsJsonObject();
                String id = tcObj.has("id") ? tcObj.get("id").getAsString() : "call_" + i;
                JsonObject fn = tcObj.getAsJsonObject("function");
                String name = fn.get("name").getAsString();
                JsonObject argsObj = new JsonObject();
                if (fn.has("arguments") && !fn.get("arguments").isJsonNull()) {
                    String rawArgs = fn.get("arguments").getAsString();
                    try {
                        JsonElement parsed = new JsonParser().parse(rawArgs);
                        if (parsed.isJsonObject()) {
                            argsObj = parsed.getAsJsonObject();
                        }
                    } catch (Exception ignored) {
                    }
                }
                toolCalls.add(new LlmModels.ToolCall(id, name, argsObj));
            }
        }
        Map<String, Object> metadata = new HashMap<String, Object>();
        if (root.has("usage") && root.get("usage").isJsonObject()) {
            JsonObject usage = root.getAsJsonObject("usage");
            if (usage.has("prompt_tokens") && usage.get("prompt_tokens").isJsonPrimitive()) {
                metadata.put("prompt_tokens", Integer.valueOf(usage.get("prompt_tokens").getAsInt()));
            }
            if (usage.has("completion_tokens") && usage.get("completion_tokens").isJsonPrimitive()) {
                metadata.put("completion_tokens", Integer.valueOf(usage.get("completion_tokens").getAsInt()));
            }
            if (usage.has("total_tokens") && usage.get("total_tokens").isJsonPrimitive()) {
                metadata.put("total_tokens", Integer.valueOf(usage.get("total_tokens").getAsInt()));
            }
        }
        return new LlmModels.LlmResponse(text, toolCalls, finishReason,
                metadata.isEmpty() ? Collections.<String, Object>emptyMap() : metadata, thinking);
    }

    @Override
    public LlmModels.LlmResponse chat(LlmModels.LlmRequest request, Consumer<String> onTokenDelta) throws IOException {
        String base = request.config().baseUrl();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        String url = base + "/chat/completions";
        Map<String, String> headers = new HashMap<String, String>();
        if (request.config().apiKey() != null && !request.config().apiKey().trim().isEmpty()) {
            headers.put("Authorization", "Bearer " + request.config().apiKey().trim());
        }
        Java8HttpClient.HttpResponse resp = Java8HttpClient.postJson(
                url, GSON.toJson(buildRequestBody(request)), headers, request.config().timeoutSeconds());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IOException("HTTP " + resp.statusCode() + ": " + resp.body());
        }
        LlmModels.LlmResponse parsed = parseResponseBody(resp.body());
        if (onTokenDelta != null && !parsed.text().isEmpty()) {
            onTokenDelta.accept(parsed.text());
        }
        return parsed;
    }
}
