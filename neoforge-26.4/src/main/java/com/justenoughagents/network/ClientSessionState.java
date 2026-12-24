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
import com.justenoughagents.llm.ChatContextCompressor;
import com.justenoughagents.llm.ContextTokenTracker;
import com.justenoughagents.llm.LlmClientFactory;
import com.justenoughagents.llm.LlmModels;
import com.justenoughagents.llm.LlmProviderType;
import com.justenoughagents.mcp.LocalMcpServer;
import com.justenoughagents.storage.StorageAggregator;
import net.minecraft.client.Minecraft;
import net.neoforged.fml.loading.FMLPaths;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Thread-safe client-side session state shared between SightHudOverlay, QuickAskScreen, JeaMainScreen, and /jeac CLI.
 * Persists each chat session to its own dedicated file <gameDir>/jea_local/chats/<safeSessionId>.json
 * alongside legacy <gameDir>/jea_local/chats.json for seamless migration.
 */
public final class ClientSessionState {
    private static final ClientSessionState INSTANCE = new ClientSessionState();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final int MAX_SAVED_SESSIONS = 30;
    public static final int MAX_CROSS_CHAT_MESSAGES = 20;
    public static final int MAX_CROSS_CHAT_CHARS = 4000;
    private static final java.util.regex.Pattern SAFE_SESSION_ID_PATTERN =
            java.util.regex.Pattern.compile("[a-zA-Z0-9_-]{1,64}");

    public static final class ChatSession {
        public final String id;
        public String title;
        public long updatedAtMs;
        public int lastReportedPromptTokens = -1;
        public final List<LlmModels.ChatMessage> messages = new ArrayList<>();

        public ChatSession(String id, String title, long updatedAtMs) {
            this.id = id;
            this.title = title;
            this.updatedAtMs = updatedAtMs;
        }
    }

    private final List<ChatSession> sessions = new ArrayList<>();
    private ChatSession activeSession;
    private boolean loadedFromDisk = false;
    private Path testGameDirOverride = null;

    private volatile String activeStatus = "";
    private volatile String activeThinking = "";
    private volatile String pendingStatusNotice = "";
    private volatile boolean busy = false;
    private volatile String draftChatText = "";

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

    private synchronized void ensureLoaded() {
        if (loadedFromDisk) return;
        loadedFromDisk = true;
        loadChatsFromDisk();
        if (sessions.isEmpty()) {
            ChatSession fresh = new ChatSession(newSessionId(), "New Chat", System.currentTimeMillis());
            sessions.add(fresh);
            activeSession = fresh;
            writeSessionContextFile(fresh);
        } else {
            sessions.sort(Comparator.comparingLong((ChatSession s) -> s.updatedAtMs).reversed());
            activeSession = sessions.get(0);
        }
    }

    public static boolean isValidSessionId(String sessionId) {
        return sessionId != null && SAFE_SESSION_ID_PATTERN.matcher(sessionId).matches();
    }

    public static String sanitizeSessionId(String rawId) {
        if (rawId == null || rawId.isBlank()) {
            return "";
        }
        String cleaned = rawId.replaceAll("[^a-zA-Z0-9_-]", "");
        return cleaned.length() > 64 ? cleaned.substring(0, 64) : cleaned;
    }

    public static Path resolveSessionFile(Path chatsDir, String sessionId) {
        if (!isValidSessionId(sessionId)) {
            throw new IllegalArgumentException("Invalid session ID (must match [a-zA-Z0-9_-]{1,64}): " + sessionId);
        }
        Path normalizedDir = chatsDir.toAbsolutePath().normalize();
        Path resolved = normalizedDir.resolve(sessionId + ".json").normalize();
        if (!resolved.startsWith(normalizedDir) || !normalizedDir.equals(resolved.getParent())) {
            throw new IllegalArgumentException("Path traversal rejected for session ID: " + sessionId);
        }
        return resolved;
    }

    public synchronized void setTestGameDir(Path gameDir) {
        this.testGameDirOverride = gameDir;
        this.sessions.clear();
        this.activeSession = null;
        this.loadedFromDisk = false;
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
        writeSessionContextFile(fresh);
        while (sessions.size() > MAX_SAVED_SESSIONS) {
            ChatSession evicted = sessions.remove(sessions.size() - 1);
            deleteSessionContextFile(evicted.id);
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

    public synchronized boolean renameSession(String id, String newTitle) {
        if (id == null || id.isBlank() || newTitle == null) {
            return false;
        }
        String cleaned = newTitle.replaceAll("\\s*[\\r\\n]+\\s*", " ").trim();
        if (cleaned.isEmpty()) {
            return false;
        }
        if (cleaned.length() > 40) {
            cleaned = cleaned.substring(0, 40).trim();
            if (cleaned.isEmpty()) {
                return false;
            }
        }
        ensureLoaded();
        for (ChatSession s : sessions) {
            if (s.id.equals(id)) {
                s.title = cleaned;
                s.updatedAtMs = System.currentTimeMillis();
                writeSessionContextFile(s);
                saveChatsToDiskAsync();
                return true;
            }
        }
        return false;
    }

    public synchronized void deleteSession(String sessionId) {
        ensureLoaded();
        sessions.removeIf(s -> s.id.equals(sessionId));
        deleteSessionContextFile(sessionId);
        if (sessions.isEmpty()) {
            ChatSession fresh = new ChatSession(newSessionId(), "New Chat", System.currentTimeMillis());
            sessions.add(fresh);
            activeSession = fresh;
            writeSessionContextFile(fresh);
        } else if (activeSession == null || activeSession.id.equals(sessionId)) {
            activeSession = sessions.get(0);
        }
        saveChatsToDiskAsync();
    }

    public synchronized List<LlmModels.ChatMessage> getChatHistory() {
        ensureLoaded();
        return new ArrayList<>(activeSession.messages);
    }

    /**
     * Clears all messages and resets reported prompt tokens for the active chat session,
     * keeping the session itself alive, leaving other chats untouched, and persisting
     * the empty dedicated context file.
     */
    public synchronized void clearActiveSessionContent() {
        ensureLoaded();
        activeSession.messages.clear();
        activeSession.lastReportedPromptTokens = -1;
        activeSession.updatedAtMs = System.currentTimeMillis();
        writeSessionContextFile(activeSession);
        saveChatsToDiskAsync();
    }

    public synchronized void persistActiveSession() {
        ensureLoaded();
        writeSessionContextFile(activeSession);
        saveChatsToDiskAsync();
    }

    public synchronized void clearChatHistory() {
        ensureLoaded();
        activeSession.messages.clear();
        activeSession.title = "New Chat";
        activeSession.lastReportedPromptTokens = -1;
        activeSession.updatedAtMs = System.currentTimeMillis();
        writeSessionContextFile(activeSession);
        saveChatsToDiskAsync();
    }

    public void pushNotice(String notice) {
        this.pendingStatusNotice = notice == null ? "" : notice;
    }

    public String consumeNotice() {
        String current = this.pendingStatusNotice;
        if (current != null && !current.isBlank()) {
            this.pendingStatusNotice = "";
            return current;
        }
        return "";
    }

    public ContextTokenTracker.TokenUsageSnapshot getActiveTokenUsage() {
        LlmProviderType provider = JeaClientConfig.ACTIVE_PROVIDER.get();
        String model = JeaClientConfig.resolveModel(provider);
        List<LlmModels.ChatMessage> history;
        int reported;
        synchronized (this) {
            ensureLoaded();
            history = new ArrayList<>(activeSession.messages);
            reported = activeSession.lastReportedPromptTokens;
        }
        int maxTokens = ContextTokenTracker.maxContextTokens(provider, model);
        int usedTokens = ContextTokenTracker.resolveUsedTokens(reported, AgentOrchestrator.DEFAULT_SYSTEM_PROMPT, history);
        return new ContextTokenTracker.TokenUsageSnapshot(usedTokens, maxTokens, reported > 0);
    }

    public String getActiveStatus() {
        return activeStatus;
    }

    public String getActiveThinking() {
        return activeThinking;
    }

    public String getDraftChatText() {
        return draftChatText;
    }

    public void setDraftChatText(String text) {
        this.draftChatText = text == null ? "" : text;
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
                writeSessionContextFile(activeSession);
                saveChatsToDiskAsync();
            }
            String sender = LocalMcpServer.getInstance().getConnectedClientName();
            String label = sender.isBlank() ? "MCP Agent" : sender;
            pushHudMessage(label, msg);
            mc.execute(() -> {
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
                        () -> mc.getSingleplayerServer() != null ? mc.getSingleplayerServer().getRecipeManager() : null,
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
        MinecraftRecipeSource source = MinecraftRecipeSource.getCached(
                mc.getSingleplayerServer() != null ? mc.getSingleplayerServer().getRecipeManager() : null,
                resolveBestRegistryAccess(mc));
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

        String shortTargetNote = optionalTarget != null
                ? "[Looking at: " + optionalTarget.toShortSummary() + "] "
                : "";
        String displayPrompt = shortTargetNote + userPrompt;
        String llmPrompt = optionalTarget != null
                ? "[Looking at: " + optionalTarget.toShortSummary() + "]\n(Call `inspect_target` if you need full NBT, blockstate properties, tags, or Jade data.)\n\n" + userPrompt
                : userPrompt;

        final ChatSession targetSession;
        final List<LlmModels.ChatMessage> historySnapshot;
        final int sessionReportedTokens;
        synchronized (this) {
            ensureLoaded();
            targetSession = activeSession;
            sessionReportedTokens = targetSession.lastReportedPromptTokens;
            if (targetSession.messages.isEmpty() || "New Chat".equals(targetSession.title)) {
                String cleanTitle = (optionalTarget != null ? optionalTarget.displayName() + ": " : "") + userPrompt.trim();
                cleanTitle = cleanTitle.replaceAll("\\s+", " ");
                targetSession.title = cleanTitle.length() > 36 ? cleanTitle.substring(0, 36) + "..." : cleanTitle;
            }
            targetSession.messages.add(LlmModels.ChatMessage.user(displayPrompt));
            targetSession.updatedAtMs = System.currentTimeMillis();
            // Move active session to top of sidebar list
            sessions.remove(targetSession);
            sessions.add(0, targetSession);
            historySnapshot = new ArrayList<>(targetSession.messages);
            if (!historySnapshot.isEmpty()) {
                historySnapshot.set(historySnapshot.size() - 1, LlmModels.ChatMessage.user(llmPrompt));
            }
            writeSessionContextFile(targetSession);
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
                () -> mc.getSingleplayerServer() != null ? mc.getSingleplayerServer().getRecipeManager() : null,
                () -> resolveBestRegistryAccess(mc),
                () -> mc.player,
                () -> mc.getSingleplayerServer() != null ? mc.getSingleplayerServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT) : null,
                16,
                25
        ));

        LlmModels.LlmConfig config = buildClientLlmConfig();
        if (config.providerType() != LlmProviderType.MCP_AGENT && JeaClientConfig.EXTERNAL_MCP_BRIDGE_TOOLS.get()) {
            com.justenoughagents.mcp.McpClient mcpClient = new com.justenoughagents.mcp.McpClient(com.justenoughagents.llm.LlmClientFactory.sharedHttpClient());
            tools.addAll(mcpClient.buildBridgedAgentTools(
                    JeaClientConfig.EXTERNAL_MCP_URL.get(),
                    JeaApiKeyStore.getExternalMcpToken()
            ));
        }
        final StringBuilder capturedThinking = new StringBuilder();
        boolean autoCompress = JeaClientConfig.isAutoCompressEnabled();
        int maxContextTokens = ContextTokenTracker.maxContextTokens(config.providerType(), config.model());
        int currentUsedTokens = ContextTokenTracker.resolveUsedTokens(
                sessionReportedTokens, AgentOrchestrator.DEFAULT_SYSTEM_PROMPT, historySnapshot);

        CompletableFuture<List<LlmModels.ChatMessage>> preparedHistoryFuture;
        if (ContextTokenTracker.shouldAutoCompress(autoCompress, currentUsedTokens, maxContextTokens, historySnapshot.size())) {
            preparedHistoryFuture = CompletableFuture.supplyAsync(() -> {
                activeStatus = "Auto-compressing chat context...";
                if (showInHud) {
                    pushHudMessage(optionalTarget != null ? optionalTarget.displayName() : "AI Agent", activeStatus);
                }
                ChatContextCompressor.CompressionResult res = ChatContextCompressor.compressHistory(
                        historySnapshot, config, LlmClientFactory.create(config.providerType()));
                if (res.compressed() && !res.messages().isEmpty()) {
                    synchronized (ClientSessionState.this) {
                        int keep = Math.min(ContextTokenTracker.KEEP_RECENT_MESSAGES, targetSession.messages.size());
                        List<LlmModels.ChatMessage> keptDisplay = new ArrayList<>(
                                targetSession.messages.subList(targetSession.messages.size() - keep, targetSession.messages.size()));
                        targetSession.messages.clear();
                        targetSession.messages.add(res.messages().get(0));
                        targetSession.messages.addAll(keptDisplay);
                        targetSession.lastReportedPromptTokens = -1;
                        targetSession.updatedAtMs = System.currentTimeMillis();
                        writeSessionContextFile(targetSession);
                        saveChatsToDiskAsync();
                    }
                    pushNotice("Auto-compressed " + res.compressedCount() + " earlier messages into [Context Handover Summary].");
                    return res.messages();
                }
                return historySnapshot;
            });
        } else {
            preparedHistoryFuture = CompletableFuture.completedFuture(historySnapshot);
        }

        return preparedHistoryFuture.thenCompose(preparedHistory -> AgentOrchestrator.runAgentAsync(
                config,
                preparedHistory,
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
                thinking -> {
                    synchronized (capturedThinking) {
                        capturedThinking.setLength(0);
                        if (thinking != null) capturedThinking.append(thinking);
                    }
                    activeThinking = thinking == null ? "" : thinking;
                },
                promptTokens -> {
                    synchronized (ClientSessionState.this) {
                        targetSession.lastReportedPromptTokens = promptTokens;
                    }
                }
        )).whenComplete((answer, err) -> {
            busy = false;
            activeStatus = "";
            String finalThinking;
            synchronized (capturedThinking) {
                finalThinking = capturedThinking.toString().trim();
            }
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
                writeSessionContextFile(targetSession);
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

    private Path getJeaLocalDir() {
        if (testGameDirOverride != null) {
            return testGameDirOverride.resolve("jea_local");
        }
        try {
            return FMLPaths.GAMEDIR.get().resolve("jea_local");
        } catch (Throwable ignored) {
            return Path.of("jea_local");
        }
    }

    private Path getChatsFilePath() {
        return getJeaLocalDir().resolve("chats.json");
    }

    public Path getChatsDirPath() {
        return getJeaLocalDir().resolve("chats");
    }

    private JsonObject serializeSession(ChatSession s) {
        JsonObject obj = new JsonObject();
        obj.addProperty("id", s.id);
        obj.addProperty("title", s.title);
        obj.addProperty("updatedAtMs", s.updatedAtMs);
        obj.addProperty("lastReportedPromptTokens", s.lastReportedPromptTokens);
        JsonArray msgs = new JsonArray();
        for (LlmModels.ChatMessage m : s.messages) {
            if (m.role() == LlmModels.Role.USER || m.role() == LlmModels.Role.ASSISTANT) {
                JsonObject mObj = new JsonObject();
                mObj.addProperty("role", m.role().name());
                mObj.addProperty("content", m.content() == null ? "" : m.content());
                if (m.thinking() != null && !m.thinking().isBlank()) {
                    mObj.addProperty("thinking", m.thinking());
                }
                msgs.add(mObj);
            }
        }
        obj.add("messages", msgs);
        return obj;
    }

    private ChatSession deserializeSession(JsonObject obj) {
        String rawId = obj.has("id") ? obj.get("id").getAsString() : "";
        String id = sanitizeSessionId(rawId);
        if (id.isEmpty()) {
            id = newSessionId();
        }
        String title = obj.has("title") ? obj.get("title").getAsString() : "Saved Chat";
        long updated = obj.has("updatedAtMs") ? obj.get("updatedAtMs").getAsLong() : System.currentTimeMillis();
        ChatSession session = new ChatSession(id, title, updated);
        if (obj.has("lastReportedPromptTokens") && !obj.get("lastReportedPromptTokens").isJsonNull()) {
            session.lastReportedPromptTokens = obj.get("lastReportedPromptTokens").getAsInt();
        }
        if (obj.has("messages") && obj.get("messages").isJsonArray()) {
            for (JsonElement mEl : obj.getAsJsonArray("messages")) {
                JsonObject mObj = mEl.getAsJsonObject();
                String roleStr = mObj.has("role") ? mObj.get("role").getAsString() : "USER";
                String content = mObj.has("content") ? mObj.get("content").getAsString() : "";
                String thinking = mObj.has("thinking") && !mObj.get("thinking").isJsonNull()
                        ? mObj.get("thinking").getAsString() : null;
                LlmModels.Role role = "ASSISTANT".equalsIgnoreCase(roleStr) ? LlmModels.Role.ASSISTANT : LlmModels.Role.USER;
                session.messages.add(role == LlmModels.Role.ASSISTANT
                        ? LlmModels.ChatMessage.assistant(content, thinking)
                        : LlmModels.ChatMessage.user(content));
            }
        }
        return session;
    }

    private void writeSessionContextFile(ChatSession s) {
        if (s == null || !isValidSessionId(s.id)) return;
        try {
            Path file = resolveSessionFile(getChatsDirPath(), s.id);
            Files.createDirectories(file.getParent());
            Files.writeString(file, GSON.toJson(serializeSession(s)), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
        }
    }

    private void deleteSessionContextFile(String sessionId) {
        if (!isValidSessionId(sessionId)) return;
        try {
            Path file = resolveSessionFile(getChatsDirPath(), sessionId);
            Files.deleteIfExists(file);
        } catch (Exception ignored) {
        }
    }

    private ChatSession readDedicatedSessionFile(Path file) {
        try {
            if (!Files.isRegularFile(file)) return null;
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            JsonElement parsed = JsonParser.parseString(raw);
            if (!parsed.isJsonObject()) return null;
            return deserializeSession(parsed.getAsJsonObject());
        } catch (Exception ignored) {
            return null;
        }
    }

    private void loadChatsFromDisk() {
        java.util.Map<String, ChatSession> byId = new java.util.LinkedHashMap<>();

        // 1. Load dedicated per-chat context files from <gameDir>/jea_local/chats/<safeSessionId>.json
        Path chatsDir = getChatsDirPath();
        if (Files.isDirectory(chatsDir)) {
            try (var stream = Files.list(chatsDir)) {
                stream.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".json"))
                        .forEach(p -> {
                            ChatSession s = readDedicatedSessionFile(p);
                            if (s != null) {
                                byId.put(s.id, s);
                            }
                        });
            } catch (Exception ignored) {
            }
        }

        // 2. Seamlessly migrate/load any legacy sessions from <gameDir>/jea_local/chats.json
        Path file = getChatsFilePath();
        if (Files.isRegularFile(file)) {
            try {
                String raw = Files.readString(file, StandardCharsets.UTF_8);
                JsonArray arr = JsonParser.parseString(raw).getAsJsonArray();
                for (JsonElement el : arr) {
                    if (!el.isJsonObject()) continue;
                    ChatSession session = deserializeSession(el.getAsJsonObject());
                    if (!byId.containsKey(session.id)) {
                        byId.put(session.id, session);
                        writeSessionContextFile(session);
                    }
                }
            } catch (Exception ignored) {
            }
        }

        sessions.addAll(byId.values());
    }

    public synchronized String listSavedChatsForTool() {
        ensureLoaded();
        if (sessions.isEmpty()) {
            return "No saved chats found.";
        }
        String activeId = activeSession != null ? activeSession.id : "";
        StringBuilder sb = new StringBuilder();
        sb.append("Saved chats (").append(sessions.size()).append("):\n");
        for (ChatSession s : sessions) {
            boolean isActive = s.id.equals(activeId);
            String preview = "(empty)";
            if (!s.messages.isEmpty()) {
                LlmModels.ChatMessage last = s.messages.get(s.messages.size() - 1);
                String text = last.content() == null ? "" : last.content().replaceAll("\\s+", " ").trim();
                if (!text.isEmpty()) {
                    preview = text.length() > 80 ? text.substring(0, 80) + "..." : text;
                }
            }
            sb.append("- id=").append(s.id)
                    .append(" | title=\"").append(s.title).append("\"")
                    .append(isActive ? " [ACTIVE]" : "")
                    .append(" | messages=").append(s.messages.size())
                    .append(" | preview=\"").append(preview).append("\"\n");
        }
        return sb.toString().trim();
    }

    public synchronized String readOtherChatForTool(String chatId, String query) {
        ensureLoaded();
        String trimmedId = chatId == null ? "" : chatId.trim();
        String trimmedQuery = query == null ? "" : query.trim();
        Path chatsDir = getChatsDirPath();

        ChatSession target = null;
        if (!trimmedId.isEmpty()) {
            if (!isValidSessionId(trimmedId)) {
                return "Error: Invalid chat_id '" + trimmedId
                        + "'. Path traversal and characters outside [a-zA-Z0-9_-] are rejected.";
            }
            Path file = resolveSessionFile(chatsDir, trimmedId);
            if (!Files.isRegularFile(file)) {
                return "No saved chat found with id '" + trimmedId + "'. Use action='list' to see available chats.";
            }
            target = readDedicatedSessionFile(file);
            if (target == null) {
                return "Failed to read saved chat '" + trimmedId + "'.";
            }
        } else if (!trimmedQuery.isEmpty()) {
            String lower = trimmedQuery.toLowerCase(java.util.Locale.ROOT);
            String activeId = activeSession != null ? activeSession.id : "";
            // Prefer non-active chats matching title, then non-active matching content, then active chat
            ChatSession matched = findSessionByQuery(lower, activeId, false);
            if (matched == null) {
                matched = findSessionByQuery(lower, activeId, true);
            }
            if (matched == null) {
                return "No saved chat matching query '" + trimmedQuery + "'. Use action='list' to see available chats.";
            }
            Path file = resolveSessionFile(chatsDir, matched.id);
            if (!Files.isRegularFile(file)) {
                writeSessionContextFile(matched);
            }
            target = readDedicatedSessionFile(file);
            if (target == null) {
                target = matched;
            }
        } else {
            return "Error: Provide 'chat_id' or 'query' to read a chat, or use action='list' to list saved chats.";
        }

        boolean isActive = activeSession != null && target.id.equals(activeSession.id);
        return formatSessionForTool(target, isActive);
    }

    private ChatSession findSessionByQuery(String lowerQuery, String activeId, boolean includeActiveOnly) {
        // First pass: title match
        for (ChatSession s : sessions) {
            boolean isActive = s.id.equals(activeId);
            if (includeActiveOnly != isActive) continue;
            if (s.title != null && s.title.toLowerCase(java.util.Locale.ROOT).contains(lowerQuery)) {
                return s;
            }
        }
        // Second pass: message content match
        for (ChatSession s : sessions) {
            boolean isActive = s.id.equals(activeId);
            if (includeActiveOnly != isActive) continue;
            for (LlmModels.ChatMessage m : s.messages) {
                if (m.content() != null && m.content().toLowerCase(java.util.Locale.ROOT).contains(lowerQuery)) {
                    return s;
                }
            }
        }
        return null;
    }

    private static String formatSessionForTool(ChatSession session, boolean isActive) {
        int total = session.messages.size();
        StringBuilder sb = new StringBuilder();
        sb.append("Chat [").append(session.id).append("] \"").append(session.title).append("\"")
                .append(isActive ? " [ACTIVE]" : "")
                .append(" (").append(total).append(" message(s))\n");
        if (total == 0) {
            sb.append("(This chat has no messages.)");
            return sb.toString();
        }
        int start = Math.max(0, total - MAX_CROSS_CHAT_MESSAGES);
        if (start > 0) {
            sb.append("[Showing latest ").append(MAX_CROSS_CHAT_MESSAGES)
                    .append(" of ").append(total).append(" messages; ")
                    .append(start).append(" earlier omitted]\n");
        }
        for (int i = start; i < total; i++) {
            LlmModels.ChatMessage m = session.messages.get(i);
            String role = m.role() == LlmModels.Role.ASSISTANT ? "Assistant" : "User";
            String content = m.content() == null ? "" : m.content();
            sb.append(role).append(": ").append(content).append("\n");
        }
        String out = sb.toString().trim();
        if (out.length() > MAX_CROSS_CHAT_CHARS) {
            String suffix = "\n...[truncated to " + MAX_CROSS_CHAT_CHARS + " chars]";
            out = out.substring(0, MAX_CROSS_CHAT_CHARS - suffix.length()) + suffix;
        }
        return out;
    }

    private void saveChatsToDiskAsync() {
        JsonArray arr = new JsonArray();
        for (ChatSession s : sessions) {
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
