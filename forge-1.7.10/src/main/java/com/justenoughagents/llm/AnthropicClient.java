package com.justenoughagents.llm;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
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
 * Anthropic Claude Messages API client (with extended thinking budget) in pure Java 8.
 */
public class AnthropicClient implements LlmClient {
    private static final Gson GSON = new Gson();
    private static final String ANTHROPIC_VERSION = "2023-06-01";

    public JsonObject buildRequestBody(LlmModels.LlmRequest request) {
        JsonObject root = new JsonObject();
        root.addProperty("model", request.config().model());
        LlmModels.ThinkingDepth depth = request.config().thinkingDepth();
        if (depth != null && depth != LlmModels.ThinkingDepth.OFF) {
            int budget = depth.getAnthropicBudget();
            int maxTok = Math.max(request.config().maxTokens(), budget + 1024);
            root.addProperty("max_tokens", maxTok);
            JsonObject thinking = new JsonObject();
            thinking.addProperty("type", "enabled");
            thinking.addProperty("budget_tokens", budget);
            root.add("thinking", thinking);
        } else {
            root.addProperty("max_tokens", request.config().maxTokens());
            root.addProperty("temperature", request.config().temperature());
        }

        StringBuilder systemPrompt = new StringBuilder();
        JsonArray messages = new JsonArray();
        for (LlmModels.ChatMessage msg : request.messages()) {
            switch (msg.role()) {
                case SYSTEM:
                    if (systemPrompt.length() > 0) systemPrompt.append("\n\n");
                    systemPrompt.append(msg.content());
                    break;
                case USER: {
                    JsonObject m = new JsonObject();
                    m.addProperty("role", "user");
                    m.addProperty("content", msg.content());
                    messages.add(m);
                    break;
                }
                case ASSISTANT: {
                    JsonObject m = new JsonObject();
                    m.addProperty("role", "assistant");
                    JsonArray contentArr = new JsonArray();
                    if (msg.content() != null && !msg.content().isEmpty()) {
                        JsonObject textBlock = new JsonObject();
                        textBlock.addProperty("type", "text");
                        textBlock.addProperty("text", msg.content());
                        contentArr.add(textBlock);
                    }
                    if (msg.toolCalls() != null) {
                        for (LlmModels.ToolCall tc : msg.toolCalls()) {
                            JsonObject tu = new JsonObject();
                            tu.addProperty("type", "tool_use");
                            tu.addProperty("id", tc.id());
                            tu.addProperty("name", tc.name());
                            tu.add("input", tc.arguments() == null ? new JsonObject() : tc.arguments());
                            contentArr.add(tu);
                        }
                    }
                    m.add("content", contentArr);
                    messages.add(m);
                    break;
                }
                case TOOL: {
                    JsonObject m = new JsonObject();
                    m.addProperty("role", "user");
                    JsonArray contentArr = new JsonArray();
                    JsonObject tr = new JsonObject();
                    tr.addProperty("type", "tool_result");
                    tr.addProperty("tool_use_id", msg.toolCallId() != null ? msg.toolCallId() : "toolu_0");
                    tr.addProperty("content", msg.content());
                    contentArr.add(tr);
                    m.add("content", contentArr);
                    messages.add(m);
                    break;
                }
            }
        }
        if (systemPrompt.length() > 0) {
            root.addProperty("system", systemPrompt.toString());
        }
        root.add("messages", messages);

        if (request.tools() != null && !request.tools().isEmpty()) {
            JsonArray toolsArr = new JsonArray();
            for (LlmModels.ToolDefinition tool : request.tools()) {
                JsonObject tObj = new JsonObject();
                tObj.addProperty("name", tool.name());
                tObj.addProperty("description", tool.description());
                tObj.add("input_schema", tool.toJsonSchema());
                toolsArr.add(tObj);
            }
            root.add("tools", toolsArr);
        }
        return root;
    }

    public LlmModels.LlmResponse parseResponseBody(String jsonBody) throws IOException {
        JsonObject root = new JsonParser().parse(jsonBody).getAsJsonObject();
        if (root.has("error") && !root.get("error").isJsonNull()) {
            throw new IOException("Anthropic API error: " + root.get("error").toString());
        }
        String stopReason = root.has("stop_reason") && !root.get("stop_reason").isJsonNull()
                ? root.get("stop_reason").getAsString() : "end_turn";
        StringBuilder text = new StringBuilder();
        StringBuilder thinking = new StringBuilder();
        List<LlmModels.ToolCall> toolCalls = new ArrayList<LlmModels.ToolCall>();

        if (root.has("content") && root.get("content").isJsonArray()) {
            JsonArray arr = root.getAsJsonArray("content");
            for (int i = 0; i < arr.size(); i++) {
                JsonObject block = arr.get(i).getAsJsonObject();
                String type = block.has("type") ? block.get("type").getAsString() : "";
                if ("thinking".equals(type) && block.has("thinking") && !block.get("thinking").isJsonNull()) {
                    if (thinking.length() > 0) thinking.append("\n");
                    thinking.append(block.get("thinking").getAsString());
                } else if ("text".equals(type) && block.has("text") && !block.get("text").isJsonNull()) {
                    text.append(block.get("text").getAsString());
                } else if ("tool_use".equals(type)) {
                    String id = block.has("id") ? block.get("id").getAsString() : "toolu_" + i;
                    String name = block.get("name").getAsString();
                    JsonObject input = block.has("input") && block.get("input").isJsonObject()
                            ? block.getAsJsonObject("input") : new JsonObject();
                    toolCalls.add(new LlmModels.ToolCall(id, name, input));
                }
            }
        }
        Map<String, Object> metadata = Collections.<String, Object>emptyMap();
        if (root.has("usage") && root.get("usage").isJsonObject()) {
            JsonObject usage = root.getAsJsonObject("usage");
            Map<String, Object> meta = new HashMap<String, Object>();
            if (usage.has("input_tokens") && !usage.get("input_tokens").isJsonNull()) {
                meta.put("input_tokens", usage.get("input_tokens").getAsInt());
            }
            if (usage.has("output_tokens") && !usage.get("output_tokens").isJsonNull()) {
                meta.put("output_tokens", usage.get("output_tokens").getAsInt());
            }
            if (!meta.isEmpty()) {
                metadata = Collections.unmodifiableMap(meta);
            }
        }
        return new LlmModels.LlmResponse(text.toString(), toolCalls, stopReason, metadata, thinking.toString());
    }

    @Override
    public LlmModels.LlmResponse chat(LlmModels.LlmRequest request, Consumer<String> onTokenDelta) throws IOException {
        String base = request.config().baseUrl();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        Map<String, String> headers = new HashMap<String, String>();
        headers.put("x-api-key", request.config().apiKey().trim());
        headers.put("anthropic-version", ANTHROPIC_VERSION);
        Java8HttpClient.HttpResponse resp = Java8HttpClient.postJson(
                base + "/messages", GSON.toJson(buildRequestBody(request)), headers, request.config().timeoutSeconds());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IOException("HTTP " + resp.statusCode() + " from Anthropic: " + resp.body());
        }
        LlmModels.LlmResponse parsed = parseResponseBody(resp.body());
        if (onTokenDelta != null && !parsed.text().isEmpty()) {
            onTokenDelta.accept(parsed.text());
        }
        return parsed;
    }
}
