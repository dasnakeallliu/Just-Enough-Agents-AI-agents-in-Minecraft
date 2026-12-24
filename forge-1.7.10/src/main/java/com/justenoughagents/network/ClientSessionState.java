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
import com.justenoughagents.compat.GregTech5MetaItemSupport;
import com.justenoughagents.config.JeaApiKeyStore;
import com.justenoughagents.config.JeaConfig;
import com.justenoughagents.crafting.CraftingTreeResult;
import com.justenoughagents.crafting.CraftingTreeSolver;
import com.justenoughagents.crafting.Minecraft1710RecipeSource;
import com.justenoughagents.llm.ContextTokenTracker;
import com.justenoughagents.llm.LlmClient;
import com.justenoughagents.llm.LlmClientFactory;
import com.justenoughagents.llm.LlmErrorTranslator;
import com.justenoughagents.llm.LlmModels;
import com.justenoughagents.llm.LlmProviderType;
import com.justenoughagents.mcp.LocalMcpServer;
import com.justenoughagents.storage.StorageAggregator;
import net.minecraft.client.Minecraft;
import net.minecraft.util.ChatComponentText;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Client-side session state for saved chats, HUD toasts, crafting trees, and Local MCP (1.7.10, Java 8).
 */
public final class ClientSessionState {
    public static final class ChatSession {
        public final String id;
        public String title;
        public final List<LlmModels.ChatMessage> messages = new ArrayList<LlmModels.ChatMessage>();
        public long updatedAtMs;
        public int lastReportedPromptTokens = 0;
        public int lastReportedHistorySize = 0;

        public ChatSession(String id, String title) {
            this.id = id;
            this.title = title;
            this.updatedAtMs = System.currentTimeMillis();
        }
    }

    private static final Gson PRETTY_GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Pattern SAFE_SESSION_ID = Pattern.compile("[a-zA-Z0-9_-]{1,64}");
    public static final int MAX_OTHER_CHAT_MESSAGES = 20;
    public static final int MAX_OTHER_CHAT_CHARS = 4000;

    private static final ClientSessionState INSTANCE = new ClientSessionState();
    private final List<ChatSession> sessions = new ArrayList<ChatSession>();
    private ChatSession activeSession;
    private Path loadedChatsDir;

    private volatile boolean busy = false;
    private volatile String activeStatus = "";
    private volatile String activeThinking = "";
    private volatile String hudTitle = "";
    private volatile String hudResponseText = "";
    private volatile long hudResponseTimestampMs = 0L;
    private volatile CraftingTreeResult lastCraftingResult;
    private volatile StorageAggregator.StorageSnapshot serverStorageSnapshot = StorageAggregator.StorageSnapshot.empty();
    private volatile String draftChatText = "";
    private volatile String draftCraftItem = "";
    private volatile String draftCraftQty = "1";
    private volatile String pendingStatusNotice = "";

    private ClientSessionState() {
        ensureLoadedLocked();
    }

    public static ClientSessionState getInstance() { return INSTANCE; }

    public static Path chatsDir() {
        return chatsDir(JeaApiKeyStore.resolveGameDir());
    }

    public static Path chatsDir(Path gameDir) {
        Path base = gameDir != null ? gameDir : JeaApiKeyStore.resolveGameDir();
        return base.toAbsolutePath().normalize().resolve("jea_local").resolve("chats");
    }

    public static boolean isSafeSessionId(String sessionId) {
        return sessionId != null && SAFE_SESSION_ID.matcher(sessionId).matches();
    }

    public static String sanitizeSessionId(String rawId) {
        if (rawId == null) {
            return UUID.randomUUID().toString().substring(0, 8);
        }
        String cleaned = rawId.replaceAll("[^a-zA-Z0-9_-]", "");
        if (cleaned.length() > 64) {
            cleaned = cleaned.substring(0, 64);
        }
        return cleaned.isEmpty() ? UUID.randomUUID().toString().substring(0, 8) : cleaned;
    }

    public static Path resolveSafeChatFile(Path gameDir, String sessionId) {
        if (!isSafeSessionId(sessionId)) {
            throw new IllegalArgumentException("Invalid session ID (must match [a-zA-Z0-9_-]): " + sessionId);
        }
        Path dir = chatsDir(gameDir).toAbsolutePath().normalize();
        Path resolved = dir.resolve(sessionId + ".json").normalize();
        if (!resolved.startsWith(dir) || resolved.getParent() == null || !resolved.getParent().equals(dir)) {
            throw new IllegalArgumentException("Path traversal rejected for session ID: " + sessionId);
        }
        return resolved;
    }

    private void ensureLoadedLocked() {
        Path currentDir = chatsDir();
        if (loadedChatsDir != null && loadedChatsDir.equals(currentDir) && activeSession != null) {
            return;
        }
        loadedChatsDir = currentDir;
        sessions.clear();
        activeSession = null;

        List<ChatSession> loaded = loadAllSessionsFromDir(JeaApiKeyStore.resolveGameDir());
        sessions.addAll(loaded);
        if (sessions.isEmpty()) {
            activeSession = new ChatSession(UUID.randomUUID().toString().substring(0, 8), "New Chat");
            sessions.add(activeSession);
            saveSessionLocked(activeSession);
        } else {
            activeSession = sessions.get(0);
        }
    }

    public synchronized void reloadFromDisk() {
        loadedChatsDir = null;
        ensureLoadedLocked();
    }

    private void saveSessionLocked(ChatSession session) {
        if (session == null || !isSafeSessionId(session.id)) return;
        try {
            saveSessionToDisk(JeaApiKeyStore.resolveGameDir(), session);
        } catch (Exception ignored) {
        }
    }

    private void deleteSessionFileLocked(String id) {
        if (!isSafeSessionId(id)) return;
        try {
            Path file = resolveSafeChatFile(JeaApiKeyStore.resolveGameDir(), id);
            Files.deleteIfExists(file);
        } catch (Exception ignored) {
        }
    }

    public static void saveSessionToDisk(Path gameDir, ChatSession session) throws IOException {
        if (session == null) return;
        Path file = resolveSafeChatFile(gameDir, session.id);
        Files.createDirectories(file.getParent());
        JsonObject root = new JsonObject();
        root.addProperty("id", session.id);
        root.addProperty("title", session.title == null ? "New Chat" : session.title);
        root.addProperty("updatedAtMs", session.updatedAtMs);
        root.addProperty("lastReportedPromptTokens", session.lastReportedPromptTokens);
        root.addProperty("lastReportedHistorySize", session.lastReportedHistorySize);
        JsonArray msgArr = new JsonArray();
        for (LlmModels.ChatMessage msg : session.messages) {
            if (msg == null) continue;
            JsonObject mObj = new JsonObject();
            mObj.addProperty("role", msg.role() != null ? msg.role().name() : LlmModels.Role.USER.name());
            mObj.addProperty("content", msg.content() == null ? "" : msg.content());
            if (msg.hasThinking()) {
                mObj.addProperty("thinking", msg.thinking());
            }
            msgArr.add(mObj);
        }
        root.add("messages", msgArr);
        Files.write(file, PRETTY_GSON.toJson(root).getBytes(StandardCharsets.UTF_8));
    }

    public static ChatSession loadSessionFromFile(Path file) {
        if (file == null || !Files.isRegularFile(file)) return null;
        try {
            String raw = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            JsonElement parsed = new JsonParser().parse(raw);
            if (parsed == null || !parsed.isJsonObject()) return null;
            JsonObject obj = parsed.getAsJsonObject();

            String fileName = file.getFileName().toString();
            String fallbackId = fileName.endsWith(".json") ? fileName.substring(0, fileName.length() - 5) : fileName;
            String id = (obj.has("id") && !obj.get("id").isJsonNull()) ? obj.get("id").getAsString().trim() : fallbackId;
            if (!isSafeSessionId(id)) {
                if (!isSafeSessionId(fallbackId)) return null;
                id = fallbackId;
            }
            String title = (obj.has("title") && !obj.get("title").isJsonNull()) ? obj.get("title").getAsString() : "New Chat";
            ChatSession session = new ChatSession(id, title);
            if (obj.has("updatedAtMs") && !obj.get("updatedAtMs").isJsonNull()) {
                session.updatedAtMs = obj.get("updatedAtMs").getAsLong();
            }
            if (obj.has("lastReportedPromptTokens") && !obj.get("lastReportedPromptTokens").isJsonNull()) {
                session.lastReportedPromptTokens = obj.get("lastReportedPromptTokens").getAsInt();
            }
            if (obj.has("lastReportedHistorySize") && !obj.get("lastReportedHistorySize").isJsonNull()) {
                session.lastReportedHistorySize = obj.get("lastReportedHistorySize").getAsInt();
            }
            if (obj.has("messages") && obj.get("messages").isJsonArray()) {
                JsonArray arr = obj.getAsJsonArray("messages");
                for (JsonElement el : arr) {
                    if (!el.isJsonObject()) continue;
                    JsonObject m = el.getAsJsonObject();
                    String roleStr = (m.has("role") && !m.get("role").isJsonNull()) ? m.get("role").getAsString() : "USER";
                    String content = (m.has("content") && !m.get("content").isJsonNull()) ? m.get("content").getAsString() : "";
                    String thinking = (m.has("thinking") && !m.get("thinking").isJsonNull()) ? m.get("thinking").getAsString() : "";
                    LlmModels.Role role;
                    try {
                        role = LlmModels.Role.valueOf(roleStr.toUpperCase(Locale.ROOT));
                    } catch (IllegalArgumentException ex) {
                        role = LlmModels.Role.USER;
                    }
                    session.messages.add(new LlmModels.ChatMessage(role, content, null, null, null, thinking));
                }
            }
            return session;
        } catch (Exception ignored) {
            return null;
        }
    }

    public static List<ChatSession> loadAllSessionsFromDir(Path gameDir) {
        List<ChatSession> result = new ArrayList<ChatSession>();
        Path dir = chatsDir(gameDir);
        if (!Files.isDirectory(dir)) {
            return result;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            stream.filter(Files::isRegularFile).forEach(file -> {
                String name = file.getFileName().toString();
                if (!name.endsWith(".json")) return;
                String base = name.substring(0, name.length() - 5);
                if (!isSafeSessionId(base)) return;
                ChatSession s = loadSessionFromFile(file);
                if (s != null) {
                    result.add(s);
                }
            });
        } catch (IOException ignored) {
        }
        Collections.sort(result, new Comparator<ChatSession>() {
            @Override
            public int compare(ChatSession a, ChatSession b) {
                return Long.compare(b.updatedAtMs, a.updatedAtMs);
            }
        });
        return result;
    }

    public static String readOtherChats(Path gameDir, String activeSessionId, String action, String chatId, String query, int maxMessages) {
        String cleanAction = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        String cleanId = chatId == null ? "" : chatId.trim();
        String cleanQuery = query == null ? "" : query.trim();

        boolean isList = "list".equals(cleanAction)
                || (cleanAction.isEmpty() && cleanId.isEmpty() && cleanQuery.isEmpty());

        if (isList) {
            List<ChatSession> all = loadAllSessionsFromDir(gameDir);
            if (all.isEmpty()) {
                return "No saved chats found.";
            }
            StringBuilder sb = new StringBuilder();
            sb.append("Saved chats (").append(all.size()).append("):\n");
            for (ChatSession s : all) {
                boolean isActive = activeSessionId != null && activeSessionId.equals(s.id);
                String preview = "(empty)";
                if (!s.messages.isEmpty()) {
                    LlmModels.ChatMessage last = s.messages.get(s.messages.size() - 1);
                    String raw = last.content() == null ? "" : last.content().replaceAll("\\s+", " ").trim();
                    preview = raw.length() > 80 ? raw.substring(0, 80) + "..." : raw;
                }
                sb.append(" - id=").append(s.id)
                        .append(isActive ? " [ACTIVE]" : "")
                        .append(" | title=\"").append(s.title == null ? "New Chat" : s.title).append("\"")
                        .append(" | msgs=").append(s.messages.size())
                        .append(" | preview: ").append(preview).append("\n");
                if (sb.length() >= MAX_OTHER_CHAT_CHARS - 64) {
                    sb.append("...(truncated)\n");
                    break;
                }
            }
            return truncateChars(sb.toString().trim(), MAX_OTHER_CHAT_CHARS);
        }

        ChatSession target = null;
        if (!cleanId.isEmpty()) {
            Path file;
            try {
                file = resolveSafeChatFile(gameDir, cleanId);
            } catch (IllegalArgumentException ex) {
                return "Error: " + ex.getMessage();
            }
            if (!Files.isRegularFile(file)) {
                return "Chat not found: " + cleanId;
            }
            target = loadSessionFromFile(file);
            if (target == null) {
                return "Failed to parse chat file: " + cleanId;
            }
        } else if (!cleanQuery.isEmpty()) {
            String qLower = cleanQuery.toLowerCase(Locale.ROOT);
            List<ChatSession> all = loadAllSessionsFromDir(gameDir);
            ChatSession activeFallback = null;
            for (ChatSession s : all) {
                if (matchesQuery(s, qLower)) {
                    if (activeSessionId != null && activeSessionId.equals(s.id)) {
                        if (activeFallback == null) activeFallback = s;
                    } else {
                        target = s;
                        break;
                    }
                }
            }
            if (target == null) {
                target = activeFallback;
            }
            if (target == null) {
                return "No saved chat matching query: " + cleanQuery;
            }
        } else {
            return "Error: Provide chat_id or query to read a chat (or use action='list').";
        }

        int limit = maxMessages <= 0 ? MAX_OTHER_CHAT_MESSAGES : Math.min(MAX_OTHER_CHAT_MESSAGES, maxMessages);
        int total = target.messages.size();
        int startIdx = Math.max(0, total - limit);
        StringBuilder sb = new StringBuilder();
        boolean isActive = activeSessionId != null && activeSessionId.equals(target.id);
        sb.append("Chat [").append(target.id).append("] \"")
                .append(target.title == null ? "New Chat" : target.title)
                .append("\" (").append(total).append(" messages")
                .append(isActive ? ", ACTIVE" : "").append(")\n");
        if (total == 0) {
            sb.append("(Chat has no messages.)");
            return sb.toString();
        }
        if (startIdx > 0) {
            sb.append("(Showing last ").append(total - startIdx).append(" of ").append(total).append(" messages)\n");
        }
        for (int i = startIdx; i < total; i++) {
            LlmModels.ChatMessage m = target.messages.get(i);
            String role = m.role() != null ? m.role().name() : "USER";
            String content = m.content() == null ? "" : m.content();
            sb.append("[").append(role).append("] ").append(content).append("\n");
            if (sb.length() > MAX_OTHER_CHAT_CHARS) {
                break;
            }
        }
        return truncateChars(sb.toString().trim(), MAX_OTHER_CHAT_CHARS);
    }

    private static boolean matchesQuery(ChatSession s, String qLower) {
        if (s == null) return false;
        if (s.id != null && s.id.toLowerCase(Locale.ROOT).contains(qLower)) return true;
        if (s.title != null && s.title.toLowerCase(Locale.ROOT).contains(qLower)) return true;
        for (LlmModels.ChatMessage m : s.messages) {
            if (m != null && m.content() != null && m.content().toLowerCase(Locale.ROOT).contains(qLower)) {
                return true;
            }
        }
        return false;
    }

    private static String truncateChars(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) return text == null ? "" : text;
        String suffix = "\n...(truncated)";
        int cut = Math.max(0, maxChars - suffix.length());
        return text.substring(0, cut) + suffix;
    }

    public synchronized List<ChatSession> getSessions() {
        ensureLoadedLocked();
        return new ArrayList<ChatSession>(sessions);
    }

    public synchronized String getActiveSessionId() {
        ensureLoadedLocked();
        return activeSession.id;
    }

    public synchronized ChatSession getActiveSession() {
        ensureLoadedLocked();
        return activeSession;
    }

    public synchronized List<LlmModels.ChatMessage> getChatHistory() {
        ensureLoadedLocked();
        return Collections.unmodifiableList(new ArrayList<LlmModels.ChatMessage>(activeSession.messages));
    }

    public synchronized void createNewSession() {
        ensureLoadedLocked();
        activeSession = new ChatSession(UUID.randomUUID().toString().substring(0, 8), "New Chat");
        sessions.add(0, activeSession);
        saveSessionLocked(activeSession);
    }

    public synchronized void clearActiveSessionContent() {
        ensureLoadedLocked();
        activeSession.messages.clear();
        activeSession.lastReportedPromptTokens = 0;
        activeSession.lastReportedHistorySize = 0;
        activeSession.updatedAtMs = System.currentTimeMillis();
        saveSessionLocked(activeSession);
    }

    public synchronized void addMessageToActiveSession(LlmModels.ChatMessage message) {
        ensureLoadedLocked();
        if (message == null) return;
        activeSession.messages.add(message);
        activeSession.updatedAtMs = System.currentTimeMillis();
        saveSessionLocked(activeSession);
    }

    public synchronized void selectSession(String id) {
        ensureLoadedLocked();
        for (ChatSession s : sessions) {
            if (s.id.equals(id)) {
                activeSession = s;
                return;
            }
        }
    }

    public synchronized boolean renameSession(String id, String newTitle) {
        ensureLoadedLocked();
        if (id == null || newTitle == null) return false;
        String cleaned = newTitle.replaceAll("[\\r\\n]+", " ").trim();
        if (cleaned.isEmpty()) return false;
        if (cleaned.length() > 40) {
            cleaned = cleaned.substring(0, 40).trim();
            if (cleaned.isEmpty()) return false;
        }
        for (ChatSession s : sessions) {
            if (s.id.equals(id)) {
                s.title = cleaned;
                s.updatedAtMs = System.currentTimeMillis();
                saveSessionLocked(s);
                return true;
            }
        }
        return false;
    }

    public synchronized void deleteSession(String id) {
        ensureLoadedLocked();
        if (sessions.size() <= 1) return;
        boolean removed = false;
        for (int i = 0; i < sessions.size(); i++) {
            if (sessions.get(i).id.equals(id)) {
                sessions.remove(i);
                removed = true;
                break;
            }
        }
        if (removed) {
            deleteSessionFileLocked(id);
        }
        if (activeSession.id.equals(id)) activeSession = sessions.get(0);
    }

    public boolean isBusy() { return busy; }
    public String getActiveStatus() { return activeStatus; }
    public String getActiveThinking() { return activeThinking; }
    public String getHudTitle() { return hudTitle; }
    public String getHudResponseText() { return hudResponseText; }
    public long getHudResponseTimestampMs() { return hudResponseTimestampMs; }
    public CraftingTreeResult getLastCraftingResult() { return lastCraftingResult; }
    public StorageAggregator.StorageSnapshot getServerStorageSnapshot() { return serverStorageSnapshot; }
    public void setServerStorageSnapshot(StorageAggregator.StorageSnapshot snap) {
        this.serverStorageSnapshot = snap == null ? StorageAggregator.StorageSnapshot.empty() : snap;
    }

    public String getDraftChatText() { return draftChatText == null ? "" : draftChatText; }
    public void setDraftChatText(String text) { this.draftChatText = text == null ? "" : text; }
    public String getDraftCraftItem() { return draftCraftItem == null ? "" : draftCraftItem; }
    public void setDraftCraftItem(String text) { this.draftCraftItem = text == null ? "" : text; }
    public String getDraftCraftQty() { return (draftCraftQty == null || draftCraftQty.isEmpty()) ? "1" : draftCraftQty; }
    public void setDraftCraftQty(String text) { this.draftCraftQty = text == null ? "1" : text; }

    public synchronized String consumeStatusNotice() {
        String notice = this.pendingStatusNotice;
        this.pendingStatusNotice = "";
        return notice == null ? "" : notice;
    }

    public int getActiveSessionMaxTokens() {
        LlmProviderType type = JeaConfig.activeProvider != null ? JeaConfig.activeProvider : LlmProviderType.OPENAI;
        return ContextTokenTracker.maxContextTokens(type, JeaConfig.resolveModel(type));
    }

    public synchronized int getActiveSessionUsedTokens() {
        ensureLoadedLocked();
        int sysChars = AgentOrchestrator.getCachedSystemPromptChars();
        return ContextTokenTracker.calculateUsedTokens(
                activeSession.lastReportedPromptTokens,
                activeSession.lastReportedHistorySize,
                sysChars,
                activeSession.messages);
    }

    public void pushHudMessage(String title, String body) {
        this.hudTitle = title == null ? "JEA" : title;
        this.hudResponseText = body == null ? "" : body;
        this.hudResponseTimestampMs = System.currentTimeMillis();
    }

    public void dismissHudMessage() {
        this.hudResponseText = "";
        this.hudResponseTimestampMs = 0L;
    }

    public LlmModels.LlmConfig buildClientLlmConfig() {
        LlmProviderType type = JeaConfig.activeProvider != null ? JeaConfig.activeProvider : LlmProviderType.OPENAI;
        return new LlmModels.LlmConfig(
                type,
                JeaConfig.resolveBaseUrl(type),
                JeaApiKeyStore.getApiKey(type),
                JeaConfig.resolveModel(type),
                JeaConfig.temperature,
                JeaConfig.maxTokens,
                JeaConfig.requestTimeoutSeconds,
                JeaConfig.thinkingDepth
        );
    }

    public String startLocalMcpServer() {
        final Minecraft mc = Minecraft.getMinecraft();
        LocalMcpServer.getInstance().setUnsolicitedReplyHandler(msg -> {
            synchronized (ClientSessionState.this) {
                ensureLoadedLocked();
                activeSession.messages.add(LlmModels.ChatMessage.assistant(msg));
                activeSession.updatedAtMs = System.currentTimeMillis();
                saveSessionLocked(activeSession);
            }
            String sender = LocalMcpServer.getInstance().getConnectedClientName();
            final String label = (sender == null || sender.trim().isEmpty()) ? "MCP Agent" : sender;
            pushHudMessage(label, msg);
            JeaNetwork.runOnClientThread(() -> {
                if (mc.thePlayer != null) mc.thePlayer.addChatMessage(new ChatComponentText("[" + label + "] " + msg));
            });
        });
        return LocalMcpServer.getInstance().start(
                JeaConfig.mcpPort,
                JeaApiKeyStore.getMcpServerAuthToken(),
                () -> JeaToolRegistry.buildDefaultTools(
                        () -> TargetInspector.inspectPlayerLook(mc.thePlayer, JeaConfig.inspectReach, true),
                        () -> mc.thePlayer,
                        () -> {
                            if (!mc.isSingleplayer()) return null;
                            java.io.File wd = net.minecraftforge.common.DimensionManager.getCurrentSaveRootDirectory();
                            return wd != null ? wd.toPath() : null;
                        },
                        JeaConfig.storageScanRadius, JeaConfig.maxCommandBatch),
                callable -> {
                    final CompletableFuture<String> f = new CompletableFuture<String>();
                    JeaNetwork.runOnClientThread(() -> {
                        try { f.complete(callable.call()); } catch (Exception e) { f.complete("Tool error: " + e.getMessage()); }
                    });
                    try {
                        return f.get(10, TimeUnit.SECONDS);
                    } catch (Exception e) {
                        return "Main-thread execution failed: " + e.getMessage();
                    }
                }
        );
    }

    public CraftingTreeResult computeClientCraftingTree(String itemId, long quantity, boolean subtractStorage) {
        if (itemId == null || itemId.trim().isEmpty()) return null;
        Minecraft mc = Minecraft.getMinecraft();
        String normalized = GregTech5MetaItemSupport.normalizeQueryToItemKey(itemId);
        CraftingTreeSolver solver = new CraftingTreeSolver(Minecraft1710RecipeSource.getCached());
        StorageAggregator.StorageSnapshot snap = StorageAggregator.StorageSnapshot.empty();
        if (subtractStorage) {
            if (!serverStorageSnapshot.totals().isEmpty()) {
                snap = serverStorageSnapshot;
            } else if (mc.thePlayer != null) {
                snap = StorageAggregator.collect(mc.thePlayer, JeaConfig.storageScanRadius);
            }
        }
        CraftingTreeResult result = solver.solve(normalized, quantity, snap.totals(), snap.byItemAndSource());
        this.lastCraftingResult = result;
        return result;
    }

    public CompletableFuture<String> submitPromptAsync(String userPrompt, final TargetInspector.TargetInfo optionalTarget, final boolean showInHud) {
        if (userPrompt == null || userPrompt.trim().isEmpty()) {
            return CompletableFuture.completedFuture("");
        }
        JeaNetwork.requestStorageSync();

        // Keep the user-visible chat query short and player-friendly; deep NBT/OreDict stays in inspect_target.
        String enriched = optionalTarget != null
                ? "[Look Target] " + optionalTarget.toShortSummary() + "\n" + userPrompt
                : userPrompt;

        final ChatSession targetSession;
        final List<LlmModels.ChatMessage> historySnapshot;
        final int preTurnUsedTokens;
        synchronized (this) {
            ensureLoadedLocked();
            targetSession = activeSession;
            if (targetSession.messages.isEmpty() || "New Chat".equals(targetSession.title)) {
                String cleanTitle = ((optionalTarget != null ? optionalTarget.displayName() + ": " : "") + userPrompt.trim()).replaceAll("\\s+", " ");
                targetSession.title = cleanTitle.length() > 34 ? cleanTitle.substring(0, 34) + "..." : cleanTitle;
            }
            targetSession.messages.add(LlmModels.ChatMessage.user(enriched));
            targetSession.updatedAtMs = System.currentTimeMillis();
            sessions.remove(targetSession);
            sessions.add(0, targetSession);
            saveSessionLocked(targetSession);
            historySnapshot = new ArrayList<LlmModels.ChatMessage>(targetSession.messages);
            preTurnUsedTokens = ContextTokenTracker.calculateUsedTokens(
                    targetSession.lastReportedPromptTokens,
                    targetSession.lastReportedHistorySize,
                    AgentOrchestrator.getCachedSystemPromptChars(),
                    targetSession.messages);
        }

        busy = true;
        activeStatus = "Contacting AI Agent...";
        activeThinking = "";
        if (showInHud) pushHudMessage(optionalTarget != null ? optionalTarget.displayName() : "AI Agent", activeStatus);

        final Minecraft mc = Minecraft.getMinecraft();
        final List<AgentTool> tools = JeaToolRegistry.buildDefaultTools(
                () -> optionalTarget != null ? optionalTarget : TargetInspector.inspectPlayerLook(mc.thePlayer, JeaConfig.inspectReach, true),
                () -> mc.thePlayer,
                () -> {
                    if (!mc.isSingleplayer()) return null;
                    java.io.File wd = net.minecraftforge.common.DimensionManager.getCurrentSaveRootDirectory();
                    return wd != null ? wd.toPath() : null;
                },
                JeaConfig.storageScanRadius, JeaConfig.maxCommandBatch);
        final LlmModels.LlmConfig config = buildClientLlmConfig();
        final int maxContextTokens = ContextTokenTracker.maxContextTokens(config.providerType(), config.model());
        final AtomicReference<String> thinkingRef = new AtomicReference<String>("");

        CompletableFuture<List<LlmModels.ChatMessage>> preparedHistoryFuture;
        if (ContextTokenTracker.shouldAutoCompress(JeaConfig.autoCompressChat, preTurnUsedTokens, maxContextTokens, historySnapshot.size())) {
            preparedHistoryFuture = AgentOrchestrator.supplyAsync(() -> {
                activeStatus = "Auto-compressing older chat context...";
                if (showInHud) pushHudMessage(optionalTarget != null ? optionalTarget.displayName() : "AI Agent", activeStatus);
                LlmClient summaryClient = null;
                try {
                    summaryClient = LlmClientFactory.create(config.providerType());
                } catch (Exception ignored) {
                }
                ContextTokenTracker.CompressionResult res = ContextTokenTracker.compressHistory(
                        historySnapshot, ContextTokenTracker.KEEP_RECENT_MESSAGES, summaryClient, config);
                if (res.compressed()) {
                    synchronized (ClientSessionState.this) {
                        targetSession.messages.clear();
                        targetSession.messages.addAll(res.messages());
                        targetSession.lastReportedPromptTokens = 0;
                        targetSession.lastReportedHistorySize = 0;
                        targetSession.updatedAtMs = System.currentTimeMillis();
                        saveSessionLocked(targetSession);
                        pendingStatusNotice = "Context auto-compressed (" + res.compressedCount()
                                + " older messages handed over" + (res.usedLlm() ? "" : ", extractive") + ").";
                    }
                    return new ArrayList<LlmModels.ChatMessage>(res.messages());
                }
                return historySnapshot;
            });
        } else {
            preparedHistoryFuture = CompletableFuture.completedFuture(historySnapshot);
        }

        return preparedHistoryFuture.thenCompose(preparedHistory -> AgentOrchestrator.runAgentAsync(
                config, preparedHistory, tools, JeaConfig.maxAgentSteps,
                status -> {
                    activeStatus = status;
                    if (showInHud) pushHudMessage(optionalTarget != null ? optionalTarget.displayName() : "AI Agent", status);
                },
                delta -> {
                    if (showInHud) pushHudMessage(optionalTarget != null ? optionalTarget.displayName() : "AI Agent", delta);
                },
                thinking -> {
                    String safe = thinking == null ? "" : thinking;
                    thinkingRef.set(safe);
                    activeThinking = safe;
                },
                promptTokens -> {
                    if (promptTokens != null && promptTokens.intValue() > 0) {
                        synchronized (ClientSessionState.this) {
                            targetSession.lastReportedPromptTokens = promptTokens.intValue();
                            targetSession.lastReportedHistorySize = targetSession.messages.size();
                        }
                    }
                }
        )).whenComplete((answer, err) -> {
            busy = false;
            activeStatus = "";
            String capturedThinking = thinkingRef.get();
            activeThinking = "";
            String finalText;
            if (err != null) {
                finalText = LlmErrorTranslator.translate(config.providerType().getDisplayName(), err);
            } else if (answer == null || answer.trim().isEmpty() || "null".equalsIgnoreCase(answer.trim())) {
                finalText = AgentOrchestrator.modelNotPluggedMessage();
            } else {
                finalText = answer;
            }
            synchronized (ClientSessionState.this) {
                targetSession.messages.add(LlmModels.ChatMessage.assistant(finalText, capturedThinking));
                targetSession.updatedAtMs = System.currentTimeMillis();
                saveSessionLocked(targetSession);
            }
            if (showInHud) pushHudMessage(optionalTarget != null ? optionalTarget.displayName() : "AI Agent", finalText);
        });
    }
}
