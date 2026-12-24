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
import java.util.stream.Stream;

/**
 * Thread-safe client-side session state shared between SightHudOverlay, QuickAskScreen, JeaMainScreen, and /jeac CLI.
 * Persists saved chat conversations to <gameDir>/jea_local/chats.json.
 */
public final class ClientSessionState {
    private static final ClientSessionState INSTANCE = new ClientSessionState();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final int MAX_SAVED_SESSIONS = 30;
    public static final int MAX_OTHER_CHAT_MESSAGES = 20;
    public static final int MAX_OTHER_CHAT_CHARS = 4000;

    private final Path storageRootOverride;

    public static final class ChatSession {
        public final String id;
        public String title;
        public long updatedAtMs;
        public final List<LlmModels.ChatMessage> messages = new ArrayList<>();
        public int lastPromptTokens = -1;
        public int lastPromptMessageCount = -1;

        public ChatSession(String id, String title, long updatedAtMs) {
            this.id = id;
            this.title = title;
            this.updatedAtMs = updatedAtMs;
        }
    }

    private final List<ChatSession> sessions = new ArrayList<>();
    private ChatSession activeSession;
    private boolean loadedFromDisk = false;

    private volatile String activeStatus = "";
    private volatile String activeThinking = "";
    private volatile boolean busy = false;
    private String pendingStatusNotice = "";

    // Floating Sight HUD response card
    private volatile String hudTitle = "";
    private volatile String hudResponseText = "";
    private volatile long hudResponseTimestampMs = 0L;

    // Latest crafting tree result
    private volatile CraftingTreeResult lastCraftingResult = null;
    private volatile StorageAggregator.StorageSnapshot serverStorageSnapshot = StorageAggregator.StorageSnapshot.empty();

    private ClientSessionState() {
        this(null);
    }

    private ClientSessionState(Path storageRootOverride) {
        this.storageRootOverride = storageRootOverride;
    }

    public static ClientSessionState getInstance() {
        return INSTANCE;
    }

    public static ClientSessionState createForTesting(Path storageRoot) {
        return new ClientSessionState(storageRoot);
    }

    public static boolean isSafeSessionId(String sessionId) {
        return sessionId != null && !sessionId.isEmpty() && sessionId.matches("[a-zA-Z0-9_-]+");
    }

    public static String sanitizeSessionId(String sessionId) {
        if (sessionId == null) return "";
        return sessionId.replaceAll("[^a-zA-Z0-9_-]", "");
    }

    private synchronized void ensureLoaded() {
        if (loadedFromDisk) return;
        loadedFromDisk = true;
        loadChatsFromDisk();
        if (sessions.isEmpty()) {
            ChatSession fresh = new ChatSession(newSessionId(), "New Chat", System.currentTimeMillis());
            sessions.add(fresh);
            activeSession = fresh;
            persistSessionContextFile(fresh);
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
        persistSessionContextFile(fresh);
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
        deleteSessionContextFile(sessionId);
        if (sessions.isEmpty()) {
            ChatSession fresh = new ChatSession(newSessionId(), "New Chat", System.currentTimeMillis());
            sessions.add(fresh);
            activeSession = fresh;
            persistSessionContextFile(fresh);
        } else if (activeSession == null || activeSession.id.equals(sessionId)) {
            activeSession = sessions.get(0);
        }
        saveChatsToDiskAsync();
    }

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
        ChatSession target = findSessionById(id);
        if (target == null) {
            return false;
        }
        target.title = cleaned;
        target.updatedAtMs = System.currentTimeMillis();
        persistSessionContextFile(target);
        saveChatsToDiskAsync();
        return true;
    }

    public synchronized List<LlmModels.ChatMessage> getChatHistory() {
        ensureLoaded();
        return new ArrayList<>(activeSession.messages);
    }

    public synchronized void appendMessageToActiveSession(LlmModels.ChatMessage message) {
        if (message == null) return;
        ensureLoaded();
        activeSession.messages.add(message);
        activeSession.updatedAtMs = System.currentTimeMillis();
        persistSessionContextFile(activeSession);
        saveChatsToDiskAsync();
    }

    public synchronized void clearActiveSessionContent() {
        ensureLoaded();
        activeSession.messages.clear();
        activeSession.lastPromptTokens = -1;
        activeSession.lastPromptMessageCount = -1;
        activeSession.updatedAtMs = System.currentTimeMillis();
        persistSessionContextFile(activeSession);
        saveChatsToDiskAsync();
    }

    public synchronized void clearChatHistory() {
        ensureLoaded();
        activeSession.title = "New Chat";
        clearActiveSessionContent();
    }

    public synchronized int getActiveSessionUsedTokens() {
        ensureLoaded();
        return ContextTokenTracker.resolveSessionUsedTokens(
                activeSession.lastPromptTokens,
                activeSession.lastPromptMessageCount,
                AgentOrchestrator.DEFAULT_SYSTEM_PROMPT,
                activeSession.messages
        );
    }

    public int getActiveSessionMaxTokens(LlmProviderType provider, String model) {
        return ContextTokenTracker.maxContextTokens(provider, model);
    }

    public synchronized String consumeNotice() {
        String n = pendingStatusNotice;
        pendingStatusNotice = "";
        return n;
    }

    private synchronized void setPendingNotice(String notice) {
        if (notice != null && !notice.isBlank()) {
            this.pendingStatusNotice = notice;
        }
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
                persistSessionContextFile(activeSession);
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
        final int reportedPromptTokens;
        final int reportedMessageCount;
        synchronized (this) {
            ensureLoaded();
            targetSession = activeSession;
            reportedPromptTokens = targetSession.lastPromptTokens;
            reportedMessageCount = targetSession.lastPromptMessageCount;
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
            persistSessionContextFile(targetSession);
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
            com.justenoughagents.mcp.McpClient mcpClient = new com.justenoughagents.mcp.McpClient(com.justenoughagents.llm.LlmClientFactory.sharedHttpClient());
            tools.addAll(mcpClient.buildBridgedAgentTools(
                    JeaClientConfig.EXTERNAL_MCP_URL.get(),
                    JeaApiKeyStore.getExternalMcpToken()
            ));
        }
        java.util.concurrent.atomic.AtomicReference<String> capturedThinking = new java.util.concurrent.atomic.AtomicReference<>("");
        boolean autoCompressEnabled = JeaClientConfig.isAutoCompressChatEnabled();
        int maxContextTokens = ContextTokenTracker.maxContextTokens(config.providerType(), config.model());
        int preTurnUsedTokens = ContextTokenTracker.resolveSessionUsedTokens(
                reportedPromptTokens,
                reportedMessageCount,
                AgentOrchestrator.DEFAULT_SYSTEM_PROMPT,
                historySnapshot
        );

        CompletableFuture<List<LlmModels.ChatMessage>> preparedHistoryFuture;
        if (ContextTokenTracker.shouldAutoCompress(autoCompressEnabled, preTurnUsedTokens, maxContextTokens, historySnapshot.size())) {
            activeStatus = "Auto-compressing older chat context...";
            preparedHistoryFuture = CompletableFuture.supplyAsync(() -> {
                java.util.function.Function<String, String> summarizer = null;
                boolean canUseLlm = config.providerType() != null
                        && config.providerType() != LlmProviderType.MCP_AGENT
                        && (!config.providerType().requiresApiKey()
                        || (config.apiKey() != null && !config.apiKey().isBlank()));
                if (canUseLlm) {
                    summarizer = prompt -> {
                        try {
                            LlmClient client = LlmClientFactory.create(config.providerType());
                            LlmModels.LlmConfig sumCfg = new LlmModels.LlmConfig(
                                    config.providerType(),
                                    config.baseUrl(),
                                    config.apiKey(),
                                    config.model(),
                                    0.2,
                                    Math.min(Math.max(256, config.maxTokens()), 768),
                                    Math.min(config.timeoutSeconds(), 30),
                                    LlmModels.ThinkingDepth.OFF
                            );
                            LlmModels.LlmRequest req = new LlmModels.LlmRequest(
                                    sumCfg,
                                    List.of(
                                            LlmModels.ChatMessage.system("You summarize earlier Minecraft assistant conversations into compact, accurate handover notes."),
                                            LlmModels.ChatMessage.user(prompt)
                                    ),
                                    List.of()
                            );
                            LlmModels.LlmResponse resp = client.chat(req, null);
                            return resp != null ? resp.text() : null;
                        } catch (Exception ignored) {
                            return null;
                        }
                    };
                }
                ContextTokenTracker.HandoverResult handover = ContextTokenTracker.compressHistoryIfNeeded(
                        historySnapshot,
                        AgentOrchestrator.DEFAULT_SYSTEM_PROMPT,
                        preTurnUsedTokens,
                        maxContextTokens,
                        true,
                        summarizer
                );
                if (handover.compressed()) {
                    synchronized (this) {
                        targetSession.messages.clear();
                        targetSession.messages.addAll(handover.messages());
                        targetSession.lastPromptTokens = -1;
                        targetSession.lastPromptMessageCount = -1;
                        targetSession.updatedAtMs = System.currentTimeMillis();
                        persistSessionContextFile(targetSession);
                        saveChatsToDiskAsync();
                    }
                    setPendingNotice(handover.notice());
                    activeStatus = handover.notice();
                    if (showInHud) {
                        pushHudMessage(optionalTarget != null ? optionalTarget.displayName() : "AI Agent", handover.notice());
                    }
                    return handover.messages();
                }
                return historySnapshot;
            });
        } else {
            preparedHistoryFuture = CompletableFuture.completedFuture(historySnapshot);
        }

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
                thinking -> {
                    String t = thinking == null ? "" : thinking;
                    capturedThinking.set(t);
                    activeThinking = t;
                },
                promptTokens -> {
                    if (promptTokens != null && promptTokens > 0) {
                        synchronized (this) {
                            targetSession.lastPromptTokens = promptTokens;
                            targetSession.lastPromptMessageCount = effectiveHistory.size();
                        }
                    }
                }
        )).whenComplete((answer, err) -> {
            busy = false;
            activeStatus = "";
            String finalThinking = capturedThinking.get();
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
                persistSessionContextFile(targetSession);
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

    private Path getStorageRoot() {
        if (storageRootOverride != null) {
            return storageRootOverride;
        }
        try {
            return FMLPaths.GAMEDIR.get().resolve("jea_local");
        } catch (Throwable ignored) {
            return Path.of("jea_local");
        }
    }

    private Path getChatsFilePath() {
        return getStorageRoot().resolve("chats.json");
    }

    public Path getChatsDirectoryPath() {
        return getStorageRoot().resolve("chats");
    }

    public Path resolveChatContextFile(String sessionId) {
        if (!isSafeSessionId(sessionId)) {
            throw new IllegalArgumentException("Invalid session ID (path traversal rejected): " + sessionId);
        }
        Path chatsDir = getChatsDirectoryPath().toAbsolutePath().normalize();
        Path candidate = chatsDir.resolve(sessionId + ".json").normalize();
        if (!candidate.startsWith(chatsDir) || !chatsDir.equals(candidate.getParent())) {
            throw new IllegalArgumentException("Path traversal rejected for session ID: " + sessionId);
        }
        return candidate;
    }

    public static String executeReadOtherChatsTool(ClientSessionState state, String action, String chatId, String query, int limit) {
        if (state == null) {
            return "Chat session storage is unavailable.";
        }
        String act = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        boolean hasId = chatId != null && !chatId.isBlank();
        boolean hasQuery = query != null && !query.isBlank();
        if ("read".equals(act) || hasId || hasQuery) {
            return state.readOtherChatForTool(chatId, query, limit);
        }
        return state.listSavedChatsForTool();
    }

    public static String executeReadOtherChatsOnInstance(String action, String chatId, String query, int limit) {
        return executeReadOtherChatsTool(getInstance(), action, chatId, query, limit);
    }

    public synchronized String listSavedChatsForTool() {
        ensureLoaded();
        if (sessions.isEmpty()) {
            return "No saved chats found.";
        }
        String activeId = activeSession != null ? activeSession.id : "";
        StringBuilder sb = new StringBuilder();
        sb.append("Saved chats (").append(sessions.size()).append(" total):\n");
        for (ChatSession s : sessions) {
            boolean isActive = s.id.equals(activeId);
            String preview = "";
            if (!s.messages.isEmpty()) {
                LlmModels.ChatMessage last = s.messages.get(s.messages.size() - 1);
                String raw = last.content() == null ? "" : last.content().replaceAll("\\s+", " ").trim();
                preview = raw.length() > 80 ? raw.substring(0, 80) + "..." : raw;
            }
            sb.append(" - ");
            if (isActive) {
                sb.append("[ACTIVE] ");
            }
            sb.append("id=").append(s.id)
                    .append(" | title=\"").append(s.title).append("\"")
                    .append(" | messages=").append(s.messages.size());
            if (!preview.isEmpty()) {
                sb.append(" | preview=\"").append(preview).append("\"");
            }
            sb.append("\n");
        }
        return sb.toString().trim();
    }

    public synchronized String readOtherChatForTool(String chatId, String query, int maxMessages) {
        ensureLoaded();
        String trimmedId = chatId == null ? "" : chatId.trim();
        String trimmedQuery = query == null ? "" : query.trim();
        if (trimmedId.isEmpty() && trimmedQuery.isEmpty()) {
            return listSavedChatsForTool();
        }

        int boundedMessages = maxMessages <= 0
                ? MAX_OTHER_CHAT_MESSAGES
                : Math.min(MAX_OTHER_CHAT_MESSAGES, maxMessages);

        String targetId;
        if (!trimmedId.isEmpty()) {
            if (!isSafeSessionId(trimmedId)) {
                return "Error: Invalid chat_id '" + trimmedId + "' — only [a-zA-Z0-9_-] characters are allowed (path traversal rejected).";
            }
            targetId = trimmedId;
        } else {
            ChatSession matched = findSessionByQuery(trimmedQuery);
            if (matched == null) {
                return "No saved chat matched query '" + trimmedQuery + "'.";
            }
            targetId = matched.id;
        }

        Path chatFile;
        try {
            chatFile = resolveChatContextFile(targetId);
        } catch (IllegalArgumentException e) {
            return "Error: " + e.getMessage();
        }

        if (!Files.isRegularFile(chatFile)) {
            ChatSession inMem = findSessionById(targetId);
            if (inMem != null) {
                persistSessionContextFile(inMem);
            }
        }
        if (!Files.isRegularFile(chatFile)) {
            return "No saved chat found with id '" + targetId + "'.";
        }

        ChatSession loaded;
        try {
            String raw = Files.readString(chatFile, StandardCharsets.UTF_8);
            JsonObject obj = JsonParser.parseString(raw).getAsJsonObject();
            loaded = deserializeSession(obj);
        } catch (Exception e) {
            return "Failed to read chat context file for '" + targetId + "': " + e.getMessage();
        }

        boolean isActive = activeSession != null && loaded.id.equals(activeSession.id);
        int total = loaded.messages.size();
        int start = Math.max(0, total - boundedMessages);
        int shown = total - start;

        StringBuilder sb = new StringBuilder();
        sb.append("=== Chat Context: \"").append(loaded.title).append("\" (id=").append(loaded.id);
        if (isActive) {
            sb.append(", ACTIVE");
        }
        sb.append(", showing ").append(shown).append("/").append(total).append(" recent messages) ===\n");
        if (total == 0) {
            sb.append("(Chat has no messages.)");
            return sb.toString();
        }
        for (int i = start; i < total; i++) {
            LlmModels.ChatMessage m = loaded.messages.get(i);
            String roleLabel = m.role() == LlmModels.Role.ASSISTANT ? "ASSISTANT" : "USER";
            String content = m.content() == null ? "" : m.content();
            sb.append("[").append(roleLabel).append("] ").append(content).append("\n");
        }

        String result = sb.toString().trim();
        if (result.length() > MAX_OTHER_CHAT_CHARS) {
            String suffix = "\n...[truncated to " + MAX_OTHER_CHAT_CHARS + " chars]";
            int keep = Math.max(0, MAX_OTHER_CHAT_CHARS - suffix.length());
            return result.substring(0, keep) + suffix;
        }
        return result;
    }

    private ChatSession findSessionById(String sessionId) {
        for (ChatSession s : sessions) {
            if (s.id.equals(sessionId)) {
                return s;
            }
        }
        return null;
    }

    private ChatSession findSessionByQuery(String query) {
        String lower = query.toLowerCase(Locale.ROOT);
        String activeId = activeSession != null ? activeSession.id : "";
        ChatSession activeFallback = null;
        for (ChatSession s : sessions) {
            if (matchesSession(s, lower)) {
                if (!s.id.equals(activeId)) {
                    return s;
                }
                if (activeFallback == null) {
                    activeFallback = s;
                }
            }
        }
        return activeFallback;
    }

    private static boolean matchesSession(ChatSession s, String lowerQuery) {
        if (s.id != null && s.id.toLowerCase(Locale.ROOT).contains(lowerQuery)) return true;
        if (s.title != null && s.title.toLowerCase(Locale.ROOT).contains(lowerQuery)) return true;
        for (LlmModels.ChatMessage m : s.messages) {
            if (m.content() != null && m.content().toLowerCase(Locale.ROOT).contains(lowerQuery)) {
                return true;
            }
        }
        return false;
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

    private static ChatSession deserializeSession(JsonObject obj) {
        String rawId = obj.has("id") ? obj.get("id").getAsString() : "";
        String id = sanitizeSessionId(rawId);
        if (id.isEmpty()) {
            id = newSessionId();
        }
        String title = obj.has("title") ? obj.get("title").getAsString() : "Saved Chat";
        long updated = obj.has("updatedAtMs") ? obj.get("updatedAtMs").getAsLong() : System.currentTimeMillis();
        ChatSession session = new ChatSession(id, title, updated);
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

    private void persistSessionContextFile(ChatSession s) {
        if (s == null || !isSafeSessionId(s.id)) return;
        try {
            Path file = resolveChatContextFile(s.id);
            Files.createDirectories(file.getParent());
            Files.writeString(file, GSON.toJson(serializeSession(s)), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
        }
    }

    private void deleteSessionContextFile(String sessionId) {
        if (!isSafeSessionId(sessionId)) return;
        try {
            Files.deleteIfExists(resolveChatContextFile(sessionId));
        } catch (Exception ignored) {
        }
    }

    private void loadChatsFromDisk() {
        Map<String, ChatSession> loadedById = new LinkedHashMap<>();

        // 1. Load dedicated per-chat context files from <storageRoot>/chats/<safeSessionId>.json
        Path chatsDir = getChatsDirectoryPath();
        if (Files.isDirectory(chatsDir)) {
            try (Stream<Path> stream = Files.list(chatsDir)) {
                List<Path> files = stream
                        .filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().endsWith(".json"))
                        .toList();
                for (Path p : files) {
                    try {
                        String raw = Files.readString(p, StandardCharsets.UTF_8);
                        JsonObject obj = JsonParser.parseString(raw).getAsJsonObject();
                        ChatSession session = deserializeSession(obj);
                        loadedById.put(session.id, session);
                    } catch (Exception ignored) {
                    }
                }
            } catch (Exception ignored) {
            }
        }

        // 2. Migrate / load seamlessly from legacy <storageRoot>/chats.json
        Path legacyFile = getChatsFilePath();
        if (Files.isRegularFile(legacyFile)) {
            try {
                String raw = Files.readString(legacyFile, StandardCharsets.UTF_8);
                JsonArray arr = JsonParser.parseString(raw).getAsJsonArray();
                for (JsonElement el : arr) {
                    JsonObject obj = el.getAsJsonObject();
                    ChatSession session = deserializeSession(obj);
                    if (!loadedById.containsKey(session.id)) {
                        loadedById.put(session.id, session);
                        persistSessionContextFile(session);
                    }
                }
            } catch (Exception ignored) {
            }
        }

        sessions.addAll(loadedById.values());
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
