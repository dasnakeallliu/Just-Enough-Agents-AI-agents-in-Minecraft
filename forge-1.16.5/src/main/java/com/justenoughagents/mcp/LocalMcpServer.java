package com.justenoughagents.mcp;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.justenoughagents.agent.AgentTool;
import com.justenoughagents.llm.LlmModels;
import com.justenoughagents.util.Java8Compat;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Localhost-only (127.0.0.1) MCP JSON-RPC 2.0 server (Java 8 compatible) with DNS-rebinding
 * Host/Origin protection, 1 MiB body limit, constant-time Bearer token check, and bidirectional
 * player inbox (`get_player_messages` / `reply_to_player`).
 */
public final class LocalMcpServer {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final JsonParser PARSER = new JsonParser();
    private static final String PROTOCOL_VERSION = "2025-03-26";
    private static final int MAX_REQUEST_BODY_BYTES = 1024 * 1024;

    private static final LocalMcpServer INSTANCE = new LocalMcpServer();

    private volatile HttpServer server;
    private volatile int activePort = 25580;
    private volatile String authToken = "";
    private volatile String connectedClientName = "";
    private volatile Supplier<List<AgentTool>> toolSupplier;
    private volatile Function<Callable<String>, String> mainThreadExecutor;
    private volatile Supplier<Path> gameDirSupplier;

    private final BlockingQueue<String> playerInbox = new LinkedBlockingQueue<String>();
    private volatile CompletableFuture<String> pendingReplyFuture;
    private volatile Consumer<String> unsolicitedReplyHandler;

    private LocalMcpServer() {
    }

    public static LocalMcpServer getInstance() { return INSTANCE; }

    public void setUnsolicitedReplyHandler(Consumer<String> handler) {
        this.unsolicitedReplyHandler = handler;
    }

    public synchronized String start(int port, String bearerToken,
                                     Supplier<List<AgentTool>> toolSupplier,
                                     Function<Callable<String>, String> mainThreadExecutor,
                                     Supplier<Path> gameDirSupplier) {
        if (isRunning()) {
            return "Local MCP server is already running at http://127.0.0.1:" + activePort + "/mcp";
        }
        this.toolSupplier = toolSupplier;
        this.mainThreadExecutor = mainThreadExecutor;
        this.gameDirSupplier = gameDirSupplier;
        this.authToken = bearerToken == null ? "" : bearerToken.trim();
        try {
            HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
            http.createContext("/mcp", this::handleMcpEndpoint);
            http.createContext("/health", this::handleHealthEndpoint);
            http.setExecutor(Executors.newFixedThreadPool(4, r -> {
                Thread t = new Thread(r, "JEA-Local-MCP");
                t.setDaemon(true);
                return t;
            }));
            http.start();
            this.server = http;
            this.activePort = port;
            return "Local MCP server started at http://127.0.0.1:" + port + "/mcp";
        } catch (IOException e) {
            return "Failed to start Local MCP server on port " + port + ": " + e.getMessage();
        }
    }

    public synchronized String stop() {
        HttpServer s = this.server;
        if (s == null) return "Local MCP server is not running.";
        s.stop(0);
        this.server = null;
        this.connectedClientName = "";
        CompletableFuture<String> pending = this.pendingReplyFuture;
        if (pending != null && !pending.isDone()) pending.complete("Local MCP server was stopped.");
        return "Stopped Local MCP server.";
    }

    public boolean isRunning() { return this.server != null; }
    public int getActivePort() { return activePort; }
    public String getConnectedClientName() { return connectedClientName; }

    public String getStatusSummary(int configuredPort) {
        if (!isRunning()) return "STOPPED (port " + configuredPort + ")";
        String client = Java8Compat.isBlank(connectedClientName) ? "waiting for client" : "client: " + connectedClientName;
        return "RUNNING at http://127.0.0.1:" + activePort + "/mcp (" + client + ")";
    }

    public void enqueuePlayerMessage(String playerMessage) {
        if (!Java8Compat.isBlank(playerMessage)) this.playerInbox.offer(playerMessage);
    }

    public String buildStarterPromptText() {
        return "You are now my live Minecraft 1.16.5 Forge companion connected via the `just-enough-agents` MCP server.\n"
                + "1. Call `get_player_messages` with `{\"wait_seconds\": 20}` right now.\n"
                + "2. Whenever a message arrives, use JEA tools to inspect my world and help me.\n"
                + "3. Send every response back into Minecraft using `reply_to_player`.\n"
                + "4. Keep calling `get_player_messages(wait_seconds=20)` so you stay live in-game until I tell you to stop.";
    }

    public String sendPlayerMessageAndAwaitReply(String playerMessage, int timeoutSeconds) throws InterruptedException {
        if (!isRunning()) {
            return "Local MCP server is not running. Open Settings (Gear icon) and turn 'MCP: ON'.";
        }
        CompletableFuture<String> future = new CompletableFuture<String>();
        this.pendingReplyFuture = future;
        this.playerInbox.offer(playerMessage);
        try {
            return future.get(Math.max(10, timeoutSeconds), TimeUnit.SECONDS);
        } catch (Exception e) {
            String client = Java8Compat.isBlank(connectedClientName) ? "your MCP agent" : connectedClientName;
            return "Queued message in Local MCP inbox (http://127.0.0.1:" + activePort + "/mcp); waiting for " + client + " to call `get_player_messages` and `reply_to_player`.";
        }
    }

    public String buildClientConfigSnippet(int port, String token) {
        String url = "http://127.0.0.1:" + port + "/mcp";
        if (!Java8Compat.isBlank(token)) {
            return "{\n  \"mcpServers\": {\n    \"just-enough-agents\": {\n      \"url\": \"" + url
                    + "\",\n      \"headers\": { \"Authorization\": \"Bearer " + token.trim() + "\" }\n    }\n  }\n}";
        }
        return "{\n  \"mcpServers\": {\n    \"just-enough-agents\": {\n      \"url\": \"" + url + "\"\n    }\n  }\n}";
    }

    private List<AgentTool> buildBridgeTools() {
        List<AgentTool> bridge = new ArrayList<AgentTool>();
        bridge.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "get_player_messages",
                        "Reads pending messages typed by the player in Minecraft JEA Chat or @bot chat.",
                        Java8Compat.listOf(new LlmModels.ToolParameter("wait_seconds", "integer", "Seconds to long-poll (0-25)", false))
                );
            }

            @Override
            public String execute(JsonObject args) {
                int wait = args.has("wait_seconds") ? Math.min(25, Math.max(0, args.get("wait_seconds").getAsInt())) : 0;
                List<String> drained = new ArrayList<String>();
                playerInbox.drainTo(drained);
                if (drained.isEmpty() && wait > 0) {
                    try {
                        String next = playerInbox.poll(wait, TimeUnit.SECONDS);
                        if (next != null) {
                            drained.add(next);
                            playerInbox.drainTo(drained);
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                if (drained.isEmpty()) return "No new messages from player.";
                return "Player message(s) from Minecraft:\n" + String.join("\n---\n", drained);
            }
        });
        bridge.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "reply_to_player",
                        "Sends a reply from the MCP agent directly into Minecraft JEA Chat and HUD.",
                        Java8Compat.listOf(new LlmModels.ToolParameter("message", "string", "Reply text", true))
                );
            }

            @Override
            public String execute(JsonObject args) {
                String msg = args.has("message") ? args.get("message").getAsString() : "";
                if (Java8Compat.isBlank(msg)) return "Error: message is required.";
                CompletableFuture<String> pending = pendingReplyFuture;
                if (pending != null && !pending.isDone()) {
                    pending.complete(msg);
                    return "Delivered reply to active Minecraft JEA Chat.";
                }
                Consumer<String> handler = unsolicitedReplyHandler;
                if (handler != null) handler.accept(msg);
                return "Posted message to Minecraft JEA Chat & HUD.";
            }
        });
        return bridge;
    }

    private void handleHealthEndpoint(HttpExchange exchange) throws IOException {
        if (!isAllowedLocalHostAndOrigin(exchange)) {
            sendJson(exchange, 403, "{\"error\":\"Forbidden: invalid Host or Origin\"}");
            return;
        }
        JsonObject health = new JsonObject();
        health.addProperty("status", "ok");
        health.addProperty("server", "just-enough-agents");
        health.addProperty("protocol", PROTOCOL_VERSION);
        health.addProperty("connectedClient", connectedClientName == null ? "" : connectedClientName);
        sendJson(exchange, 200, GSON.toJson(health));
    }

    private void handleMcpEndpoint(HttpExchange exchange) throws IOException {
        if (!isAllowedLocalHostAndOrigin(exchange)) {
            sendJson(exchange, 403, "{\"jsonrpc\":\"2.0\",\"error\":{\"code\":-32003,\"message\":\"Forbidden: non-localhost Host or Origin\"}}");
            return;
        }
        if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.getResponseHeaders().add("Access-Control-Allow-Origin", "http://127.0.0.1");
            exchange.getResponseHeaders().add("Access-Control-Allow-Methods", "POST, GET, OPTIONS");
            exchange.getResponseHeaders().add("Access-Control-Allow-Headers", "Content-Type, Authorization, Mcp-Session-Id");
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
            return;
        }
        if (!Java8Compat.isBlank(authToken)) {
            String header = exchange.getRequestHeaders().getFirst("Authorization");
            byte[] expected = ("Bearer " + authToken).getBytes(StandardCharsets.UTF_8);
            byte[] actual = header == null ? new byte[0] : header.getBytes(StandardCharsets.UTF_8);
            if (!MessageDigest.isEqual(expected, actual)) {
                sendJson(exchange, 401, "{\"jsonrpc\":\"2.0\",\"error\":{\"code\":-32001,\"message\":\"Unauthorized\"}}");
                return;
            }
        }
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, "{\"error\":\"Use POST /mcp with JSON-RPC 2.0\"}");
            return;
        }
        String requestBody;
        try (InputStream is = exchange.getRequestBody()) {
            byte[] bytes = Java8Compat.readLimitedBytes(is, MAX_REQUEST_BODY_BYTES);
            if (bytes == null) {
                sendJson(exchange, 413, "{\"jsonrpc\":\"2.0\",\"error\":{\"code\":-32002,\"message\":\"Payload too large\"}}");
                return;
            }
            requestBody = new String(bytes, StandardCharsets.UTF_8);
        }

        try {
            JsonObject parsed = PARSER.parse(requestBody).getAsJsonObject();
            if ("initialize".equals(parsed.has("method") ? parsed.get("method").getAsString() : "")
                    && parsed.has("params") && parsed.get("params").isJsonObject()) {
                JsonObject p = parsed.getAsJsonObject("params");
                if (p.has("clientInfo") && p.get("clientInfo").isJsonObject() && p.getAsJsonObject("clientInfo").has("name")) {
                    connectedClientName = p.getAsJsonObject("clientInfo").get("name").getAsString();
                }
            }
        } catch (Exception ignored) {
        }

        List<AgentTool> allTools = new ArrayList<AgentTool>();
        if (toolSupplier != null) allTools.addAll(toolSupplier.get());
        allTools.addAll(buildBridgeTools());

        String responseJson = handleJsonRpc(requestBody, allTools, mainThreadExecutor);
        if (responseJson == null) {
            exchange.sendResponseHeaders(202, -1);
            exchange.close();
            return;
        }
        sendJson(exchange, 200, responseJson);
    }

    public static String handleJsonRpc(String rawJson, List<AgentTool> tools, Function<Callable<String>, String> mainThreadExecutor) {
        JsonObject req;
        try {
            req = PARSER.parse(rawJson).getAsJsonObject();
        } catch (Exception e) {
            return GSON.toJson(errorResp(null, -32700, "Parse error: " + e.getMessage()));
        }
        JsonElement id = req.has("id") ? req.get("id") : null;
        String method = req.has("method") ? req.get("method").getAsString() : "";
        if (method.startsWith("notifications/")) return null;

        if ("initialize".equals(method)) {
            JsonObject result = new JsonObject();
            result.addProperty("protocolVersion", PROTOCOL_VERSION);
            JsonObject caps = new JsonObject();
            caps.add("tools", new JsonObject());
            result.add("capabilities", caps);
            JsonObject serverInfo = new JsonObject();
            serverInfo.addProperty("name", "just-enough-agents");
            serverInfo.addProperty("version", "1.0.0-1.16.5");
            result.add("serverInfo", serverInfo);
            result.addProperty("instructions", INSTANCE.buildStarterPromptText());
            return GSON.toJson(okResp(id, result));
        }
        if ("tools/list".equals(method)) {
            JsonArray arr = new JsonArray();
            if (tools != null) {
                for (AgentTool t : tools) {
                    JsonObject obj = new JsonObject();
                    obj.addProperty("name", t.definition().name());
                    obj.addProperty("description", t.definition().description());
                    obj.add("inputSchema", t.definition().toJsonSchema());
                    arr.add(obj);
                }
            }
            JsonObject result = new JsonObject();
            result.add("tools", arr);
            return GSON.toJson(okResp(id, result));
        }
        if ("tools/call".equals(method)) {
            JsonObject params = req.has("params") && req.get("params").isJsonObject() ? req.getAsJsonObject("params") : new JsonObject();
            String name = params.has("name") ? params.get("name").getAsString() : "";
            JsonObject args = params.has("arguments") && params.get("arguments").isJsonObject() ? params.getAsJsonObject("arguments") : new JsonObject();
            AgentTool found = null;
            if (tools != null) {
                for (AgentTool t : tools) {
                    if (t.definition().name().equals(name)) { found = t; break; }
                }
            }
            if (found == null) return GSON.toJson(errorResp(id, -32602, "Unknown tool: " + name));
            final AgentTool target = found;
            String out;
            try {
                if ("get_player_messages".equals(name) || "reply_to_player".equals(name) || mainThreadExecutor == null) {
                    out = target.execute(args);
                } else {
                    out = mainThreadExecutor.apply(() -> target.execute(args));
                }
            } catch (Exception e) {
                out = "Tool error: " + e.getMessage();
            }
            JsonObject contentItem = new JsonObject();
            contentItem.addProperty("type", "text");
            contentItem.addProperty("text", out == null ? "" : out);
            JsonArray content = new JsonArray();
            content.add(contentItem);
            JsonObject result = new JsonObject();
            result.add("content", content);
            return GSON.toJson(okResp(id, result));
        }
        return GSON.toJson(errorResp(id, -32601, "Method not found: " + method));
    }

    private static JsonObject okResp(JsonElement id, JsonObject result) {
        JsonObject resp = new JsonObject();
        resp.addProperty("jsonrpc", "2.0");
        if (id != null) resp.add("id", id);
        resp.add("result", result);
        return resp;
    }

    private static JsonObject errorResp(JsonElement id, int code, String msg) {
        JsonObject resp = new JsonObject();
        resp.addProperty("jsonrpc", "2.0");
        if (id != null) resp.add("id", id);
        JsonObject err = new JsonObject();
        err.addProperty("code", code);
        err.addProperty("message", msg);
        resp.add("error", err);
        return resp;
    }

    private static boolean isAllowedLocalHostAndOrigin(HttpExchange exchange) {
        String host = exchange.getRequestHeaders().getFirst("Host");
        if (!Java8Compat.isBlank(host)) {
            String h = host.trim().toLowerCase();
            boolean validHost = h.equals("127.0.0.1") || h.startsWith("127.0.0.1:")
                    || h.equals("localhost") || h.startsWith("localhost:")
                    || h.equals("[::1]") || h.startsWith("[::1]:");
            if (!validHost) return false;
        }
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        if (!Java8Compat.isBlank(origin)) {
            String o = origin.trim().toLowerCase();
            boolean validOrigin = o.equals("http://127.0.0.1") || o.startsWith("http://127.0.0.1:")
                    || o.equals("http://localhost") || o.startsWith("http://localhost:")
                    || o.equals("http://[::1]") || o.startsWith("http://[::1]:");
            if (!validOrigin) return false;
        }
        return true;
    }

    private static void sendJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}
