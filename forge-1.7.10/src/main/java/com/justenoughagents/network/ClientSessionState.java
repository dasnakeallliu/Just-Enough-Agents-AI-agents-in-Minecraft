package com.justenoughagents.network;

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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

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

    private static final ClientSessionState INSTANCE = new ClientSessionState();
    private final List<ChatSession> sessions = new ArrayList<ChatSession>();
    private ChatSession activeSession;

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
        for (int i = 0; i < sessions.size(); i++) {
            if (sessions.get(i).id.equals(id)) {
                sessions.remove(i);
                break;
            }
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
                activeSession.messages.add(LlmModels.ChatMessage.assistant(msg));
                activeSession.updatedAtMs = System.currentTimeMillis();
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
                        () -> mc.thePlayer, JeaConfig.storageScanRadius, JeaConfig.maxCommandBatch),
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
                () -> mc.thePlayer, JeaConfig.storageScanRadius, JeaConfig.maxCommandBatch);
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
            }
            if (showInHud) pushHudMessage(optionalTarget != null ? optionalTarget.displayName() : "AI Agent", finalText);
        });
    }
}
