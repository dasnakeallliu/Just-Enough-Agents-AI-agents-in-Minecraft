package com.justenoughagents.llm;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Google Gemini REST client (with thoughtSignature preservation and thinkingBudget) in pure Java 8.
 */
public class GeminiClient implements LlmClient {
    private static final Gson GSON = new Gson();

    public JsonObject buildRequestBody(LlmModels.LlmRequest request) {
        JsonObject root = new JsonObject();
        StringBuilder systemPrompt = new StringBuilder();
        JsonArray contents = new JsonArray();

        for (LlmModels.ChatMessage msg : request.messages()) {
            switch (msg.role()) {
                case SYSTEM:
                    if (systemPrompt.length() > 0) systemPrompt.append("\n\n");
                    systemPrompt.append(msg.content());
                    break;
                case USER: {
                    JsonObject c = new JsonObject();
                    c.addProperty("role", "user");
                    JsonArray parts = new JsonArray();
                    JsonObject p = new JsonObject();
                    p.addProperty("text", msg.content());
                    parts.add(p);
                    c.add("parts", parts);
                    contents.add(c);
                    break;
                }
                case ASSISTANT: {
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
                            if (tc.thoughtSignature() != null && !tc.thoughtSignature().trim().isEmpty()) {
                                fcPart.addProperty("thoughtSignature", tc.thoughtSignature());
                            }
                            parts.add(fcPart);
                        }
                    }
                    c.add("parts", parts);
                    contents.add(c);
                    break;
                }
                case TOOL: {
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
                    break;
                }
            }
        }

        if (systemPrompt.length() > 0) {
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
        JsonObject root = new JsonParser().parse(jsonBody).getAsJsonObject();
        if (root.has("error") && !root.get("error").isJsonNull()) {
            throw new IOException("Gemini API error: " + root.get("error").toString());
        }
        JsonArray candidates = root.getAsJsonArray("candidates");
        if (candidates == null || candidates.size() == 0) {
            throw new IOException("Empty candidates from Gemini API");
        }
        JsonObject first = candidates.get(0).getAsJsonObject();
        String finishReason = first.has("finishReason") ? first.get("finishReason").getAsString() : "STOP";
        StringBuilder text = new StringBuilder();
        StringBuilder thinking = new StringBuilder();
        List<LlmModels.ToolCall> toolCalls = new ArrayList<LlmModels.ToolCall>();

        if (first.has("content") && first.get("content").isJsonObject()) {
            JsonArray parts = first.getAsJsonObject("content").getAsJsonArray("parts");
            if (parts != null) {
                for (int i = 0; i < parts.size(); i++) {
                    JsonObject part = parts.get(i).getAsJsonObject();
                    boolean isThought = part.has("thought") && !part.get("thought").isJsonNull()
                            && part.get("thought").getAsBoolean();
                    if (part.has("text") && !part.get("text").isJsonNull()) {
                        if (isThought) {
                            if (thinking.length() > 0) thinking.append("\n");
                            thinking.append(part.get("text").getAsString());
                        } else {
                            text.append(part.get("text").getAsString());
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
                        toolCalls.add(new LlmModels.ToolCall("gemini_call_" + i, name, args, thoughtSig));
                    }
                }
            }
        }
        Map<String, Object> metadata = Collections.<String, Object>emptyMap();
        if (root.has("usageMetadata") && root.get("usageMetadata").isJsonObject()) {
            JsonObject usage = root.getAsJsonObject("usageMetadata");
            Map<String, Object> meta = new HashMap<String, Object>();
            if (usage.has("promptTokenCount") && !usage.get("promptTokenCount").isJsonNull()) {
                meta.put("promptTokenCount", usage.get("promptTokenCount").getAsInt());
            }
            if (usage.has("candidatesTokenCount") && !usage.get("candidatesTokenCount").isJsonNull()) {
                meta.put("candidatesTokenCount", usage.get("candidatesTokenCount").getAsInt());
            }
            if (usage.has("totalTokenCount") && !usage.get("totalTokenCount").isJsonNull()) {
                meta.put("totalTokenCount", usage.get("totalTokenCount").getAsInt());
            }
            if (!meta.isEmpty()) {
                metadata = Collections.unmodifiableMap(meta);
            }
        }
        return new LlmModels.LlmResponse(text.toString(), toolCalls, finishReason, metadata, thinking.toString());
    }

    @Override
    public LlmModels.LlmResponse chat(LlmModels.LlmRequest request, Consumer<String> onTokenDelta) throws IOException {
        String base = request.config().baseUrl();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        String url = base + "/models/" + request.config().model() + ":generateContent?key="
                + URLEncoder.encode(request.config().apiKey().trim(), "UTF-8");
        Java8HttpClient.HttpResponse resp = Java8HttpClient.postJson(
                url, GSON.toJson(buildRequestBody(request)), null, request.config().timeoutSeconds());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IOException("HTTP " + resp.statusCode() + " from Gemini: " + resp.body());
        }
        LlmModels.LlmResponse parsed = parseResponseBody(resp.body());
        if (onTokenDelta != null && !parsed.text().isEmpty()) {
            onTokenDelta.accept(parsed.text());
        }
        return parsed;
    }
}
