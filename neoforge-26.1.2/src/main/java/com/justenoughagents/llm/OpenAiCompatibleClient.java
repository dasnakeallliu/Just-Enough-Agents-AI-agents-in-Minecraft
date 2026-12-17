package com.justenoughagents.llm;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * OpenAI-compatible Chat Completions client.
 * Supports OpenAI, DeepSeek, Grok (xAI), Kimi (Moonshot), Ollama, LM Studio, and Custom endpoints.
 */
public class OpenAiCompatibleClient implements LlmClient {
    private static final Gson GSON = new Gson();
    private final HttpClient httpClient;

    public OpenAiCompatibleClient(HttpClient httpClient) {
        this.httpClient = httpClient;
    }

    public JsonObject buildRequestBody(LlmModels.LlmRequest request) {
        JsonObject root = new JsonObject();
        root.addProperty("model", request.config().model());
        root.addProperty("temperature", request.config().temperature());
        root.addProperty("max_tokens", request.config().maxTokens());
        LlmModels.ThinkingDepth depth = request.config().thinkingDepth();
        if (depth != null && depth.getOpenAiEffort() != null) {
            String modelLower = request.config().model() != null ? request.config().model().toLowerCase() : "";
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
                case SYSTEM -> {
                    m.addProperty("role", "system");
                    m.addProperty("content", msg.content());
                }
                case USER -> {
                    m.addProperty("role", "user");
                    m.addProperty("content", msg.content());
                }
                case ASSISTANT -> {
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
                }
                case TOOL -> {
                    m.addProperty("role", "tool");
                    m.addProperty("tool_call_id", msg.toolCallId() != null ? msg.toolCallId() : "call_0");
                    if (msg.toolName() != null) {
                        m.addProperty("name", msg.toolName());
                    }
                    m.addProperty("content", msg.content());
                }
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
        JsonObject root = JsonParser.parseString(jsonBody).getAsJsonObject();
        if (root.has("error") && !root.get("error").isJsonNull()) {
            JsonElement err = root.get("error");
            String errMsg = err.isJsonObject() && err.getAsJsonObject().has("message")
                    ? err.getAsJsonObject().get("message").getAsString()
                    : err.toString();
            throw new IOException("LLM API error: " + errMsg);
        }
        JsonArray choices = root.getAsJsonArray("choices");
        if (choices == null || choices.isEmpty()) {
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
        StringBuilder thinkingBuf = new StringBuilder();
        if (message.has("reasoning_content") && !message.get("reasoning_content").isJsonNull()) {
            thinkingBuf.append(message.get("reasoning_content").getAsString());
        } else if (message.has("reasoning") && !message.get("reasoning").isJsonNull()) {
            JsonElement rEl = message.get("reasoning");
            thinkingBuf.append(rEl.isJsonPrimitive() ? rEl.getAsString() : rEl.toString());
        } else if (message.has("thinking") && !message.get("thinking").isJsonNull()) {
            thinkingBuf.append(message.get("thinking").getAsString());
        }
        // Extract inline <think>...</think> blocks emitted by local reasoning models (e.g. Ollama DeepSeek-R1/QwQ)
        if (!text.isEmpty() && text.contains("<think>")) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("<think>([\\s\\S]*?)</think>", java.util.regex.Pattern.CASE_INSENSITIVE)
                    .matcher(text);
            StringBuilder stripped = new StringBuilder();
            while (m.find()) {
                String block = m.group(1).trim();
                if (!block.isEmpty()) {
                    if (!thinkingBuf.isEmpty()) thinkingBuf.append("\n");
                    thinkingBuf.append(block);
                }
                m.appendReplacement(stripped, "");
            }
            m.appendTail(stripped);
            text = stripped.toString().trim();
        }
        List<LlmModels.ToolCall> toolCalls = new ArrayList<>();
        if (message.has("tool_calls") && message.get("tool_calls").isJsonArray()) {
            for (JsonElement el : message.getAsJsonArray("tool_calls")) {
                JsonObject tcObj = el.getAsJsonObject();
                String id = tcObj.has("id") ? tcObj.get("id").getAsString() : "call_" + UUID.randomUUID().toString().substring(0, 8);
                JsonObject fn = tcObj.getAsJsonObject("function");
                String name = fn.get("name").getAsString();
                JsonObject args = new JsonObject();
                if (fn.has("arguments") && !fn.get("arguments").isJsonNull()) {
                    JsonElement argEl = fn.get("arguments");
                    if (argEl.isJsonObject()) {
                        args = argEl.getAsJsonObject();
                    } else {
                        String rawArgs = argEl.getAsString();
                        if (!rawArgs.isBlank()) {
                            try {
                                JsonElement parsed = JsonParser.parseString(rawArgs);
                                if (parsed.isJsonObject()) {
                                    args = parsed.getAsJsonObject();
                                }
                            } catch (Exception ignored) {
                                args.addProperty("raw", rawArgs);
                            }
                        }
                    }
                }
                toolCalls.add(new LlmModels.ToolCall(id, name, args));
            }
        }
        Map<String, Object> metadata = new java.util.LinkedHashMap<>();
        if (root.has("usage") && root.get("usage").isJsonObject()) {
            JsonObject usage = root.getAsJsonObject("usage");
            if (usage.has("prompt_tokens") && !usage.get("prompt_tokens").isJsonNull()) {
                metadata.put("prompt_tokens", usage.get("prompt_tokens").getAsInt());
            }
            if (usage.has("completion_tokens") && !usage.get("completion_tokens").isJsonNull()) {
                metadata.put("completion_tokens", usage.get("completion_tokens").getAsInt());
            }
            if (usage.has("total_tokens") && !usage.get("total_tokens").isJsonNull()) {
                metadata.put("total_tokens", usage.get("total_tokens").getAsInt());
            }
        }
        return new LlmModels.LlmResponse(text, toolCalls, finishReason, metadata.isEmpty() ? Map.of() : Map.copyOf(metadata), thinkingBuf.toString().trim());
    }

    @Override
    public LlmModels.LlmResponse chat(LlmModels.LlmRequest request, Consumer<String> onTextDelta) throws IOException, InterruptedException {
        String base = request.config().baseUrl().replaceAll("/+$", "");
        String endpoint = base.endsWith("/chat/completions") ? base : base + "/chat/completions";
        JsonObject body = buildRequestBody(request);

        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .timeout(Duration.ofSeconds(request.config().timeoutSeconds()))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(body)));

        if (request.config().apiKey() != null && !request.config().apiKey().isBlank()) {
            reqBuilder.header("Authorization", "Bearer " + request.config().apiKey());
        }

        HttpResponse<String> response = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("HTTP " + response.statusCode() + " from " + request.config().providerType().getDisplayName() + ": " + truncate(response.body(), 400));
        }

        LlmModels.LlmResponse parsed = parseResponseBody(response.body());
        if (onTextDelta != null && parsed.text() != null && !parsed.text().isEmpty()) {
            onTextDelta.accept(parsed.text());
        }
        return parsed;
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
}
