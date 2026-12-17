package com.justenoughagents.llm;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Native Google Gemini REST API client supporting functionDeclarations, functionCall, and functionResponse.
 */
public class GeminiClient implements LlmClient {
    private static final Gson GSON = new Gson();
    private final HttpClient httpClient;

    public GeminiClient(HttpClient httpClient) {
        this.httpClient = httpClient;
    }

    public JsonObject buildRequestBody(LlmModels.LlmRequest request) {
        JsonObject root = new JsonObject();
        JsonArray contents = new JsonArray();
        StringBuilder systemPrompt = new StringBuilder();

        for (LlmModels.ChatMessage msg : request.messages()) {
            switch (msg.role()) {
                case SYSTEM -> {
                    if (!systemPrompt.isEmpty()) systemPrompt.append("\n\n");
                    systemPrompt.append(msg.content());
                }
                case USER -> {
                    JsonObject c = new JsonObject();
                    c.addProperty("role", "user");
                    JsonArray parts = new JsonArray();
                    JsonObject p = new JsonObject();
                    p.addProperty("text", msg.content());
                    parts.add(p);
                    c.add("parts", parts);
                    contents.add(c);
                }
                case ASSISTANT -> {
                    JsonObject c = new JsonObject();
                    c.addProperty("role", "model");
                    JsonArray parts = new JsonArray();
                    if (msg.content() != null && !msg.content().isEmpty()) {
                        JsonObject p = new JsonObject();
                        p.addProperty("text", msg.content());
                        parts.add(p);
                    }
                    if (msg.toolCalls() != null) {
                        for (LlmModels.ToolCall tc : msg.toolCalls()) {
                            JsonObject fcPart = new JsonObject();
                            JsonObject fc = new JsonObject();
                            fc.addProperty("name", tc.name());
                            fc.add("args", tc.arguments() == null ? new JsonObject() : tc.arguments());
                            fcPart.add("functionCall", fc);
                            if (tc.thoughtSignature() != null && !tc.thoughtSignature().isBlank()) {
                                fcPart.addProperty("thoughtSignature", tc.thoughtSignature());
                            }
                            parts.add(fcPart);
                        }
                    }
                    c.add("parts", parts);
                    contents.add(c);
                }
                case TOOL -> {
                    JsonObject c = new JsonObject();
                    c.addProperty("role", "user");
                    JsonArray parts = new JsonArray();
                    JsonObject frPart = new JsonObject();
                    JsonObject fr = new JsonObject();
                    fr.addProperty("name", msg.toolName() != null ? msg.toolName() : "tool");
                    JsonObject respObj = new JsonObject();
                    respObj.addProperty("result", msg.content());
                    fr.add("response", respObj);
                    frPart.add("functionResponse", fr);
                    parts.add(frPart);
                    c.add("parts", parts);
                    contents.add(c);
                }
            }
        }

        if (!systemPrompt.isEmpty()) {
            JsonObject sys = new JsonObject();
            JsonArray parts = new JsonArray();
            JsonObject p = new JsonObject();
            p.addProperty("text", systemPrompt.toString());
            parts.add(p);
            sys.add("parts", parts);
            root.add("systemInstruction", sys);
        }

        root.add("contents", contents);

        if (request.tools() != null && !request.tools().isEmpty()) {
            JsonArray toolsArr = new JsonArray();
            JsonObject toolWrapper = new JsonObject();
            JsonArray decls = new JsonArray();
            for (LlmModels.ToolDefinition tool : request.tools()) {
                JsonObject decl = new JsonObject();
                decl.addProperty("name", tool.name());
                decl.addProperty("description", tool.description());
                decl.add("parameters", tool.toJsonSchema());
                decls.add(decl);
            }
            toolWrapper.add("functionDeclarations", decls);
            toolsArr.add(toolWrapper);
            root.add("tools", toolsArr);
        }

        JsonObject genConfig = new JsonObject();
        genConfig.addProperty("temperature", request.config().temperature());
        genConfig.addProperty("maxOutputTokens", request.config().maxTokens());
        LlmModels.ThinkingDepth depth = request.config().thinkingDepth();
        if (depth != null) {
            JsonObject thinkingCfg = new JsonObject();
            thinkingCfg.addProperty("thinkingBudget", depth.getGeminiBudget());
            if (depth != LlmModels.ThinkingDepth.OFF) {
                thinkingCfg.addProperty("includeThoughts", true);
            }
            genConfig.add("thinkingConfig", thinkingCfg);
        }
        root.add("generationConfig", genConfig);

        return root;
    }

    public LlmModels.LlmResponse parseResponseBody(String jsonBody) throws IOException {
        JsonObject root = JsonParser.parseString(jsonBody).getAsJsonObject();
        if (root.has("error") && !root.get("error").isJsonNull()) {
            throw new IOException("Gemini API error: " + root.get("error").toString());
        }
        JsonArray candidates = root.getAsJsonArray("candidates");
        if (candidates == null || candidates.isEmpty()) {
            throw new IOException("Empty candidates from Gemini API");
        }
        JsonObject first = candidates.get(0).getAsJsonObject();
        String finishReason = first.has("finishReason") ? first.get("finishReason").getAsString() : "STOP";
        StringBuilder text = new StringBuilder();
        StringBuilder thinking = new StringBuilder();
        List<LlmModels.ToolCall> toolCalls = new ArrayList<>();

        if (first.has("content") && first.get("content").isJsonObject()) {
            JsonArray parts = first.getAsJsonObject("content").getAsJsonArray("parts");
            if (parts != null) {
                for (JsonElement el : parts) {
                    JsonObject part = el.getAsJsonObject();
                    boolean isThought = part.has("thought")
                            && !part.get("thought").isJsonNull()
                            && part.get("thought").isJsonPrimitive()
                            && part.get("thought").getAsBoolean();
                    if (part.has("text") && !part.get("text").isJsonNull()) {
                        String partText = part.get("text").getAsString();
                        if (isThought) {
                            if (!partText.isBlank()) {
                                if (!thinking.isEmpty()) thinking.append("\n");
                                thinking.append(partText.trim());
                            }
                        } else {
                            text.append(partText);
                        }
                    }
                    if (part.has("functionCall") && part.get("functionCall").isJsonObject()) {
                        JsonObject fc = part.getAsJsonObject("functionCall");
                        String name = fc.get("name").getAsString();
                        JsonObject args = fc.has("args") && fc.get("args").isJsonObject()
                                ? fc.getAsJsonObject("args") : new JsonObject();
                        String thoughtSig = null;
                        if (part.has("thoughtSignature") && !part.get("thoughtSignature").isJsonNull()) {
                            thoughtSig = part.get("thoughtSignature").getAsString();
                        } else if (part.has("thought_signature") && !part.get("thought_signature").isJsonNull()) {
                            thoughtSig = part.get("thought_signature").getAsString();
                        }
                        toolCalls.add(new LlmModels.ToolCall("gem_" + UUID.randomUUID().toString().substring(0, 8), name, args, thoughtSig));
                    }
                }
            }
        }
        Map<String, Object> metadata = new java.util.LinkedHashMap<>();
        if (root.has("usageMetadata") && root.get("usageMetadata").isJsonObject()) {
            JsonObject usage = root.getAsJsonObject("usageMetadata");
            if (usage.has("promptTokenCount") && usage.get("promptTokenCount").isJsonPrimitive()) {
                metadata.put("promptTokenCount", usage.get("promptTokenCount").getAsInt());
            }
            if (usage.has("candidatesTokenCount") && usage.get("candidatesTokenCount").isJsonPrimitive()) {
                metadata.put("candidatesTokenCount", usage.get("candidatesTokenCount").getAsInt());
            }
            if (usage.has("totalTokenCount") && usage.get("totalTokenCount").isJsonPrimitive()) {
                metadata.put("totalTokenCount", usage.get("totalTokenCount").getAsInt());
            }
        }
        return new LlmModels.LlmResponse(text.toString(), toolCalls, finishReason, metadata.isEmpty() ? Map.of() : Map.copyOf(metadata), thinking.toString());
    }

    @Override
    public LlmModels.LlmResponse chat(LlmModels.LlmRequest request, Consumer<String> onTextDelta) throws IOException, InterruptedException {
        String base = request.config().baseUrl().replaceAll("/+$", "");
        String model = request.config().model();
        String apiKey = URLEncoder.encode(request.config().apiKey(), StandardCharsets.UTF_8);
        String endpoint = base + "/models/" + model + ":generateContent?key=" + apiKey;

        JsonObject body = buildRequestBody(request);
        HttpRequest httpReq = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .timeout(Duration.ofSeconds(request.config().timeoutSeconds()))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(body)))
                .build();

        HttpResponse<String> response = httpClient.send(httpReq, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("HTTP " + response.statusCode() + " from Gemini: " + response.body());
        }

        LlmModels.LlmResponse parsed = parseResponseBody(response.body());
        if (onTextDelta != null && parsed.text() != null && !parsed.text().isEmpty()) {
            onTextDelta.accept(parsed.text());
        }
        return parsed;
    }
}
