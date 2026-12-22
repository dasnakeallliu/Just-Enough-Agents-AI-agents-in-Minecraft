package com.justenoughagents.client.gui;

import com.justenoughagents.agent.SkillManager;
import com.justenoughagents.agent.TargetInspector;
import com.justenoughagents.config.JeaApiKeyStore;
import com.justenoughagents.config.JeaClientConfig;
import com.justenoughagents.crafting.CraftingTreeResult;
import com.justenoughagents.graph.GraphModel;
import com.justenoughagents.llm.ContextTokenTracker;
import com.justenoughagents.llm.LlmClient;
import com.justenoughagents.llm.LlmClientFactory;
import com.justenoughagents.llm.LlmModels;
import com.justenoughagents.llm.LlmProviderType;
import com.justenoughagents.mcp.LocalMcpServer;
import com.justenoughagents.network.ClientSessionState;
import com.justenoughagents.network.JeaNetwork;
import com.justenoughagents.safety.ActionExecutor;
import com.justenoughagents.safety.PendingActionManager;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.neoforged.fml.loading.FMLPaths;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * DeepSeek-Harness-styled two-column GUI for Just Enough Agents (Keybind: J).
 * Left sidebar: Brand, + New Chat, Navigation with live pending badge, Status & HUD toggle.
 * Main workspace: Top quick model-switcher bar + Agent Chat (bubbles & floating composer),
 * Crafting Tree, Scripts & Safety, Skills (SKILL.md), and Settings / Local MCP.
 */
public class JeaMainScreen extends Screen {
    // DeepSeek-inspired dark palette
    private static final int COL_WINDOW_BG = 0xF2121722;
    private static final int COL_SIDEBAR_BG = 0xF80D111A;
    private static final int COL_TOPBAR_BG = 0xF5101520;
    private static final int COL_SURFACE = 0xFF171E2E;
    private static final int COL_SURFACE_ALT = 0xFF1B2438;
    private static final int COL_USER_BUBBLE = 0xFF1D2C4F;
    private static final int COL_BORDER = 0xFF263147;
    private static final int COL_ACCENT = 0xFF4D6BFE;
    private static final int COL_TEXT = 0xFFF1F5F9;
    private static final int COL_MUTED = 0xFF94A3B8;

    private int activeTab;
    private final long openedAtMs = System.currentTimeMillis();
    private int lastNonSettingsTab = 0;
    private final Screen returnScreen;
    private String initialCraftItem;
    private int scrollOffset = 0;
    private int sidebarScrollOffset = 0;
    private int selectedPendingIndex = 0;
    private int lastKnownPendingCount = -1;
    private volatile String statusBanner = "";
    private volatile int statusBannerColor = 0xFF34D399;

    // Two-column layout geometry
    private int left;
    private int top;
    private int boxW;
    private int boxH;
    private int sidebarW = 122;
    private int mainX;
    private int mainW;
    private int topBarH = 28;

    // Tab 0 (Chat) widgets
    private EditBox chatInput;
    private String unsentChatDraft = "";
    private boolean attachLookTarget = true;

    // Sidebar inline chat rename state
    private String renamingSessionId = null;
    private EditBox renameInput = null;
    private String renameDraft = "";

    // Tab 1 (Crafting Tree) widgets
    private EditBox craftItemInput;
    private EditBox craftCountInput;
    private String unsentCraftItemDraft = null;
    private String unsentCraftCountDraft = "1";
    private boolean subtractStorage = true;

    // Tab 3 (Settings) & global dropdown state
    private EditBox apiKeyInput;
    private EditBox customModelInput;
    private EditBox baseUrlInput;
    private boolean revealApiKey = false;
    private boolean customModelMode = false;
    private boolean modelDropdownOpen = false;
    private boolean endpointUrlUnlocked = false;
    private boolean showingUrlUnlockWarning = false;
    private boolean urlRiskCheckboxTicked = false;
    private int dropdownX, dropdownY, dropdownW;

    // Tab 4 (Skills / SKILL.md) widgets
    private int selectedSkillIndex = 0;
    private boolean creatingNewSkill = false;
    private EditBox skillNameInput;
    private MultiLineEditBox skillContentBox;

    // Tab 5 (Interactive Graph Canvas) state
    private float graphPanX = 0.0f;
    private float graphPanY = 18.0f;
    private float graphZoom = 1.0f;
    private boolean draggingGraph = false;
    private int graphCanvasX, graphCanvasY, graphCanvasW, graphCanvasH;

    public JeaMainScreen() {
        this(0, "", null);
    }

    public JeaMainScreen(int initialTab, String initialCraftItem) {
        this(initialTab, initialCraftItem, null);
    }

    public JeaMainScreen(int initialTab, String initialCraftItem, Screen returnScreen) {
        super(Component.translatable("jea.screen.title"));
        this.activeTab = initialTab;
        this.initialCraftItem = initialCraftItem == null ? "" : initialCraftItem;
        this.returnScreen = returnScreen;
    }

    private static String tr(String key, Object... args) {
        return Component.translatable(key, args).getString();
    }

    @Override
    public void onClose() {
        JeaClientConfig.saveToDisk();
        Minecraft.getInstance().setScreen(this.returnScreen);
    }

    @Override
    protected void init() {
        this.boxW = Math.min(780, this.width - 16);
        this.boxH = Math.min(460, this.height - 16);
        this.left = (this.width - boxW) / 2;
        this.top = (this.height - boxH) / 2;
        this.sidebarW = Math.min(144, Math.max(112, boxW / 5));
        this.mainX = left + sidebarW;
        this.mainW = boxW - sidebarW;

        rebuildLayout();
    }

    private void rebuildLayout() {
        // Preserve unsent user input across rebuildLayout() / button clicks / window resize
        if (this.chatInput != null) {
            this.unsentChatDraft = this.chatInput.getValue();
        }
        if (this.renameInput != null && this.renamingSessionId != null) {
            this.renameDraft = this.renameInput.getValue();
        }
        if (this.craftItemInput != null) {
            this.unsentCraftItemDraft = this.craftItemInput.getValue();
        }
        if (this.craftCountInput != null) {
            this.unsentCraftCountDraft = this.craftCountInput.getValue();
        }

        this.clearWidgets();
        this.renameInput = null;
        this.scrollOffset = 0;
        this.modelDropdownOpen = false;

        LlmProviderType current = JeaClientConfig.ACTIVE_PROVIDER.get();
        String activeModelId = JeaClientConfig.resolveModel(current);

        // ---- 1. LEFT SIDEBAR (DeepSeek Saved Chats) ----
        int sbX = left + 8;
        int sbW = sidebarW - 16;

        // "+ New Chat" primary button
        this.addRenderableWidget(ModernButton.of(sbX, top + 30, sbW, 20, tr("jea.ui.new_chat"), ModernButton.Style.PRIMARY, () -> {
            this.renamingSessionId = null;
            this.renameDraft = "";
            ClientSessionState.getInstance().createNewSession();
            this.activeTab = 0;
            this.sidebarScrollOffset = 0;
            setStatus("Started a new chat.", 0xFF60A5FA);
            rebuildLayout();
        }));

        // Saved Chats list filling the sidebar
        boolean hasActiveTask = com.justenoughagents.agent.TaskTracker.getInstance().getActiveTask() != null;
        List<ClientSessionState.ChatSession> sessions = ClientSessionState.getInstance().getSessions();
        String activeSessionId = ClientSessionState.getInstance().getActiveSessionId();
        if (this.renamingSessionId != null && (this.activeTab != 0 || !this.renamingSessionId.equals(activeSessionId))) {
            this.renamingSessionId = null;
            this.renameDraft = "";
        }
        int chatsTop = top + 66;
        int chatsBottom = top + boxH - (hasActiveTask ? 92 : 70);
        int rowStep = 21;
        int maxVisibleChats = Math.max(1, (chatsBottom - chatsTop) / rowStep);
        int maxSidebarScroll = Math.max(0, sessions.size() - maxVisibleChats);
        if (sidebarScrollOffset > maxSidebarScroll) sidebarScrollOffset = maxSidebarScroll;

        for (int i = 0; i < Math.min(maxVisibleChats, sessions.size() - sidebarScrollOffset); i++) {
            ClientSessionState.ChatSession sess = sessions.get(sidebarScrollOffset + i);
            boolean isCurrent = sess.id.equals(activeSessionId) && activeTab == 0;
            int ry = chatsTop + i * rowStep;

            if (isCurrent && sess.id.equals(this.renamingSessionId)) {
                int okW = 24;
                int editW = Math.max(40, sbW - okW - 2);
                this.renameInput = new EditBox(this.font, sbX, ry + 1, editW, 17, Component.literal("Rename chat"));
                this.renameInput.setMaxLength(40);
                this.renameInput.setValue(this.renameDraft != null ? this.renameDraft : (sess.title == null ? "" : sess.title));
                this.renameInput.moveCursorToEnd(false);
                this.renameInput.setResponder(val -> this.renameDraft = val == null ? "" : val);
                this.addRenderableWidget(this.renameInput);
                this.addRenderableWidget(ModernButton.of(sbX + sbW - okW, ry, okW, 19, "OK", ModernButton.Style.PRIMARY, this::commitRename));
                continue;
            }

            boolean showDelete = isCurrent && sessions.size() > 1;
            int itemW = isCurrent ? (showDelete ? sbW - 36 : sbW - 18) : sbW;

            this.addRenderableWidget(ModernButton.nav(sbX, ry, itemW, 19, sess.title, isCurrent, () -> {
                this.renamingSessionId = null;
                this.renameDraft = "";
                ClientSessionState.getInstance().selectSession(sess.id);
                this.activeTab = 0;
                this.scrollOffset = 0;
                rebuildLayout();
            }));

            if (isCurrent) {
                int renameX = showDelete ? (sbX + sbW - 34) : (sbX + sbW - 16);
                this.addRenderableWidget(ModernButton.of(renameX, ry, 16, 19, "R", ModernButton.Style.NAV_INACTIVE, () -> startRename(sess)));
            }

            if (showDelete) {
                this.addRenderableWidget(ModernButton.of(sbX + sbW - 16, ry, 16, 19, "x", ModernButton.Style.NAV_INACTIVE, () -> {
                    this.renamingSessionId = null;
                    this.renameDraft = "";
                    ClientSessionState.getInstance().deleteSession(sess.id);
                    rebuildLayout();
                }));
            }
        }

        // Clear Active Task button (shown above status card whenever a HUD task is active)
        if (hasActiveTask) {
            this.addRenderableWidget(ModernButton.of(sbX, top + boxH - 86, sbW, 18,
                    tr("jea.ui.clear_task"), ModernButton.Style.DANGER, () -> {
                        com.justenoughagents.agent.TaskTracker.getInstance().clearTask();
                        setStatus(tr("jea.ui.task_cleared"), 0xFFF59E0B);
                        rebuildLayout();
                    }));
        }

        // Bottom sidebar HUD toggle pill
        this.addRenderableWidget(ModernButton.of(sbX, top + boxH - 26, sbW, 18,
                tr("jea.ui.sight_hud", JeaClientConfig.HUD_ENABLED.get() ? tr("jea.ui.on") : tr("jea.ui.off")),
                ModernButton.Style.CHIP, () -> {
                    JeaClientConfig.HUD_ENABLED.set(!JeaClientConfig.HUD_ENABLED.get());
                    JeaClientConfig.saveToDisk();
                    rebuildLayout();
                }));

        // ---- 2. TOP HEADER BAR (Model Switcher + Mode Pills + Gear Settings + Close) ----
        int pendingCount = PendingActionManager.getInstance().listAll().size();
        String chatLabel = tr("jea.tab.chat");
        String craftLabel = tr("jea.tab.craft");
        String graphLabel = tr("jea.tab.graph");
        String skillsLabel = tr("jea.tab.skills");
        String scriptsBase = tr("jea.tab.scripts");
        String scriptsLabel = pendingCount > 0 ? scriptsBase + "(" + pendingCount + ")" : scriptsBase;

        int chatW = Math.max(38, this.font.width(chatLabel) + 14);
        int craftW = Math.max(42, this.font.width(craftLabel) + 14);
        int graphW = Math.max(44, this.font.width(graphLabel) + 14);
        int scriptsW = Math.max(50, this.font.width(scriptsLabel) + 14);
        int skillsW = Math.max(42, this.font.width(skillsLabel) + 14);
        int gap = 3;
        int tabsTotalW = chatW + craftW + graphW + scriptsW + skillsW + gap * 4;

        int rightCursor = mainX + mainW - 8;
        // Close [X]
        rightCursor -= 18;
        this.addRenderableWidget(ModernButton.of(rightCursor, top + 5, 18, 18, "X", ModernButton.Style.NAV_INACTIVE, this::onClose));

        // Gear Settings button
        rightCursor -= 22;
        this.addRenderableWidget(ModernButton.gear(rightCursor, top + 5, 18, activeTab == 3, () -> {
            if (activeTab == 3) {
                switchTab(lastNonSettingsTab);
            } else {
                if (activeTab != 6) lastNonSettingsTab = activeTab;
                switchTab(3);
            }
        }));

        // Quick-Start Tutorial [?] button
        rightCursor -= 21;
        this.addRenderableWidget(ModernButton.of(rightCursor, top + 5, 18, 18, "?",
                activeTab == 6 ? ModernButton.Style.PRIMARY : ModernButton.Style.CHIP, () -> {
                    if (activeTab == 6) {
                        switchTab(lastNonSettingsTab);
                    } else {
                        if (activeTab != 3) lastNonSettingsTab = activeTab;
                        switchTab(6);
                    }
                }));

        // Decide whether tabs fit cleanly on 1 header row alongside the Model Selector, or wrap to a 2nd header row
        boolean singleRowHeader = (rightCursor - tabsTotalW - 10) - (mainX + 10) >= 135;
        this.topBarH = singleRowHeader ? 28 : 50;

        int modelMaxRight;
        if (singleRowHeader) {
            int tabY = top + 5;
            rightCursor -= (skillsW + gap);
            this.addRenderableWidget(ModernButton.of(rightCursor, tabY, skillsW, 18, skillsLabel,
                    activeTab == 4 ? ModernButton.Style.PRIMARY : ModernButton.Style.CHIP, () -> switchTab(4)));

            rightCursor -= (scriptsW + gap);
            this.addRenderableWidget(ModernButton.of(rightCursor, tabY, scriptsW, 18, scriptsLabel,
                    activeTab == 2 ? ModernButton.Style.PRIMARY : ModernButton.Style.CHIP, () -> switchTab(2)));

            rightCursor -= (graphW + gap);
            this.addRenderableWidget(ModernButton.of(rightCursor, tabY, graphW, 18, graphLabel,
                    activeTab == 5 ? ModernButton.Style.PRIMARY : ModernButton.Style.CHIP, () -> switchTab(5)));

            rightCursor -= (craftW + gap);
            this.addRenderableWidget(ModernButton.of(rightCursor, tabY, craftW, 18, craftLabel,
                    activeTab == 1 ? ModernButton.Style.PRIMARY : ModernButton.Style.CHIP, () -> switchTab(1)));

            rightCursor -= (chatW + gap);
            this.addRenderableWidget(ModernButton.of(rightCursor, tabY, chatW, 18, chatLabel,
                    activeTab == 0 ? ModernButton.Style.PRIMARY : ModernButton.Style.CHIP, () -> switchTab(0)));

            modelMaxRight = rightCursor - 6;
        } else {
            // Row 2: Dedicated full-width tab strip so nothing ever crowds or truncates
            int tabY = top + 27;
            int tx = mainX + 10;
            this.addRenderableWidget(ModernButton.of(tx, tabY, chatW, 18, chatLabel,
                    activeTab == 0 ? ModernButton.Style.PRIMARY : ModernButton.Style.CHIP, () -> switchTab(0)));
            tx += chatW + gap;
            this.addRenderableWidget(ModernButton.of(tx, tabY, craftW, 18, craftLabel,
                    activeTab == 1 ? ModernButton.Style.PRIMARY : ModernButton.Style.CHIP, () -> switchTab(1)));
            tx += craftW + gap;
            this.addRenderableWidget(ModernButton.of(tx, tabY, graphW, 18, graphLabel,
                    activeTab == 5 ? ModernButton.Style.PRIMARY : ModernButton.Style.CHIP, () -> switchTab(5)));
            tx += graphW + gap;
            this.addRenderableWidget(ModernButton.of(tx, tabY, scriptsW, 18, scriptsLabel,
                    activeTab == 2 ? ModernButton.Style.PRIMARY : ModernButton.Style.CHIP, () -> switchTab(2)));
            tx += scriptsW + gap;
            this.addRenderableWidget(ModernButton.of(tx, tabY, skillsW, 18, skillsLabel,
                    activeTab == 4 ? ModernButton.Style.PRIMARY : ModernButton.Style.CHIP, () -> switchTab(4)));

            modelMaxRight = rightCursor - 6;
        }

        // Left: Quick Model Selector pill
        int topModelW = Math.max(110, modelMaxRight - (mainX + 10));
        String topModelText = current.getDisplayName() + " · " + current.getModelDisplayLabel(activeModelId) + "  v";
        this.addRenderableWidget(ModernButton.of(mainX + 10, top + 5, topModelW, 18, topModelText, ModernButton.Style.CHIP, () -> {
            this.dropdownX = mainX + 10;
            this.dropdownY = top + 25;
            this.dropdownW = Math.max(topModelW, 240);
            this.modelDropdownOpen = !this.modelDropdownOpen;
        }));

        // ---- 3. MAIN WORKSPACE CONTENT ----
        int contentTop = top + topBarH + 8;
        int contentBottom = top + boxH - 18;

        switch (activeTab) {
            case 0 -> initChatTab(contentTop, contentBottom);
            case 1 -> initCraftTab(contentTop, contentBottom);
            case 2 -> initScriptsTab(contentTop, contentBottom);
            case 3 -> initSettingsTab(contentTop, contentBottom);
            case 4 -> initSkillsTab(contentTop, contentBottom);
            case 5 -> initGraphTab(contentTop, contentBottom);
            case 6 -> initTutorialTab(contentTop, contentBottom);
        }

        if (this.renameInput != null) {
            this.setFocused(this.renameInput);
            this.renameInput.setFocused(true);
        }
    }

    private void switchTab(int tab) {
        this.renamingSessionId = null;
        this.renameDraft = "";
        this.activeTab = tab;
        rebuildLayout();
    }

    private void initChatTab(int contentTop, int contentBottom) {
        int composerH = 48;
        int composerY = contentBottom - composerH;
        int padX = mainX + 12;
        int innerW = mainW - 24;

        List<PendingActionManager.PendingAction> pendingList = PendingActionManager.getInstance().listAll();
        this.lastKnownPendingCount = pendingList.size();

        // Compact Clear Chat Content button in the top-right corner of the chat area
        String clearChatLabel = "Clear";
        int clearChatW = Math.max(40, this.font.width(clearChatLabel) + 12);
        this.addRenderableWidget(ModernButton.of(padX + innerW - clearChatW - 6, contentTop, clearChatW, 16,
                clearChatLabel, ModernButton.Style.CHIP, () -> {
                    ClientSessionState.getInstance().clearActiveSessionContent();
                    this.scrollOffset = 0;
                    setStatus("Chat cleared.", 0xFFF59E0B);
                    rebuildLayout();
                }));

        // Inline 1-click Pending Action Approval Bar right above the composer
        if (!pendingList.isEmpty()) {
            PendingActionManager.PendingAction latest = pendingList.get(pendingList.size() - 1);
            int barY = composerY - 24;
            this.addRenderableWidget(ModernButton.of(padX + innerW - 154, barY + 2, 54, 16, "Approve", ModernButton.Style.SUCCESS, () -> {
                PendingActionManager.getInstance().consume(latest.id());
                Minecraft mc = Minecraft.getInstance();
                if (mc.hasSingleplayerServer() || mc.getConnection() != null) {
                    JeaNetwork.sendToServer(new JeaNetwork.ApproveActionPacket(
                            latest.id(), latest.type().name(), latest.title(), latest.targetPathOrComputerId(), latest.content()
                    ));
                    setStatus("Approved & ran " + latest.id() + "!", 0xFF34D399);
                } else {
                    setStatus(ActionExecutor.exportToClientSandbox(latest), 0xFF34D399);
                }
                rebuildLayout();
            }));
            this.addRenderableWidget(ModernButton.of(padX + innerW - 96, barY + 2, 44, 16, "View", ModernButton.Style.CHIP, () -> switchTab(2)));
            this.addRenderableWidget(ModernButton.of(padX + innerW - 48, barY + 2, 46, 16, "Reject", ModernButton.Style.DANGER, () -> {
                PendingActionManager.getInstance().reject(latest.id());
                setStatus("Rejected " + latest.id(), 0xFFF59E0B);
                rebuildLayout();
            }));
        }

        // If chat is empty, render up to 4 starter prompt chips (customizable by modpack creators in justenoughagents-modpack.toml!)
        if (ClientSessionState.getInstance().getChatHistory().isEmpty() && !ClientSessionState.getInstance().isBusy()) {
            List<String> starters = com.justenoughagents.config.JeaModpackConfig.getStarterPrompts();
            int chipW = (innerW - 8) / 2;
            int chipY = contentTop + 62;
            int count = Math.min(4, starters.size());
            for (int i = 0; i < count; i++) {
                String entry = starters.get(i);
                int pipe = entry.indexOf('|');
                String label = pipe >= 0 ? entry.substring(0, pipe).trim() : entry.trim();
                String prompt = pipe >= 0 ? entry.substring(pipe + 1).trim() : entry.trim();
                int cx = padX + (i % 2) * (chipW + 8);
                int cy = chipY + (i / 2) * 26;
                this.addRenderableWidget(ModernButton.of(cx, cy, chipW, 20, label, ModernButton.Style.CHIP, () ->
                        submitQuickStarter(prompt)));
            }
        }

        // Floating Bottom Composer Box (DeepSeek style)
        this.chatInput = new EditBox(this.font, padX + 6, composerY + 6, innerW - 12, 16, Component.literal("Message JEA"));
        this.chatInput.setBordered(false);
        this.chatInput.setMaxLength(1000);
        this.chatInput.setHint(Component.translatable("jea.ui.chat_hint"));
        if (this.unsentChatDraft != null && !this.unsentChatDraft.isEmpty()) {
            this.chatInput.setValue(this.unsentChatDraft);
            this.chatInput.moveCursorToEnd(false);
        }
        this.chatInput.setResponder(val -> this.unsentChatDraft = val == null ? "" : val);
        this.addRenderableWidget(this.chatInput);
        if (this.renameInput == null) {
            this.setInitialFocus(this.chatInput);
        }

        int barY = composerY + 26;
        String sendLabel = tr("jea.ui.send");
        int sendW = Math.max(50, this.font.width(sendLabel) + 14);
        int maxToolbarX = padX + innerW - sendW - 8;

        String lookLabel = tr("jea.ui.look_target", attachLookTarget ? tr("jea.ui.on") : tr("jea.ui.off"));
        int lookW = Math.max(82, this.font.width(lookLabel) + 12);
        int bx = padX + 4;
        this.addRenderableWidget(ModernButton.of(bx, barY, lookW, 17,
                lookLabel,
                attachLookTarget ? ModernButton.Style.NAV_ACTIVE : ModernButton.Style.CHIP, () -> {
                    attachLookTarget = !attachLookTarget;
                    rebuildLayout();
                }));
        bx += lookW + 4;

        String clearHudLabel = tr("jea.ui.clear_hud");
        int clearHudW = Math.max(60, this.font.width(clearHudLabel) + 10);
        if (bx + clearHudW <= maxToolbarX) {
            this.addRenderableWidget(ModernButton.of(bx, barY, clearHudW, 17, clearHudLabel, ModernButton.Style.CHIP, () ->
                    ClientSessionState.getInstance().dismissHudMessage()));
            bx += clearHudW + 4;
        }

        // Thinking Depth switcher pill when using an API provider
        if (JeaClientConfig.ACTIVE_PROVIDER.get() != LlmProviderType.MCP_AGENT) {
            LlmModels.ThinkingDepth depth = JeaClientConfig.THINKING_DEPTH.get();
            String depthName = tr(depth.getLangKey());
            String thinkLabel = tr("jea.thinking.label", depthName);
            int thinkW = Math.max(64, this.font.width(thinkLabel) + 10);
            if (bx + thinkW <= maxToolbarX) {
                this.addRenderableWidget(ModernButton.of(bx, barY, thinkW, 17,
                        thinkLabel,
                        depth != LlmModels.ThinkingDepth.OFF ? ModernButton.Style.NAV_ACTIVE : ModernButton.Style.CHIP, () -> {
                            LlmModels.ThinkingDepth next = depth.next();
                            JeaClientConfig.THINKING_DEPTH.set(next);
                            JeaClientConfig.saveToDisk();
                            setStatus(tr("jea.thinking.label", tr(next.getLangKey())), 0xFF60A5FA);
                            rebuildLayout();
                        }));
                bx += thinkW + 4;
            }
        }

        // Persisted Show Thinking ON/OFF toggle pill
        boolean showThinking = JeaClientConfig.SHOW_THINKING.get();
        String showThinkLabel = tr("jea.ui.show_thinking", showThinking ? tr("jea.ui.on") : tr("jea.ui.off"));
        int showThinkW = Math.max(82, this.font.width(showThinkLabel) + 10);
        if (bx + showThinkW <= maxToolbarX) {
            this.addRenderableWidget(ModernButton.of(bx, barY, showThinkW, 17,
                    showThinkLabel,
                    showThinking ? ModernButton.Style.NAV_ACTIVE : ModernButton.Style.CHIP, () -> {
                        boolean next = !JeaClientConfig.SHOW_THINKING.get();
                        JeaClientConfig.SHOW_THINKING.set(next);
                        JeaClientConfig.saveToDisk();
                        setStatus(tr("jea.ui.show_thinking", next ? tr("jea.ui.on") : tr("jea.ui.off")), 0xFF60A5FA);
                        rebuildLayout();
                    }));
            bx += showThinkW + 4;
        }

        // Antigravity-style 3-mode Action Execution Policy pill (Ask / Auto / Turbo)
        com.justenoughagents.safety.ActionExecutionMode actionMode = JeaClientConfig.getActionExecutionMode();
        String modeLabel = tr("jea.mode.label", tr(actionMode.getLangKey()));
        int modeW = Math.max(62, this.font.width(modeLabel) + 10);
        ModernButton.Style modeStyle = switch (actionMode) {
            case ASK -> ModernButton.Style.CHIP;
            case AUTO_SAFE -> ModernButton.Style.NAV_ACTIVE;
            case TURBO -> ModernButton.Style.DANGER;
        };
        if (bx + modeW <= maxToolbarX) {
            this.addRenderableWidget(ModernButton.of(bx, barY, modeW, 17, modeLabel, modeStyle, () -> {
                com.justenoughagents.safety.ActionExecutionMode next = actionMode.next();
                JeaClientConfig.ACTION_MODE.set(next);
                JeaClientConfig.saveToDisk();
                String toastKey = switch (next) {
                    case ASK -> "jea.mode.toast_ask";
                    case AUTO_SAFE -> "jea.mode.toast_auto_safe";
                    case TURBO -> "jea.mode.toast_turbo";
                };
                int toastColor = next == com.justenoughagents.safety.ActionExecutionMode.TURBO ? 0xFFF87171 : 0xFF60A5FA;
                setStatus(tr(toastKey), toastColor);
                rebuildLayout();
            }));
        }

        this.addRenderableWidget(ModernButton.of(padX + innerW - sendW - 4, barY, sendW, 17, sendLabel, ModernButton.Style.PRIMARY, this::sendChatPrompt));
    }

    private void submitQuickStarter(String prompt) {
        TargetInspector.TargetInfo target = attachLookTarget
                ? TargetInspector.inspectPlayerLook(Minecraft.getInstance().player, JeaClientConfig.INSPECT_REACH.get())
                : null;
        ClientSessionState.getInstance().submitPromptAsync(prompt, target, false);
        rebuildLayout();
    }

    private void initCraftTab(int contentTop, int contentBottom) {
        int padX = mainX + 12;
        int innerW = mainW - 24;

        String stockLabel = tr("jea.ui.stock", subtractStorage ? tr("jea.ui.on") : tr("jea.ui.off"));
        String calcLabel = tr("jea.ui.calculate");
        String viewGraphLabel = tr("jea.ui.view_graph");
        String setTaskLabel = tr("jea.ui.set_task");
        int setTaskW = Math.max(54, this.font.width(setTaskLabel) + 12);
        int viewGraphW = Math.max(64, this.font.width(viewGraphLabel) + 12);
        int calcW = Math.max(56, this.font.width(calcLabel) + 12);
        int stockW = Math.max(58, this.font.width(stockLabel) + 12);
        int qtyW = 32;
        int rightBlockW = qtyW + stockW + calcW + viewGraphW + setTaskW + 22;
        int itemInputW = Math.max(70, innerW - rightBlockW - 6);

        int cx = padX + 4;
        this.craftItemInput = new EditBox(this.font, cx, contentTop + 4, itemInputW, 16, Component.literal("Item ID"));
        this.craftItemInput.setMaxLength(120);
        String craftItemVal = unsentCraftItemDraft != null
                ? unsentCraftItemDraft
                : (initialCraftItem.isEmpty() ? "minecraft:piston" : initialCraftItem);
        this.craftItemInput.setValue(craftItemVal);
        this.craftItemInput.setResponder(val -> this.unsentCraftItemDraft = val == null ? "" : val);
        this.addRenderableWidget(this.craftItemInput);
        cx += itemInputW + 4;

        this.craftCountInput = new EditBox(this.font, cx, contentTop + 4, qtyW, 16, Component.literal("Qty"));
        this.craftCountInput.setValue(unsentCraftCountDraft == null || unsentCraftCountDraft.isEmpty() ? "1" : unsentCraftCountDraft);
        this.craftCountInput.setResponder(val -> this.unsentCraftCountDraft = val == null ? "1" : val);
        this.addRenderableWidget(this.craftCountInput);
        cx += qtyW + 4;

        this.addRenderableWidget(ModernButton.of(cx, contentTop + 3, stockW, 18,
                stockLabel,
                subtractStorage ? ModernButton.Style.NAV_ACTIVE : ModernButton.Style.CHIP, () -> {
                    subtractStorage = !subtractStorage;
                    rebuildLayout();
                }));
        cx += stockW + 4;

        this.addRenderableWidget(ModernButton.of(cx, contentTop + 3, calcW, 18,
                calcLabel, ModernButton.Style.PRIMARY, this::runCraftingCalculation));
        cx += calcW + 4;

        this.addRenderableWidget(ModernButton.of(cx, contentTop + 3, viewGraphW, 18,
                viewGraphLabel, ModernButton.Style.SUCCESS, () -> {
                    CraftingTreeResult res = ClientSessionState.getInstance().getLastCraftingResult();
                    if (res == null) {
                        runCraftingCalculation();
                        res = ClientSessionState.getInstance().getLastCraftingResult();
                    }
                    if (res != null) {
                        GraphModel.GraphStore.getInstance().addGraph(GraphModel.fromCraftingTree(res));
                        this.graphPanX = 0.0f;
                        this.graphPanY = 18.0f;
                        this.graphZoom = 1.0f;
                        switchTab(5);
                    }
                }));
        cx += viewGraphW + 4;

        this.addRenderableWidget(ModernButton.of(cx, contentTop + 3, setTaskW, 18,
                setTaskLabel, ModernButton.Style.CHIP, () -> {
                    CraftingTreeResult res = ClientSessionState.getInstance().getLastCraftingResult();
                    if (res == null) {
                        runCraftingCalculation();
                        res = ClientSessionState.getInstance().getLastCraftingResult();
                    }
                    if (res != null) {
                        var doc = com.justenoughagents.agent.TaskTracker.fromCraftingTree(res);
                        com.justenoughagents.agent.TaskTracker.getInstance().setActiveTask(doc);
                        setStatus("Pinned '" + doc.title() + "' to top-right Task HUD!", 0xFF34D399);
                    }
                }));

        try {
            if (Minecraft.getInstance().getConnection() != null) {
                JeaNetwork.sendToServer(new JeaNetwork.StorageSyncRequestPacket());
            }
        } catch (Exception ignored) {
        }
    }

    private void initScriptsTab(int contentTop, int contentBottom) {
        int padX = mainX + 12;
        List<PendingActionManager.PendingAction> actions = PendingActionManager.getInstance().listAll();
        if (selectedPendingIndex >= actions.size()) {
            selectedPendingIndex = Math.max(0, actions.size() - 1);
        }

        int btnY = contentTop;
        this.addRenderableWidget(ModernButton.of(padX, btnY, 44, 18, "<", ModernButton.Style.SECONDARY, () -> {
            if (!actions.isEmpty()) {
                selectedPendingIndex = (selectedPendingIndex - 1 + actions.size()) % actions.size();
                rebuildLayout();
            }
        }));
        this.addRenderableWidget(ModernButton.of(padX + 48, btnY, 44, 18, ">", ModernButton.Style.SECONDARY, () -> {
            if (!actions.isEmpty()) {
                selectedPendingIndex = (selectedPendingIndex + 1) % actions.size();
                rebuildLayout();
            }
        }));

        if (!actions.isEmpty()) {
            PendingActionManager.PendingAction selected = actions.get(selectedPendingIndex);

            this.addRenderableWidget(ModernButton.of(padX + 100, btnY, 46, 18, "Copy", ModernButton.Style.SECONDARY, () -> {
                Minecraft.getInstance().keyboardHandler.setClipboard(selected.content());
                setStatus("Copied " + selected.id() + " to clipboard.", 0xFF34D399);
            }));

            this.addRenderableWidget(ModernButton.of(padX + 150, btnY, 100, 18, "Approve & Apply", ModernButton.Style.SUCCESS, () -> {
                PendingActionManager.getInstance().consume(selected.id());
                Minecraft mc = Minecraft.getInstance();
                if (mc.hasSingleplayerServer() || mc.getConnection() != null) {
                    JeaNetwork.sendToServer(new JeaNetwork.ApproveActionPacket(
                            selected.id(), selected.type().name(), selected.title(), selected.targetPathOrComputerId(), selected.content()
                    ));
                    setStatus("Approved " + selected.id() + " (sent to server).", 0xFF34D399);
                } else {
                    setStatus(ActionExecutor.exportToClientSandbox(selected), 0xFF34D399);
                }
                rebuildLayout();
            }));

            this.addRenderableWidget(ModernButton.of(padX + 254, btnY, 68, 18, "Save Local", ModernButton.Style.CHIP, () ->
                    setStatus(ActionExecutor.exportToClientSandbox(selected), 0xFF34D399)));

            this.addRenderableWidget(ModernButton.of(padX + 326, btnY, 54, 18, "Reject", ModernButton.Style.DANGER, () -> {
                PendingActionManager.getInstance().reject(selected.id());
                setStatus("Rejected " + selected.id(), 0xFFF59E0B);
                rebuildLayout();
            }));
        }
    }

    private void initSettingsTab(int contentTop, int contentBottom) {
        LlmProviderType current = JeaClientConfig.ACTIVE_PROVIDER.get();
        String activeModelId = JeaClientConfig.resolveModel(current);
        int padX = mainX + 12;
        int innerW = mainW - 24;

        // 1. Provider Pill Grid (2 rows x 4 cols for all 8 providers)
        LlmProviderType[] allProviders = LlmProviderType.values();
        int cols = 4;
        int pillW = (innerW - (cols - 1) * 4) / cols;
        int y = contentTop + 14;
        for (int i = 0; i < allProviders.length; i++) {
            final LlmProviderType p = allProviders[i];
            int col = i % cols;
            int row = i / cols;
            int px = padX + col * (pillW + 4);
            int py = y + row * 22;
            ModernButton.Style st = (p == current) ? ModernButton.Style.PRIMARY : ModernButton.Style.SECONDARY;
            this.addRenderableWidget(ModernButton.of(px, py, pillW, 18, p.getDisplayName(), st, () -> {
                JeaClientConfig.ACTIVE_PROVIDER.set(p);
                JeaClientConfig.MODEL_OVERRIDE.set("");
                JeaClientConfig.saveToDisk();
                customModelMode = false;
                revealApiKey = false;
                endpointUrlUnlocked = false;
                showingUrlUnlockWarning = false;
                urlRiskCheckboxTicked = false;
                setStatus("Switched to " + p.getDisplayName() + " (" + p.getDefaultModel() + ")", 0xFF60A5FA);
                rebuildLayout();
            }));
        }

        // 2. Harness Model Selector Row
        y += 56;
        final int modelRowY = y;
        int selX = padX + 54;
        int selW = innerW - 154;

        if (!customModelMode) {
            this.addRenderableWidget(ModernButton.of(selX - 20, modelRowY, 18, 18, "<", ModernButton.Style.SECONDARY, () -> cyclePresetModel(current, -1)));

            String modelLabel = current.getModelDisplayLabel(activeModelId) + "  v";
            this.addRenderableWidget(ModernButton.of(selX, modelRowY, selW, 18, modelLabel, ModernButton.Style.CHIP, () -> {
                this.dropdownX = selX;
                this.dropdownY = modelRowY + 20;
                this.dropdownW = selW;
                this.modelDropdownOpen = !this.modelDropdownOpen;
            }));

            this.addRenderableWidget(ModernButton.of(selX + selW + 2, modelRowY, 18, 18, ">", ModernButton.Style.SECONDARY, () -> cyclePresetModel(current, 1)));
            this.customModelInput = null;
        } else {
            this.customModelInput = new EditBox(this.font, selX - 20, y + 1, selW + 40, 16, Component.literal("Custom Model ID"));
            this.customModelInput.setMaxLength(160);
            this.customModelInput.setValue(activeModelId);
            this.customModelInput.setHint(Component.literal("Enter custom model ID..."));
            this.addRenderableWidget(this.customModelInput);
        }

        this.addRenderableWidget(ModernButton.of(padX + innerW - 76, y, 76, 18,
                customModelMode ? "Presets" : "Custom ID", ModernButton.Style.SECONDARY, () -> {
                    customModelMode = !customModelMode;
                    modelDropdownOpen = false;
                    rebuildLayout();
                }));

        // 3. Credentials OR External MCP Agent Panel (with Endpoint URL Security Lock)
        y += 30;
        this.apiKeyInput = null;
        this.baseUrlInput = null;

        if (showingUrlUnlockWarning && (current == LlmProviderType.MCP_AGENT || current == LlmProviderType.CUSTOM_OPENAI)) {
            // Security Warning Card + Mandatory Confirm Tick Box before unlocking URL
            int checkY = y + 36;
            this.addRenderableWidget(ModernButton.of(padX + 6, checkY, innerW - 12, 18,
                    (urlRiskCheckboxTicked ? "[X] " : "[ ] ") + "I understand the risk and trust this endpoint URL",
                    urlRiskCheckboxTicked ? ModernButton.Style.NAV_ACTIVE : ModernButton.Style.CHIP, () -> {
                        urlRiskCheckboxTicked = !urlRiskCheckboxTicked;
                        rebuildLayout();
                    }));

            int actY = checkY + 22;
            ModernButton confirmBtn = ModernButton.of(padX + 6, actY, 118, 18, "Confirm Unlock", ModernButton.Style.DANGER, () -> {
                if (urlRiskCheckboxTicked) {
                    endpointUrlUnlocked = true;
                    showingUrlUnlockWarning = false;
                    setStatus("Endpoint URL unlocked for editing. Only use trusted servers!", 0xFFF59E0B);
                    rebuildLayout();
                }
            });
            confirmBtn.active = urlRiskCheckboxTicked;
            this.addRenderableWidget(confirmBtn);

            this.addRenderableWidget(ModernButton.of(padX + 130, actY, 68, 18, "Cancel", ModernButton.Style.SECONDARY, () -> {
                showingUrlUnlockWarning = false;
                urlRiskCheckboxTicked = false;
                setStatus("Endpoint URL remains locked.", 0xFF34D399);
                rebuildLayout();
            }));
        } else if (current == LlmProviderType.MCP_AGENT) {
            // Dedicated External MCP Agent / GrokBot panel (URL locked by default)
            this.baseUrlInput = new EditBox(this.font, padX + 64, y, innerW - 144, 16, Component.literal("MCP URL"));
            this.baseUrlInput.setMaxLength(256);
            this.baseUrlInput.setValue(JeaClientConfig.EXTERNAL_MCP_URL.get());
            this.baseUrlInput.setEditable(endpointUrlUnlocked);
            this.baseUrlInput.setHint(Component.literal("http://127.0.0.1:3000/mcp"));
            this.addRenderableWidget(this.baseUrlInput);

            this.addRenderableWidget(ModernButton.of(padX + innerW - 76, y - 1, 76, 18,
                    endpointUrlUnlocked ? "Lock URL" : "Unlock URL",
                    endpointUrlUnlocked ? ModernButton.Style.SUCCESS : ModernButton.Style.DANGER, () -> {
                        if (endpointUrlUnlocked) {
                            endpointUrlUnlocked = false;
                            setStatus("MCP URL locked.", 0xFF34D399);
                        } else {
                            showingUrlUnlockWarning = true;
                            urlRiskCheckboxTicked = false;
                        }
                        rebuildLayout();
                    }));

            y += 22;
            String existingTok = JeaApiKeyStore.getExternalMcpToken();
            this.apiKeyInput = new EditBox(this.font, padX + 64, y, innerW - 122, 16, Component.literal("MCP Token"));
            this.apiKeyInput.setMaxLength(256);
            this.apiKeyInput.setValue((revealApiKey || existingTok.isEmpty()) ? existingTok : maskKey(existingTok));
            this.apiKeyInput.setHint(Component.literal("Optional Bearer token..."));
            this.addRenderableWidget(this.apiKeyInput);

            this.addRenderableWidget(ModernButton.of(padX + innerW - 52, y - 1, 52, 18,
                    revealApiKey ? "Hide" : "Show", ModernButton.Style.SECONDARY, () -> {
                        if (revealApiKey && apiKeyInput != null && !isMasked(apiKeyInput.getValue())) {
                            JeaApiKeyStore.setExternalMcpToken(apiKeyInput.getValue().trim());
                        }
                        revealApiKey = !revealApiKey;
                        rebuildLayout();
                    }));

            y += 24;
            this.addRenderableWidget(ModernButton.of(padX, y, 108, 18, "Discover Tools", ModernButton.Style.SECONDARY, () -> {
                saveSettings();
                String url = JeaClientConfig.EXTERNAL_MCP_URL.get();
                String tok = JeaApiKeyStore.getExternalMcpToken();
                setStatus("Connecting to MCP server " + url + "...", 0xFF60A5FA);
                CompletableFuture.runAsync(() -> {
                    try {
                        var client = new com.justenoughagents.mcp.McpClient(LlmClientFactory.sharedHttpClient());
                        String serverName = client.initialize(url, tok);
                        var remoteTools = client.listRemoteTools(url, tok);
                        List<String> names = remoteTools.stream().map(com.justenoughagents.mcp.McpClient.RemoteToolInfo::name).limit(6).toList();
                        setStatus("Connected to " + serverName + " | " + remoteTools.size() + " tool(s): " + String.join(", ", names), 0xFF34D399);
                    } catch (Exception e) {
                        String m = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                        setStatus("MCP discover failed: " + m, 0xFFF87171);
                    }
                });
            }));

            boolean bridging = JeaClientConfig.EXTERNAL_MCP_BRIDGE_TOOLS.get();
            this.addRenderableWidget(ModernButton.of(padX + 112, y, 134, 18,
                    "Bridge Tools: " + (bridging ? "ON" : "OFF"),
                    bridging ? ModernButton.Style.SUCCESS : ModernButton.Style.CHIP, () -> {
                        JeaClientConfig.EXTERNAL_MCP_BRIDGE_TOOLS.set(!bridging);
                        JeaClientConfig.saveToDisk();
                        setStatus("External MCP tool bridging " + (!bridging ? "enabled" : "disabled") + " for all providers.", 0xFF60A5FA);
                        rebuildLayout();
                    }));

            this.addRenderableWidget(ModernButton.of(padX + 250, y, 108, 18, "Copy Bot Prompt", ModernButton.Style.PRIMARY, () -> {
                Minecraft.getInstance().keyboardHandler.setClipboard(LocalMcpServer.getInstance().buildStarterPromptText());
                setStatus("Copied GrokBot / MCP Companion starting prompt to clipboard!", 0xFF34D399);
            }));
        } else {
            String existingKey = JeaClientConfig.resolveApiKey(current);
            this.apiKeyInput = new EditBox(this.font, padX + 64, y, innerW - 122, 16, Component.literal("API Key"));
            this.apiKeyInput.setMaxLength(256);
            this.apiKeyInput.setValue((revealApiKey || existingKey.isEmpty()) ? existingKey : maskKey(existingKey));
            this.apiKeyInput.setHint(Component.literal("Paste " + current.getDisplayName() + " API key..."));
            this.addRenderableWidget(this.apiKeyInput);

            this.addRenderableWidget(ModernButton.of(padX + innerW - 52, y - 1, 52, 18,
                    revealApiKey ? "Hide" : "Show", ModernButton.Style.SECONDARY, () -> {
                        if (revealApiKey && apiKeyInput != null && !isMasked(apiKeyInput.getValue())) {
                            JeaClientConfig.setApiKey(current, apiKeyInput.getValue());
                        }
                        revealApiKey = !revealApiKey;
                        rebuildLayout();
                    }));

            if (current == LlmProviderType.CUSTOM_OPENAI) {
                y += 26;
                this.baseUrlInput = new EditBox(this.font, padX + 64, y, innerW - 144, 16, Component.literal("Base URL"));
                this.baseUrlInput.setMaxLength(256);
                this.baseUrlInput.setValue(JeaClientConfig.CUSTOM_BASE_URL.get().isBlank()
                        ? current.getDefaultBaseUrl()
                        : JeaClientConfig.CUSTOM_BASE_URL.get());
                this.baseUrlInput.setEditable(endpointUrlUnlocked);
                this.addRenderableWidget(this.baseUrlInput);

                this.addRenderableWidget(ModernButton.of(padX + innerW - 76, y - 1, 76, 18,
                        endpointUrlUnlocked ? "Lock URL" : "Unlock URL",
                        endpointUrlUnlocked ? ModernButton.Style.SUCCESS : ModernButton.Style.DANGER, () -> {
                            if (endpointUrlUnlocked) {
                                endpointUrlUnlocked = false;
                                setStatus("Ollama/Custom URL locked.", 0xFF34D399);
                            } else {
                                showingUrlUnlockWarning = true;
                                urlRiskCheckboxTicked = false;
                            }
                            rebuildLayout();
                        }));
            }
        }

        // Bottom Settings Action Bar (Local MCP toggle + Copy MCP JSON + Save + Test)
        int bottomY = contentBottom - 22;
        boolean mcpOn = LocalMcpServer.getInstance().isRunning();
        this.addRenderableWidget(ModernButton.of(padX, bottomY, 82, 20,
                mcpOn ? "MCP: ON" : "MCP: OFF",
                mcpOn ? ModernButton.Style.SUCCESS : ModernButton.Style.CHIP, () -> {
                    String msg;
                    if (mcpOn) {
                        msg = LocalMcpServer.getInstance().stop();
                        JeaClientConfig.MCP_AUTO_START.set(false);
                    } else {
                        msg = ClientSessionState.getInstance().startLocalMcpServer();
                        JeaClientConfig.MCP_AUTO_START.set(LocalMcpServer.getInstance().isRunning());
                    }
                    JeaClientConfig.saveToDisk();
                    setStatus(msg, LocalMcpServer.getInstance().isRunning() ? 0xFF34D399 : 0xFFF59E0B);
                    rebuildLayout();
                }));

        this.addRenderableWidget(ModernButton.of(padX + 86, bottomY, 92, 20, "Copy MCP JSON", ModernButton.Style.CHIP, () -> {
            String snippet = LocalMcpServer.getInstance().buildClientConfigSnippet(
                    JeaClientConfig.MCP_PORT.get(), JeaApiKeyStore.getMcpServerAuthToken());
            Minecraft.getInstance().keyboardHandler.setClipboard(snippet);
            setStatus("Copied MCP config (http://127.0.0.1:" + JeaClientConfig.MCP_PORT.get() + "/mcp) to clipboard!", 0xFF34D399);
        }));

        int curSteps = JeaClientConfig.MAX_AGENT_STEPS.get();
        boolean stepsOnBottomRow = (innerW - 196) >= 258;
        int stepsX = stepsOnBottomRow ? (padX + 182) : padX;
        int stepsY = stepsOnBottomRow ? bottomY : (bottomY - 24);
        int stepsW = stepsOnBottomRow ? 72 : 82;
        int stepsH = stepsOnBottomRow ? 20 : 18;
        this.addRenderableWidget(ModernButton.of(stepsX, stepsY, stepsW, stepsH,
                "Steps: " + curSteps, ModernButton.Style.CHIP, () -> {
                    int nextSteps = nextAgentStepsPreset(JeaClientConfig.MAX_AGENT_STEPS.get());
                    JeaClientConfig.MAX_AGENT_STEPS.set(nextSteps);
                    JeaClientConfig.saveToDisk();
                    setStatus("Max tool steps set to " + nextSteps + ".", 0xFF60A5FA);
                    rebuildLayout();
                }));

        boolean autoCompress = JeaClientConfig.isAutoCompressChatEnabled();
        String autoCompressLabel = "Auto-Compress: " + (autoCompress ? tr("jea.ui.on") : tr("jea.ui.off"));
        int autoCompX = stepsOnBottomRow ? padX : (padX + 86);
        int autoCompY = bottomY - 24;
        int autoCompW = Math.max(118, this.font.width(autoCompressLabel) + 12);
        this.addRenderableWidget(ModernButton.of(autoCompX, autoCompY, autoCompW, 18,
                autoCompressLabel,
                autoCompress ? ModernButton.Style.NAV_ACTIVE : ModernButton.Style.CHIP, () -> {
                    boolean next = !JeaClientConfig.isAutoCompressChatEnabled();
                    JeaClientConfig.AUTO_COMPRESS_CHAT.set(next);
                    JeaClientConfig.saveToDisk();
                    setStatus("Auto-Compress / Handover " + (next ? "enabled" : "disabled") + ".", 0xFF60A5FA);
                    rebuildLayout();
                }));

        this.addRenderableWidget(ModernButton.of(padX + innerW - 196, bottomY, 86, 20, tr("jea.ui.save"), ModernButton.Style.SECONDARY, this::saveSettings));
        this.addRenderableWidget(ModernButton.of(padX + innerW - 106, bottomY, 106, 20, tr("jea.ui.test_connection"), ModernButton.Style.PRIMARY, this::testConnectionAsync));
    }

    private static int nextAgentStepsPreset(int current) {
        if (current < 6) return 6;
        if (current < 10) return 10;
        if (current < 15) return 15;
        if (current < 20) return 20;
        return 6;
    }

    private void initSkillsTab(int contentTop, int contentBottom) {
        int padX = mainX + 12;
        int innerW = mainW - 24;
        var gameDir = FMLPaths.GAMEDIR.get();
        List<SkillManager.SkillEntry> skills = SkillManager.listSkills(gameDir);
        if (selectedSkillIndex >= skills.size()) {
            selectedSkillIndex = Math.max(0, skills.size() - 1);
        }

        SkillManager.SkillEntry currentSkill = (!creatingNewSkill && !skills.isEmpty())
                ? skills.get(selectedSkillIndex) : null;

        // Top toolbar
        int y = contentTop;
        this.addRenderableWidget(ModernButton.of(padX, y, 22, 18, "<", ModernButton.Style.SECONDARY, () -> {
            if (!skills.isEmpty()) {
                creatingNewSkill = false;
                selectedSkillIndex = (selectedSkillIndex - 1 + skills.size()) % skills.size();
                rebuildLayout();
            }
        }));
        this.addRenderableWidget(ModernButton.of(padX + 24, y, 22, 18, ">", ModernButton.Style.SECONDARY, () -> {
            if (!skills.isEmpty()) {
                creatingNewSkill = false;
                selectedSkillIndex = (selectedSkillIndex + 1) % skills.size();
                rebuildLayout();
            }
        }));
        this.addRenderableWidget(ModernButton.of(padX + 50, y, 56, 18, "+ New", ModernButton.Style.PRIMARY, () -> {
            creatingNewSkill = true;
            rebuildLayout();
        }));

        if (currentSkill != null) {
            this.addRenderableWidget(ModernButton.of(padX + 110, y, 58, 18,
                    currentSkill.enabled() ? "ON" : "OFF",
                    currentSkill.enabled() ? ModernButton.Style.SUCCESS : ModernButton.Style.SECONDARY, () -> {
                        SkillManager.setSkillEnabled(gameDir, currentSkill.id(), !currentSkill.enabled());
                        setStatus("Skill '" + currentSkill.id() + "' " + (!currentSkill.enabled() ? "enabled" : "disabled") + ".", 0xFF60A5FA);
                        rebuildLayout();
                    }));
        }

        this.addRenderableWidget(ModernButton.of(padX + innerW - 156, y, 48, 18, "Save", ModernButton.Style.PRIMARY, () -> {
            String rawName = skillNameInput != null ? skillNameInput.getValue().trim() : "";
            String body = skillContentBox != null ? skillContentBox.getValue() : "";
            try {
                var saved = SkillManager.saveSkill(gameDir, rawName, body);
                creatingNewSkill = false;
                List<SkillManager.SkillEntry> refreshed = SkillManager.listSkills(gameDir);
                String normId = SkillManager.sanitizeSkillId(rawName);
                for (int i = 0; i < refreshed.size(); i++) {
                    if (refreshed.get(i).id().equals(normId)) {
                        selectedSkillIndex = i;
                        break;
                    }
                }
                setStatus("Saved " + saved.getParent().getFileName() + "/SKILL.md!", 0xFF34D399);
                rebuildLayout();
            } catch (Exception e) {
                setStatus("Save failed: " + e.getMessage(), 0xFFF87171);
            }
        }));

        if (currentSkill != null) {
            this.addRenderableWidget(ModernButton.of(padX + innerW - 104, y, 48, 18, "Delete", ModernButton.Style.DANGER, () -> {
                SkillManager.deleteSkill(gameDir, currentSkill.id());
                setStatus("Deleted skill '" + currentSkill.id() + "'.", 0xFFF59E0B);
                rebuildLayout();
            }));
        }

        this.addRenderableWidget(ModernButton.of(padX + innerW - 52, y, 52, 18, "Folder", ModernButton.Style.CHIP, () -> {
            try {
                java.nio.file.Files.createDirectories(SkillManager.getSkillsRoot(gameDir));
                Util.getPlatform().openFile(SkillManager.getSkillsRoot(gameDir).toFile());
            } catch (Exception e) {
                setStatus("Folder: " + SkillManager.getSkillsRoot(gameDir), 0xFF60A5FA);
            }
        }));

        // Skill name input row
        int nameY = y + 24;
        this.skillNameInput = new EditBox(this.font, padX + 76, nameY, innerW - 76, 16, Component.literal("Skill Name"));
        this.skillNameInput.setMaxLength(64);
        this.skillNameInput.setValue(currentSkill != null ? currentSkill.id() : "new-skill");
        this.addRenderableWidget(this.skillNameInput);

        // Multi-line SKILL.md editor
        int editorY = nameY + 22;
        int editorH = Math.max(80, contentBottom - editorY - 4);
        this.skillContentBox = new MultiLineEditBox(
                this.font, padX, editorY, innerW, editorH,
                Component.literal("Write SKILL.md instructions here..."),
                Component.literal("SKILL.md")
        );
        this.skillContentBox.setCharacterLimit(12000);
        this.skillContentBox.setValue(currentSkill != null ? currentSkill.content() : SkillManager.defaultTemplate("new-skill"));
        this.addRenderableWidget(this.skillContentBox);
    }

    private void initGraphTab(int contentTop, int contentBottom) {
        int padX = mainX + 12;
        int innerW = mainW - 24;
        int y = contentTop;

        this.addRenderableWidget(ModernButton.of(padX, y, 22, 18, "<", ModernButton.Style.SECONDARY, () -> {
            GraphModel.GraphStore.getInstance().stepActive(-1);
            this.graphPanX = 0.0f;
            this.graphPanY = 18.0f;
            rebuildLayout();
        }));
        this.addRenderableWidget(ModernButton.of(padX + 24, y, 22, 18, ">", ModernButton.Style.SECONDARY, () -> {
            GraphModel.GraphStore.getInstance().stepActive(1);
            this.graphPanX = 0.0f;
            this.graphPanY = 18.0f;
            rebuildLayout();
        }));

        this.addRenderableWidget(ModernButton.of(padX + 50, y, 92, 18, "From Craft Tree", ModernButton.Style.CHIP, () -> {
            CraftingTreeResult res = ClientSessionState.getInstance().getLastCraftingResult();
            if (res == null) {
                setStatus("Calculate a Crafting Tree first (Craft tab or press [C] on any item).", 0xFFF59E0B);
            } else {
                GraphModel.GraphStore.getInstance().addGraph(GraphModel.fromCraftingTree(res));
                this.graphPanX = 0.0f;
                this.graphPanY = 18.0f;
                this.graphZoom = 1.0f;
                setStatus("Generated graph from " + res.getRoot().displayName() + " crafting tree!", 0xFF34D399);
                rebuildLayout();
            }
        }));

        boolean pinGraph = JeaClientConfig.HUD_SHOW_GRAPH_WINDOW.get();
        this.addRenderableWidget(ModernButton.of(padX + 146, y, 68, 18,
                "HUD: " + (pinGraph ? "ON" : "OFF"),
                pinGraph ? ModernButton.Style.NAV_ACTIVE : ModernButton.Style.CHIP, () -> {
                    JeaClientConfig.HUD_SHOW_GRAPH_WINDOW.set(!pinGraph);
                    JeaClientConfig.saveToDisk();
                    setStatus("Bottom-right Mini Graph HUD " + (!pinGraph ? "enabled" : "hidden") + ".", 0xFF60A5FA);
                    rebuildLayout();
                }));

        this.addRenderableWidget(ModernButton.of(padX + innerW - 144, y, 20, 18, "-", ModernButton.Style.SECONDARY, () ->
                this.graphZoom = Math.max(0.5f, this.graphZoom - 0.15f)));
        this.addRenderableWidget(ModernButton.of(padX + innerW - 122, y, 20, 18, "+", ModernButton.Style.SECONDARY, () ->
                this.graphZoom = Math.min(1.6f, this.graphZoom + 0.15f)));
        this.addRenderableWidget(ModernButton.of(padX + innerW - 98, y, 48, 18, "Reset", ModernButton.Style.CHIP, () -> {
            this.graphPanX = 0.0f;
            this.graphPanY = 18.0f;
            this.graphZoom = 1.0f;
        }));
        this.addRenderableWidget(ModernButton.of(padX + innerW - 46, y, 46, 18, "Clear", ModernButton.Style.DANGER, () -> {
            GraphModel.GraphStore.getInstance().clear();
            rebuildLayout();
        }));
    }

    private void cyclePresetModel(LlmProviderType provider, int delta) {
        List<LlmProviderType.ModelOption> options = provider.getPresetModels();
        if (options.isEmpty()) return;
        String currentModel = JeaClientConfig.resolveModel(provider);
        int idx = 0;
        for (int i = 0; i < options.size(); i++) {
            if (options.get(i).id().equals(currentModel)) {
                idx = i;
                break;
            }
        }
        selectPresetModel(provider, options.get((idx + delta + options.size()) % options.size()));
    }

    private void selectPresetModel(LlmProviderType provider, LlmProviderType.ModelOption opt) {
        JeaClientConfig.MODEL_OVERRIDE.set(opt.id());
        JeaClientConfig.saveToDisk();
        modelDropdownOpen = false;
        setStatus("Model set to " + opt.label(), 0xFF34D399);
        rebuildLayout();
    }

    private void saveSettings() {
        LlmProviderType current = JeaClientConfig.ACTIVE_PROVIDER.get();
        if (apiKeyInput != null && !isMasked(apiKeyInput.getValue())) {
            JeaClientConfig.setApiKey(current, apiKeyInput.getValue());
        }
        if (customModelMode && customModelInput != null) {
            JeaClientConfig.MODEL_OVERRIDE.set(customModelInput.getValue().trim());
        }
        if (baseUrlInput != null && endpointUrlUnlocked) {
            if (current == LlmProviderType.MCP_AGENT) {
                JeaClientConfig.EXTERNAL_MCP_URL.set(baseUrlInput.getValue().trim());
            } else {
                JeaClientConfig.CUSTOM_BASE_URL.set(baseUrlInput.getValue().trim());
            }
        }
        JeaClientConfig.saveToDisk();
        setStatus("Saved settings for " + current.getDisplayName() + " (" + JeaClientConfig.resolveModel(current) + ").", 0xFF34D399);
    }

    private void testConnectionAsync() {
        saveSettings();
        LlmModels.LlmConfig cfg = ClientSessionState.getInstance().buildClientLlmConfig();
        if (cfg.providerType().requiresApiKey() && (cfg.apiKey() == null || cfg.apiKey().isBlank())) {
            setStatus(com.justenoughagents.agent.AgentOrchestrator.modelNotPluggedMessage(), 0xFFF87171);
            return;
        }
        setStatus("Testing " + cfg.providerType().getDisplayName() + " (" + cfg.model() + ")...", 0xFFFBBF24);
        CompletableFuture.runAsync(() -> {
            try {
                LlmClient client = LlmClientFactory.create(cfg.providerType());
                LlmModels.LlmRequest req = new LlmModels.LlmRequest(
                        new LlmModels.LlmConfig(cfg.providerType(), cfg.baseUrl(), cfg.apiKey(), cfg.model(), 0.0, 16, 20),
                        List.of(LlmModels.ChatMessage.user("Reply with exactly: OK")),
                        List.of()
                );
                LlmModels.LlmResponse resp = client.chat(req, null);
                String reply = resp.text() == null ? "OK" : resp.text().trim().replaceAll("\\s+", " ");
                setStatus("Connected to " + cfg.providerType().getDisplayName() + "! Reply: " + reply, 0xFF34D399);
            } catch (Exception e) {
                String msg = com.justenoughagents.llm.LlmErrorTranslator.translate(
                        cfg.providerType().getDisplayName(), e);
                setStatus(msg, 0xFFF87171);
            }
        });
    }

    private void setStatus(String msg, int color) {
        this.statusBanner = msg == null ? "" : msg;
        this.statusBannerColor = color;
    }

    private static String maskKey(String key) {
        if (key == null || key.length() <= 8) return "••••••••";
        return key.substring(0, 4) + "••••••••" + key.substring(key.length() - 4);
    }

    private static boolean isMasked(String val) {
        return val != null && val.contains("••••");
    }

    private void startRename(ClientSessionState.ChatSession sess) {
        if (sess == null) return;
        this.renamingSessionId = sess.id;
        this.renameDraft = sess.title == null ? "" : sess.title;
        rebuildLayout();
    }

    private void commitRename() {
        if (this.renamingSessionId == null) return;
        String id = this.renamingSessionId;
        String newTitle = this.renameInput != null ? this.renameInput.getValue() : this.renameDraft;
        this.renamingSessionId = null;
        this.renameDraft = "";
        this.renameInput = null;
        if (ClientSessionState.getInstance().renameSession(id, newTitle)) {
            setStatus("Renamed chat.", 0xFF34D399);
        }
        rebuildLayout();
    }

    private void cancelRename() {
        this.renamingSessionId = null;
        this.renameDraft = "";
        this.renameInput = null;
        rebuildLayout();
    }

    private void sendChatPrompt() {
        if (chatInput == null) return;
        String text = chatInput.getValue().trim();
        if (text.isEmpty()) return;
        this.unsentChatDraft = "";
        chatInput.setValue("");
        TargetInspector.TargetInfo target = attachLookTarget
                ? TargetInspector.inspectPlayerLook(Minecraft.getInstance().player, JeaClientConfig.INSPECT_REACH.get())
                : null;
        ClientSessionState.getInstance().submitPromptAsync(text, target, false);
        rebuildLayout();
    }

    private void runCraftingCalculation() {
        if (craftItemInput == null) return;
        String itemId = craftItemInput.getValue().trim();
        long qty = 1;
        try {
            qty = Math.max(1L, Long.parseLong(craftCountInput.getValue().trim()));
        } catch (NumberFormatException ignored) {
        }
        initialCraftItem = itemId;
        ClientSessionState.getInstance().computeClientCraftingTree(itemId, qty, subtractStorage);
        scrollOffset = 0;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (activeTab == 5 && button == 0
                && mouseX >= graphCanvasX && mouseX <= graphCanvasX + graphCanvasW
                && mouseY >= graphCanvasY && mouseY <= graphCanvasY + graphCanvasH) {
            draggingGraph = true;
            return true;
        }
        if (modelDropdownOpen) {
            LlmProviderType current = JeaClientConfig.ACTIVE_PROVIDER.get();
            List<LlmProviderType.ModelOption> opts = current.getPresetModels();
            int rowH = 18;
            int totalRows = opts.size() + 1;
            int dropH = totalRows * rowH + 4;

            if (mouseX >= dropdownX && mouseX <= dropdownX + dropdownW && mouseY >= dropdownY && mouseY <= dropdownY + dropH) {
                int clickedIdx = (int) ((mouseY - dropdownY - 2) / rowH);
                if (clickedIdx >= 0 && clickedIdx < opts.size()) {
                    selectPresetModel(current, opts.get(clickedIdx));
                    return true;
                } else if (clickedIdx == opts.size()) {
                    modelDropdownOpen = false;
                    customModelMode = true;
                    activeTab = 3;
                    rebuildLayout();
                    return true;
                }
            } else {
                modelDropdownOpen = false;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (activeTab == 5 && draggingGraph && button == 0) {
            this.graphPanX += (float) dragX;
            this.graphPanY += (float) dragY;
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == 0) {
            draggingGraph = false;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double delta) {
        if (activeTab == 5
                && mouseX >= graphCanvasX && mouseX <= graphCanvasX + graphCanvasW
                && mouseY >= graphCanvasY && mouseY <= graphCanvasY + graphCanvasH) {
            this.graphZoom = Math.max(0.5f, Math.min(1.6f, this.graphZoom + (float) (delta * 0.12)));
            return true;
        }
        if (mouseX >= left && mouseX < mainX) {
            // Sidebar is top-anchored (sessions.get(sidebarScrollOffset + i)):
            // wheel UP (delta > 0) decreases offset, wheel DOWN (delta < 0) increases offset.
            int step = delta > 0 ? Math.max(1, (int) Math.round(delta)) : (delta < 0 ? Math.min(-1, (int) Math.round(delta)) : 0);
            int next = Math.max(0, sidebarScrollOffset - step);
            if (next != sidebarScrollOffset) {
                sidebarScrollOffset = next;
                rebuildLayout();
            }
            return true;
        }
        if (activeTab == 4 && super.mouseScrolled(mouseX, mouseY, scrollX, delta)) {
            return true;
        }
        int step = delta > 0 ? Math.max(1, (int) Math.round(delta * 2)) : (delta < 0 ? Math.min(-1, (int) Math.round(delta * 2)) : 0);
        if (activeTab == 0) {
            // Chat is bottom-anchored (startIdx = maxScroll - scrollOffset):
            // wheel UP (delta > 0) increases scrollOffset to reveal earlier/higher messages;
            // wheel DOWN (delta < 0) decreases scrollOffset to reveal later/lower messages.
            scrollOffset = Math.max(0, scrollOffset + step);
        } else {
            // Craft, Scripts, Tutorial are top-anchored (start = scrollOffset):
            // wheel UP (delta > 0) decreases scrollOffset to reveal earlier/higher lines;
            // wheel DOWN (delta < 0) increases scrollOffset to reveal later/lower lines.
            scrollOffset = Math.max(0, scrollOffset - step);
        }
        return true;
    }

    @Override
    public boolean charTyped(char codePoint, int modifiers) {
        if (System.currentTimeMillis() - openedAtMs < 150L) {
            return true;
        }
        return super.charTyped(codePoint, modifiers);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE && this.renamingSessionId != null) {
            cancelRename();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE && modelDropdownOpen) {
            modelDropdownOpen = false;
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
            if (this.renamingSessionId != null && this.renameInput != null && this.renameInput.isFocused()) {
                commitRename();
                return true;
            }
            if (activeTab == 0 && chatInput != null && chatInput.isFocused()) {
                sendChatPrompt();
                return true;
            }
            if (activeTab == 1 && craftItemInput != null && (craftItemInput.isFocused() || craftCountInput.isFocused())) {
                runCraftingCalculation();
                return true;
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void tick() {
        super.tick();
        String notice = ClientSessionState.getInstance().consumeNotice();
        if (notice != null && !notice.isBlank()) {
            setStatus(notice, 0xFFFBBF24);
        }
        int currentPending = PendingActionManager.getInstance().listAll().size();
        if (currentPending != lastKnownPendingCount) {
            lastKnownPendingCount = currentPending;
            rebuildLayout();
        }
    }

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        // Prevent 1.21.1 Screen.super.render from applying a full-screen blur over our already-drawn panels
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        this.renderTransparentBackground(g);

        // Outer window shell with subtle border
        g.fill(left - 1, top - 1, left + boxW + 1, top + boxH + 1, COL_BORDER);
        g.fill(left, top, left + boxW, top + boxH, COL_WINDOW_BG);

        // Left Sidebar surface + vertical divider
        g.fill(left, top, left + sidebarW, top + boxH, COL_SIDEBAR_BG);
        g.fill(left + sidebarW - 1, top, left + sidebarW, top + boxH, COL_BORDER);

        // Sidebar Brand Header (Cobalt JEA pill + title)
        g.fill(left + 8, top + 8, left + 30, top + 21, COL_ACCENT);
        g.drawString(this.font, "JEA", left + 11, top + 11, 0xFFFFFFFF, true);
        g.drawString(this.font, "Agents", left + 35, top + 11, COL_TEXT, true);
        g.drawString(this.font, tr("jea.ui.saved_chats"), left + 10, top + 55, COL_MUTED, false);

        // Sidebar bottom status card
        LlmProviderType provider = JeaClientConfig.ACTIVE_PROVIDER.get();
        int sbCardY = top + boxH - 64;
        g.fill(left + 8, sbCardY, left + sidebarW - 8, sbCardY + 32, COL_SURFACE);
        g.fill(left + 8, sbCardY, left + sidebarW - 8, sbCardY + 1, COL_BORDER);
        boolean mcpReady = provider == LlmProviderType.MCP_AGENT && LocalMcpServer.getInstance().isRunning();
        boolean cloudReady = provider != LlmProviderType.MCP_AGENT && (!provider.requiresApiKey() || !JeaClientConfig.resolveApiKey(provider).isBlank());
        int dotColor = (mcpReady || cloudReady) ? 0xFF34D399 : 0xFFF59E0B;
        g.fill(left + 13, sbCardY + 7, left + 17, sbCardY + 11, dotColor);
        g.drawString(this.font, this.font.plainSubstrByWidth(provider.getDisplayName(), sidebarW - 30), left + 21, sbCardY + 5, COL_TEXT, false);
        String shortModel = JeaClientConfig.resolveModel(provider);
        if (shortModel.contains("/")) shortModel = shortModel.substring(shortModel.indexOf('/') + 1);
        g.drawString(this.font, this.font.plainSubstrByWidth(shortModel, sidebarW - 22), left + 13, sbCardY + 18, COL_MUTED, false);

        // Top Header Bar
        g.fill(mainX, top, mainX + mainW, top + topBarH, COL_TOPBAR_BG);
        g.fill(mainX, top + topBarH - 1, mainX + mainW, top + topBarH, COL_BORDER);

        int contentTop = top + topBarH + 8;
        int contentBottom = top + boxH - 18;
        int padX = mainX + 12;
        int innerW = mainW - 24;

        switch (activeTab) {
            case 0 -> renderChatView(g, padX, contentTop, innerW, contentBottom - contentTop);
            case 1 -> renderCraftView(g, padX, contentTop, innerW, contentBottom - contentTop);
            case 2 -> renderScriptsView(g, padX, contentTop, innerW, contentBottom - contentTop);
            case 3 -> renderSettingsView(g, padX, contentTop, innerW);
            case 4 -> renderSkillsView(g, padX, contentTop, innerW);
            case 5 -> renderGraphView(g, padX, contentTop, innerW, contentBottom - contentTop);
            case 6 -> renderTutorialView(g, padX, contentTop, innerW, contentBottom - contentTop);
        }

        // Bottom Status Toast Line (+ compact Chat Token Progress Bar & Counter on Chat tab)
        int statusMaxW = innerW;
        if (activeTab == 0) {
            String activeModel = JeaClientConfig.resolveModel(provider);
            int usedTokens = ClientSessionState.getInstance().getActiveSessionUsedTokens();
            int maxTokens = ClientSessionState.getInstance().getActiveSessionMaxTokens(provider, activeModel);
            String tokenLabel = ContextTokenTracker.formatTokenIndicator(usedTokens, maxTokens);
            int tokenColor = ContextTokenTracker.usageColorArgb(usedTokens, maxTokens);
            int tokenW = this.font.width(tokenLabel);
            int tokenX = padX + innerW - tokenW;
            int footerTextY = top + boxH - 12;
            g.drawString(this.font, tokenLabel, tokenX, footerTextY, tokenColor, false);

            int barW = 58;
            int barH = 6;
            int barX = tokenX - barW - 6;
            int barY = footerTextY + 1;
            g.fill(barX, barY, barX + barW, barY + barH, COL_BORDER);
            g.fill(barX + 1, barY + 1, barX + barW - 1, barY + barH - 1, 0xFF0B101A);
            int innerBarW = barW - 2;
            double ratio = Math.max(0.0, Math.min(1.0, ContextTokenTracker.usageRatio(usedTokens, maxTokens)));
            int fillW = (int) Math.round(innerBarW * ratio);
            if (usedTokens > 0 && fillW < 1) {
                fillW = 1;
            }
            if (fillW > innerBarW) {
                fillW = innerBarW;
            }
            if (fillW > 0) {
                g.fill(barX + 1, barY + 1, barX + 1 + fillW, barY + barH - 1, tokenColor);
            }
            if (JeaClientConfig.AUTO_COMPRESS_CHAT.get()) {
                int tickX = barX + 1 + (int) Math.round(innerBarW * ContextTokenTracker.AUTO_COMPRESS_THRESHOLD);
                g.fill(tickX, barY + 1, tickX + 1, barY + barH - 1, 0x99F1F5F9);
            }

            statusMaxW = Math.max(40, innerW - tokenW - (barW + 6) - 8);
        }
        if (!statusBanner.isBlank()) {
            g.drawString(this.font, this.font.plainSubstrByWidth(statusBanner, statusMaxW),
                    padX, top + boxH - 12, statusBannerColor, false);
        }

        super.render(g, mouseX, mouseY, partialTick);

        // Render floating Model Selector dropdown ON TOP of all widgets
        if (modelDropdownOpen) {
            renderModelDropdown(g, mouseX, mouseY);
        }
    }

    private void renderChatView(GuiGraphics g, int x, int y, int w, int h) {
        int composerH = 48;
        int composerY = y + h - composerH;
        List<PendingActionManager.PendingAction> pendingList = PendingActionManager.getInstance().listAll();
        boolean hasPendingBar = !pendingList.isEmpty();
        int feedH = h - composerH - (hasPendingBar ? 34 : 8);

        // Inline Pending Action Banner right above the composer
        if (hasPendingBar) {
            PendingActionManager.PendingAction latest = pendingList.get(pendingList.size() - 1);
            int barY = composerY - 24;
            int riskColor = 0xFF000000 | latest.safetyReport().riskLevel().getColorRgb();
            g.fill(x - 1, barY - 1, x + w + 1, barY + 21, riskColor);
            g.fill(x, barY, x + w, barY + 20, COL_SURFACE_ALT);
            g.fill(x, barY, x + 3, barY + 20, riskColor);
            String label = "[" + latest.safetyReport().riskLevel().getLabel() + "] " + latest.title();
            g.drawString(this.font, this.font.plainSubstrByWidth(label, w - 166), x + 7, barY + 6, COL_TEXT, false);
        }

        // Floating Composer Card (DeepSeek style)
        int compBorder = (chatInput != null && chatInput.isFocused()) ? COL_ACCENT : COL_BORDER;
        g.fill(x - 1, composerY - 1, x + w + 1, composerY + composerH + 1, compBorder);
        g.fill(x, composerY, x + w, composerY + composerH, COL_SURFACE);

        ClientSessionState state = ClientSessionState.getInstance();
        List<LlmModels.ChatMessage> history = state.getChatHistory();

        if (history.isEmpty() && !state.isBusy()) {
            // Centered DeepSeek-style greeting
            String greeting = tr("jea.ui.greeting");
            int gw = this.font.width(greeting);
            g.drawString(this.font, greeting, x + (w - gw) / 2, y + 20, COL_TEXT, true);

            String sub = tr("jea.ui.greeting_sub");
            int sw = this.font.width(sub);
            g.drawString(this.font, sub, x + (w - sw) / 2, y + 36, COL_MUTED, false);
            return;
        }

        // Render message bubbles inside feed area with Markdown, Emojis, Inline Item Icons & Thinking blocks
        List<BubbleLine> displayLines = new ArrayList<>();
        int bubbleMaxW = w - 32;
        boolean showThinking = JeaClientConfig.SHOW_THINKING.get();
        for (LlmModels.ChatMessage msg : history) {
            boolean isUser = msg.role() == LlmModels.Role.USER;
            String content = msg.content() == null ? "" : msg.content();

            if (!isUser && showThinking && msg.hasThinking()) {
                displayLines.add(new BubbleLine(tr("jea.ui.thinking_header"), false, true, true, null));
                List<RichTextRenderer.WrappedRichLine> thinkWrapped = RichTextRenderer.layout(this.font, msg.thinking(), bubbleMaxW, COL_MUTED);
                for (RichTextRenderer.WrappedRichLine rl : thinkWrapped) {
                    displayLines.add(new BubbleLine("", false, false, true, rl));
                }
            }

            displayLines.add(new BubbleLine(isUser ? "You" : "JEA", isUser, true, false, null));
            List<RichTextRenderer.WrappedRichLine> wrapped = RichTextRenderer.layout(this.font, content, bubbleMaxW, COL_TEXT);
            if (wrapped.isEmpty()) {
                displayLines.add(new BubbleLine("", isUser, false, false, new RichTextRenderer.WrappedRichLine(MarkdownParser.LineKind.NORMAL, 0, List.of())));
            } else {
                for (RichTextRenderer.WrappedRichLine rl : wrapped) {
                    displayLines.add(new BubbleLine("", isUser, false, false, rl));
                }
            }
            displayLines.add(new BubbleLine("", false, false, false, null)); // Spacer
        }
        if (state.isBusy()) {
            if (showThinking && !state.getActiveThinking().isBlank()) {
                displayLines.add(new BubbleLine(tr("jea.ui.thinking_header"), false, true, true, null));
                List<RichTextRenderer.WrappedRichLine> liveThink = RichTextRenderer.layout(this.font, state.getActiveThinking(), bubbleMaxW, COL_MUTED);
                for (RichTextRenderer.WrappedRichLine rl : liveThink) {
                    displayLines.add(new BubbleLine("", false, false, true, rl));
                }
            }
            String dots = ".".repeat((int) ((System.currentTimeMillis() / 350L) % 4));
            displayLines.add(new BubbleLine("JEA · " + state.getActiveStatus() + dots, false, true, false, null));
        }

        int lineH = 12;
        int maxVisible = Math.max(1, feedH / lineH);
        int maxScroll = Math.max(0, displayLines.size() - maxVisible);
        if (scrollOffset > maxScroll) scrollOffset = maxScroll;
        // Auto-anchor near bottom if user hasn't scrolled up
        int startIdx = Math.max(0, maxScroll - scrollOffset);

        int drawY = y + 2;
        for (int i = startIdx; i < Math.min(displayLines.size(), startIdx + maxVisible); i++) {
            BubbleLine bl = displayLines.get(i);
            if (bl.header) {
                int bx = bl.isUser ? x + 20 : x;
                int bw = w - 20;
                int bgCol = bl.isThinking ? 0xFF15182B : (bl.isUser ? COL_USER_BUBBLE : COL_SURFACE);
                int accentCol = bl.isThinking ? 0xFF8B5CF6 : (bl.isUser ? 0xFF60A5FA : COL_ACCENT);
                int titleCol = bl.isThinking ? 0xFFC4B5FD : (bl.isUser ? 0xFF93C5FD : COL_ACCENT);
                g.fill(bx, drawY, bx + bw, drawY + lineH, bgCol);
                g.fill(bx, drawY, bx + 2, drawY + lineH, accentCol);
                g.drawString(this.font, bl.headerText, bx + 6, drawY + 2, titleCol, true);
            } else if (bl.richLine != null) {
                int bx = bl.isUser ? x + 20 : x;
                int bw = w - 20;
                int bgCol = bl.isThinking ? 0xFF15182B : (bl.isUser ? COL_USER_BUBBLE : COL_SURFACE);
                int accentCol = bl.isThinking ? 0xFF8B5CF6 : (bl.isUser ? 0xFF60A5FA : COL_ACCENT);
                g.fill(bx, drawY, bx + bw, drawY + lineH, bgCol);
                g.fill(bx, drawY, bx + 2, drawY + lineH, accentCol);
                RichTextRenderer.drawLine(g, this.font, bl.richLine, bx + 6, drawY + 2);
            }
            drawY += lineH;
        }

        // Visible vertical scrollbar indicator when chat exceeds viewport
        if (maxScroll > 0 && feedH > 16) {
            int trackX = x + w - 4;
            int trackY = y + 2;
            int trackH = feedH - 4;
            g.fill(trackX, trackY, trackX + 3, trackY + trackH, COL_BORDER);
            int thumbH = Math.max(16, (int) ((long) trackH * maxVisible / Math.max(1, displayLines.size())));
            float progress = (float) startIdx / (float) maxScroll;
            int thumbY = trackY + (int) ((trackH - thumbH) * progress);
            g.fill(trackX, thumbY, trackX + 3, thumbY + thumbH, COL_ACCENT);
        }
    }

    private record BubbleLine(String headerText, boolean isUser, boolean header, boolean isThinking, RichTextRenderer.WrappedRichLine richLine) {
    }

    private void renderCraftView(GuiGraphics g, int x, int y, int w, int h) {
        // Input bar surface
        g.fill(x - 1, y - 1, x + w + 1, y + 25, COL_BORDER);
        g.fill(x, y, x + w, y + 24, COL_SURFACE);

        int listY = y + 30;
        int listH = h - 30;
        g.fill(x - 1, listY - 1, x + w + 1, listY + listH + 1, COL_BORDER);
        g.fill(x, listY, x + w, listY + listH, 0xFF0E131E);

        CraftingTreeResult res = ClientSessionState.getInstance().getLastCraftingResult();
        if (res == null) {
            g.drawString(this.font, tr("jea.ui.craft_empty"), x + 8, listY + 10, COL_MUTED, false);
            return;
        }
        List<String> lines = List.of(res.toAsciiSummary().split("\\r?\\n"));
        drawColorCodedLines(g, x + 6, listY + 6, w - 12, listH - 12, lines);
    }

    private void renderScriptsView(GuiGraphics g, int x, int y, int w, int h) {
        int cardY = y + 24;
        int cardH = h - 24;
        g.fill(x - 1, cardY - 1, x + w + 1, cardY + cardH + 1, COL_BORDER);
        g.fill(x, cardY, x + w, cardY + cardH, 0xFF0E131E);

        List<PendingActionManager.PendingAction> actions = PendingActionManager.getInstance().listAll();
        if (actions.isEmpty()) {
            g.drawString(this.font, "No pending scripts. Ask JEA to write a .mcfunction or ComputerCraft Lua script!", x + 8, cardY + 10, COL_MUTED, false);
            return;
        }
        PendingActionManager.PendingAction a = actions.get(Math.min(selectedPendingIndex, actions.size() - 1));
        int riskColor = 0xFF000000 | a.safetyReport().riskLevel().getColorRgb();
        g.fill(x, cardY, x + w, cardY + 38, COL_SURFACE);
        g.fill(x, cardY, x + 3, cardY + 38, riskColor);

        g.drawString(this.font, "[" + (selectedPendingIndex + 1) + "/" + actions.size() + "] "
                + a.id() + " · " + a.type().getDisplayName() + ": " + a.title(), x + 8, cardY + 5, COL_TEXT, true);
        g.drawString(this.font, this.font.plainSubstrByWidth(a.safetyReport().formatSummary(), w - 16), x + 8, cardY + 16, riskColor, false);
        g.drawString(this.font, "Target: " + a.targetPathOrComputerId(), x + 8, cardY + 27, 0xFF93C5FD, false);

        String[] rawLines = a.content().split("\\r?\\n");
        List<String> numbered = new ArrayList<>(rawLines.length);
        for (int i = 0; i < rawLines.length; i++) {
            numbered.add(String.format("%2d | %s", i + 1, rawLines[i]));
        }
        drawScrollableLines(g, x + 6, cardY + 44, w - 12, cardH - 50, numbered, 0xFFCBD5E1);
    }

    private void renderSettingsView(GuiGraphics g, int x, int contentTop, int innerW) {
        LlmProviderType current = JeaClientConfig.ACTIVE_PROVIDER.get();

        g.drawString(this.font, tr("jea.ui.provider_step"), x, contentTop + 2, 0xFF93C5FD, true);

        int modelY = contentTop + 70;
        g.drawString(this.font, tr("jea.ui.model_step"), x, modelY + 5, 0xFF93C5FD, true);

        int credY = modelY + 30;
        if (showingUrlUnlockWarning && (current == LlmProviderType.MCP_AGENT || current == LlmProviderType.CUSTOM_OPENAI)) {
            g.fill(x - 1, credY - 3, x + innerW + 1, credY + 81, 0xFFEF4444);
            g.fill(x, credY - 2, x + innerW, credY + 80, 0xFF1F1218);
            g.drawString(this.font, "SECURITY WARNING: Unlocking Endpoint URL", x + 6, credY + 3, 0xFFF87171, true);
            g.drawString(this.font, this.font.plainSubstrByWidth("Untrusted remote URLs can receive your prompts, world info, or API tokens.", innerW - 12),
                    x + 6, credY + 14, 0xFFFDE68A, false);
            g.drawString(this.font, this.font.plainSubstrByWidth("Only use localhost (127.0.0.1) or servers you personally control.", innerW - 12),
                    x + 6, credY + 24, 0xFFE2E8F0, false);
        } else if (current == LlmProviderType.MCP_AGENT) {
            g.drawString(this.font, endpointUrlUnlocked ? "MCP URL *" : "MCP URL", x, credY + 4, endpointUrlUnlocked ? 0xFFFBBF24 : 0xFF93C5FD, true);
            g.drawString(this.font, "Token", x, credY + 26, 0xFFCBD5E1, false);
        } else {
            g.drawString(this.font, "3. API Key", x, credY + 4, 0xFF93C5FD, true);
            String key = JeaClientConfig.resolveApiKey(current);
            String badge = !key.isBlank() ? "[Key Ready]" : (!current.requiresApiKey() ? "[Optional]" : "[Key Missing]");
            int badgeColor = !key.isBlank() ? 0xFF34D399 : (!current.requiresApiKey() ? COL_MUTED : 0xFFF87171);
            g.drawString(this.font, badge, x, credY + 24, badgeColor, false);

            if (current == LlmProviderType.CUSTOM_OPENAI) {
                g.drawString(this.font, "Base URL", x, credY + 30, 0xFFCBD5E1, false);
                g.drawString(this.font, "Keys stored in <instance>/jeaApi_PRIVITE_DO_NOT_SHARE (outside config/)", x, credY + 50, 0xFF64748B, false);
            } else {
                g.drawString(this.font, "Endpoint: " + current.getDefaultBaseUrl(), x + 76, credY + 24, 0xFF64748B, false);
                g.drawString(this.font, "Keys stored in <instance>/jeaApi_PRIVITE_DO_NOT_SHARE (outside config/)", x, credY + 38, 0xFF64748B, false);
            }
        }
    }

    private void renderSkillsView(GuiGraphics g, int x, int contentTop, int innerW) {
        List<SkillManager.SkillEntry> skills = SkillManager.listSkills(FMLPaths.GAMEDIR.get());
        String countText = creatingNewSkill
                ? "New Skill:"
                : (skills.isEmpty() ? "Skill ID:" : "Skill " + (Math.min(selectedSkillIndex, skills.size() - 1) + 1) + "/" + skills.size() + ":");
        g.drawString(this.font, countText, x, contentTop + 28, 0xFF93C5FD, true);
    }

    private void renderGraphView(GuiGraphics g, int x, int y, int w, int h) {
        int canvasY = y + 24;
        int canvasH = Math.max(60, h - 24);
        this.graphCanvasX = x;
        this.graphCanvasY = canvasY;
        this.graphCanvasW = w;
        this.graphCanvasH = canvasH;

        g.fill(x - 1, canvasY - 1, x + w + 1, canvasY + canvasH + 1, COL_BORDER);
        g.fill(x, canvasY, x + w, canvasY + canvasH, 0xFF0B101B);

        GraphModel.GraphStore store = GraphModel.GraphStore.getInstance();
        GraphModel.GraphDocument doc = store.getActive();
        List<GraphModel.GraphDocument> all = store.listAll();

        if (doc == null) {
            String msg = "No graphs yet — ask JEA to draw a factory/tech plan, or click 'From Craft Tree'!";
            int mw = this.font.width(msg);
            g.drawString(this.font, this.font.plainSubstrByWidth(msg, w - 16),
                    x + Math.max(8, (w - mw) / 2), canvasY + canvasH / 2 - 4, COL_MUTED, false);
            return;
        }

        // Subtle dot-grid background
        g.enableScissor(x, canvasY, x + w, canvasY + canvasH);
        int gridStep = Math.max(12, (int) (20 * graphZoom));
        for (int gx = x + ((int) graphPanX % gridStep + gridStep) % gridStep; gx < x + w; gx += gridStep) {
            for (int gy = canvasY + ((int) graphPanY % gridStep + gridStep) % gridStep; gy < canvasY + canvasH; gy += gridStep) {
                g.fill(gx, gy, gx + 1, gy + 1, 0xFF1E293B);
            }
        }

        java.util.Map<String, GraphModel.NodeBox> layout = GraphModel.computeLayeredLayout(doc);
        float originX = x + (w / 2.0f) + graphPanX;
        float originY = canvasY + 24.0f + graphPanY;

        g.pose().pushPose();
        g.pose().translate(originX, originY, 0);
        g.pose().scale(graphZoom, graphZoom, 1.0f);

        // 1. Draw elbow edges + arrowheads + edge labels
        for (GraphModel.GraphEdge edge : doc.edges()) {
            GraphModel.NodeBox fromBox = layout.get(edge.from());
            GraphModel.NodeBox toBox = layout.get(edge.to());
            if (fromBox == null || toBox == null) continue;

            int x1 = fromBox.centerX();
            int y1 = fromBox.bottomY();
            int x2 = toBox.centerX();
            int y2 = toBox.y();
            int midY = (y1 + y2) / 2;
            int lineCol = 0xFF475569;

            g.fill(x1, Math.min(y1, midY), x1 + 1, Math.max(y1, midY) + 1, lineCol);
            g.fill(Math.min(x1, x2), midY, Math.max(x1, x2) + 1, midY + 1, lineCol);
            g.fill(x2, Math.min(midY, y2), x2 + 1, Math.max(midY, y2), lineCol);

            // Arrowhead pointing into top of target node
            g.fill(x2 - 2, y2 - 3, x2 + 3, y2 - 2, 0xFF60A5FA);
            g.fill(x2 - 1, y2 - 2, x2 + 2, y2 - 1, 0xFF60A5FA);
            g.fill(x2, y2 - 1, x2 + 1, y2, 0xFF60A5FA);

            if (edge.label() != null && !edge.label().isBlank()) {
                int lw = this.font.width(edge.label());
                int lx = (x1 + x2) / 2 - lw / 2;
                g.fill(lx - 2, midY - 5, lx + lw + 2, midY + 5, 0xEE0F172A);
                g.drawString(this.font, edge.label(), lx, midY - 4, 0xFF93C5FD, false);
            }
        }

        // 2. Draw color-coded node cards
        for (GraphModel.NodeBox box : layout.values()) {
            int nx = box.x();
            int ny = box.y();
            int nw = box.width();
            int nh = box.height();
            int accent = box.node().category().getAccentColor();

            g.fill(nx - 1, ny - 1, nx + nw + 1, ny + nh + 1, COL_BORDER);
            g.fill(nx, ny, nx + nw, ny + nh, COL_SURFACE);
            g.fill(nx, ny, nx + nw, ny + 2, accent);

            String title = this.font.plainSubstrByWidth(box.node().label(), nw - 8);
            g.drawString(this.font, title, nx + 4, ny + 6, COL_TEXT, true);

            if (!box.node().subtitle().isBlank()) {
                String sub = this.font.plainSubstrByWidth(box.node().subtitle(), nw - 8);
                g.drawString(this.font, sub, nx + 4, ny + 19, COL_MUTED, false);
            }
        }

        g.pose().popPose();

        // Top-left graph title & zoom badge inside canvas
        String badge = "[" + (store.getActiveIndex() + 1) + "/" + all.size() + "] " + doc.title()
                + String.format("  (%.0f%% · Drag to pan, Scroll to zoom)", graphZoom * 100f);
        g.fill(x + 4, canvasY + 4, x + Math.min(w - 8, this.font.width(badge) + 12), canvasY + 17, 0xCC0D111A);
        g.drawString(this.font, this.font.plainSubstrByWidth(badge, w - 16), x + 8, canvasY + 7, 0xFF93C5FD, false);

        g.disableScissor();
    }

    private void initTutorialTab(int contentTop, int contentBottom) {
        int padX = mainX + 12;
        int innerW = mainW - 24;
        int btnY = contentBottom - 22;

        this.addRenderableWidget(ModernButton.of(padX, btnY, 104, 20, tr("jea.ui.open_settings"), ModernButton.Style.PRIMARY, () -> switchTab(3)));
        this.addRenderableWidget(ModernButton.of(padX + 108, btnY, 96, 20, tr("jea.ui.back_to_chat"), ModernButton.Style.SECONDARY, () -> switchTab(0)));
        this.addRenderableWidget(ModernButton.of(padX + innerW - 118, btnY, 118, 20, tr("jea.ui.copy_mcp_prompt"), ModernButton.Style.CHIP, () -> {
            Minecraft.getInstance().keyboardHandler.setClipboard(LocalMcpServer.getInstance().buildStarterPromptText());
            setStatus("Copied MCP companion prompt to clipboard!", 0xFF34D399);
        }));
    }

    private void renderTutorialView(GuiGraphics g, int x, int y, int w, int h) {
        int cardH = h - 28;
        g.fill(x - 1, y - 1, x + w + 1, y + cardH + 1, COL_BORDER);
        g.fill(x, y, x + w, y + cardH, 0xFF0E131E);

        List<String> guide = List.of(
                tr("jea.tutorial.title"),
                "",
                tr("jea.tutorial.s1_title"),
                tr("jea.tutorial.s1_b1"),
                tr("jea.tutorial.s1_b2"),
                tr("jea.tutorial.s1_b3"),
                tr("jea.tutorial.s1_b4"),
                "",
                tr("jea.tutorial.s2_title"),
                tr("jea.tutorial.s2_b1"),
                tr("jea.tutorial.s2_b2"),
                tr("jea.tutorial.s2_b3"),
                "",
                tr("jea.tutorial.s3_title"),
                tr("jea.tutorial.s3_b1"),
                tr("jea.tutorial.s3_b2"),
                tr("jea.tutorial.s3_b3"),
                tr("jea.tutorial.s3_b4"),
                tr("jea.tutorial.s3_b5"),
                "",
                tr("jea.tutorial.s4_title"),
                tr("jea.tutorial.s4_b1"),
                "",
                tr("jea.tutorial.s5_title"),
                tr("jea.tutorial.s5_b1"),
                tr("jea.tutorial.s5_b2"),
                tr("jea.tutorial.s5_b3")
        );
        drawColorCodedLines(g, x + 8, y + 6, w - 16, cardH - 12, guide);
    }

    private void renderModelDropdown(GuiGraphics g, int mouseX, int mouseY) {
        LlmProviderType current = JeaClientConfig.ACTIVE_PROVIDER.get();
        String activeModelId = JeaClientConfig.resolveModel(current);
        List<LlmProviderType.ModelOption> opts = current.getPresetModels();
        int rowH = 18;
        int totalRows = opts.size() + 1;
        int dropH = totalRows * rowH + 4;

        g.pose().pushPose();
        g.pose().translate(0, 0, 300);

        g.fill(dropdownX - 1, dropdownY - 1, dropdownX + dropdownW + 1, dropdownY + dropH + 1, COL_ACCENT);
        g.fill(dropdownX, dropdownY, dropdownX + dropdownW, dropdownY + dropH, 0xFA0D121F);

        for (int i = 0; i < totalRows; i++) {
            int ry = dropdownY + 2 + i * rowH;
            boolean hovered = mouseX >= dropdownX && mouseX <= dropdownX + dropdownW && mouseY >= ry && mouseY < ry + rowH;
            if (hovered) {
                g.fill(dropdownX + 1, ry, dropdownX + dropdownW - 1, ry + rowH, 0xFF1E2D52);
            }
            if (i < opts.size()) {
                LlmProviderType.ModelOption opt = opts.get(i);
                boolean selected = opt.id().equals(activeModelId);
                String text = (selected ? "* " : "  ") + opt.label();
                int color = selected ? 0xFF60A5FA : COL_TEXT;
                g.drawString(this.font, this.font.plainSubstrByWidth(text, dropdownW - 10), dropdownX + 6, ry + 5, color, false);
            } else {
                g.drawString(this.font, "  + Custom model ID...", dropdownX + 6, ry + 5, COL_MUTED, false);
            }
        }
        g.pose().popPose();
    }

    private void drawColorCodedLines(GuiGraphics g, int x, int y, int w, int h, List<String> rawLines) {
        List<ColoredLine> wrapped = new ArrayList<>();
        for (String line : rawLines) {
            int color = COL_TEXT;
            if (line.startsWith("===")) color = 0xFF60A5FA;
            else if (line.contains("missing 0")) color = 0xFF34D399;
            else if (line.contains("missing ")) color = 0xFFFBBF24;
            else if (line.contains("[storage:")) color = 0xFF34D399;

            if (line.isEmpty()) {
                wrapped.add(new ColoredLine(FormattedCharSequence.EMPTY, color));
            } else {
                for (FormattedCharSequence seq : this.font.split(Component.literal(line), w)) {
                    wrapped.add(new ColoredLine(seq, color));
                }
            }
        }
        int maxVisible = Math.max(1, h / 10);
        int maxScroll = Math.max(0, wrapped.size() - maxVisible);
        if (scrollOffset > maxScroll) scrollOffset = maxScroll;

        int drawY = y;
        for (int i = scrollOffset; i < Math.min(wrapped.size(), scrollOffset + maxVisible); i++) {
            g.drawString(this.font, wrapped.get(i).seq, x, drawY, wrapped.get(i).color, false);
            drawY += 10;
        }
    }

    private record ColoredLine(FormattedCharSequence seq, int color) {
    }

    private void drawScrollableLines(GuiGraphics g, int x, int y, int w, int h, List<String> rawLines, int color) {
        List<FormattedCharSequence> wrapped = new ArrayList<>();
        for (String line : rawLines) {
            if (line.isEmpty()) {
                wrapped.add(FormattedCharSequence.EMPTY);
            } else {
                wrapped.addAll(this.font.split(Component.literal(line), w));
            }
        }
        int maxVisible = Math.max(1, h / 10);
        int maxScroll = Math.max(0, wrapped.size() - maxVisible);
        if (scrollOffset > maxScroll) scrollOffset = maxScroll;

        int drawY = y;
        for (int i = scrollOffset; i < Math.min(wrapped.size(), scrollOffset + maxVisible); i++) {
            g.drawString(this.font, wrapped.get(i), x, drawY, color, false);
            drawY += 10;
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
