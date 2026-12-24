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
import com.justenoughagents.crafting.CraftingTreeResult;
import com.justenoughagents.crafting.CraftingTreeSolver;
import com.justenoughagents.crafting.MinecraftRecipeSource;
import com.justenoughagents.llm.ContextTokenTracker;
import com.justenoughagents.llm.LlmClientFactory;
import com.justenoughagents.llm.LlmModels;
import com.justenoughagents.llm.LlmProviderType;
import com.justenoughagents.mcp.LocalMcpServer;
import com.justenoughagents.storage.StorageAggregator;
import net.minecraft.client.Minecraft;
import net.minecraftforge.fml.loading.FMLPaths;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Thread-safe client-side session state shared between SightHudOverlay, QuickAskScreen, JeaMainScreen, and /jeac CLI.
 * Persists saved chat conversations to <gameDir>/jea_local/chats.json.
 */
public final class ClientSessionState {
    private static final ClientSessionState INSTANCE = new ClientSessionState();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final int MAX_SAVED_SESSIONS = 30;
    public static final int MAX_CROSS_CHAT_MESSAGES = 20;
    public static final int MAX_CROSS_CHAT_CHARS = 4000;
    public static final int MAX_SESSION_TITLE_LENGTH = 40;
    private static final Pattern SAFE_SESSION_ID_PATTERN = Pattern.compile("[a-zA-Z0-9_-]{1,64}");

    public static final class ChatSession {
        public final String id;
        public String title;
        public long updatedAtMs;
        public final List<LlmModels.ChatMessage> messages = new ArrayList<>();
        public int lastPromptTokens = -1;
        public int lastPromptMessageCount = 0;

        public ChatSession(String id, String title, long updatedAtMs) {
            this.id = id;
            this.title = title;
            this.updatedAtMs = updatedAtMs;
        }
    }

    private final List<ChatSession> sessions = new ArrayList<>();
    private ChatSession activeSession;
    private boolean loadedFromDisk = false;
    private volatile Path customGameDirOverride = null;

    private volatile String activeStatus = "";
    private volatile String activeThinking = "";
    private volatile boolean busy = false;
    private volatile String pendingHandoverNotice = "";

    // Floating Sight HUD response card
    private volatile String hudTitle = "";
    private volatile String hudResponseText = "";
    private volatile long hudResponseTimestampMs = 0L;

    // Latest crafting tree result
    private volatile CraftingTreeResult lastCraftingResult = null;
    private volatile StorageAggregator.StorageSnapshot serverStorageSnapshot = StorageAggregator.StorageSnapshot.empty();

    private ClientSessionState() {
    }

    public static ClientSessionState getInstance() {
        return INSTANCE;
    }

    public synchronized void resetForTesting(Path gameDirOverride) {
        this.customGameDirOverride = gameDirOverride;
        this.sessions.clear();
        this.activeSession = null;
        this.loadedFromDisk = false;
    }

    public static boolean isValidSessionId(String sessionId) {
        return sessionId != null && SAFE_SESSION_ID_PATTERN.matcher(sessionId).matches();
    }

    public static String sanitizeSessionId(String rawId) {
        if (rawId == null || rawId.isBlank()) {
            return newSessionId();
        }
        String cleaned = rawId.replaceAll("[^a-zA-Z0-9_-]", "");
        if (cleaned.length() > 64) {
            cleaned = cleaned.substring(0, 64);
        }
        return cleaned.isEmpty() ? newSessionId() : cleaned;
    }

    public static Path getChatsDirectory(Path gameDir) {
        return gameDir.resolve("jea_local").resolve("chats");
    }

    public static Path resolveSessionFile(Path gameDir, String sessionId) {
        if (!isValidSessionId(sessionId)) {
            throw new IllegalArgumentException("Invalid session ID (allowed: [a-zA-Z0-9_-]): " + sessionId);
        }
        Path chatsDir = getChatsDirectory(gameDir).toAbsolutePath().normalize();
        Path resolved = chatsDir.resolve(sessionId + ".json").normalize();
        if (!resolved.startsWith(chatsDir) || !chatsDir.equals(resolved.getParent())) {
            throw new IllegalArgumentException("Path traversal rejected for session ID: " + sessionId);
        }
        return resolved;
    }

    private synchronized void ensureLoaded() {
        if (loadedFromDisk) return;
        loadedFromDisk = true;
        loadChatsFromDisk();
        if (sessions.isEmpty()) {
            ChatSession fresh = new ChatSession(newSessionId(), "New Chat", System.currentTimeMillis());
            sessions.add(fresh);
            activeSession = fresh;
        } else {
            sessions.sort(Comparator.comparingLong((ChatSession s) -> s.updatedAtMs).reversed());
            activeSession = sessions.get(0);
        }
    }

    private static String newSessionId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    public synchronized List<ChatSession> getSessions() {
        ensureLoaded();
        return new ArrayList<>(sessions);
    }

    public synchronized String getActiveSessionId() {
        ensureLoaded();
        return activeSession.id;
    }

    public synchronized ChatSession createNewSession() {
        ensureLoaded();
        // Reuse current session if it's already empty
        if (activeSession != null && activeSession.messages.isEmpty()) {
            return activeSession;
        }
        ChatSession fresh = new ChatSession(newSessionId(), "New Chat", System.currentTimeMillis());
        sessions.add(0, fresh);
        activeSession = fresh;
        while (sessions.size() > MAX_SAVED_SESSIONS) {
            ChatSession removed = sessions.remove(sessions.size() - 1);
            deleteDedicatedSessionFile(removed.id);
        }
        saveChatsToDiskAsync();
        return fresh;
    }

    public synchronized void selectSession(String sessionId) {
        ensureLoaded();
        for (ChatSession s : sessions) {
            if (s.id.equals(sessionId)) {
                activeSession = s;
                return;
            }
        }
    }

    public synchronized void deleteSession(String sessionId) {
        ensureLoaded();
        sessions.removeIf(s -> s.id.equals(sessionId));
        deleteDedicatedSessionFile(sessionId);
        if (sessions.isEmpty()) {
            ChatSession fresh = new ChatSession(newSessionId(), "New Chat", System.currentTimeMillis());
            sessions.add(fresh);
            activeSession = fresh;
        } else if (activeSession == null || activeSession.id.equals(sessionId)) {
            activeSession = sessions.get(0);
        }
        saveChatsToDiskAsync();
    }

    public synchronized boolean renameSession(String id, String newTitle) {
        ensureLoaded();
        if (id == null || id.isBlank() || newTitle == null) {
            return false;
        }
        String cleaned = newTitle.replaceAll("[\\r\\n]+", " ").replaceAll("\\s+", " ").trim();
        if (cleaned.isEmpty()) {
            return false;
        }
        if (cleaned.length() > MAX_SESSION_TITLE_LENGTH) {
            cleaned = cleaned.substring(0, MAX_SESSION_TITLE_LENGTH).trim();
        }
        if (cleaned.isEmpty()) {
            return false;
        }
        for (ChatSession s : sessions) {
            if (s.id.equals(id)) {
                s.title = cleaned;
                s.updatedAtMs = System.currentTimeMillis();
                writeDedicatedSessionFile(s);
                saveChatsToDiskAsync();
                return true;
            }
        }
        return false;
    }

    public synchronized List<LlmModels.ChatMessage> getChatHistory() {
        ensureLoaded();
        return new ArrayList<>(activeSession.messages);
    }

    public synchronized void clearActiveSessionContent() {
        ensureLoaded();
        activeSession.messages.clear();
        activeSession.lastPromptTokens = -1;
        activeSession.lastPromptMessageCount = 0;
        activeSession.updatedAtMs = System.currentTimeMillis();
        writeDedicatedSessionFile(activeSession);
        saveChatsToDiskAsync();
    }

    public synchronized void saveAllSessionsNow() {
        ensureLoaded();
        for (ChatSession s : sessions) {
            writeDedicatedSessionFile(s);
        }
        saveChatsToDiskAsync();
    }

    public synchronized String executeReadOtherChats(String action, String chatId, String query, int maxMessages) {
        ensureLoaded();
        for (ChatSession s : sessions) {
            writeDedicatedSessionFile(s);
        }
        return executeReadOtherChats(getGameDir(), activeSession != null ? activeSession.id : "", action, chatId, query, maxMessages);
    }

    public synchronized void clearChatHistory() {
        ensureLoaded();
        activeSession.messages.clear();
        activeSession.lastPromptTokens = -1;
        activeSession.lastPromptMessageCount = 0;
        activeSession.title = "New Chat";
        activeSession.updatedAtMs = System.currentTimeMillis();
        saveChatsToDiskAsync();
    }

    public synchronized ContextTokenTracker.TokenUsage getActiveSessionTokenUsage(LlmProviderType provider, String modelId) {
        ensureLoaded();
        int maxTokens = ContextTokenTracker.maxContextTokens(provider, modelId);
        int usedTokens = ContextTokenTracker.computeUsedTokens(
                activeSession.lastPromptTokens,
                activeSession.lastPromptMessageCount,
                AgentOrchestrator.DEFAULT_SYSTEM_PROMPT,
                activeSession.messages
        );
        return new ContextTokenTracker.TokenUsage(usedTokens, maxTokens);
    }

    public String consumeHandoverNotice() {
        String notice = pendingHandoverNotice;
        if (notice != null && !notice.isEmpty()) {
            pendingHandoverNotice = "";
            return notice;
        }
        return "";
    }

    public String getActiveStatus() {
        return activeStatus;
    }

    public String getActiveThinking() {
        return activeThinking;
    }

    public boolean isBusy() {
        return busy;
    }

    public void pushHudMessage(String title, String text) {
        this.hudTitle = title == null ? "JEA" : title;
        this.hudResponseText = text == null ? "" : text;
        this.hudResponseTimestampMs = System.currentTimeMillis();
    }

    public void dismissHudMessage() {
        this.hudResponseText = "";
        this.hudResponseTimestampMs = 0L;
    }

    public String getHudTitle() {
        return hudTitle;
    }

    public String getHudResponseText() {
        return hudResponseText;
    }

    public long getHudResponseTimestampMs() {
        return hudResponseTimestampMs;
    }

    public CraftingTreeResult getLastCraftingResult() {
        return lastCraftingResult;
    }

    public void setLastCraftingResult(CraftingTreeResult result) {
        this.lastCraftingResult = result;
    }

    public StorageAggregator.StorageSnapshot getServerStorageSnapshot() {
        return serverStorageSnapshot;
    }

    public void setServerStorageSnapshot(StorageAggregator.StorageSnapshot snapshot) {
        this.serverStorageSnapshot = snapshot == null ? StorageAggregator.StorageSnapshot.empty() : snapshot;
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
        if (!com.justenoughagents.config.JeaModpackConfig.isLocalMcpAllowed()) {
            return "Local MCP server is disabled by this modpack's config (config/justenoughagents-modpack.toml).";
        }
        Minecraft mc = Minecraft.getInstance();
        LocalMcpServer.getInstance().setUnsolicitedReplyHandler(msg -> {
            synchronized (this) {
                ensureLoaded();
                activeSession.messages.add(LlmModels.ChatMessage.assistant(msg));
                activeSession.updatedAtMs = System.currentTimeMillis();
                saveChatsToDiskAsync();
            }
            String sender = LocalMcpServer.getInstance().getConnectedClientName();
            String label = sender.isBlank() ? "MCP Agent" : sender;
            pushHudMessage(label, msg);
            mc.tell(() -> {
                if (mc.player != null) {
                    mc.player.sendSystemMessage(net.minecraft.network.chat.Component.literal("[" + label + "] " + msg));
                }
            });
        });
        return LocalMcpServer.getInstance().start(
                JeaClientConfig.MCP_PORT.get(),
                JeaApiKeyStore.getMcpServerAuthToken(),
                () -> JeaToolRegistry.buildDefaultTools(
                        () -> TargetInspector.inspectPlayerLook(mc.player, JeaClientConfig.INSPECT_REACH.get()),
                        () -> mc.level != null ? mc.level.getRecipeManager() : null,
                        () -> resolveBestRegistryAccess(mc),
                        () -> mc.player,
                        () -> mc.getSingleplayerServer() != null ? mc.getSingleplayerServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT) : null,
                        16,
                        25
                ),
                callable -> {
                    try {
                        return mc.submit(() -> {
                            try {
                                return callable.call();
                            } catch (Exception e) {
                                return "Tool error: " + e.getMessage();
                            }
                        }).get(10, java.util.concurrent.TimeUnit.SECONDS);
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
        MinecraftRecipeSource source = MinecraftRecipeSource.getCached(mc.level.getRecipeManager(), mc.level.registryAccess());
        CraftingTreeSolver solver = new CraftingTreeSolver(source);

        StorageAggregator.StorageSnapshot snap = StorageAggregator.StorageSnapshot.empty();
        if (subtractStorage) {
            if (!serverStorageSnapshot.totals().isEmpty()) {
                snap = serverStorageSnapshot;
            } else if (mc.player != null) {
                snap = StorageAggregator.collect(mc.player, 16);
            }
        }
        CraftingTreeResult result = solver.solve(normalized, quantity, snap.totals(), snap.byItemAndSource());
        this.lastCraftingResult = result;
        return result;
    }

    public CompletableFuture<String> submitPromptAsync(String userPrompt, TargetInspector.TargetInfo optionalTarget, boolean showInHud) {
        if (userPrompt == null || userPrompt.isBlank()) {
            return CompletableFuture.completedFuture("");
        }

        try {
            if (Minecraft.getInstance().getConnection() != null) {
                JeaNetwork.sendToServer(new JeaNetwork.StorageSyncRequestPacket());
            }
        } catch (Exception ignored) {
        }

        String enrichedPrompt = optionalTarget != null
                ? "[Target: " + optionalTarget.toShortSummary() + "]\n" + userPrompt
                : userPrompt;

        final ChatSession targetSession;
        final List<LlmModels.ChatMessage> historySnapshot;
        final int initialReportedTokens;
        final int initialReportedCount;
        synchronized (this) {
            ensureLoaded();
            targetSession = activeSession;
            if (targetSession.messages.isEmpty() || "New Chat".equals(targetSession.title)) {
                String cleanTitle = (optionalTarget != null ? optionalTarget.displayName() + ": " : "") + userPrompt.trim();
                cleanTitle = cleanTitle.replaceAll("\\s+", " ");
                targetSession.title = cleanTitle.length() > 36 ? cleanTitle.substring(0, 36) + "..." : cleanTitle;
            }
            targetSession.messages.add(LlmModels.ChatMessage.user(enrichedPrompt));
            targetSession.updatedAtMs = System.currentTimeMillis();
            // Move active session to top of sidebar list
            sessions.remove(targetSession);
            sessions.add(0, targetSession);
            historySnapshot = new ArrayList<>(targetSession.messages);
            initialReportedTokens = targetSession.lastPromptTokens;
            initialReportedCount = targetSession.lastPromptMessageCount;
            saveChatsToDiskAsync();
        }

        busy = true;
        activeStatus = "Contacting AI Agent...";
        activeThinking = "";
        if (showInHud) {
            pushHudMessage(optionalTarget != null ? optionalTarget.displayName() : "AI Agent", activeStatus);
        }

        Minecraft mc = Minecraft.getInstance();
        List<AgentTool> tools = new ArrayList<>(JeaToolRegistry.buildDefaultTools(
                () -> optionalTarget != null ? optionalTarget : TargetInspector.inspectPlayerLook(mc.player, JeaClientConfig.INSPECT_REACH.get()),
                () -> mc.level != null ? mc.level.getRecipeManager() : null,
                () -> resolveBestRegistryAccess(mc),
                () -> mc.player,
                () -> mc.getSingleplayerServer() != null ? mc.getSingleplayerServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT) : null,
                16,
                25
        ));

        LlmModels.LlmConfig config = buildClientLlmConfig();
        if (config.providerType() != LlmProviderType.MCP_AGENT && JeaClientConfig.EXTERNAL_MCP_BRIDGE_TOOLS.get()) {
            com.justenoughagents.mcp.McpClient mcpClient = new com.justenoughagents.mcp.McpClient(LlmClientFactory.sharedHttpClient());
            tools.addAll(mcpClient.buildBridgedAgentTools(
                    JeaClientConfig.EXTERNAL_MCP_URL.get(),
                    JeaApiKeyStore.getExternalMcpToken()
            ));
        }

        int maxContext = ContextTokenTracker.maxContextTokens(config.providerType(), config.model());
        int currentUsed = ContextTokenTracker.computeUsedTokens(
                initialReportedTokens,
                initialReportedCount,
                AgentOrchestrator.DEFAULT_SYSTEM_PROMPT,
                historySnapshot
        );
        boolean shouldCompress = JeaClientConfig.isAutoCompressChatEnabled()
                && ContextTokenTracker.shouldAutoCompress(currentUsed, maxContext, historySnapshot.size());

        CompletableFuture<List<LlmModels.ChatMessage>> preparedHistoryFuture = shouldCompress
                ? CompletableFuture.supplyAsync(() -> {
                    activeStatus = "Auto-compressing older chat context...";
                    if (showInHud) {
                        pushHudMessage(optionalTarget != null ? optionalTarget.displayName() : "AI Agent", activeStatus);
                    }
                    ContextTokenTracker.CompressionResult compressed = ContextTokenTracker.compressHistory(
                            historySnapshot,
                            config,
                            LlmClientFactory.create(config.providerType())
                    );
                    if (compressed.compressed()) {
                        synchronized (ClientSessionState.this) {
                            targetSession.messages.clear();
                            targetSession.messages.addAll(compressed.messages());
                            targetSession.lastPromptTokens = -1;
                            targetSession.lastPromptMessageCount = 0;
                            targetSession.updatedAtMs = System.currentTimeMillis();
                            saveChatsToDiskAsync();
                        }
                        pendingHandoverNotice = "Auto-compressed " + compressed.summarizedCount()
                                + " older messages into handover summary.";
                        return compressed.messages();
                    }
                    return historySnapshot;
                })
                : CompletableFuture.completedFuture(historySnapshot);

        return preparedHistoryFuture.thenCompose(effectiveHistory -> AgentOrchestrator.runAgentAsync(
                config,
                effectiveHistory,
                tools,
                JeaClientConfig.MAX_AGENT_STEPS.get(),
                status -> {
                    activeStatus = status;
                    if (showInHud) {
                        pushHudMessage(optionalTarget != null ? optionalTarget.displayName() : "AI Agent", status);
                    }
                },
                delta -> {
                    if (showInHud) {
                        pushHudMessage(optionalTarget != null ? optionalTarget.displayName() : "AI Agent", delta);
                    }
                },
                thinking -> activeThinking = thinking == null ? "" : thinking,
                reportedTokens -> {
                    synchronized (ClientSessionState.this) {
                        targetSession.lastPromptTokens = reportedTokens;
                        targetSession.lastPromptMessageCount = effectiveHistory.size();
                    }
                }
        )).whenComplete((answer, err) -> {
            String finalThinking = activeThinking;
            busy = false;
            activeStatus = "";
            activeThinking = "";
            String finalText;
            if (err != null) {
                finalText = com.justenoughagents.llm.LlmErrorTranslator.translate(
                        config.providerType().getDisplayName(), err);
            } else if (answer == null || answer.isBlank() || "null".equalsIgnoreCase(answer.trim())) {
                finalText = AgentOrchestrator.modelNotPluggedMessage();
            } else {
                finalText = answer;
            }
            synchronized (this) {
                targetSession.messages.add(LlmModels.ChatMessage.assistant(finalText, finalThinking));
                targetSession.updatedAtMs = System.currentTimeMillis();
                saveChatsToDiskAsync();
            }
            if (showInHud) {
                pushHudMessage(optionalTarget != null ? optionalTarget.displayName() : "AI Agent", finalText);
            }
        });
    }

    private static net.minecraft.core.RegistryAccess resolveBestRegistryAccess(Minecraft mc) {
        if (mc.getSingleplayerServer() != null) {
            return mc.getSingleplayerServer().registryAccess();
        }
        return mc.level != null ? mc.level.registryAccess() : null;
    }

    private Path getGameDir() {
        Path override = this.customGameDirOverride;
        if (override != null) {
            return override;
        }
        try {
            return FMLPaths.GAMEDIR.get();
        } catch (Throwable ignored) {
            return Path.of(".");
        }
    }

    private Path getChatsFilePath() {
        return getGameDir().resolve("jea_local").resolve("chats.json");
    }

    private Path getChatsDirPath() {
        return getChatsDirectory(getGameDir());
    }

    private static JsonObject serializeSession(ChatSession s) {
        JsonObject obj = new JsonObject();
        obj.addProperty("id", s.id);
        obj.addProperty("title", s.title);
        obj.addProperty("updatedAtMs", s.updatedAtMs);
        JsonArray msgs = new JsonArray();
        for (LlmModels.ChatMessage m : s.messages) {
            if (m.role() == LlmModels.Role.USER || m.role() == LlmModels.Role.ASSISTANT) {
                JsonObject mObj = new JsonObject();
                mObj.addProperty("role", m.role().name());
                mObj.addProperty("content", m.content() == null ? "" : m.content());
                if (m.hasThinking()) {
                    mObj.addProperty("thinking", m.thinking());
                }
                msgs.add(mObj);
            }
        }
        obj.add("messages", msgs);
        return obj;
    }

    private static ChatSession deserializeSession(JsonObject obj, String fallbackId) {
        String rawId = obj.has("id") && !obj.get("id").isJsonNull() ? obj.get("id").getAsString() : fallbackId;
        String safeId = sanitizeSessionId(rawId);
        String title = obj.has("title") && !obj.get("title").isJsonNull() ? obj.get("title").getAsString() : "Saved Chat";
        long updated = obj.has("updatedAtMs") && !obj.get("updatedAtMs").isJsonNull()
                ? obj.get("updatedAtMs").getAsLong() : System.currentTimeMillis();
        ChatSession session = new ChatSession(safeId, title, updated);
        if (obj.has("messages") && obj.get("messages").isJsonArray()) {
            for (JsonElement mEl : obj.getAsJsonArray("messages")) {
                if (!mEl.isJsonObject()) continue;
                JsonObject mObj = mEl.getAsJsonObject();
                String roleStr = mObj.has("role") ? mObj.get("role").getAsString() : "USER";
                String content = mObj.has("content") ? mObj.get("content").getAsString() : "";
                String thinking = mObj.has("thinking") && !mObj.get("thinking").isJsonNull()
                        ? mObj.get("thinking").getAsString() : "";
                LlmModels.Role role = "ASSISTANT".equalsIgnoreCase(roleStr) ? LlmModels.Role.ASSISTANT : LlmModels.Role.USER;
                session.messages.add(role == LlmModels.Role.ASSISTANT
                        ? LlmModels.ChatMessage.assistant(content, thinking)
                        : LlmModels.ChatMessage.user(content));
            }
        }
        return session;
    }

    private void writeDedicatedSessionFile(ChatSession session) {
        if (session == null) return;
        try {
            Path file = resolveSessionFile(getGameDir(), sanitizeSessionId(session.id));
            Files.createDirectories(file.getParent());
            Files.writeString(file, GSON.toJson(serializeSession(session)), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
        }
    }

    private void deleteDedicatedSessionFile(String sessionId) {
        if (!isValidSessionId(sessionId)) return;
        try {
            Path file = resolveSessionFile(getGameDir(), sessionId);
            Files.deleteIfExists(file);
        } catch (Exception ignored) {
        }
    }

    private static List<ChatSession> loadDedicatedSessionsFromDir(Path gameDir) {
        List<ChatSession> result = new ArrayList<>();
        Path chatsDir = getChatsDirectory(gameDir);
        if (!Files.isDirectory(chatsDir)) {
            return result;
        }
        try (Stream<Path> stream = Files.list(chatsDir)) {
            List<Path> files = stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".json"))
                    .toList();
            for (Path p : files) {
                String fname = p.getFileName().toString();
                String baseId = fname.substring(0, fname.length() - ".json".length());
                if (!isValidSessionId(baseId)) continue;
                try {
                    String raw = Files.readString(p, StandardCharsets.UTF_8);
                    JsonElement parsed = JsonParser.parseString(raw);
                    if (parsed.isJsonObject()) {
                        result.add(deserializeSession(parsed.getAsJsonObject(), baseId));
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        result.sort(Comparator.comparingLong((ChatSession s) -> s.updatedAtMs).reversed());
        return result;
    }

    public static String executeReadOtherChats(
            Path gameDir,
            String activeSessionId,
            String action,
            String chatId,
            String query,
            int maxMessages
    ) {
        String act = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        String cid = chatId == null ? "" : chatId.trim();
        String q = query == null ? "" : query.trim();

        boolean isList = "list".equals(act) || (act.isEmpty() && cid.isEmpty() && q.isEmpty());
        if (isList) {
            List<ChatSession> saved = loadDedicatedSessionsFromDir(gameDir);
            if (saved.isEmpty()) {
                return "No saved chats found.";
            }
            StringBuilder sb = new StringBuilder();
            sb.append("Saved chats (").append(saved.size()).append("):\n");
            for (ChatSession s : saved) {
                String activeTag = s.id.equals(activeSessionId) ? " [ACTIVE]" : "";
                String preview = "(empty)";
                if (!s.messages.isEmpty()) {
                    String last = s.messages.get(s.messages.size() - 1).content();
                    if (last != null && !last.isBlank()) {
                        String flat = last.replaceAll("\\s+", " ").trim();
                        preview = flat.length() > 80 ? flat.substring(0, 80) + "..." : flat;
                    }
                }
                sb.append("- id=").append(s.id).append(activeTag)
                        .append(" | title=\"").append(s.title).append("\"")
                        .append(" | messages=").append(s.messages.size())
                        .append(" | preview: ").append(preview).append("\n");
            }
            return truncateCrossChatOutput(sb.toString());
        }

        ChatSession target = null;
        if (!cid.isEmpty()) {
            if (!isValidSessionId(cid)) {
                return "Error: Invalid chat_id '" + cid + "'. Only [a-zA-Z0-9_-] characters are allowed (path traversal rejected).";
            }
            Path file;
            try {
                file = resolveSessionFile(gameDir, cid);
            } catch (IllegalArgumentException e) {
                return "Error: " + e.getMessage();
            }
            if (!Files.isRegularFile(file)) {
                return "No saved chat found with id '" + cid + "'.";
            }
            try {
                String raw = Files.readString(file, StandardCharsets.UTF_8);
                JsonElement parsed = JsonParser.parseString(raw);
                if (parsed.isJsonObject()) {
                    target = deserializeSession(parsed.getAsJsonObject(), cid);
                }
            } catch (Exception e) {
                return "Error reading chat '" + cid + "': " + e.getMessage();
            }
        } else if (!q.isEmpty()) {
            String lowerQ = q.toLowerCase(Locale.ROOT);
            List<ChatSession> saved = loadDedicatedSessionsFromDir(gameDir);
            ChatSession activeFallback = null;
            for (ChatSession s : saved) {
                boolean matches = s.id.toLowerCase(Locale.ROOT).contains(lowerQ)
                        || (s.title != null && s.title.toLowerCase(Locale.ROOT).contains(lowerQ));
                if (matches) {
                    if (!s.id.equals(activeSessionId)) {
                        target = s;
                        break;
                    } else if (activeFallback == null) {
                        activeFallback = s;
                    }
                }
            }
            if (target == null) {
                target = activeFallback;
            }
            if (target == null) {
                return "No saved chat matched query '" + q + "'.";
            }
        } else {
            return "Error: Provide chat_id or query to read a chat, or use action='list' to list saved chats.";
        }

        if (target == null) {
            return "No saved chat found.";
        }

        StringBuilder sb = new StringBuilder();
        String activeTag = target.id.equals(activeSessionId) ? " [ACTIVE]" : "";
        sb.append("Chat [").append(target.id).append("]").append(activeTag)
                .append(": ").append(target.title)
                .append(" (").append(target.messages.size()).append(" message(s))\n");
        if (target.messages.isEmpty()) {
            sb.append("(No messages in this chat.)");
            return sb.toString();
        }

        int limit = maxMessages > 0 ? Math.min(maxMessages, MAX_CROSS_CHAT_MESSAGES) : MAX_CROSS_CHAT_MESSAGES;
        int total = target.messages.size();
        int start = Math.max(0, total - limit);
        if (start > 0) {
            sb.append("(Showing latest ").append(total - start).append(" of ").append(total).append(" messages)\n");
        }
        for (int i = start; i < total; i++) {
            LlmModels.ChatMessage m = target.messages.get(i);
            sb.append("[").append(m.role().name()).append("] ")
                    .append(m.content() == null ? "" : m.content())
                    .append("\n");
        }
        return truncateCrossChatOutput(sb.toString());
    }

    private static String truncateCrossChatOutput(String text) {
        if (text == null) return "";
        if (text.length() <= MAX_CROSS_CHAT_CHARS) return text;
        String suffix = "\n... [truncated]";
        return text.substring(0, Math.max(0, MAX_CROSS_CHAT_CHARS - suffix.length())) + suffix;
    }

    private void loadChatsFromDisk() {
        Map<String, ChatSession> byId = new LinkedHashMap<>();
        Set<String> loadedFromDedicated = new HashSet<>();

        Path legacyFile = getChatsFilePath();
        if (Files.isRegularFile(legacyFile)) {
            try {
                String raw = Files.readString(legacyFile, StandardCharsets.UTF_8);
                JsonArray arr = JsonParser.parseString(raw).getAsJsonArray();
                for (JsonElement el : arr) {
                    if (!el.isJsonObject()) continue;
                    ChatSession session = deserializeSession(el.getAsJsonObject(), newSessionId());
                    byId.put(session.id, session);
                }
            } catch (Exception ignored) {
            }
        }

        for (ChatSession dedicated : loadDedicatedSessionsFromDir(getGameDir())) {
            byId.put(dedicated.id, dedicated);
            loadedFromDedicated.add(dedicated.id);
        }

        sessions.addAll(byId.values());

        // Migrate any legacy-only sessions to dedicated per-chat files
        for (ChatSession s : byId.values()) {
            if (!loadedFromDedicated.contains(s.id)) {
                writeDedicatedSessionFile(s);
            }
        }
    }

    private void saveChatsToDiskAsync() {
        JsonArray arr = new JsonArray();
        for (ChatSession s : sessions) {
            writeDedicatedSessionFile(s);
            arr.add(serializeSession(s));
        }
        String json = GSON.toJson(arr);
        Path file = getChatsFilePath();
        CompletableFuture.runAsync(() -> {
            try {
                Files.createDirectories(file.getParent());
                Files.writeString(file, json, StandardCharsets.UTF_8);
            } catch (Exception ignored) {
            }
        });
    }
}
