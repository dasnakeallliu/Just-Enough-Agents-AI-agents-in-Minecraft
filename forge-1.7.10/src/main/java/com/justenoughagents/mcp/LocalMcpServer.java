package com.justenoughagents.mcp;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.justenoughagents.agent.AgentTool;
import com.justenoughagents.llm.LlmModels;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Hardened localhost-only MCP server (http://127.0.0.1:<port>/mcp) in pure Java 8:
 * - Strict Host & Origin validation (anti-DNS-rebinding & anti-CSRF)
 * - 1 MiB request body cap & constant-time Bearer token comparison
 * - Bidirectional player chat inbox (get_player_messages / reply_to_player)
 */
public final class LocalMcpServer {
    private static final Gson GSON = new Gson();
    private static final String PROTOCOL_VERSION = "2025-03-26";
    private static final int MAX_BODY_BYTES = 1024 * 1024;
    private static final LocalMcpServer INSTANCE = new LocalMcpServer();

    private HttpServer server;
    private int activePort = 25580;
    private String authToken = "";
    private Supplier<List<AgentTool>> toolSupplier;
    private Function<Callable<String>, String> mainThreadExecutor;

    private final BlockingQueue<String> playerInbox = new LinkedBlockingQueue<String>();
    private volatile CompletableFuture<String> pendingReplyFuture;
    private volatile Consumer<String> unsolicitedReplyHandler;
    private volatile String connectedClientName = "";

    private LocalMcpServer() {
    }

    public static LocalMcpServer getInstance() { return INSTANCE; }

    public void setUnsolicitedReplyHandler(Consumer<String> handler) { this.unsolicitedReplyHandler = handler; }

    public synchronized String start(int port, String bearerToken,
                                     Supplier<List<AgentTool>> toolSupplier,
                                     Function<Callable<String>, String> mainThreadExecutor) {
        if (isRunning()) return "Local MCP server already running at http://127.0.0.1:" + activePort + "/mcp";
        this.toolSupplier = toolSupplier;
        this.mainThreadExecutor = mainThreadExecutor;
        this.authToken = bearerToken == null ? "" : bearerToken.trim();
        try {
            HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
            http.createContext("/mcp", this::handleMcpEndpoint);
            http.createContext("/health", this::handleHealthEndpoint);
            http.setExecutor(Executors.newFixedThreadPool(4, new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "JEA-Local-MCP");
                    t.setDaemon(true);
                    return t;
                }
            }));
            http.start();
            this.server = http;
            this.activePort = port;
            return "Local MCP server started at http://127.0.0.1:" + port + "/mcp";
        } catch (IOException e) {
            return "Failed to start Local MCP server: " + e.getMessage();
        }
    }

    public synchronized String stop() {
        HttpServer s = this.server;
        if (s == null) return "Local MCP server is not running.";
        s.stop(0);
        this.server = null;
        this.connectedClientName = "";
        CompletableFuture<String> pending = this.pendingReplyFuture;
        if (pending != null && !pending.isDone()) pending.complete("Local MCP server stopped.");
        return "Stopped Local MCP server.";
    }

    public boolean isRunning() { return this.server != null; }
    public String getConnectedClientName() { return connectedClientName; }

    public void enqueuePlayerMessage(String msg) {
        if (msg != null && !msg.trim().isEmpty()) playerInbox.offer(msg);
    }

    public String buildStarterPromptText() {
        return "You are my live Minecraft 1.12.2 Forge companion via the `just-enough-agents` MCP server.\n"
                + "1. Call `get_player_messages` with {\"wait_seconds\": 20} right now.\n"
                + "2. Use JEA tools to inspect my world and help me.\n"
                + "3. Reply back into Minecraft via `reply_to_player` and keep polling `get_player_messages`.";
    }

    public String buildClientConfigSnippet(int port, String token) {
        String url = "http://127.0.0.1:" + port + "/mcp";
        if (token != null && !token.trim().isEmpty()) {
            return "{\n  \"mcpServers\": {\n    \"just-enough-agents\": {\n      \"url\": \"" + url
                    + "\",\n      \"headers\": { \"Authorization\": \"Bearer " + token.trim() + "\" }\n    }\n  }\n}";
        }
        return "{\n  \"mcpServers\": {\n    \"just-enough-agents\": {\n      \"url\": \"" + url + "\"\n    }\n  }\n}";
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
        } catch (TimeoutException e) {
            return "Queued your message in Local MCP inbox (http://127.0.0.1:" + activePort
                    + "/mcp), waiting for MCP client to call `get_player_messages` and `reply_to_player`.";
        } catch (Exception e) {
            return "MCP bridge error: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
        } finally {
            if (this.pendingReplyFuture == future) this.pendingReplyFuture = null;
        }
    }

    private List<AgentTool> buildBridgeTools() {
        List<AgentTool> bridge = new ArrayList<AgentTool>();
        bridge.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("get_player_messages",
                        "Polls messages sent by the player in Minecraft JEA Chat or via @bot.",
                        Collections.singletonList(new LlmModels.ToolParameter("wait_seconds", "integer", "Long-poll seconds (0-25)", false)));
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
                return drained.isEmpty() ? "No new messages from player."
                        : "Player message(s):\n" + String.join("\n---\n", drained);
            }
        });
        bridge.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition("reply_to_player",
                        "Sends a reply from the MCP agent directly into Minecraft JEA Chat & HUD.",
                        Collections.singletonList(new LlmModels.ToolParameter("message", "string", "Reply text", true)));
            }
            @Override
            public String execute(JsonObject args) {
                String msg = args.has("message") ? args.get("message").getAsString() : "";
                if (msg.trim().isEmpty()) return "Error: message is required.";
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
            sendJson(exchange, 403, "{\"error\":\"Forbidden\"}");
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
        if (!authToken.isEmpty()) {
            String header = exchange.getRequestHeaders().getFirst("Authorization");
            byte[] expected = ("Bearer " + authToken).getBytes(StandardCharsets.UTF_8);
            byte[] actual = header == null ? new byte[0] : header.getBytes(StandardCharsets.UTF_8);
            if (!MessageDigest.isEqual(expected, actual)) {
                sendJson(exchange, 401, "{\"jsonrpc\":\"2.0\",\"error\":{\"code\":-32001,\"message\":\"Unauthorized\"}}");
                return;
            }
        }
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, "{\"error\":\"Use POST /mcp\"}");
            return;
        }
        byte[] bytes;
        try (InputStream is = exchange.getRequestBody()) {
            bytes = readLimitedBytes(is, MAX_BODY_BYTES);
        }
        if (bytes == null) {
            sendJson(exchange, 413, "{\"jsonrpc\":\"2.0\",\"error\":{\"code\":-32002,\"message\":\"Payload too large\"}}");
            return;
        }
        String body = new String(bytes, StandardCharsets.UTF_8);
        List<AgentTool> allTools = new ArrayList<AgentTool>();
        if (toolSupplier != null) allTools.addAll(toolSupplier.get());
        allTools.addAll(buildBridgeTools());

        String resp = handleJsonRpc(body, allTools, mainThreadExecutor);
        if (resp == null) {
            exchange.sendResponseHeaders(202, -1);
            exchange.close();
            return;
        }
        sendJson(exchange, 200, resp);
    }

    public String handleJsonRpc(String rawJson, List<AgentTool> tools, Function<Callable<String>, String> executor) {
        JsonObject req;
        try {
            req = new JsonParser().parse(rawJson).getAsJsonObject();
        } catch (Exception e) {
            return GSON.toJson(errorResp(null, -32700, "Parse error"));
        }
        JsonElement id = req.has("id") ? req.get("id") : null;
        String method = req.has("method") ? req.get("method").getAsString() : "";
        JsonObject params = req.has("params") && req.get("params").isJsonObject()
                ? req.getAsJsonObject("params") : new JsonObject();

        if ("notifications/initialized".equals(method)) return null;

        if ("initialize".equals(method)) {
            if (params.has("clientInfo") && params.get("clientInfo").isJsonObject()
                    && params.getAsJsonObject("clientInfo").has("name")) {
                connectedClientName = params.getAsJsonObject("clientInfo").get("name").getAsString();
            }
            JsonObject result = new JsonObject();
            result.addProperty("protocolVersion", PROTOCOL_VERSION);
            JsonObject caps = new JsonObject();
            caps.add("tools", new JsonObject());
            result.add("capabilities", caps);
            JsonObject info = new JsonObject();
            info.addProperty("name", "just-enough-agents");
            info.addProperty("version", "1.0.0-1.12.2");
            result.add("serverInfo", info);
            result.addProperty("instructions", buildStarterPromptText());
            return GSON.toJson(okResp(id, result));
        }

        if ("tools/list".equals(method)) {
            JsonArray arr = new JsonArray();
            for (AgentTool t : tools) {
                JsonObject o = new JsonObject();
                o.addProperty("name", t.definition().name());
                o.addProperty("description", t.definition().description());
                o.add("inputSchema", t.definition().toJsonSchema());
                arr.add(o);
            }
            JsonObject result = new JsonObject();
            result.add("tools", arr);
            return GSON.toJson(okResp(id, result));
        }

        if ("tools/call".equals(method)) {
            String name = params.has("name") ? params.get("name").getAsString() : "";
            final JsonObject toolArgs = params.has("arguments") && params.get("arguments").isJsonObject()
                    ? params.getAsJsonObject("arguments") : new JsonObject();
            Map<String, AgentTool> map = new LinkedHashMap<String, AgentTool>();
            for (AgentTool t : tools) map.put(t.definition().name(), t);
            final AgentTool target = map.get(name);
            if (target == null) return GSON.toJson(errorResp(id, -32602, "Unknown tool: " + name));
            String output;
            try {
                if ("get_player_messages".equals(name) || "reply_to_player".equals(name) || executor == null) {
                    output = target.execute(toolArgs);
                } else {
                    output = executor.apply(() -> target.execute(toolArgs));
                }
            } catch (Exception e) {
                output = "Tool error: " + e.getMessage();
            }
            JsonArray content = new JsonArray();
            JsonObject textObj = new JsonObject();
            textObj.addProperty("type", "text");
            textObj.addProperty("text", output == null ? "" : output);
            content.add(textObj);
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
        if (host != null && !host.trim().isEmpty()) {
            String h = host.trim().toLowerCase();
            if (!(h.equals("127.0.0.1") || h.startsWith("127.0.0.1:")
                    || h.equals("localhost") || h.startsWith("localhost:")
                    || h.equals("[::1]") || h.startsWith("[::1]:"))) return false;
        }
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        if (origin != null && !origin.trim().isEmpty()) {
            String o = origin.trim().toLowerCase();
            if (!(o.equals("http://127.0.0.1") || o.startsWith("http://127.0.0.1:")
                    || o.equals("http://localhost") || o.startsWith("http://localhost:")
                    || o.equals("http://[::1]") || o.startsWith("http://[::1]:"))) return false;
        }
        return true;
    }

    private static byte[] readLimitedBytes(InputStream is, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0, read;
        while ((read = is.read(buf)) != -1) {
            total += read;
            if (total > maxBytes) return null;
            out.write(buf, 0, read);
        }
        return out.toByteArray();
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
