package com.justenoughagents.llm;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.justenoughagents.util.Java8Compat;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/**
 * Google Gemini generateContent REST client (Java 8 HttpURLConnection) with thoughtSignature
 * preservation and thinkingConfig.thinkingBudget support.
 */
public class GeminiClient implements LlmClient {
    private static final Gson GSON = new Gson();
    private static final JsonParser PARSER = new JsonParser();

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
                    if (!Java8Compat.isBlank(msg.content())) {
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
                            if (!Java8Compat.isBlank(tc.thoughtSignature())) {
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
            genConfig.add("thinkingConfig", thinkingCfg);
        }
        root.add("generationConfig", genConfig);

        return root;
    }

    public LlmModels.LlmResponse parseResponseBody(String jsonBody) throws IOException {
        JsonObject root = PARSER.parse(jsonBody).getAsJsonObject();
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
        List<LlmModels.ToolCall> toolCalls = new ArrayList<LlmModels.ToolCall>();

        if (first.has("content") && first.get("content").isJsonObject()) {
            JsonObject content = first.getAsJsonObject("content");
            if (content.has("parts") && content.get("parts").isJsonArray()) {
                for (JsonElement partEl : content.getAsJsonArray("parts")) {
                    JsonObject part = partEl.getAsJsonObject();
                    if (part.has("text") && !part.get("text").isJsonNull()) {
                        if (!(part.has("thought") && part.get("thought").getAsBoolean())) {
                            text.append(part.get("text").getAsString());
                        }
                    }
                    if (part.has("functionCall") && part.get("functionCall").isJsonObject()) {
                        JsonObject fc = part.getAsJsonObject("functionCall");
                        String name = fc.get("name").getAsString();
                        JsonObject args = fc.has("args") && fc.get("args").isJsonObject()
                                ? fc.getAsJsonObject("args")
                                : new JsonObject();
                        String thoughtSig = null;
                        if (part.has("thoughtSignature") && !part.get("thoughtSignature").isJsonNull()) {
                            thoughtSig = part.get("thoughtSignature").getAsString();
                        } else if (part.has("thought_signature") && !part.get("thought_signature").isJsonNull()) {
                            thoughtSig = part.get("thought_signature").getAsString();
                        }
                        toolCalls.add(new LlmModels.ToolCall("gemini_" + toolCalls.size(), name, args, thoughtSig));
                    }
                }
            }
        }
        return new LlmModels.LlmResponse(text.toString(), toolCalls, finishReason, Collections.<String, Object>emptyMap());
    }

    @Override
    public LlmModels.LlmResponse chat(LlmModels.LlmRequest request, Consumer<String> onTextDelta) throws IOException {
        String base = request.config().baseUrl();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        String model = request.config().model();
        String apiKey = URLEncoder.encode(request.config().apiKey() == null ? "" : request.config().apiKey().trim(), "UTF-8");
        String endpoint = base + "/models/" + model + ":generateContent?key=" + apiKey;

        Java8Compat.HttpResult resp = Java8Compat.httpPostJson(
                endpoint, Collections.<String, String>emptyMap(), GSON.toJson(buildRequestBody(request)), request.config().timeoutSeconds());
        if (resp.statusCode < 200 || resp.statusCode >= 300) {
            throw new IOException("HTTP " + resp.statusCode + " from Gemini: " + resp.body);
        }
        LlmModels.LlmResponse parsed = parseResponseBody(resp.body);
        if (onTextDelta != null && !Java8Compat.isBlank(parsed.text())) {
            onTextDelta.accept(parsed.text());
        }
        return parsed;
    }
}
