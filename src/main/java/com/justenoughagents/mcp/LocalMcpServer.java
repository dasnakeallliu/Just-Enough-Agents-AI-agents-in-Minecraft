package com.justenoughagents.mcp;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.justenoughagents.agent.AgentTool;
import com.justenoughagents.agent.SkillManager;
import com.justenoughagents.llm.LlmModels;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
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
 * Built-in localhost-only Model Context Protocol (MCP) JSON-RPC 2.0 HTTP server (127.0.0.1).
 * Allows external local agents (GrokBot, Claude Desktop, Cursor, OpenClaw, custom scripts)
 * to inspect and safely interact with the live Minecraft 1.20.1 world AND chat directly with
 * the player via the Connected MCP Bridge (get_player_messages / reply_to_player).
 */
public final class LocalMcpServer {
    private static final LocalMcpServer INSTANCE = new LocalMcpServer();
    private static final Gson GSON = new GsonBuilder().create();
    private static final String PROTOCOL_VERSION = "2024-11-05";

    public static final String MCP_SERVER_INSTRUCTIONS = """
            You are connected to a live Minecraft 1.20.1 Forge world via Just Enough Agents (JEA).
            HOW TO COMMUNICATE WITH THE PLAYER IN-GAME:
            1. Call `get_player_messages` with `{"wait_seconds": 20}` to receive messages typed by the player in the JEA Chat GUI or via `@bot <message>` in Minecraft chat.
            2. Use the live Minecraft tools (`inspect_target`, `get_player_status`, `scan_nearby_entities`, `scan_nearby_blocks`, `inspect_recipes`, `inspect_ore_dictionary`, `inspect_worldgen`, `inspect_quests`, `read_modpack_guide`, `calculate_crafting_tree`, `create_graph`, `stock_summary`, `search_modpack_scripts`, `propose_command`, `propose_mcfunction`, `propose_cc_lua`) to answer accurately or stage safe actions.
            3. ALWAYS send your answer back to the player using `reply_to_player(message="...")` so it appears directly in their Minecraft HUD and JEA Chat.
            4. If the player asked you to stay active as an in-game companion, loop back to `get_player_messages(wait_seconds=20)` after replying.
            5. Fair-Play Rule: In Survival/non-OP mode, world scan tools only return blocks, mobs, and players in direct line-of-sight (no X-Ray/ESP).
            """;

    public static final String STARTER_PROMPT_NAME = "minecraft_companion_loop";

    private volatile HttpServer server;
    private volatile int activePort = 25580;
    private volatile String authToken = "";
    private volatile Supplier<List<AgentTool>> toolSupplier;
    private volatile Function<Callable<String>, String> mainThreadExecutor;
    private volatile Supplier<Path> gameDirSupplier;
    private volatile Consumer<String> unsolicitedReplyHandler;

    // Connected client tracking + Player-to-MCP Chat Bridge
    private volatile String connectedClientName = "";
    private volatile long lastClientPingMs = 0L;
    private final BlockingQueue<String> playerInbox = new LinkedBlockingQueue<>();
    private volatile CompletableFuture<String> pendingReplyFuture = null;

    private LocalMcpServer() {
        Runtime.getRuntime().addShutdownHook(new Thread(this::stop, "JEA-MCP-Shutdown"));
    }

    public static LocalMcpServer getInstance() {
        return INSTANCE;
    }

    public void setUnsolicitedReplyHandler(Consumer<String> handler) {
        this.unsolicitedReplyHandler = handler;
    }

    public synchronized String start(
            int port,
            String bearerToken,
            Supplier<List<AgentTool>> toolSupplier,
            Function<Callable<String>, String> mainThreadExecutor,
            Supplier<Path> gameDirSupplier
    ) {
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
            http.setExecutor(Executors.newFixedThreadPool(6, r -> {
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
        if (s == null) {
            return "Local MCP server is not running.";
        }
        s.stop(0);
        this.server = null;
        this.connectedClientName = "";
        CompletableFuture<String> pending = this.pendingReplyFuture;
        if (pending != null && !pending.isDone()) {
            pending.complete("Local MCP server was stopped.");
        }
        return "Stopped Local MCP server.";
    }

    public boolean isRunning() {
        return this.server != null;
    }

    public int getActivePort() {
        return activePort;
    }

    public String getConnectedClientName() {
        return connectedClientName;
    }

    public String getStatusSummary(int configuredPort) {
        if (!isRunning()) {
            return "STOPPED (port " + configuredPort + ")";
        }
        String client = connectedClientName.isBlank() ? "waiting for client" : "client: " + connectedClientName;
        return "RUNNING at http://127.0.0.1:" + activePort + "/mcp (" + client + ")";
    }

    /**
     * Enqueues a message typed via `@bot` / `@jea` in normal Minecraft chat without blocking.
     */
    public void enqueuePlayerMessage(String playerMessage) {
        if (playerMessage != null && !playerMessage.isBlank()) {
            this.playerInbox.offer(playerMessage);
        }
    }

    public String buildStarterPromptText() {
        return """
                You are now my live Minecraft 1.20.1 Forge companion connected via the `just-enough-agents` MCP server.
                Please start listening for my in-game messages automatically:
                1. Call `get_player_messages` with `{"wait_seconds": 20}` right now.
                2. Whenever a message arrives, use the JEA Minecraft tools (`inspect_target`, `get_player_status`, `scan_nearby_entities`, `inspect_recipes`, `calculate_crafting_tree`, `stock_summary`, `search_modpack_scripts`, `propose_command`, `propose_cc_lua`, etc.) to inspect my live world and help me.
                3. Send every response back into Minecraft using `reply_to_player`.
                4. After replying (or if no message arrived yet), keep calling `get_player_messages(wait_seconds=20)` so you stay live in-game until I tell you to stop.
                """;
    }

    /**
     * Enqueues a message typed by the player in the Minecraft JEA Chat GUI for the connected MCP agent
     * (e.g. GrokBot) to read via `get_player_messages` and answer via `reply_to_player`.
     */
    public String sendPlayerMessageAndAwaitReply(String playerMessage, int timeoutSeconds) throws InterruptedException {
        if (!isRunning()) {
            return "Local MCP server is not running. Open Settings (Gear icon) and turn 'MCP: ON', then connect GrokBot to http://127.0.0.1:" + activePort + "/mcp.";
        }
        CompletableFuture<String> future = new CompletableFuture<>();
        this.pendingReplyFuture = future;
        this.playerInbox.offer(playerMessage);

        try {
            return future.get(Math.max(5, timeoutSeconds), TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException te) {
            String clientHint = connectedClientName.isBlank() ? "your MCP agent (e.g. GrokBot)" : connectedClientName;
            return "Queued your message in Local MCP inbox (http://127.0.0.1:" + activePort + "/mcp), waiting for "
                    + clientHint + " to call `get_player_messages` and `reply_to_player`. "
                    + "(Tip: tell " + clientHint + " to poll `get_player_messages` and respond via `reply_to_player`!)";
        } catch (Exception e) {
            return "MCP bridge error: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
        } finally {
            if (this.pendingReplyFuture == future) {
                this.pendingReplyFuture = null;
            }
        }
    }

    private List<AgentTool> buildBridgeTools() {
        List<AgentTool> bridge = new ArrayList<>();

        bridge.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "get_player_messages",
                        "Reads messages typed by the Minecraft player in the Just Enough Agents in-game Chat GUI. Optionally long-polls up to 25 seconds waiting for the next player message.",
                        List.of(
                                new LlmModels.ToolParameter("wait_seconds", "integer", "Optional seconds to wait for a new message (0-25, default 0)", false)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                int wait = args.has("wait_seconds") ? Math.min(25, Math.max(0, args.get("wait_seconds").getAsInt())) : 0;
                List<String> drained = new ArrayList<>();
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
                if (drained.isEmpty()) {
                    return "No new messages from player.";
                }
                return "Player message(s) from Minecraft JEA Chat:\n" + String.join("\n---\n", drained);
            }
        });

        bridge.add(new AgentTool() {
            @Override
            public LlmModels.ToolDefinition definition() {
                return new LlmModels.ToolDefinition(
                        "reply_to_player",
                        "Sends a reply from the connected MCP agent (e.g. GrokBot) directly into the player's Minecraft JEA Chat GUI and Sight HUD.",
                        List.of(
                                new LlmModels.ToolParameter("message", "string", "The reply text to display to the player in Minecraft", true)
                        )
                );
            }

            @Override
            public String execute(JsonObject args) {
                String msg = args.has("message") ? args.get("message").getAsString() : "";
                if (msg.isBlank()) return "Error: message is required.";
                CompletableFuture<String> pending = pendingReplyFuture;
                if (pending != null && !pending.isDone()) {
                    pending.complete(msg);
                    return "Delivered reply to player's active Minecraft JEA Chat.";
                }
                Consumer<String> handler = unsolicitedReplyHandler;
                if (handler != null) {
                    handler.accept(msg);
                }
                return "Posted message to player's Minecraft JEA Chat & Sight HUD.";
            }
        });

        return bridge;
    }

    public String buildClientConfigSnippet(int port, String token) {
        String url = "http://127.0.0.1:" + port + "/mcp";
        if (token != null && !token.isBlank()) {
            return "{\n  \"mcpServers\": {\n    \"just-enough-agents\": {\n      \"url\": \"" + url
                    + "\",\n      \"headers\": { \"Authorization\": \"Bearer " + token.trim() + "\" }\n    }\n  }\n}";
        }
        return "{\n  \"mcpServers\": {\n    \"just-enough-agents\": {\n      \"url\": \"" + url + "\"\n    }\n  }\n}";
    }

    private static final int MAX_REQUEST_BODY_BYTES = 1024 * 1024; // 1 MiB safety cap

    private void handleHealthEndpoint(HttpExchange exchange) throws IOException {
        if (!isAllowedLocalHostAndOrigin(exchange)) {
            sendJson(exchange, 403, "{\"error\":\"Forbidden: invalid Host or Origin header\"}");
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

        if (!authToken.isBlank()) {
            String header = exchange.getRequestHeaders().getFirst("Authorization");
            byte[] expected = ("Bearer " + authToken).getBytes(StandardCharsets.UTF_8);
            byte[] actual = header == null ? new byte[0] : header.getBytes(StandardCharsets.UTF_8);
            if (!java.security.MessageDigest.isEqual(expected, actual)) {
                sendJson(exchange, 401, "{\"jsonrpc\":\"2.0\",\"error\":{\"code\":-32001,\"message\":\"Unauthorized: invalid Bearer token\"}}");
                return;
            }
        }

        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, "{\"error\":\"Use POST /mcp with JSON-RPC 2.0\"}");
            return;
        }

        String requestBody;
        try (InputStream is = exchange.getRequestBody()) {
            byte[] bytes = readLimitedBytes(is, MAX_REQUEST_BODY_BYTES);
            if (bytes == null) {
                sendJson(exchange, 413, "{\"jsonrpc\":\"2.0\",\"error\":{\"code\":-32002,\"message\":\"Payload too large (max 1 MiB)\"}}");
                return;
            }
            requestBody = new String(bytes, StandardCharsets.UTF_8);
        }

        // Capture client name on initialize
        try {
            JsonObject parsed = JsonParser.parseString(requestBody).getAsJsonObject();
            lastClientPingMs = System.currentTimeMillis();
            if ("initialize".equals(parsed.has("method") ? parsed.get("method").getAsString() : "")
                    && parsed.has("params") && parsed.get("params").isJsonObject()) {
                JsonObject p = parsed.getAsJsonObject("params");
                if (p.has("clientInfo") && p.get("clientInfo").isJsonObject() && p.getAsJsonObject("clientInfo").has("name")) {
                    connectedClientName = p.getAsJsonObject("clientInfo").get("name").getAsString();
                }
            }
        } catch (Exception ignored) {
        }

        List<AgentTool> allTools = new ArrayList<>();
        if (toolSupplier != null) {
            allTools.addAll(toolSupplier.get());
        }
        allTools.addAll(buildBridgeTools());

        // Bridge tools run off the Minecraft main thread (especially long-polling get_player_messages!)
        Function<Callable<String>, String> safeExecutor = callable -> {
            if (mainThreadExecutor != null) {
                return mainThreadExecutor.apply(callable);
            }
            try {
                return callable.call();
            } catch (Exception e) {
                return "Error: " + e.getMessage();
            }
        };

        String responseJson = handleJsonRpc(requestBody, allTools, safeExecutor,
                gameDirSupplier != null ? gameDirSupplier.get() : null);

        if (responseJson == null) {
            exchange.sendResponseHeaders(202, -1);
            exchange.close();
            return;
        }
        sendJson(exchange, 200, responseJson);
    }

    /**
     * Pure JSON-RPC 2.0 MCP dispatcher (testable directly in JUnit without binding a socket).
     */
    public static String handleJsonRpc(
            String rawJson,
            List<AgentTool> tools,
            Function<Callable<String>, String> mainThreadExecutor,
            Path gameDir
    ) {
        JsonObject req;
        try {
            req = JsonParser.parseString(rawJson).getAsJsonObject();
        } catch (Exception e) {
            return GSON.toJson(errorResp(null, -32700, "Parse error: " + e.getMessage()));
        }

        JsonElement id = req.has("id") ? req.get("id") : null;
        String method = req.has("method") ? req.get("method").getAsString() : "";
        JsonObject params = (req.has("params") && req.get("params").isJsonObject())
                ? req.getAsJsonObject("params") : new JsonObject();

        if (method.startsWith("notifications/") && id == null) {
            return null;
        }

        return switch (method) {
            case "initialize" -> {
                JsonObject res = new JsonObject();
                res.addProperty("protocolVersion", PROTOCOL_VERSION);
                JsonObject caps = new JsonObject();
                caps.add("tools", new JsonObject());
                caps.add("resources", new JsonObject());
                caps.add("prompts", new JsonObject());
                res.add("capabilities", caps);
                JsonObject info = new JsonObject();
                info.addProperty("name", "just-enough-agents");
                info.addProperty("version", "1.0.0");
                res.add("serverInfo", info);
                res.addProperty("instructions", MCP_SERVER_INSTRUCTIONS);
                yield GSON.toJson(okResp(id, res));
            }
            case "prompts/list" -> {
                JsonArray arr = new JsonArray();
                JsonObject p = new JsonObject();
                p.addProperty("name", STARTER_PROMPT_NAME);
                p.addProperty("description", "Starts the live Minecraft in-game companion loop (auto-reads player messages via get_player_messages and replies via reply_to_player).");
                arr.add(p);
                JsonObject res = new JsonObject();
                res.add("prompts", arr);
                yield GSON.toJson(okResp(id, res));
            }
            case "prompts/get" -> {
                String pName = params.has("name") ? params.get("name").getAsString() : "";
                if (!STARTER_PROMPT_NAME.equals(pName)) {
                    yield GSON.toJson(errorResp(id, -32602, "Unknown prompt: " + pName));
                }
                JsonObject msg = new JsonObject();
                msg.addProperty("role", "user");
                JsonObject content = new JsonObject();
                content.addProperty("type", "text");
                content.addProperty("text", INSTANCE.buildStarterPromptText());
                msg.add("content", content);
                JsonArray msgs = new JsonArray();
                msgs.add(msg);
                JsonObject res = new JsonObject();
                res.addProperty("description", "Start live Minecraft companion loop with Just Enough Agents");
                res.add("messages", msgs);
                yield GSON.toJson(okResp(id, res));
            }
            case "ping" -> GSON.toJson(okResp(id, new JsonObject()));
            case "tools/list" -> {
                JsonArray arr = new JsonArray();
                if (tools != null) {
                    for (AgentTool t : tools) {
                        LlmModels.ToolDefinition def = t.definition();
                        JsonObject obj = new JsonObject();
                        obj.addProperty("name", def.name());
                        obj.addProperty("description", def.description());
                        obj.add("inputSchema", def.toJsonSchema());
                        arr.add(obj);
                    }
                }
                JsonObject res = new JsonObject();
                res.add("tools", arr);
                yield GSON.toJson(okResp(id, res));
            }
            case "tools/call" -> {
                String name = params.has("name") ? params.get("name").getAsString() : "";
                JsonObject args = (params.has("arguments") && params.get("arguments").isJsonObject())
                        ? params.getAsJsonObject("arguments") : new JsonObject();

                AgentTool target = null;
                if (tools != null) {
                    for (AgentTool t : tools) {
                        if (t.definition().name().equals(name)) {
                            target = t;
                            break;
                        }
                    }
                }
                if (target == null) {
                    yield GSON.toJson(errorResp(id, -32602, "Unknown tool: " + name));
                }

                final AgentTool finalTool = target;
                boolean runOffMainThread = "get_player_messages".equals(name) || "reply_to_player".equals(name);
                String output;
                boolean isError = false;
                try {
                    if (mainThreadExecutor != null && !runOffMainThread) {
                        output = mainThreadExecutor.apply(() -> finalTool.execute(args));
                    } else {
                        output = finalTool.execute(args);
                    }
                } catch (Exception e) {
                    output = "Tool error: " + e.getMessage();
                    isError = true;
                }

                JsonObject contentItem = new JsonObject();
                contentItem.addProperty("type", "text");
                contentItem.addProperty("text", output == null ? "" : output);
                JsonArray contentArr = new JsonArray();
                contentArr.add(contentItem);

                JsonObject res = new JsonObject();
                res.add("content", contentArr);
                res.addProperty("isError", isError);
                yield GSON.toJson(okResp(id, res));
            }
            case "resources/list" -> {
                JsonArray arr = new JsonArray();
                if (gameDir != null) {
                    if (com.justenoughagents.crafting.QuestAndPackInspector.findJeapackFile(gameDir).isPresent()) {
                        JsonObject packRes = new JsonObject();
                        packRes.addProperty("uri", "jea://modpack/jeapack.md");
                        packRes.addProperty("name", "Modpack Creator Guide (jeapack.md)");
                        packRes.addProperty("mimeType", "text/markdown");
                        packRes.addProperty("description", "Author-provided modpack notes, rules, and progression tips.");
                        arr.add(packRes);
                    }
                    for (SkillManager.SkillEntry s : SkillManager.listSkills(gameDir)) {
                        JsonObject r = new JsonObject();
                        r.addProperty("uri", "jea://skills/" + s.id());
                        r.addProperty("name", s.displayName());
                        r.addProperty("mimeType", "text/markdown");
                        r.addProperty("description", (s.enabled() ? "[Enabled] " : "[Disabled] ") + "SKILL.md stored in jea_local/skills/" + s.id());
                        arr.add(r);
                    }
                }
                JsonObject res = new JsonObject();
                res.add("resources", arr);
                yield GSON.toJson(okResp(id, res));
            }
            case "resources/read" -> {
                String uri = params.has("uri") ? params.get("uri").getAsString() : "";
                if ("jea://modpack/jeapack.md".equals(uri) && gameDir != null) {
                    String text = com.justenoughagents.crafting.QuestAndPackInspector.readJeapackGuide(gameDir, 12000);
                    if (text.isBlank()) {
                        yield GSON.toJson(errorResp(id, -32602, "jeapack.md not found"));
                    }
                    JsonObject item = new JsonObject();
                    item.addProperty("uri", uri);
                    item.addProperty("mimeType", "text/markdown");
                    item.addProperty("text", text);
                    JsonArray contents = new JsonArray();
                    contents.add(item);
                    JsonObject res = new JsonObject();
                    res.add("contents", contents);
                    yield GSON.toJson(okResp(id, res));
                }
                if (!uri.startsWith("jea://skills/") || gameDir == null) {
                    yield GSON.toJson(errorResp(id, -32602, "Unknown resource URI: " + uri));
                }
                String skillId = uri.substring("jea://skills/".length());
                SkillManager.SkillEntry found = null;
                for (SkillManager.SkillEntry s : SkillManager.listSkills(gameDir)) {
                    if (s.id().equals(skillId)) {
                        found = s;
                        break;
                    }
                }
                if (found == null) {
                    yield GSON.toJson(errorResp(id, -32602, "Skill not found: " + skillId));
                }
                JsonObject item = new JsonObject();
                item.addProperty("uri", uri);
                item.addProperty("mimeType", "text/markdown");
                item.addProperty("text", found.content());
                JsonArray contents = new JsonArray();
                contents.add(item);
                JsonObject res = new JsonObject();
                res.add("contents", contents);
                yield GSON.toJson(okResp(id, res));
            }
            default -> GSON.toJson(errorResp(id, -32601, "Method not found: " + method));
        };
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
        if (host != null && !host.isBlank()) {
            String h = host.trim().toLowerCase();
            boolean validHost = h.equals("127.0.0.1") || h.startsWith("127.0.0.1:")
                    || h.equals("localhost") || h.startsWith("localhost:")
                    || h.equals("[::1]") || h.startsWith("[::1]:");
            if (!validHost) {
                return false;
            }
        }
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        if (origin != null && !origin.isBlank()) {
            String o = origin.trim().toLowerCase();
            boolean validOrigin = o.equals("http://127.0.0.1") || o.startsWith("http://127.0.0.1:")
                    || o.equals("http://localhost") || o.startsWith("http://localhost:")
                    || o.equals("http://[::1]") || o.startsWith("http://[::1]:");
            if (!validOrigin) {
                return false;
            }
        }
        return true;
    }

    private static byte[] readLimitedBytes(InputStream is, int maxBytes) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int read;
        while ((read = is.read(buf)) != -1) {
            total += read;
            if (total > maxBytes) {
                return null;
            }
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
