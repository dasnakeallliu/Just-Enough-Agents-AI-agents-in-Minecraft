package com.justenoughagents.network;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.justenoughagents.agent.AgentOrchestrator;
import com.justenoughagents.agent.AgentTool;
import com.justenoughagents.agent.JeaToolRegistry;
import com.justenoughagents.agent.TargetInspector;
import com.justenoughagents.config.JeaApiKeyStore;
import com.justenoughagents.config.JeaClientConfig;
import com.justenoughagents.config.JeaModpackConfig;
import com.justenoughagents.crafting.CraftingTreeResult;
import com.justenoughagents.crafting.CraftingTreeSolver;
import com.justenoughagents.crafting.MinecraftRecipeSource;
import com.justenoughagents.llm.LlmErrorTranslator;
import com.justenoughagents.llm.LlmModels;
import com.justenoughagents.llm.LlmProviderType;
import com.justenoughagents.mcp.LocalMcpServer;
import com.justenoughagents.storage.StorageAggregator;
import com.justenoughagents.util.Java8Compat;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Util;
import net.minecraft.util.text.StringTextComponent;
import net.minecraftforge.fml.loading.FMLPaths;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public final class ClientSessionState {
    private static final ClientSessionState INSTANCE = new ClientSessionState();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final JsonParser PARSER = new JsonParser();

    public static final class ChatSession {
        public final String id;
        public String title;
        public long updatedAtMs;
        public final List<LlmModels.ChatMessage> messages = new ArrayList<LlmModels.ChatMessage>();

        public ChatSession(String id, String title, long updatedAtMs) {
            this.id = id; this.title = title; this.updatedAtMs = updatedAtMs;
        }
    }

    private final List<ChatSession> sessions = new ArrayList<ChatSession>();
    private ChatSession activeSession;
    private boolean chatsLoaded = false;

    private volatile boolean busy = false;
    private volatile String activeStatus = "";
    private volatile String hudTitle = "";
    private volatile String hudResponseText = "";
    private volatile long hudResponseTimestampMs = 0L;
    private volatile CraftingTreeResult lastCraftingResult;
    private volatile StorageAggregator.StorageSnapshot serverStorageSnapshot = StorageAggregator.StorageSnapshot.empty();

    private ClientSessionState() {
    }

    public static ClientSessionState getInstance() { return INSTANCE; }

    private synchronized void ensureLoaded() {
        if (chatsLoaded) return;
        chatsLoaded = true;
        loadChatsFromDisk();
        if (sessions.isEmpty()) createNewSession();
        else if (activeSession == null) activeSession = sessions.get(0);
    }

    public synchronized List<ChatSession> getSessions() {
        ensureLoaded();
        return new ArrayList<ChatSession>(sessions);
    }

    public synchronized String getActiveSessionId() {
        ensureLoaded();
        return activeSession.id;
    }

    public synchronized ChatSession createNewSession() {
        ensureLoaded();
        ChatSession s = new ChatSession("chat-" + UUID.randomUUID().toString().substring(0, 8), "New Chat", System.currentTimeMillis());
        sessions.add(0, s);
        activeSession = s;
        saveChatsToDiskAsync();
        return s;
    }

    public synchronized void selectSession(String id) {
        ensureLoaded();
        for (ChatSession s : sessions) {
            if (s.id.equals(id)) { activeSession = s; return; }
        }
    }

    public synchronized void deleteSession(String id) {
        ensureLoaded();
        sessions.removeIf(s -> s.id.equals(id));
        if (sessions.isEmpty()) createNewSession();
        else if (activeSession == null || activeSession.id.equals(id)) activeSession = sessions.get(0);
        saveChatsToDiskAsync();
    }

    public synchronized List<LlmModels.ChatMessage> getChatHistory() {
        ensureLoaded();
        return new ArrayList<LlmModels.ChatMessage>(activeSession.messages);
    }

    public boolean isBusy() { return busy; }
    public String getActiveStatus() { return activeStatus; }
    public String getHudTitle() { return hudTitle; }
    public String getHudResponseText() { return hudResponseText; }
    public long getHudResponseTimestampMs() { return hudResponseTimestampMs; }
    public CraftingTreeResult getLastCraftingResult() { return lastCraftingResult; }
    public StorageAggregator.StorageSnapshot getServerStorageSnapshot() { return serverStorageSnapshot; }
    public void setServerStorageSnapshot(StorageAggregator.StorageSnapshot snap) {
        this.serverStorageSnapshot = snap == null ? StorageAggregator.StorageSnapshot.empty() : snap;
    }

    public void pushHudMessage(String title, String message) {
        this.hudTitle = title == null ? "JEA" : title;
        this.hudResponseText = message == null ? "" : message;
        this.hudResponseTimestampMs = System.currentTimeMillis();
    }

    public void dismissHudMessage() {
        this.hudResponseText = "";
        this.hudResponseTimestampMs = 0L;
    }

    public LlmModels.LlmConfig buildClientLlmConfig() {
        LlmProviderType type = JeaClientConfig.ACTIVE_PROVIDER.get();
        return new LlmModels.LlmConfig(
                type,
                JeaClientConfig.resolveBaseUrl(type),
                JeaClientConfig.resolveApiKey(type),
                JeaClientConfig.resolveModel(type),
                JeaClientConfig.TEMPERATURE.get(),
                JeaClientConfig.MAX_TOKENS.get(),
                JeaClientConfig.REQUEST_TIMEOUT_SECONDS.get(),
                JeaClientConfig.THINKING_DEPTH.get()
        );
    }

    public String startLocalMcpServer() {
        if (!JeaModpackConfig.isLocalMcpAllowed()) {
            return "Local MCP server is disabled by modpack config.";
        }
        final Minecraft mc = Minecraft.getInstance();
        LocalMcpServer.getInstance().setUnsolicitedReplyHandler(msg -> {
            synchronized (ClientSessionState.this) {
                ensureLoaded();
                activeSession.messages.add(LlmModels.ChatMessage.assistant(msg));
                activeSession.updatedAtMs = System.currentTimeMillis();
                saveChatsToDiskAsync();
            }
            String sender = LocalMcpServer.getInstance().getConnectedClientName();
            String label = Java8Compat.isBlank(sender) ? "MCP Agent" : sender;
            pushHudMessage(label, msg);
            mc.execute(() -> {
                if (mc.player != null) {
                    mc.player.sendMessage(new StringTextComponent("[" + label + "] " + msg), Util.NIL_UUID);
                }
            });
        });
        return LocalMcpServer.getInstance().start(
                JeaClientConfig.MCP_PORT.get(),
                JeaApiKeyStore.getMcpServerAuthToken(),
                () -> JeaToolRegistry.buildDefaultTools(
                        () -> TargetInspector.inspectPlayerLook(mc.player, JeaClientConfig.INSPECT_REACH.get()),
                        () -> mc.level != null ? mc.level.getRecipeManager() : null,
                        () -> mc.player,
                        16, 25),
                callable -> {
                    try {
                        return mc.submit(() -> {
                            try { return callable.call(); } catch (Exception e) { return "Tool error: " + e.getMessage(); }
                        }).get(10, TimeUnit.SECONDS);
                    } catch (Exception e) {
                        return "Main-thread execution failed: " + e.getMessage();
                    }
                },
                () -> FMLPaths.GAMEDIR.get()
        );
    }

    public CraftingTreeResult computeClientCraftingTree(String itemId, long quantity, boolean subtractStorage) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return null;
        String normalized = itemId.contains(":") ? itemId.trim() : "minecraft:" + itemId.trim();
        MinecraftRecipeSource source = MinecraftRecipeSource.getCached(mc.level.getRecipeManager());
        CraftingTreeSolver solver = new CraftingTreeSolver(source);
        StorageAggregator.StorageSnapshot snap = StorageAggregator.StorageSnapshot.empty();
        if (subtractStorage) {
            if (!serverStorageSnapshot.totals().isEmpty()) snap = serverStorageSnapshot;
            else if (mc.player != null) snap = StorageAggregator.collect(mc.player, 16);
        }
        CraftingTreeResult result = solver.solve(normalized, quantity, snap.totals(), snap.byItemAndSource());
        this.lastCraftingResult = result;
        return result;
    }

    public CompletableFuture<String> submitPromptAsync(String userPrompt, final TargetInspector.TargetInfo optionalTarget, final boolean showInHud) {
        if (Java8Compat.isBlank(userPrompt)) return CompletableFuture.completedFuture("");
        try {
            if (Minecraft.getInstance().getConnection() != null) {
                JeaNetwork.sendToServer(new JeaNetwork.StorageSyncRequestPacket());
            }
        } catch (Exception ignored) {
        }
        String enriched = optionalTarget != null
                ? "[Looked-At Context]\n" + optionalTarget.toPromptContext() + "\n\n[User Question]\n" + userPrompt
                : userPrompt;

        final ChatSession targetSession;
        final List<LlmModels.ChatMessage> historySnapshot;
        synchronized (this) {
            ensureLoaded();
            targetSession = activeSession;
            if (targetSession.messages.isEmpty() || "New Chat".equals(targetSession.title)) {
                String cleanTitle = ((optionalTarget != null ? optionalTarget.displayName() + ": " : "") + userPrompt.trim()).replaceAll("\\s+", " ");
                targetSession.title = cleanTitle.length() > 36 ? cleanTitle.substring(0, 36) + "..." : cleanTitle;
            }
            targetSession.messages.add(LlmModels.ChatMessage.user(enriched));
            targetSession.updatedAtMs = System.currentTimeMillis();
            sessions.remove(targetSession);
            sessions.add(0, targetSession);
            historySnapshot = new ArrayList<LlmModels.ChatMessage>(targetSession.messages);
            saveChatsToDiskAsync();
        }

        busy = true;
        activeStatus = "Contacting AI Agent...";
        if (showInHud) pushHudMessage(optionalTarget != null ? optionalTarget.displayName() : "AI Agent", activeStatus);

        final Minecraft mc = Minecraft.getInstance();
        List<AgentTool> tools = JeaToolRegistry.buildDefaultTools(
                () -> optionalTarget != null ? optionalTarget : TargetInspector.inspectPlayerLook(mc.player, JeaClientConfig.INSPECT_REACH.get()),
                () -> mc.level != null ? mc.level.getRecipeManager() : null,
                () -> mc.player,
                16, 25);

        final LlmModels.LlmConfig config = buildClientLlmConfig();
        return AgentOrchestrator.runAgentAsync(
                config, historySnapshot, tools, JeaClientConfig.MAX_AGENT_STEPS.get(),
                status -> {
                    activeStatus = status;
                    if (showInHud) pushHudMessage(optionalTarget != null ? optionalTarget.displayName() : "AI Agent", status);
                },
                delta -> {
                    if (showInHud) pushHudMessage(optionalTarget != null ? optionalTarget.displayName() : "AI Agent", delta);
                }
        ).whenComplete((answer, err) -> {
            busy = false;
            activeStatus = "";
            String finalText;
            if (err != null) {
                finalText = LlmErrorTranslator.translate(config.providerType().getDisplayName(), err);
            } else if (Java8Compat.isBlank(answer) || "null".equalsIgnoreCase(answer.trim())) {
                finalText = AgentOrchestrator.modelNotPluggedMessage();
            } else {
                finalText = answer;
            }
            synchronized (ClientSessionState.this) {
                targetSession.messages.add(LlmModels.ChatMessage.assistant(finalText));
                targetSession.updatedAtMs = System.currentTimeMillis();
                saveChatsToDiskAsync();
            }
            if (showInHud) pushHudMessage(optionalTarget != null ? optionalTarget.displayName() : "AI Agent", finalText);
        });
    }

    private Path getChatsFilePath() {
        try { return FMLPaths.GAMEDIR.get().resolve("jea_local").resolve("chats.json"); }
        catch (Throwable ignored) { return Paths.get("jea_local", "chats.json"); }
    }

    private void loadChatsFromDisk() {
        Path file = getChatsFilePath();
        if (!Files.isRegularFile(file)) return;
        try {
            JsonObject root = PARSER.parse(Java8Compat.readString(file)).getAsJsonObject();
            if (!root.has("sessions") || !root.get("sessions").isJsonArray()) return;
            for (JsonElement el : root.getAsJsonArray("sessions")) {
                if (!el.isJsonObject()) continue;
                JsonObject o = el.getAsJsonObject();
                ChatSession s = new ChatSession(
                        o.has("id") ? o.get("id").getAsString() : UUID.randomUUID().toString(),
                        o.has("title") ? o.get("title").getAsString() : "Chat",
                        o.has("updatedAtMs") ? o.get("updatedAtMs").getAsLong() : 0L);
                if (o.has("messages") && o.get("messages").isJsonArray()) {
                    for (JsonElement mEl : o.getAsJsonArray("messages")) {
                        JsonObject m = mEl.getAsJsonObject();
                        String role = m.has("role") ? m.get("role").getAsString() : "USER";
                        String content = m.has("content") ? m.get("content").getAsString() : "";
                        s.messages.add("ASSISTANT".equals(role) ? LlmModels.ChatMessage.assistant(content) : LlmModels.ChatMessage.user(content));
                    }
                }
                sessions.add(s);
            }
            Collections.sort(sessions, Comparator.comparingLong((ChatSession a) -> a.updatedAtMs).reversed());
        } catch (Exception ignored) {
        }
    }

    private void saveChatsToDiskAsync() {
        final JsonObject root = new JsonObject();
        JsonArray arr = new JsonArray();
        synchronized (this) {
            int limit = Math.min(sessions.size(), 30);
            for (int i = 0; i < limit; i++) {
                ChatSession s = sessions.get(i);
                JsonObject o = new JsonObject();
                o.addProperty("id", s.id);
                o.addProperty("title", s.title);
                o.addProperty("updatedAtMs", s.updatedAtMs);
                JsonArray msgs = new JsonArray();
                for (LlmModels.ChatMessage m : s.messages) {
                    JsonObject mo = new JsonObject();
                    mo.addProperty("role", m.role().name());
                    mo.addProperty("content", m.content());
                    msgs.add(mo);
                }
                o.add("messages", msgs);
                arr.add(o);
            }
        }
        root.add("sessions", arr);
        CompletableFuture.runAsync(() -> {
            try {
                Path file = getChatsFilePath();
                if (file.getParent() != null) Files.createDirectories(file.getParent());
                Java8Compat.writeString(file, GSON.toJson(root));
            } catch (Exception ignored) {
            }
        });
    }
}
