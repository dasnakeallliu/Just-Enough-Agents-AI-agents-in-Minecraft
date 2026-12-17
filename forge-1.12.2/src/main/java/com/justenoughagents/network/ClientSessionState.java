package com.justenoughagents.network;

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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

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
        activeSession = new ChatSession(UUID.randomUUID().toString().substring(0, 8), "New Chat");
        sessions.add(activeSession);
    }

    public static ClientSessionState getInstance() { return INSTANCE; }

    public synchronized List<ChatSession> getSessions() { return new ArrayList<ChatSession>(sessions); }
    public synchronized String getActiveSessionId() { return activeSession.id; }
    public synchronized List<LlmModels.ChatMessage> getChatHistory() { return Collections.unmodifiableList(new ArrayList<LlmModels.ChatMessage>(activeSession.messages)); }

    public synchronized void createNewSession() {
        activeSession = new ChatSession(UUID.randomUUID().toString().substring(0, 8), "New Chat");
        sessions.add(0, activeSession);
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
                        () -> mc.player, 16, 25),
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
                () -> mc.player, 16, 25);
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
            }
            if (showInHud) pushHudMessage(optionalTarget != null ? optionalTarget.displayName() : "AI Agent", finalText);
        });
    }
}
