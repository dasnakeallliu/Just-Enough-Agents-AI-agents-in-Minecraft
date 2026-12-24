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
import com.justenoughagents.config.JeaConfig;
import com.justenoughagents.crafting.CraftingTreeResult;
import com.justenoughagents.crafting.CraftingTreeSolver;
import com.justenoughagents.crafting.Minecraft112RecipeSource;
import com.justenoughagents.llm.ContextTokenTracker;
import com.justenoughagents.llm.LlmClient;
import com.justenoughagents.llm.LlmClientFactory;
import com.justenoughagents.llm.LlmErrorTranslator;
import com.justenoughagents.llm.LlmModels;
import com.justenoughagents.llm.LlmProviderType;
import com.justenoughagents.mcp.LocalMcpServer;
import com.justenoughagents.storage.StorageAggregator;
import net.minecraft.client.Minecraft;
import net.minecraft.util.text.TextComponentString;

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
import java.util.stream.Stream;

/**
 * Client-side session state for saved chats, HUD toasts, crafting trees, and Local MCP (1.12.2, Java 8).
 */
public final class ClientSessionState {
    public static final class ChatSession {
        public final String id;
        public String title;
        public final List<LlmModels.ChatMessage> messages = new ArrayList<LlmModels.ChatMessage>();
        public long updatedAtMs;
        public int lastReportedPromptTokens = -1;
        public int lastReportedMessageCount = -1;

        public ChatSession(String id, String title) {
            this.id = id;
            this.title = title;
            this.updatedAtMs = System.currentTimeMillis();
        }
    }

    public static final int MAX_CROSS_CHAT_MESSAGES = 20;
    public static final int MAX_CROSS_CHAT_CHARS = 4000;
    private static final Gson PRETTY_GSON = new GsonBuilder().setPrettyPrinting().create();

    private static final ClientSessionState INSTANCE = new ClientSessionState();
    private final List<ChatSession> sessions = new ArrayList<ChatSession>();
    private ChatSession activeSession;

    private volatile boolean busy = false;
    private volatile String activeStatus = "";
    private volatile String hudTitle = "";
    private volatile String hudResponseText = "";
    private volatile long hudResponseTimestampMs = 0L;
    private volatile CraftingTreeResult lastCraftingResult;
    private volatile StorageAggregator.StorageSnapshot serverStorageSnapshot = StorageAggregator.StorageSnapshot.empty();
    private volatile String draftChatText = "";
    private volatile String lastCompressionNotice = "";
    private volatile long lastCompressionNoticeMs = 0L;

    private ClientSessionState() {
        loadSessionsFromDirLocked(JeaApiKeyStore.resolveGameDir());
    }

    public static ClientSessionState getInstance() { return INSTANCE; }

    public synchronized void reloadFromDisk() {
        loadSessionsFromDirLocked(JeaApiKeyStore.resolveGameDir());
    }

    public synchronized void reloadFromDisk(Path gameDir) {
        loadSessionsFromDirLocked(gameDir);
    }

    private void loadSessionsFromDirLocked(Path gameDir) {
        sessions.clear();
        List<ChatSession> loaded = loadAllSessionsFromDisk(gameDir);
        if (!loaded.isEmpty()) {
            sessions.addAll(loaded);
            activeSession = sessions.get(0);
        } else {
            activeSession = new ChatSession(UUID.randomUUID().toString().substring(0, 8), "New Chat");
            sessions.add(activeSession);
        }
    }

    public synchronized List<ChatSession> getSessions() { return new ArrayList<ChatSession>(sessions); }
    public synchronized String getActiveSessionId() { return activeSession.id; }
    public synchronized List<LlmModels.ChatMessage> getChatHistory() { return Collections.unmodifiableList(new ArrayList<LlmModels.ChatMessage>(activeSession.messages)); }

    public synchronized void createNewSession() {
        activeSession = new ChatSession(UUID.randomUUID().toString().substring(0, 8), "New Chat");
        sessions.add(0, activeSession);
        saveSessionToDisk(JeaApiKeyStore.resolveGameDir(), activeSession);
    }

    public synchronized void clearActiveSessionContent() {
        if (activeSession == null) {
            return;
        }
        activeSession.messages.clear();
        activeSession.lastReportedPromptTokens = -1;
        activeSession.lastReportedMessageCount = -1;
        activeSession.updatedAtMs = System.currentTimeMillis();
        lastCompressionNotice = "";
        lastCompressionNoticeMs = 0L;
        saveSessionToDisk(JeaApiKeyStore.resolveGameDir(), activeSession);
    }

    public synchronized void persistSession(ChatSession session) {
        if (session != null) {
            saveSessionToDisk(JeaApiKeyStore.resolveGameDir(), session);
        }
    }

    public synchronized void selectSession(String id) {
        for (ChatSession s : sessions) {
            if (s.id.equals(id)) {
                activeSession = s;
                return;
            }
        }
    }

    public synchronized void deleteSession(String id) {
        if (sessions.size() <= 1) return;
        sessions.removeIf(s -> s.id.equals(id));
        if (activeSession.id.equals(id)) activeSession = sessions.get(0);
        deleteSessionFile(JeaApiKeyStore.resolveGameDir(), id);
    }

    public synchronized boolean renameSession(String id, String newTitle) {
        if (id == null || newTitle == null) {
            return false;
        }
        String clean = newTitle.replaceAll("[\\r\\n]+", " ").replaceAll("\\s+", " ").trim();
        if (clean.isEmpty()) {
            return false;
        }
        if (clean.length() > 40) {
            clean = clean.substring(0, 40).trim();
            if (clean.isEmpty()) {
                return false;
            }
        }
        for (ChatSession s : sessions) {
            if (s.id.equals(id)) {
                s.title = clean;
                s.updatedAtMs = System.currentTimeMillis();
                saveSessionToDisk(JeaApiKeyStore.resolveGameDir(), s);
                return true;
            }
        }
        return false;
    }

    public static Path chatsDirectory(Path gameDir) {
        Path base = gameDir != null ? gameDir : JeaApiKeyStore.resolveGameDir();
        return base.resolve("jea_local").resolve("chats");
    }

    public static boolean isValidSessionId(String sessionId) {
        if (sessionId == null || sessionId.isEmpty() || sessionId.length() > 64) {
            return false;
        }
        for (int i = 0; i < sessionId.length(); i++) {
            char c = sessionId.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    public static String sanitizeSessionId(String rawId) {
        if (rawId == null) {
            return "";
        }
        String trimmed = rawId.trim();
        return isValidSessionId(trimmed) ? trimmed : "";
    }

    public static Path resolveSessionFile(Path gameDir, String sessionId) {
        String safe = sanitizeSessionId(sessionId);
        if (safe.isEmpty()) {
            throw new SecurityException("Invalid session ID (allowed: [a-zA-Z0-9_-]): " + sessionId);
        }
        Path dir = chatsDirectory(gameDir).toAbsolutePath().normalize();
        Path target = dir.resolve(safe + ".json").normalize();
        if (!target.startsWith(dir) || !dir.equals(target.getParent())) {
            throw new SecurityException("Path traversal blocked for session ID: " + sessionId);
        }
        return target;
    }

    public static Path saveSessionToDisk(Path gameDir, ChatSession session) {
        if (session == null) {
            return null;
        }
        Path file = resolveSessionFile(gameDir, session.id);
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            JsonObject root = new JsonObject();
            root.addProperty("id", session.id);
            root.addProperty("title", session.title == null ? "New Chat" : session.title);
            root.addProperty("updatedAtMs", session.updatedAtMs);
            root.addProperty("lastReportedPromptTokens", session.lastReportedPromptTokens);
            root.addProperty("lastReportedMessageCount", session.lastReportedMessageCount);
            JsonArray arr = new JsonArray();
            for (LlmModels.ChatMessage m : session.messages) {
                if (m == null) continue;
                JsonObject mo = new JsonObject();
                mo.addProperty("role", m.role() != null ? m.role().name() : LlmModels.Role.USER.name());
                mo.addProperty("content", m.content() != null ? m.content() : "");
                if (m.hasThinking()) {
                    mo.addProperty("thinking", m.thinking());
                }
                arr.add(mo);
            }
            root.add("messages", arr);
            Files.write(file, PRETTY_GSON.toJson(root).getBytes(StandardCharsets.UTF_8));
            return file;
        } catch (IOException ignored) {
            return null;
        }
    }

    public static ChatSession loadSessionFromDisk(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return null;
        }
        try {
            String raw = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            JsonElement parsed = new JsonParser().parse(raw);
            if (!parsed.isJsonObject()) {
                return null;
            }
            JsonObject root = parsed.getAsJsonObject();
            String id = root.has("id") ? sanitizeSessionId(root.get("id").getAsString()) : "";
            if (id.isEmpty()) {
                String fn = file.getFileName().toString();
                if (fn.endsWith(".json")) {
                    id = sanitizeSessionId(fn.substring(0, fn.length() - 5));
                }
            }
            if (id.isEmpty()) {
                return null;
            }
            String title = root.has("title") && !root.get("title").isJsonNull()
                    ? root.get("title").getAsString() : "New Chat";
            ChatSession session = new ChatSession(id, title);
            if (root.has("updatedAtMs") && !root.get("updatedAtMs").isJsonNull()) {
                session.updatedAtMs = root.get("updatedAtMs").getAsLong();
            }
            if (root.has("lastReportedPromptTokens") && !root.get("lastReportedPromptTokens").isJsonNull()) {
                session.lastReportedPromptTokens = root.get("lastReportedPromptTokens").getAsInt();
            }
            if (root.has("lastReportedMessageCount") && !root.get("lastReportedMessageCount").isJsonNull()) {
                session.lastReportedMessageCount = root.get("lastReportedMessageCount").getAsInt();
            }
            if (root.has("messages") && root.get("messages").isJsonArray()) {
                JsonArray arr = root.getAsJsonArray("messages");
                for (JsonElement el : arr) {
                    if (!el.isJsonObject()) continue;
                    JsonObject mo = el.getAsJsonObject();
                    String roleStr = mo.has("role") && !mo.get("role").isJsonNull()
                            ? mo.get("role").getAsString() : "USER";
                    String content = mo.has("content") && !mo.get("content").isJsonNull()
                            ? mo.get("content").getAsString() : "";
                    String thinking = mo.has("thinking") && !mo.get("thinking").isJsonNull()
                            ? mo.get("thinking").getAsString() : "";
                    LlmModels.Role role;
                    try {
                        role = LlmModels.Role.valueOf(roleStr.trim().toUpperCase(Locale.ROOT));
                    } catch (IllegalArgumentException ex) {
                        role = LlmModels.Role.USER;
                    }
                    if (role == LlmModels.Role.ASSISTANT) {
                        session.messages.add(LlmModels.ChatMessage.assistant(content, thinking));
                    } else if (role == LlmModels.Role.SYSTEM) {
                        session.messages.add(LlmModels.ChatMessage.system(content));
                    } else {
                        session.messages.add(LlmModels.ChatMessage.user(content));
                    }
                }
            }
            return session;
        } catch (Exception ignored) {
            return null;
        }
    }

    public static List<ChatSession> loadAllSessionsFromDisk(Path gameDir) {
        List<ChatSession> result = new ArrayList<ChatSession>();
        Path dir = chatsDirectory(gameDir);
        if (!Files.isDirectory(dir)) {
            return result;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                    .forEach(p -> {
                        ChatSession s = loadSessionFromDisk(p);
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

    public static boolean deleteSessionFile(Path gameDir, String sessionId) {
        try {
            Path file = resolveSessionFile(gameDir, sessionId);
            return Files.deleteIfExists(file);
        } catch (SecurityException | IOException ignored) {
            return false;
        }
    }

    public static String listSavedChatsSummary(Path gameDir, String activeSessionId) {
        List<ChatSession> all = loadAllSessionsFromDisk(gameDir);
        if (all.isEmpty()) {
            return "No saved chats found.";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Saved chats (").append(all.size()).append("):\n");
        for (ChatSession s : all) {
            boolean isActive = activeSessionId != null && activeSessionId.equals(s.id);
            sb.append("- [").append(s.id).append("] \"")
                    .append(s.title == null ? "New Chat" : s.title).append("\" (")
                    .append(s.messages.size()).append(" msgs)");
            if (isActive) {
                sb.append(" [ACTIVE]");
            }
            if (!s.messages.isEmpty()) {
                LlmModels.ChatMessage last = s.messages.get(s.messages.size() - 1);
                String preview = (last.content() == null ? "" : last.content()).replaceAll("\\s+", " ").trim();
                if (preview.length() > 80) {
                    preview = preview.substring(0, 80) + "...";
                }
                sb.append(" — ").append(preview);
            } else {
                sb.append(" — (empty)");
            }
            sb.append("\n");
        }
        return sb.toString().trim();
    }

    public static String readOtherChatContext(Path gameDir, String activeSessionId, String chatId, String query, int maxMessages) {
        int limit = maxMessages <= 0 ? MAX_CROSS_CHAT_MESSAGES : Math.min(MAX_CROSS_CHAT_MESSAGES, maxMessages);
        String cleanId = chatId == null ? "" : chatId.trim();
        String cleanQuery = query == null ? "" : query.trim();

        ChatSession target = null;
        if (!cleanId.isEmpty()) {
            Path file;
            try {
                file = resolveSessionFile(gameDir, cleanId);
            } catch (SecurityException e) {
                return "Blocked invalid chat_id: " + e.getMessage();
            }
            if (!Files.isRegularFile(file)) {
                return "Saved chat not found: " + cleanId;
            }
            target = loadSessionFromDisk(file);
            if (target == null) {
                return "Failed to read saved chat: " + cleanId;
            }
        } else if (!cleanQuery.isEmpty()) {
            String lowerQ = cleanQuery.toLowerCase(Locale.ROOT);
            List<ChatSession> all = loadAllSessionsFromDisk(gameDir);
            ChatSession fallbackActive = null;
            for (ChatSession s : all) {
                boolean matches = (s.title != null && s.title.toLowerCase(Locale.ROOT).contains(lowerQ));
                if (!matches) {
                    for (LlmModels.ChatMessage m : s.messages) {
                        if (m.content() != null && m.content().toLowerCase(Locale.ROOT).contains(lowerQ)) {
                            matches = true;
                            break;
                        }
                    }
                }
                if (matches) {
                    if (activeSessionId != null && activeSessionId.equals(s.id)) {
                        if (fallbackActive == null) fallbackActive = s;
                    } else {
                        target = s;
                        break;
                    }
                }
            }
            if (target == null) {
                target = fallbackActive;
            }
            if (target == null) {
                return "No saved chat matching '" + cleanQuery + "'.";
            }
        } else {
            return "Specify chat_id or query to read a chat.\n" + listSavedChatsSummary(gameDir, activeSessionId);
        }

        int total = target.messages.size();
        int startIdx = Math.max(0, total - limit);
        int shown = total - startIdx;
        StringBuilder sb = new StringBuilder();
        sb.append("Chat [").append(target.id).append("] \"")
                .append(target.title == null ? "New Chat" : target.title).append("\"");
        if (activeSessionId != null && activeSessionId.equals(target.id)) {
            sb.append(" [ACTIVE]");
        }
        sb.append(" (").append(total).append(" messages total, showing last ").append(shown).append("):\n");
        if (total == 0) {
            sb.append("(no messages)");
            return sb.toString();
        }
        String suffix = "\n...(truncated at " + MAX_CROSS_CHAT_CHARS + " chars)";
        int budget = MAX_CROSS_CHAT_CHARS - suffix.length();
        for (int i = startIdx; i < total; i++) {
            LlmModels.ChatMessage m = target.messages.get(i);
            String roleLabel = m.role() == LlmModels.Role.USER ? "User"
                    : (m.role() == LlmModels.Role.ASSISTANT ? "Assistant" : String.valueOf(m.role()));
            String entry = "[" + roleLabel + "]: " + (m.content() == null ? "" : m.content()) + "\n";
            if (sb.length() + entry.length() > MAX_CROSS_CHAT_CHARS) {
                int remain = Math.max(0, budget - sb.length());
                if (remain > 0) {
                    sb.append(entry.substring(0, Math.min(remain, entry.length())));
                }
                sb.append(suffix);
                break;
            }
            sb.append(entry);
        }
        return sb.toString().trim();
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
    public String getDraftChatText() { return draftChatText; }
    public void setDraftChatText(String draft) { this.draftChatText = draft == null ? "" : draft; }

    public String getLastCompressionNotice() {
        if (lastCompressionNotice == null || lastCompressionNotice.isEmpty()) return "";
        if (System.currentTimeMillis() - lastCompressionNoticeMs > 12000L) {
            lastCompressionNotice = "";
            return "";
        }
        return lastCompressionNotice;
    }

    public synchronized ContextTokenTracker.UsageSnapshot getCurrentTokenUsage() {
        LlmProviderType provider = JeaConfig.activeProvider != null ? JeaConfig.activeProvider : LlmProviderType.OPENAI;
        String modelId = JeaConfig.resolveModel(provider);
        String sysPrompt = AgentOrchestrator.DEFAULT_SYSTEM_PROMPT + JeaConfig.buildModpackPromptHeader();
        return ContextTokenTracker.computeUsage(
                provider,
                modelId,
                activeSession.lastReportedPromptTokens,
                activeSession.lastReportedMessageCount,
                sysPrompt,
                activeSession.messages
        );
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
        if (!JeaConfig.allowLocalMcpServer) {
            return "Local MCP server is disabled by config/justenoughagents-modpack.cfg.";
        }
        final Minecraft mc = Minecraft.getMinecraft();
        LocalMcpServer.getInstance().setUnsolicitedReplyHandler(msg -> {
            synchronized (ClientSessionState.this) {
                activeSession.messages.add(LlmModels.ChatMessage.assistant(msg));
                activeSession.updatedAtMs = System.currentTimeMillis();
                saveSessionToDisk(JeaApiKeyStore.resolveGameDir(), activeSession);
            }
            String sender = LocalMcpServer.getInstance().getConnectedClientName();
            final String label = (sender == null || sender.trim().isEmpty()) ? "MCP Agent" : sender;
            pushHudMessage(label, msg);
            mc.addScheduledTask(() -> {
                if (mc.player != null) mc.player.sendMessage(new TextComponentString("[" + label + "] " + msg));
            });
        });
        return LocalMcpServer.getInstance().start(
                JeaConfig.mcpPort,
                JeaApiKeyStore.getMcpServerAuthToken(),
                () -> JeaToolRegistry.buildDefaultTools(
                        () -> TargetInspector.inspectPlayerLook(mc.player, JeaConfig.inspectReach, true),
                        () -> mc.player,
                        () -> {
                            net.minecraft.server.MinecraftServer srv = mc.getIntegratedServer();
                            if (srv == null) return null;
                            java.io.File wd = srv.getActiveAnvilConverter().getFile(srv.getFolderName(), "");
                            return wd != null ? wd.toPath() : null;
                        },
                        16, 25),
                callable -> {
                    try {
                        return mc.addScheduledTask(() -> {
                            try { return callable.call(); } catch (Exception e) { return "Tool error: " + e.getMessage(); }
                        }).get(10, TimeUnit.SECONDS);
                    } catch (Exception e) {
                        return "Main-thread execution failed: " + e.getMessage();
                    }
                }
        );
    }

    public CraftingTreeResult computeClientCraftingTree(String itemId, long quantity, boolean subtractStorage) {
        Minecraft mc = Minecraft.getMinecraft();
        String normalized = itemId.contains(":") ? itemId.trim() : "minecraft:" + itemId.trim();
        CraftingTreeSolver solver = new CraftingTreeSolver(Minecraft112RecipeSource.getCached());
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

    public CompletableFuture<String> submitPromptAsync(String userPrompt, final TargetInspector.TargetInfo optionalTarget, final boolean showInHud) {
        if (userPrompt == null || userPrompt.trim().isEmpty()) {
            return CompletableFuture.completedFuture("");
        }
        JeaNetwork.requestStorageSync();

        String enriched = optionalTarget != null
                ? "[Sight: " + optionalTarget.toShortSightSummary() + "]\n" + userPrompt
                : userPrompt;

        final ChatSession targetSession;
        final List<LlmModels.ChatMessage> historySnapshot;
        final int prevReportedTokens;
        final int prevReportedMsgCount;
        synchronized (this) {
            targetSession = activeSession;
            if (targetSession.messages.isEmpty() || "New Chat".equals(targetSession.title)) {
                String cleanTitle = ((optionalTarget != null ? optionalTarget.displayName() + ": " : "") + userPrompt.trim()).replaceAll("\\s+", " ");
                targetSession.title = cleanTitle.length() > 34 ? cleanTitle.substring(0, 34) + "..." : cleanTitle;
            }
            targetSession.messages.add(LlmModels.ChatMessage.user(enriched));
            targetSession.updatedAtMs = System.currentTimeMillis();
            sessions.remove(targetSession);
            sessions.add(0, targetSession);
            saveSessionToDisk(JeaApiKeyStore.resolveGameDir(), targetSession);
            historySnapshot = new ArrayList<LlmModels.ChatMessage>(targetSession.messages);
            prevReportedTokens = targetSession.lastReportedPromptTokens;
            prevReportedMsgCount = targetSession.lastReportedMessageCount;
        }

        busy = true;
        activeStatus = "Contacting AI Agent...";
        if (showInHud) pushHudMessage(optionalTarget != null ? optionalTarget.displayName() : "AI Agent", activeStatus);

        final Minecraft mc = Minecraft.getMinecraft();
        final List<AgentTool> tools = JeaToolRegistry.buildDefaultTools(
                () -> optionalTarget != null ? optionalTarget : TargetInspector.inspectPlayerLook(mc.player, JeaConfig.inspectReach, true),
                () -> mc.player,
                () -> {
                    net.minecraft.server.MinecraftServer srv = mc.getIntegratedServer();
                    if (srv == null) return null;
                    java.io.File wd = srv.getActiveAnvilConverter().getFile(srv.getFolderName(), "");
                    return wd != null ? wd.toPath() : null;
                },
                16, 25);
        final LlmModels.LlmConfig config = buildClientLlmConfig();
        final String[] capturedThinking = new String[] { "" };

        String sysPrompt = AgentOrchestrator.DEFAULT_SYSTEM_PROMPT + JeaConfig.buildModpackPromptHeader();
        ContextTokenTracker.UsageSnapshot preUsage = ContextTokenTracker.computeUsage(
                config.providerType(), config.model(), prevReportedTokens, prevReportedMsgCount, sysPrompt, historySnapshot);
        final boolean needsCompress = ContextTokenTracker.shouldAutoCompress(
                JeaConfig.autoCompressChat, preUsage.usedTokens(), preUsage.maxTokens(), historySnapshot.size());

        CompletableFuture<List<LlmModels.ChatMessage>> preparedHistoryFuture;
        if (needsCompress) {
            activeStatus = "Auto-compressing chat history...";
            if (showInHud) pushHudMessage(optionalTarget != null ? optionalTarget.displayName() : "AI Agent", activeStatus);
            preparedHistoryFuture = CompletableFuture.supplyAsync(() -> {
                LlmClient client = LlmClientFactory.create(config.providerType());
                ContextTokenTracker.CompressionResult res = ContextTokenTracker.compressHistory(historySnapshot, config, client);
                if (res.compressed()) {
                    synchronized (ClientSessionState.this) {
                        targetSession.messages.clear();
                        targetSession.messages.addAll(res.history());
                        targetSession.lastReportedPromptTokens = -1;
                        targetSession.lastReportedMessageCount = -1;
                        targetSession.updatedAtMs = System.currentTimeMillis();
                        saveSessionToDisk(JeaApiKeyStore.resolveGameDir(), targetSession);
                    }
                    lastCompressionNotice = res.notice();
                    lastCompressionNoticeMs = System.currentTimeMillis();
                    activeStatus = res.notice();
                    return new ArrayList<LlmModels.ChatMessage>(res.history());
                }
                return historySnapshot;
            });
        } else {
            preparedHistoryFuture = CompletableFuture.completedFuture(historySnapshot);
        }

        return preparedHistoryFuture.thenCompose(historyForRun -> {
            final int runHistorySize = historyForRun.size();
            return AgentOrchestrator.runAgentAsync(
                    config, historyForRun, tools, JeaConfig.maxAgentSteps,
                    status -> {
                        activeStatus = status;
                        if (showInHud) pushHudMessage(optionalTarget != null ? optionalTarget.displayName() : "AI Agent", status);
                    },
                    delta -> {
                        if (showInHud) pushHudMessage(optionalTarget != null ? optionalTarget.displayName() : "AI Agent", delta);
                    },
                    thinking -> capturedThinking[0] = thinking == null ? "" : thinking,
                    reportedTokens -> {
                        if (reportedTokens != null && reportedTokens.intValue() > 0) {
                            synchronized (ClientSessionState.this) {
                                targetSession.lastReportedPromptTokens = reportedTokens.intValue();
                                targetSession.lastReportedMessageCount = runHistorySize;
                            }
                        }
                    }
            );
        }).whenComplete((answer, err) -> {
            busy = false;
            activeStatus = "";
            String finalText;
            if (err != null) {
                finalText = LlmErrorTranslator.translate(config.providerType().getDisplayName(), err);
            } else if (answer == null || answer.trim().isEmpty() || "null".equalsIgnoreCase(answer.trim())) {
                finalText = AgentOrchestrator.modelNotPluggedMessage();
            } else {
                finalText = answer;
            }
            synchronized (ClientSessionState.this) {
                targetSession.messages.add(LlmModels.ChatMessage.assistant(finalText, capturedThinking[0]));
                targetSession.updatedAtMs = System.currentTimeMillis();
                saveSessionToDisk(JeaApiKeyStore.resolveGameDir(), targetSession);
            }
            if (showInHud) pushHudMessage(optionalTarget != null ? optionalTarget.displayName() : "AI Agent", finalText);
        });
    }
}
