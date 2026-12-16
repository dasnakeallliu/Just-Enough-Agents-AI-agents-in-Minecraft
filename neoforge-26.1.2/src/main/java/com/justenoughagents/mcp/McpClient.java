package com.justenoughagents.mcp;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.justenoughagents.agent.AgentTool;
import com.justenoughagents.llm.LlmClient;
import com.justenoughagents.llm.LlmModels;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Outbound Model Context Protocol (MCP) JSON-RPC 2.0 HTTP client.
 * 1. Implements LlmClient so players can chat directly with a local MCP agent/model (e.g., GrokBot, OpenClaw, MCP bridge)
 *    via MCP tools (chat/ask/agent/custom) or MCP sampling/createMessage.
 * 2. Bridges remote MCP server tools into JEA's AgentTool list so any in-game LLM can call external MCP tools.
 */
public class McpClient implements LlmClient {
    private static final Gson GSON = new Gson();
    private static final AtomicInteger NEXT_ID = new AtomicInteger(1);
    private static final Set<String> KNOWN_CHAT_TOOLS = Set.of("chat", "ask", "prompt", "message", "agent", "run_agent", "send_message");

    private final HttpClient httpClient;
    private volatile String sessionId = null;

    public McpClient(HttpClient httpClient) {
        this.httpClient = httpClient;
    }

    public record RemoteToolInfo(String name, String description, JsonObject inputSchema) {
    }

    public JsonObject sendRpc(String endpointUrl, String bearerToken, String method, JsonObject params, int timeoutSeconds)
            throws IOException, InterruptedException {
        JsonObject req = new JsonObject();
        req.addProperty("jsonrpc", "2.0");
        req.addProperty("id", NEXT_ID.getAndIncrement());
        req.addProperty("method", method);
        if (params != null) {
            req.add("params", params);
        }

        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(endpointUrl.trim()))
                .timeout(Duration.ofSeconds(Math.max(5, timeoutSeconds)))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(req)));

        if (bearerToken != null && !bearerToken.isBlank()) {
            builder.header("Authorization", "Bearer " + bearerToken.trim());
        }
        if (sessionId != null && !sessionId.isBlank()) {
            builder.header("Mcp-Session-Id", sessionId);
        }

        HttpResponse<String> resp;
        try {
            resp = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException ioe) {
            String detail = ioe.getMessage() != null && !ioe.getMessage().isBlank()
                    ? ioe.getMessage()
                    : ioe.getClass().getSimpleName() + " (nothing listening at " + endpointUrl + "?)";
            throw new IOException(detail, ioe);
        }

        resp.headers().firstValue("Mcp-Session-Id").ifPresent(id -> this.sessionId = id);

        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IOException("MCP HTTP " + resp.statusCode() + " from " + endpointUrl + ": " + truncate(resp.body(), 240));
        }

        String rawBody = resp.body() == null ? "" : resp.body().trim();
        // Support Streamable HTTP SSE responses ("event: message\ndata: {...}")
        if (rawBody.startsWith("event:") || rawBody.startsWith("data:")) {
            String lastData = null;
            for (String line : rawBody.split("\\r?\\n")) {
                if (line.startsWith("data:")) {
                    String payload = line.substring(5).trim();
                    if (!payload.isEmpty() && !"[DONE]".equals(payload)) {
                        lastData = payload;
                    }
                }
            }
            if (lastData != null) {
                rawBody = lastData;
            }
        }

        JsonObject parsed = JsonParser.parseString(rawBody).getAsJsonObject();
        if (parsed.has("error") && !parsed.get("error").isJsonNull()) {
            throw new IOException("MCP error: " + parsed.get("error").toString());
        }
        return parsed.has("result") && parsed.get("result").isJsonObject()
                ? parsed.getAsJsonObject("result")
                : new JsonObject();
    }

    public String initialize(String endpointUrl, String bearerToken) throws IOException, InterruptedException {
        JsonObject params = new JsonObject();
        params.addProperty("protocolVersion", "2024-11-05");
        params.add("capabilities", new JsonObject());
        JsonObject clientInfo = new JsonObject();
        clientInfo.addProperty("name", "just-enough-agents");
        clientInfo.addProperty("version", "1.0.0");
        params.add("clientInfo", clientInfo);

        JsonObject res = sendRpc(endpointUrl, bearerToken, "initialize", params, 10);
        if (res.has("serverInfo") && res.get("serverInfo").isJsonObject()) {
            JsonObject info = res.getAsJsonObject("serverInfo");
            String name = info.has("name") ? info.get("name").getAsString() : "MCP Server";
            String ver = info.has("version") ? info.get("version").getAsString() : "";
            return ver.isBlank() ? name : name + " v" + ver;
        }
        return "MCP Server";
    }

    public List<RemoteToolInfo> listRemoteTools(String endpointUrl, String bearerToken) throws IOException, InterruptedException {
        JsonObject res = sendRpc(endpointUrl, bearerToken, "tools/list", new JsonObject(), 10);
        List<RemoteToolInfo> list = new ArrayList<>();
        if (res.has("tools") && res.get("tools").isJsonArray()) {
            for (JsonElement el : res.getAsJsonArray("tools")) {
                JsonObject obj = el.getAsJsonObject();
                String name = obj.has("name") ? obj.get("name").getAsString() : "";
                String desc = obj.has("description") ? obj.get("description").getAsString() : "";
                JsonObject schema = obj.has("inputSchema") && obj.get("inputSchema").isJsonObject()
                        ? obj.getAsJsonObject("inputSchema") : new JsonObject();
                if (!name.isBlank()) {
                    list.add(new RemoteToolInfo(name, desc, schema));
                }
            }
        }
        return list;
    }

    public String callRemoteTool(String endpointUrl, String bearerToken, String toolName, JsonObject arguments, int timeoutSeconds)
            throws IOException, InterruptedException {
        JsonObject params = new JsonObject();
        params.addProperty("name", toolName);
        params.add("arguments", arguments == null ? new JsonObject() : arguments);
        JsonObject res = sendRpc(endpointUrl, bearerToken, "tools/call", params, timeoutSeconds);
        return extractMcpContentText(res);
    }

    /**
     * Wraps all remote tools from an external MCP server as JEA AgentTools so any in-game LLM can invoke them.
     */
    public List<AgentTool> buildBridgedAgentTools(String endpointUrl, String bearerToken) {
        List<AgentTool> bridged = new ArrayList<>();
        if (endpointUrl == null || endpointUrl.isBlank()) return bridged;
        try {
            List<RemoteToolInfo> remotes = listRemoteTools(endpointUrl, bearerToken);
            for (RemoteToolInfo info : remotes) {
                List<LlmModels.ToolParameter> params = parseSchemaParams(info.inputSchema());
                String safeName = "mcp_" + info.name().replaceAll("[^a-zA-Z0-9_]", "_");
                bridged.add(new AgentTool() {
                    @Override
                    public LlmModels.ToolDefinition definition() {
                        return new LlmModels.ToolDefinition(
                                safeName,
                                "[External MCP] " + (info.description().isBlank() ? info.name() : info.description()),
                                params
                        );
                    }

                    @Override
                    public String execute(JsonObject args) {
                        try {
                            return callRemoteTool(endpointUrl, bearerToken, info.name(), args, 45);
                        } catch (Exception e) {
                            return "External MCP tool '" + info.name() + "' failed: " + e.getMessage();
                        }
                    }
                });
            }
        } catch (Exception ignored) {
        }
        return bridged;
    }

    @Override
    public LlmModels.LlmResponse chat(LlmModels.LlmRequest request, Consumer<String> onTextDelta) throws IOException, InterruptedException {
        String url = request.config().baseUrl();
        String token = request.config().apiKey();
        String modeOrTool = request.config().model() == null ? "auto" : request.config().model().trim();
        int timeout = request.config().timeoutSeconds();

        // Extract latest user prompt (plus system summary if first turn)
        String latestUser = "";
        for (int i = request.messages().size() - 1; i >= 0; i--) {
            if (request.messages().get(i).role() == LlmModels.Role.USER) {
                latestUser = request.messages().get(i).content();
                break;
            }
        }

        // 0. Connected MCP Bridge mode (default for inbound MCP clients like GrokBot / Claude / Cursor!)
        if ("bridge".equalsIgnoreCase(modeOrTool)) {
            String reply = LocalMcpServer.getInstance().sendPlayerMessageAndAwaitReply(latestUser, timeout);
            if (onTextDelta != null && !reply.isBlank()) onTextDelta.accept(reply);
            return new LlmModels.LlmResponse(reply, List.of(), "stop", Map.of());
        }

        // 1. Explicit MCP Sampling mode
        if ("sampling".equalsIgnoreCase(modeOrTool)) {
            String reply = sendSamplingRequest(url, token, request.messages(), request.config().maxTokens(), timeout);
            if (onTextDelta != null && !reply.isBlank()) onTextDelta.accept(reply);
            return new LlmModels.LlmResponse(reply, List.of(), "stop", Map.of());
        }

        // 2. Discover remote tools & pick conversational tool (explicit name or auto-match chat/ask/agent)
        String chosenTool = null;
        RemoteToolInfo chosenInfo = null;
        try {
            List<RemoteToolInfo> remotes = listRemoteTools(url, token);
            if (!"auto".equalsIgnoreCase(modeOrTool)) {
                for (RemoteToolInfo r : remotes) {
                    if (r.name().equalsIgnoreCase(modeOrTool)) {
                        chosenTool = r.name();
                        chosenInfo = r;
                        break;
                    }
                }
                if (chosenTool == null) {
                    chosenTool = modeOrTool;
                }
            } else {
                for (RemoteToolInfo r : remotes) {
                    if (KNOWN_CHAT_TOOLS.contains(r.name().toLowerCase())) {
                        chosenTool = r.name();
                        chosenInfo = r;
                        break;
                    }
                }
            }
        } catch (Exception ignored) {
        }

        String reply;
        if (chosenTool != null) {
            JsonObject toolArgs = buildChatToolArguments(chosenInfo, latestUser);
            reply = callRemoteTool(url, token, chosenTool, toolArgs, timeout);
        } else {
            // Fallback to MCP sampling/createMessage
            reply = sendSamplingRequest(url, token, request.messages(), request.config().maxTokens(), timeout);
        }

        if (onTextDelta != null && reply != null && !reply.isBlank()) {
            onTextDelta.accept(reply);
        }
        return new LlmModels.LlmResponse(reply == null ? "" : reply, List.of(), "stop", Map.of());
    }

    private String sendSamplingRequest(String url, String token, List<LlmModels.ChatMessage> history, int maxTokens, int timeout)
            throws IOException, InterruptedException {
        JsonObject params = new JsonObject();
        JsonArray msgs = new JsonArray();
        for (LlmModels.ChatMessage m : history) {
            if (m.role() == LlmModels.Role.USER || m.role() == LlmModels.Role.ASSISTANT) {
                JsonObject obj = new JsonObject();
                obj.addProperty("role", m.role() == LlmModels.Role.USER ? "user" : "assistant");
                JsonObject content = new JsonObject();
                content.addProperty("type", "text");
                content.addProperty("text", m.content() == null ? "" : m.content());
                obj.add("content", content);
                msgs.add(obj);
            }
        }
        params.add("messages", msgs);
        params.addProperty("maxTokens", maxTokens);

        JsonObject res = sendRpc(url, token, "sampling/createMessage", params, timeout);
        if (res.has("content") && res.get("content").isJsonObject()) {
            JsonObject c = res.getAsJsonObject("content");
            if (c.has("text")) return c.get("text").getAsString();
        }
        return extractMcpContentText(res);
    }

    private static JsonObject buildChatToolArguments(RemoteToolInfo info, String prompt) {
        JsonObject args = new JsonObject();
        if (info != null && info.inputSchema() != null && info.inputSchema().has("properties")) {
            JsonObject props = info.inputSchema().getAsJsonObject("properties");
            for (String candidate : new String[]{"message", "prompt", "query", "input", "text", "msg", "question"}) {
                if (props.has(candidate)) {
                    args.addProperty(candidate, prompt);
                    return args;
                }
            }
            if (!props.keySet().isEmpty()) {
                args.addProperty(props.keySet().iterator().next(), prompt);
                return args;
            }
        }
        args.addProperty("message", prompt);
        args.addProperty("prompt", prompt);
        return args;
    }

    private static String extractMcpContentText(JsonObject res) {
        if (res == null) return "";
        if (res.has("content") && res.get("content").isJsonArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonElement el : res.getAsJsonArray("content")) {
                if (el.isJsonObject() && el.getAsJsonObject().has("text")) {
                    if (!sb.isEmpty()) sb.append("\n");
                    sb.append(el.getAsJsonObject().get("text").getAsString());
                }
            }
            if (!sb.isEmpty()) return sb.toString();
        }
        return res.toString();
    }

    private static List<LlmModels.ToolParameter> parseSchemaParams(JsonObject schema) {
        List<LlmModels.ToolParameter> list = new ArrayList<>();
        if (schema == null || !schema.has("properties") || !schema.get("properties").isJsonObject()) {
            return list;
        }
        Set<String> required = new java.util.HashSet<>();
        if (schema.has("required") && schema.get("required").isJsonArray()) {
            for (JsonElement el : schema.getAsJsonArray("required")) {
                required.add(el.getAsString());
            }
        }
        JsonObject props = schema.getAsJsonObject("properties");
        for (Map.Entry<String, JsonElement> e : props.entrySet()) {
            if (!e.getValue().isJsonObject()) continue;
            JsonObject p = e.getValue().getAsJsonObject();
            String type = p.has("type") ? p.get("type").getAsString() : "string";
            String desc = p.has("description") ? p.get("description").getAsString() : e.getKey();
            list.add(new LlmModels.ToolParameter(e.getKey(), type, desc, required.contains(e.getKey())));
        }
        return list;
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
}
