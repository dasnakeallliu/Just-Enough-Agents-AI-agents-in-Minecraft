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
 * Native Anthropic Claude Messages API client supporting tools, tool_use, and tool_result blocks.
 */
public class AnthropicClient implements LlmClient {
    private static final Gson GSON = new Gson();
    private static final String ANTHROPIC_VERSION = "2023-06-01";
    private final HttpClient httpClient;

    public AnthropicClient(HttpClient httpClient) {
        this.httpClient = httpClient;
    }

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
                case SYSTEM -> {
                    if (!systemPrompt.isEmpty()) systemPrompt.append("\n\n");
                    systemPrompt.append(msg.content());
                }
                case USER -> {
                    JsonObject m = new JsonObject();
                    m.addProperty("role", "user");
                    m.addProperty("content", msg.content());
                    messages.add(m);
                }
                case ASSISTANT -> {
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
                }
                case TOOL -> {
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
                }
            }
        }

        if (!systemPrompt.isEmpty()) {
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
        JsonObject root = JsonParser.parseString(jsonBody).getAsJsonObject();
        if (root.has("error") && !root.get("error").isJsonNull()) {
            throw new IOException("Anthropic API error: " + root.get("error").toString());
        }
        String stopReason = root.has("stop_reason") && !root.get("stop_reason").isJsonNull()
                ? root.get("stop_reason").getAsString() : "end_turn";
        StringBuilder text = new StringBuilder();
        StringBuilder thinking = new StringBuilder();
        List<LlmModels.ToolCall> toolCalls = new ArrayList<>();

        JsonArray content = root.getAsJsonArray("content");
        if (content != null) {
            for (JsonElement el : content) {
                JsonObject block = el.getAsJsonObject();
                String type = block.has("type") ? block.get("type").getAsString() : "";
                if ("thinking".equals(type) && block.has("thinking") && !block.get("thinking").isJsonNull()) {
                    String thought = block.get("thinking").getAsString();
                    if (!thought.isBlank()) {
                        if (!thinking.isEmpty()) thinking.append("\n");
                        thinking.append(thought.trim());
                    }
                } else if ("text".equals(type) && block.has("text") && !block.get("text").isJsonNull()) {
                    text.append(block.get("text").getAsString());
                } else if ("tool_use".equals(type)) {
                    String id = block.has("id") ? block.get("id").getAsString() : "toolu_" + UUID.randomUUID().toString().substring(0, 8);
                    String name = block.get("name").getAsString();
                    JsonObject input = block.has("input") && block.get("input").isJsonObject()
                            ? block.getAsJsonObject("input") : new JsonObject();
                    toolCalls.add(new LlmModels.ToolCall(id, name, input));
                }
            }
        }
        Map<String, Object> metadata = new java.util.LinkedHashMap<>();
        if (root.has("usage") && root.get("usage").isJsonObject()) {
            JsonObject usage = root.getAsJsonObject("usage");
            if (usage.has("input_tokens") && usage.get("input_tokens").isJsonPrimitive()) {
                metadata.put("input_tokens", usage.get("input_tokens").getAsInt());
            }
            if (usage.has("output_tokens") && usage.get("output_tokens").isJsonPrimitive()) {
                metadata.put("output_tokens", usage.get("output_tokens").getAsInt());
            }
        }
        return new LlmModels.LlmResponse(text.toString(), toolCalls, stopReason, metadata.isEmpty() ? Map.of() : Map.copyOf(metadata), thinking.toString());
    }

    @Override
    public LlmModels.LlmResponse chat(LlmModels.LlmRequest request, Consumer<String> onTextDelta) throws IOException, InterruptedException {
        String base = request.config().baseUrl().replaceAll("/+$", "");
        String endpoint = base.endsWith("/messages") ? base : base + "/messages";
        JsonObject body = buildRequestBody(request);

        HttpRequest httpReq = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .timeout(Duration.ofSeconds(request.config().timeoutSeconds()))
                .header("Content-Type", "application/json")
                .header("x-api-key", request.config().apiKey())
                .header("anthropic-version", ANTHROPIC_VERSION)
                .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(body)))
                .build();

        HttpResponse<String> response = httpClient.send(httpReq, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("HTTP " + response.statusCode() + " from Anthropic: " + response.body());
        }

        LlmModels.LlmResponse parsed = parseResponseBody(response.body());
        if (onTextDelta != null && parsed.text() != null && !parsed.text().isEmpty()) {
            onTextDelta.accept(parsed.text());
        }
        return parsed;
    }
}
