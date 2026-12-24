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
import com.justenoughagents.llm.LlmClient;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
    private static final Pattern SAFE_SESSION_ID_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{1,64}$");
    public static final int MAX_READ_OTHER_CHAT_MESSAGES = 20;
    public static final int MAX_READ_OTHER_CHAT_CHARS = 4000;

    public static final class ChatSession {
        public final String id;
        public String title;
        public long updatedAtMs;
        public final List<LlmModels.ChatMessage> messages = new ArrayList<>();
        public int lastReportedPromptTokens = -1;
        public int lastReportedMessageCount = 0;

        public ChatSession(String id, String title, long updatedAtMs) {
            this.id = id;
            this.title = title;
            this.updatedAtMs = updatedAtMs;
        }
    }

    private final List<ChatSession> sessions = new ArrayList<>();
    private ChatSession activeSession;
    private boolean loadedFromDisk = false;
    private volatile Path customGameDir = null;

    private volatile String activeStatus = "";
    private volatile String liveThinking = "";
    private volatile boolean busy = false;
    private volatile String lastCompressionNotice = "";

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

    /**
     * Overrides the base game directory for unit tests and reloads state cleanly from that directory.
     */
    public synchronized void setGameDirForTesting(Path gameDir) {
        this.customGameDir = gameDir;
        this.sessions.clear();
        this.activeSession = null;
        this.loadedFromDisk = false;
    }

    private synchronized void ensureLoaded() {
        if (loadedFromDisk) return;
        loadedFromDisk = true;
        loadChatsFromDisk();
        if (sessions.isEmpty()) {
            ChatSession fresh = new ChatSession(newSessionId(), "New Chat", System.currentTimeMillis());
            sessions.add(fresh);
            activeSession = fresh;
            saveSessionContextSync(fresh);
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
            deleteSessionContextFile(removed.id);
        }
        saveSessionContextSync(fresh);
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

    /**
     * Renames an existing chat session: trims whitespace, collapses newlines, clamps to 40 chars,
     * ignores blank inputs, updates title & updatedAtMs, and immediately persists <gameDir>/jea_local/chats/<safeId>.json.
     */
    public synchronized boolean renameSession(String id, String newTitle) {
        if (id == null || id.isBlank() || newTitle == null) {
            return false;
        }
        String cleaned = newTitle.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
        if (cleaned.isEmpty()) {
            return false;
        }
        if (cleaned.length() > 40) {
            cleaned = cleaned.substring(0, 40).trim();
        }
        if (cleaned.isEmpty()) {
            return false;
        }
        ensureLoaded();
        for (ChatSession s : sessions) {
            if (s.id.equals(id)) {
                s.title = cleaned;
                s.updatedAtMs = System.currentTimeMillis();
                saveSessionContextSync(s);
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
            saveSessionContextSync(fresh);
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
     * Clears all messages and resets reported prompt tokens for the active chat session
     * while keeping the session itself alive, leaving other chats untouched, and persisting
     * the empty dedicated context file.
     */
    public synchronized void clearActiveSessionContent() {
        ensureLoaded();
        activeSession.messages.clear();
        activeSession.lastReportedPromptTokens = -1;
        activeSession.lastReportedMessageCount = 0;
        activeSession.updatedAtMs = System.currentTimeMillis();
        saveSessionContextSync(activeSession);
        saveChatsToDiskAsync();
    }

    public synchronized void clearChatHistory() {
        ensureLoaded();
        activeSession.messages.clear();
        activeSession.lastReportedPromptTokens = -1;
        activeSession.lastReportedMessageCount = 0;
        activeSession.title = "New Chat";
        activeSession.updatedAtMs = System.currentTimeMillis();
        saveSessionContextSync(activeSession);
        saveChatsToDiskAsync();
    }

    public synchronized int getUsedContextTokens() {
        ensureLoaded();
        int reported = activeSession.lastReportedPromptTokens;
        if (reported > 0) {
            int msgCount = activeSession.messages.size();
            if (msgCount == activeSession.lastReportedMessageCount) {
                return reported;
            }
            if (msgCount > activeSession.lastReportedMessageCount) {
                List<LlmModels.ChatMessage> delta = activeSession.messages.subList(activeSession.lastReportedMessageCount, msgCount);
                return reported + ContextTokenTracker.estimateContextTokens("", delta);
            }
        }
        return ContextTokenTracker.estimateContextTokens(AgentOrchestrator.DEFAULT_SYSTEM_PROMPT, activeSession.messages);
    }

    public int getMaxContextTokens() {
        LlmProviderType provider = JeaClientConfig.ACTIVE_PROVIDER.get();
        String model = JeaClientConfig.resolveModel(provider);
        return ContextTokenTracker.maxContextTokens(provider, model);
    }

    public String consumeCompressionNotice() {
        String notice = this.lastCompressionNotice;
        if (notice != null && !notice.isEmpty()) {
            this.lastCompressionNotice = "";
            return notice;
        }
        return "";
    }

    public String getActiveStatus() {
        return activeStatus;
    }

    public String getLiveThinking() {
        return liveThinking;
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
                saveSessionContextSync(activeSession);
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

        String enrichedPrompt = optionalTarget != null
                ? "[Look Target] " + optionalTarget.toShortSummary() + "\n" + userPrompt
                : userPrompt;

        final ChatSession targetSession;
        final List<LlmModels.ChatMessage> historySnapshot;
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
            saveSessionContextSync(targetSession);
            saveChatsToDiskAsync();
        }

        busy = true;
        activeStatus = "Contacting AI Agent...";
        liveThinking = "";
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
        final String[] capturedThinking = {""};
        final int preTurnReportedTokens;
        final int preTurnReportedCount;
        synchronized (this) {
            preTurnReportedTokens = targetSession.lastReportedPromptTokens;
            preTurnReportedCount = targetSession.lastReportedMessageCount;
        }

        return CompletableFuture.supplyAsync(() -> {
            List<LlmModels.ChatMessage> effectiveHistory = historySnapshot;
            if (JeaClientConfig.isAutoCompressChatEnabled()) {
                int maxCtx = ContextTokenTracker.maxContextTokens(config.providerType(), config.model());
                int usedTokens = preTurnReportedTokens > 0
                        ? (historySnapshot.size() > preTurnReportedCount
                            ? preTurnReportedTokens + ContextTokenTracker.estimateContextTokens("", historySnapshot.subList(preTurnReportedCount, historySnapshot.size()))
                            : preTurnReportedTokens)
                        : ContextTokenTracker.estimateContextTokens(AgentOrchestrator.DEFAULT_SYSTEM_PROMPT, historySnapshot);
                if (ContextTokenTracker.shouldAutoCompress(true, usedTokens, maxCtx, historySnapshot.size())) {
                    activeStatus = "Auto-compressing older chat history...";
                    ContextTokenTracker.CompressionResult comp = ContextTokenTracker.compressHistory(
                            historySnapshot,
                            older -> summarizeOlderMessagesViaLlm(config, older)
                    );
                    if (comp.compressed()) {
                        effectiveHistory = comp.messages();
                        synchronized (this) {
                            targetSession.messages.clear();
                            targetSession.messages.addAll(comp.messages());
                            targetSession.lastReportedPromptTokens = -1;
                            targetSession.lastReportedMessageCount = 0;
                            targetSession.updatedAtMs = System.currentTimeMillis();
                            saveSessionContextSync(targetSession);
                            saveChatsToDiskAsync();
                        }
                        String notice = "Auto-compressed " + comp.compressedMessageCount() + " older messages into handover summary.";
                        this.lastCompressionNotice = notice;
                        activeStatus = notice;
                    }
                }
            }
            return effectiveHistory;
        }).thenCompose(effectiveHistory -> AgentOrchestrator.runAgentAsync(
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
                thinking -> {
                    capturedThinking[0] = thinking == null ? "" : thinking;
                    liveThinking = capturedThinking[0];
                },
                reportedPromptTokens -> {
                    synchronized (this) {
                        targetSession.lastReportedPromptTokens = reportedPromptTokens;
                        targetSession.lastReportedMessageCount = targetSession.messages.size();
                    }
                }
        )).whenComplete((answer, err) -> {
            busy = false;
            activeStatus = "";
            liveThinking = "";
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
                targetSession.messages.add(LlmModels.ChatMessage.assistant(finalText, capturedThinking[0]));
                targetSession.updatedAtMs = System.currentTimeMillis();
                saveSessionContextSync(targetSession);
                saveChatsToDiskAsync();
            }
            if (showInHud) {
                pushHudMessage(optionalTarget != null ? optionalTarget.displayName() : "AI Agent", finalText);
            }
        });
    }

    private static String summarizeOlderMessagesViaLlm(LlmModels.LlmConfig config, List<LlmModels.ChatMessage> olderMessages) {
        if (config == null || config.providerType() == null
                || config.providerType() == LlmProviderType.MCP_AGENT
                || (config.providerType().requiresApiKey() && (config.apiKey() == null || config.apiKey().isBlank()))) {
            return null;
        }
        try {
            LlmClient client = LlmClientFactory.create(config.providerType());
            LlmModels.LlmConfig sumCfg = new LlmModels.LlmConfig(
                    config.providerType(),
                    config.baseUrl(),
                    config.apiKey(),
                    config.model(),
                    0.1,
                    Math.min(512, Math.max(256, config.maxTokens())),
                    Math.min(20, Math.max(10, config.timeoutSeconds())),
                    LlmModels.ThinkingDepth.OFF
            );
            LlmModels.LlmRequest req = new LlmModels.LlmRequest(
                    sumCfg,
                    ContextTokenTracker.buildSummarizationPrompt(olderMessages),
                    List.of()
            );
            LlmModels.LlmResponse resp = client.chat(req, null);
            return resp != null ? resp.text() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static net.minecraft.core.RegistryAccess resolveBestRegistryAccess(Minecraft mc) {
        if (mc.getSingleplayerServer() != null) {
            return mc.getSingleplayerServer().registryAccess();
        }
        return mc.level != null ? mc.level.registryAccess() : null;
    }

    public static boolean isValidSessionId(String sessionId) {
        return sessionId != null && SAFE_SESSION_ID_PATTERN.matcher(sessionId).matches();
    }

    public static String sanitizeSessionId(String rawSessionId) {
        if (rawSessionId == null || rawSessionId.isBlank()) {
            return newSessionId();
        }
        String cleaned = rawSessionId.replaceAll("[^a-zA-Z0-9_-]", "");
        if (cleaned.length() > 64) {
            cleaned = cleaned.substring(0, 64);
        }
        return cleaned.isEmpty() ? newSessionId() : cleaned;
    }

    public static Path resolveSessionContextFile(Path chatsDir, String sessionId) {
        if (!isValidSessionId(sessionId)) {
            throw new IllegalArgumentException("Invalid sessionId (only [a-zA-Z0-9_-] allowed): " + sessionId);
        }
        Path normalizedDir = chatsDir.toAbsolutePath().normalize();
        Path resolved = normalizedDir.resolve(sessionId + ".json").normalize();
        if (!resolved.startsWith(normalizedDir) || !normalizedDir.equals(resolved.getParent())) {
            throw new IllegalArgumentException("Path traversal rejected for sessionId: " + sessionId);
        }
        return resolved;
    }

    private Path getGameDir() {
        if (customGameDir != null) {
            return customGameDir;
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

    public Path getChatsDirPath() {
        return getGameDir().resolve("jea_local").resolve("chats");
    }

    public synchronized void persistSessionNow(ChatSession session) {
        if (session == null) return;
        saveSessionContextSync(session);
    }

    private void saveSessionContextSync(ChatSession session) {
        if (session == null) return;
        try {
            Path file = resolveSessionContextFile(getChatsDirPath(), session.id);
            Files.createDirectories(file.getParent());
            Files.writeString(file, GSON.toJson(serializeSession(session)), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
        }
    }

    private void deleteSessionContextFile(String sessionId) {
        if (!isValidSessionId(sessionId)) return;
        try {
            Path file = resolveSessionContextFile(getChatsDirPath(), sessionId);
            Files.deleteIfExists(file);
        } catch (Exception ignored) {
        }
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

    private static ChatSession parseSessionObject(JsonObject obj) {
        String rawId = obj.has("id") && !obj.get("id").isJsonNull() ? obj.get("id").getAsString() : "";
        String safeId = isValidSessionId(rawId) ? rawId : sanitizeSessionId(rawId);
        String title = obj.has("title") && !obj.get("title").isJsonNull() ? obj.get("title").getAsString() : "Saved Chat";
        long updated = obj.has("updatedAtMs") && !obj.get("updatedAtMs").isJsonNull()
                ? obj.get("updatedAtMs").getAsLong() : System.currentTimeMillis();
        ChatSession session = new ChatSession(safeId, title, updated);
        if (obj.has("messages") && obj.get("messages").isJsonArray()) {
            for (JsonElement mEl : obj.getAsJsonArray("messages")) {
                if (!mEl.isJsonObject()) continue;
                JsonObject mObj = mEl.getAsJsonObject();
                String roleStr = mObj.has("role") && !mObj.get("role").isJsonNull() ? mObj.get("role").getAsString() : "USER";
                String content = mObj.has("content") && !mObj.get("content").isJsonNull() ? mObj.get("content").getAsString() : "";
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

    private static ChatSession readSessionFromFile(Path file) throws Exception {
        String raw = Files.readString(file, StandardCharsets.UTF_8);
        return parseSessionObject(JsonParser.parseString(raw).getAsJsonObject());
    }

    public String readOtherChats(String action, String chatId, String query, int maxMessages) {
        List<ChatSession> snapshot;
        String activeId;
        synchronized (this) {
            ensureLoaded();
            snapshot = new ArrayList<>(sessions);
            activeId = activeSession != null ? activeSession.id : "";
        }

        String normAction = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        String normChatId = chatId == null ? "" : chatId.trim();
        String normQuery = query == null ? "" : query.trim();
        if (normAction.isEmpty()) {
            normAction = (normChatId.isEmpty() && normQuery.isEmpty()) ? "list" : "read";
        }

        Path chatsDir = getChatsDirPath();

        if ("list".equals(normAction)) {
            if (snapshot.isEmpty()) {
                return "No saved chats found.";
            }
            StringBuilder sb = new StringBuilder();
            sb.append("Saved chats (").append(snapshot.size()).append("):\n");
            for (ChatSession s : snapshot) {
                String preview = "(empty)";
                if (!s.messages.isEmpty()) {
                    String last = s.messages.get(s.messages.size() - 1).content();
                    if (last != null && !last.isBlank()) {
                        String flat = last.replaceAll("\\s+", " ").trim();
                        preview = flat.length() > 80 ? flat.substring(0, 80) + "..." : flat;
                    }
                }
                sb.append(" - id=").append(s.id)
                        .append(s.id.equals(activeId) ? " [ACTIVE]" : "")
                        .append(" | title=\"").append(s.title).append("\"")
                        .append(" | messages=").append(s.messages.size())
                        .append(" | preview: ").append(preview)
                        .append("\n");
            }
            return sb.toString().trim();
        }

        if ("read".equals(normAction)) {
            int limit = Math.min(MAX_READ_OTHER_CHAT_MESSAGES,
                    Math.max(1, maxMessages <= 0 ? MAX_READ_OTHER_CHAT_MESSAGES : maxMessages));

            if (!normChatId.isEmpty()) {
                if (!isValidSessionId(normChatId)) {
                    return "Error: Invalid chat_id '" + normChatId + "' — path traversal or illegal characters rejected. Only [a-zA-Z0-9_-] characters are allowed.";
                }
                try {
                    Path file = resolveSessionContextFile(chatsDir, normChatId);
                    if (!Files.isRegularFile(file)) {
                        return "Chat session '" + normChatId + "' not found.";
                    }
                    ChatSession loaded = readSessionFromFile(file);
                    return formatReadChatResult(loaded, activeId, limit);
                } catch (IllegalArgumentException iae) {
                    return "Error: " + iae.getMessage();
                } catch (Exception e) {
                    return "Failed to read chat '" + normChatId + "': " + e.getMessage();
                }
            }

            if (!normQuery.isEmpty()) {
                String qLower = normQuery.toLowerCase(Locale.ROOT);
                ChatSession matched = null;
                // Prefer non-active chats first when searching by query
                for (ChatSession s : snapshot) {
                    if (!s.id.equals(activeId) && matchesChatQuery(s, qLower)) {
                        matched = s;
                        break;
                    }
                }
                if (matched == null) {
                    for (ChatSession s : snapshot) {
                        if (matchesChatQuery(s, qLower)) {
                            matched = s;
                            break;
                        }
                    }
                }
                if (matched == null) {
                    return "No saved chat matched query '" + normQuery + "'.";
                }
                try {
                    Path file = resolveSessionContextFile(chatsDir, matched.id);
                    ChatSession loaded = Files.isRegularFile(file) ? readSessionFromFile(file) : matched;
                    return formatReadChatResult(loaded, activeId, limit);
                } catch (Exception e) {
                    return "Failed to read chat '" + matched.id + "': " + e.getMessage();
                }
            }

            return "Error: Provide chat_id or query when action='read', or use action='list' to list saved chats.";
        }

        return "Error: Unknown action '" + normAction + "'. Use 'list' or 'read'.";
    }

    private static boolean matchesChatQuery(ChatSession s, String qLower) {
        if (s.id != null && s.id.toLowerCase(Locale.ROOT).contains(qLower)) return true;
        return s.title != null && s.title.toLowerCase(Locale.ROOT).contains(qLower);
    }

    private static String formatReadChatResult(ChatSession session, String activeId, int maxMessages) {
        int total = session.messages.size();
        int start = Math.max(0, total - maxMessages);
        int shown = total - start;

        StringBuilder sb = new StringBuilder();
        sb.append("=== Chat: ").append(session.title).append(" (id: ").append(session.id).append(")");
        if (session.id.equals(activeId)) {
            sb.append(" [ACTIVE]");
        }
        sb.append(" ===\n");
        sb.append("Messages: ").append(total).append(" (showing last ").append(shown).append(")\n");

        if (total == 0) {
            sb.append("(Chat is empty.)");
        } else {
            for (int i = start; i < total; i++) {
                LlmModels.ChatMessage m = session.messages.get(i);
                String roleLabel = m.role() == LlmModels.Role.ASSISTANT ? "ASSISTANT" : "USER";
                sb.append("[").append(roleLabel).append("]: ")
                        .append(m.content() == null ? "" : m.content())
                        .append("\n");
            }
        }

        String out = sb.toString().trim();
        if (out.length() > MAX_READ_OTHER_CHAT_CHARS) {
            String suffix = "\n...(truncated at " + MAX_READ_OTHER_CHAT_CHARS + " chars)";
            out = out.substring(0, Math.max(0, MAX_READ_OTHER_CHAT_CHARS - suffix.length())) + suffix;
        }
        return out;
    }

    private void loadChatsFromDisk() {
        Map<String, ChatSession> byId = new LinkedHashMap<>();

        // 1. Load dedicated per-chat files from <gameDir>/jea_local/chats/<safeSessionId>.json
        Path chatsDir = getChatsDirPath();
        if (Files.isDirectory(chatsDir)) {
            try (Stream<Path> stream = Files.list(chatsDir)) {
                List<Path> files = stream.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".json")).toList();
                for (Path p : files) {
                    try {
                        ChatSession s = readSessionFromFile(p);
                        byId.put(s.id, s);
                    } catch (Exception ignored) {
                    }
                }
            } catch (Exception ignored) {
            }
        }

        // 2. Seamlessly load & migrate any sessions from legacy <gameDir>/jea_local/chats.json
        Path legacyFile = getChatsFilePath();
        if (Files.isRegularFile(legacyFile)) {
            try {
                String raw = Files.readString(legacyFile, StandardCharsets.UTF_8);
                JsonArray arr = JsonParser.parseString(raw).getAsJsonArray();
                for (JsonElement el : arr) {
                    if (!el.isJsonObject()) continue;
                    ChatSession session = parseSessionObject(el.getAsJsonObject());
                    if (!byId.containsKey(session.id)) {
                        byId.put(session.id, session);
                        saveSessionContextSync(session);
                    }
                }
            } catch (Exception ignored) {
            }
        }

        sessions.addAll(byId.values());
    }

    private void saveChatsToDiskAsync() {
        JsonArray arr = new JsonArray();
        for (ChatSession s : sessions) {
            arr.add(serializeSession(s));
        }
        String json = GSON.toJson(arr);
        Path file = getChatsFilePath();
        Runnable writeTask = () -> {
            try {
                Files.createDirectories(file.getParent());
                Files.writeString(file, json, StandardCharsets.UTF_8);
            } catch (Exception ignored) {
            }
        };
        if (customGameDir != null) {
            writeTask.run();
        } else {
            CompletableFuture.runAsync(writeTask);
        }
    }
}
