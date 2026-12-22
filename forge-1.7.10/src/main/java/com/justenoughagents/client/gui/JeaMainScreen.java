package com.justenoughagents.client.gui;

import com.justenoughagents.agent.AgentOrchestrator;
import com.justenoughagents.agent.SkillManager;
import com.justenoughagents.agent.TargetInspector;
import com.justenoughagents.agent.TaskTracker;
import com.justenoughagents.config.JeaApiKeyStore;
import com.justenoughagents.config.JeaConfig;
import com.justenoughagents.crafting.CraftingTreeResult;
import com.justenoughagents.graph.GraphModel;
import com.justenoughagents.llm.ContextTokenTracker;
import com.justenoughagents.llm.LlmClient;
import com.justenoughagents.llm.LlmClientFactory;
import com.justenoughagents.llm.LlmErrorTranslator;
import com.justenoughagents.llm.LlmModels;
import com.justenoughagents.llm.LlmProviderType;
import com.justenoughagents.mcp.LocalMcpServer;
import com.justenoughagents.network.ClientSessionState;
import com.justenoughagents.network.JeaNetwork;
import com.justenoughagents.safety.ActionExecutionMode;
import com.justenoughagents.safety.ActionExecutor;
import com.justenoughagents.safety.PendingActionManager;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.client.resources.I18n;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;

import java.awt.Desktop;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Full DeepSeek-harness-styled two-column AI Agent GUI for Minecraft 1.7.10 Forge (pure Java 8 + GL11).
 * 1:1 parity with 1.12.2/1.20.1: original 8-tooth Gear Settings button, all 7 tabs
 * (Chat, Craft, Scripts, Settings, Skills, Graph, Tutorial), sidebar chat delete, starter prompt chips,
 * Scripts controls, Settings </> model selector + Custom ID + Show/Hide key + Copy Bot Prompt,
 * Skills SKILL.md manager, and Graph zoom/Reset/Clear.
 */
public class JeaMainScreen extends GuiScreen {
    private static final int COL_WINDOW = 0xF5111622;
    private static final int COL_SIDEBAR = 0xFF0D121D;
    private static final int COL_TOPBAR = 0xFF131926;
    private static final int COL_SURFACE = 0xFF171E2E;
    private static final int COL_BORDER = 0xFF263147;
    private static final int COL_ACCENT = 0xFF4D6BFE;
    private static final int COL_TEXT = 0xFFF1F5F9;
    private static final int COL_MUTED = 0xFF94A3B8;

    private static final List<String> DEFAULT_STARTERS = Arrays.asList(
            "Explain look target|Explain what block or entity I am looking at and its main uses.",
            "Plan crafting tree|Help me plan the crafting tree and raw materials for my next machine.",
            "Check my storage|Count key resources in my inventory and nearby chests.",
            "Write CC Lua script|Help me write a safe ComputerCraft Lua script for automating my base."
    );

    // Tab IDs: 0=Chat, 1=Craft, 2=Scripts, 3=Settings(Gear), 4=Skills, 5=Graph, 6=Tutorial(?)
    private int activeTab;
    private int lastNonSettingsTab = 0;
    private final GuiScreen returnScreen;
    private final String initialCraftItem;
    private final long openedAtMs = System.currentTimeMillis();

    private int left, top, boxW, boxH, sidebarW, mainX, mainW, topBarH = 26;
    private int craftCanvasOffsetY = 24;
    private int settingsModelY, settingsCredY, settingsUrlY, settingsStepsY;
    private int scrollOffset = 0;
    private int selectedPendingIndex = 0;
    private int selectedSkillIndex = 0;
    private boolean creatingNewSkill = false;
    private float graphZoom = 1.0f;

    private boolean attachLookTarget = true;
    private boolean subtractStorage = true;
    private boolean revealApiKey = false;
    private boolean customModelMode = false;
    private boolean endpointUrlUnlocked = false;
    private boolean showingUrlWarning = false;
    private boolean urlRiskChecked = false;
    private String statusBanner = "";
    private int statusColor = 0x34D399;

    private GuiTextField chatInput;
    private GuiTextField renameChatInput;
    private GuiTextField craftItemInput;
    private GuiTextField craftCountInput;
    private GuiTextField apiKeyInput;
    private GuiTextField customModelInput;
    private GuiTextField baseUrlInput;
    private GuiTextField skillNameInput;
    private GuiTextField skillContentInput;
    private String renamingSessionId = null;

    public JeaMainScreen() {
        this(0, "", null);
    }

    public JeaMainScreen(int initialTab, String initialCraftItem, GuiScreen returnScreen) {
        this.activeTab = initialTab;
        this.initialCraftItem = initialCraftItem == null ? "" : initialCraftItem;
        this.returnScreen = returnScreen;
    }

    @Override
    public void initGui() {
        Keyboard.enableRepeatEvents(true);
        this.boxW = Math.min(760, Math.max(320, this.width - 12));
        this.boxH = Math.min(440, Math.max(210, this.height - 12));
        this.left = (this.width - boxW) / 2;
        this.top = (this.height - boxH) / 2;
        this.sidebarW = Math.min(132, Math.max(94, boxW / 5));
        this.mainX = left + sidebarW;
        this.mainW = boxW - sidebarW;
        rebuildLayout();
    }

    @Override
    public void onGuiClosed() {
        saveUnsentDrafts();
        syncEditableSettingsFields();
        JeaConfig.saveClient();
        Keyboard.enableRepeatEvents(false);
    }

    private void syncEditableSettingsFields() {
        if (customModelMode && customModelInput != null) {
            JeaConfig.modelOverride = customModelInput.getText().trim();
        }
        if (baseUrlInput != null && endpointUrlUnlocked) {
            if (JeaConfig.activeProvider == LlmProviderType.MCP_AGENT) {
                JeaConfig.externalMcpUrl = baseUrlInput.getText().trim();
            } else {
                JeaConfig.customBaseUrl = baseUrlInput.getText().trim();
            }
        }
    }

    private void saveUnsentDrafts() {
        ClientSessionState state = ClientSessionState.getInstance();
        if (chatInput != null) state.setDraftChatText(chatInput.getText());
        if (craftItemInput != null) state.setDraftCraftItem(craftItemInput.getText());
        if (craftCountInput != null) state.setDraftCraftQty(craftCountInput.getText());
    }

    @Override
    public void updateScreen() {
        super.updateScreen();
        if (chatInput != null) chatInput.updateCursorCounter();
        if (renameChatInput != null) renameChatInput.updateCursorCounter();
        if (craftItemInput != null) craftItemInput.updateCursorCounter();
        if (craftCountInput != null) craftCountInput.updateCursorCounter();
        if (apiKeyInput != null) apiKeyInput.updateCursorCounter();
        if (customModelInput != null) customModelInput.updateCursorCounter();
        if (baseUrlInput != null) baseUrlInput.updateCursorCounter();
        if (skillNameInput != null) skillNameInput.updateCursorCounter();
        if (skillContentInput != null) skillContentInput.updateCursorCounter();
    }

    @SuppressWarnings("unchecked")
    private void rebuildLayout() {
        saveUnsentDrafts();
        this.buttonList.clear();
        ClientSessionState draftState = ClientSessionState.getInstance();
        String prevChat = draftState.getDraftChatText();
        String prevCraft = draftState.getDraftCraftItem();
        String prevQty = draftState.getDraftCraftQty();

        this.chatInput = null;
        this.renameChatInput = null;
        this.craftItemInput = null;
        this.craftCountInput = null;
        this.apiKeyInput = null;
        this.customModelInput = null;
        this.baseUrlInput = null;
        this.skillNameInput = null;
        this.skillContentInput = null;

        int sbX = left + 6;
        int sbW = sidebarW - 12;
        this.buttonList.add(new FlatButton(100, sbX, top + 26, sbW, 18, I18n.format("jea.ui.new_chat"), FlatButton.Style.ACCENT));

        List<ClientSessionState.ChatSession> sessions = ClientSessionState.getInstance().getSessions();
        String activeId = ClientSessionState.getInstance().getActiveSessionId();
        if (renamingSessionId != null && (activeTab != 0 || !renamingSessionId.equals(activeId))) {
            renamingSessionId = null;
        }
        boolean hasTask = TaskTracker.getInstance().getActiveTask() != null;
        int bottomReserve = hasTask ? 98 : 76;
        int availListH = Math.max(0, (top + boxH - bottomReserve) - (top + 58));
        int maxVisible = Math.min(sessions.size(), availListH / 20);
        for (int i = 0; i < maxVisible; i++) {
            ClientSessionState.ChatSession sess = sessions.get(i);
            boolean isCur = sess.id.equals(activeId) && activeTab == 0;
            int ry = top + 58 + i * 20;
            if (isCur && sess.id.equals(renamingSessionId)) {
                int okW = 22;
                int fieldW = Math.max(24, sbW - okW - 3);
                this.renameChatInput = new GuiTextField(fontRendererObj, sbX + 1, ry + 1, fieldW, 16);
                this.renameChatInput.setMaxStringLength(40);
                this.renameChatInput.setText(sess.title == null ? "" : sess.title);
                this.renameChatInput.setFocused(true);
                this.buttonList.add(new FlatButton(801, sbX + sbW - okW, ry, okW, 18, "OK", FlatButton.Style.SUCCESS));
            } else {
                boolean hasDelete = isCur && sessions.size() > 1;
                int itemW = isCur ? (hasDelete ? sbW - 36 : sbW - 18) : sbW;
                this.buttonList.add(FlatButton.nav(200 + i, sbX, ry, itemW, 18, sess.title, isCur));
                if (isCur) {
                    int renameX = hasDelete ? (sbX + sbW - 34) : (sbX + sbW - 16);
                    this.buttonList.add(new FlatButton(800, renameX, ry, 16, 18, "R", FlatButton.Style.GHOST));
                }
                if (hasDelete) {
                    this.buttonList.add(new FlatButton(250 + i, sbX + sbW - 16, ry, 16, 18, "x", FlatButton.Style.GHOST));
                }
            }
        }
        if (renamingSessionId != null && this.renameChatInput == null) {
            renamingSessionId = null;
        }

        if (hasTask) {
            this.buttonList.add(new FlatButton(102, sbX, top + boxH - 68, sbW, 18,
                    I18n.format("jea.ui.clear_task"), FlatButton.Style.DANGER));
        }
        String thinkVisState = JeaConfig.showThinking ? I18n.format("jea.ui.on") : I18n.format("jea.ui.off");
        this.buttonList.add(new FlatButton(103, sbX, top + boxH - 46, sbW, 18,
                I18n.format("jea.ui.show_thinking", thinkVisState),
                JeaConfig.showThinking ? FlatButton.Style.ACTIVE : FlatButton.Style.NORMAL));
        String hudState = JeaConfig.hudEnabled ? I18n.format("jea.ui.on") : I18n.format("jea.ui.off");
        this.buttonList.add(new FlatButton(101, sbX, top + boxH - 24, sbW, 18,
                I18n.format("jea.ui.sight_hud", hudState),
                JeaConfig.hudEnabled ? FlatButton.Style.ACTIVE : FlatButton.Style.NORMAL));

        int pending = PendingActionManager.getInstance().listAll().size();
        String chatLbl = I18n.format("jea.tab.chat");
        String craftLbl = I18n.format("jea.tab.craft");
        String graphLbl = I18n.format("jea.tab.graph");
        String scriptsLbl = I18n.format("jea.tab.scripts") + (pending > 0 ? "(" + pending + ")" : "");
        String skillsLbl = I18n.format("jea.tab.skills");

        int wChat = Math.max(34, fontRendererObj.getStringWidth(chatLbl) + 12);
        int wCraft = Math.max(36, fontRendererObj.getStringWidth(craftLbl) + 12);
        int wGraph = Math.max(38, fontRendererObj.getStringWidth(graphLbl) + 12);
        int wScripts = Math.max(44, fontRendererObj.getStringWidth(scriptsLbl) + 12);
        int wSkills = Math.max(36, fontRendererObj.getStringWidth(skillsLbl) + 12);
        int tabGap = 2;
        int tabsTotalW = wChat + wCraft + wGraph + wScripts + wSkills + tabGap * 4;

        int rc = mainX + mainW - 6;
        rc -= 18;
        this.buttonList.add(new FlatButton(10, rc, top + 4, 18, 18, "X", FlatButton.Style.GHOST));
        rc -= 21;
        this.buttonList.add(FlatButton.gear(13, rc, top + 4, 18, activeTab == 3));
        rc -= 20;
        this.buttonList.add(new FlatButton(15, rc, top + 4, 18, 18, "?",
                activeTab == 6 ? FlatButton.Style.ACCENT : FlatButton.Style.NORMAL));

        boolean singleRowHeader = (rc - tabsTotalW - 8) - (mainX + 6) >= 115;
        this.topBarH = singleRowHeader ? 26 : 48;

        int modelMaxRight;
        if (singleRowHeader) {
            int tabY = top + 4;
            rc -= (wSkills + tabGap);
            this.buttonList.add(new FlatButton(16, rc, tabY, wSkills, 18, skillsLbl,
                    activeTab == 4 ? FlatButton.Style.ACCENT : FlatButton.Style.NORMAL));
            rc -= (wScripts + tabGap);
            this.buttonList.add(new FlatButton(12, rc, tabY, wScripts, 18, scriptsLbl,
                    activeTab == 2 ? FlatButton.Style.ACCENT : FlatButton.Style.NORMAL));
            rc -= (wGraph + tabGap);
            this.buttonList.add(new FlatButton(14, rc, tabY, wGraph, 18, graphLbl,
                    activeTab == 5 ? FlatButton.Style.ACCENT : FlatButton.Style.NORMAL));
            rc -= (wCraft + tabGap);
            this.buttonList.add(new FlatButton(11, rc, tabY, wCraft, 18, craftLbl,
                    activeTab == 1 ? FlatButton.Style.ACCENT : FlatButton.Style.NORMAL));
            rc -= (wChat + tabGap);
            this.buttonList.add(new FlatButton(9, rc, tabY, wChat, 18, chatLbl,
                    activeTab == 0 ? FlatButton.Style.ACCENT : FlatButton.Style.NORMAL));
            modelMaxRight = rc - 4;
        } else {
            int tabY = top + 25;
            int tx = mainX + 6;
            this.buttonList.add(new FlatButton(9, tx, tabY, wChat, 18, chatLbl,
                    activeTab == 0 ? FlatButton.Style.ACCENT : FlatButton.Style.NORMAL)); tx += wChat + tabGap;
            this.buttonList.add(new FlatButton(11, tx, tabY, wCraft, 18, craftLbl,
                    activeTab == 1 ? FlatButton.Style.ACCENT : FlatButton.Style.NORMAL)); tx += wCraft + tabGap;
            this.buttonList.add(new FlatButton(14, tx, tabY, wGraph, 18, graphLbl,
                    activeTab == 5 ? FlatButton.Style.ACCENT : FlatButton.Style.NORMAL)); tx += wGraph + tabGap;
            this.buttonList.add(new FlatButton(12, tx, tabY, wScripts, 18, scriptsLbl,
                    activeTab == 2 ? FlatButton.Style.ACCENT : FlatButton.Style.NORMAL)); tx += wScripts + tabGap;
            this.buttonList.add(new FlatButton(16, tx, tabY, wSkills, 18, skillsLbl,
                    activeTab == 4 ? FlatButton.Style.ACCENT : FlatButton.Style.NORMAL));
            modelMaxRight = rc - 4;
        }

        int modelPillW = Math.max(70, modelMaxRight - (mainX + 6));
        String curModel = JeaConfig.activeProvider.getModelDisplayLabel(JeaConfig.resolveModel(JeaConfig.activeProvider));
        String pillText = JeaConfig.activeProvider.getDisplayName() + " · " + curModel + " v";
        this.buttonList.add(new FlatButton(520, mainX + 6, top + 4, modelPillW, 18, pillText, FlatButton.Style.NORMAL));

        int contentTop = top + topBarH + 6;
        int contentBottom = top + boxH - 16;
        int padX = mainX + 8;
        int innerW = mainW - 16;

        if (activeTab == 0) initChatTab(padX, innerW, contentTop, contentBottom, prevChat);
        else if (activeTab == 1) initCraftTab(padX, innerW, contentTop, prevCraft, prevQty);
        else if (activeTab == 2) initScriptsTab(padX, innerW, contentTop);
        else if (activeTab == 3) initSettingsTab(padX, innerW, contentTop, contentBottom);
        else if (activeTab == 4) initSkillsTab(padX, innerW, contentTop);
        else if (activeTab == 5) initGraphTab(padX, innerW, contentTop);
        else if (activeTab == 6) initTutorialTab(padX, innerW, contentBottom);
    }

    @SuppressWarnings("unchecked")
    private void initChatTab(int padX, int innerW, int contentTop, int contentBottom, String prevText) {
        int composerY = contentBottom - 44;
        if (!PendingActionManager.getInstance().listAll().isEmpty()) {
            this.buttonList.add(new FlatButton(301, padX + innerW - 154, composerY - 21, 54, 18, "Approve", FlatButton.Style.SUCCESS));
            this.buttonList.add(new FlatButton(303, padX + innerW - 96, composerY - 21, 44, 18, "View", FlatButton.Style.NORMAL));
            this.buttonList.add(new FlatButton(302, padX + innerW - 48, composerY - 21, 48, 18, "Reject", FlatButton.Style.DANGER));
        }

        int histH = Math.max(20, (contentBottom - contentTop) - 48);
        if (histH >= 18) {
            this.buttonList.add(new FlatButton(315, padX + innerW - 38, contentTop + 2, 36, 14, "Clear", FlatButton.Style.GHOST));
        }
        if (ClientSessionState.getInstance().getChatHistory().isEmpty() && !ClientSessionState.getInstance().isBusy() && histH >= 96) {
            int chipW = (innerW - 6) / 2;
            int chipY = contentTop + Math.min(54, histH - 48);
            for (int i = 0; i < DEFAULT_STARTERS.size(); i++) {
                String entry = DEFAULT_STARTERS.get(i);
                int pipe = entry.indexOf('|');
                String label = pipe >= 0 ? entry.substring(0, pipe).trim() : entry.trim();
                int cx = padX + (i % 2) * (chipW + 6);
                int cy = chipY + (i / 2) * 22;
                this.buttonList.add(new FlatButton(320 + i, cx, cy, chipW, 18, label, FlatButton.Style.NORMAL));
            }
        }

        this.chatInput = new GuiTextField(fontRendererObj, padX + 2, composerY + 2, innerW - 4, 16);
        this.chatInput.setMaxStringLength(1000);
        this.chatInput.setText(prevText);
        this.chatInput.setFocused(this.renameChatInput == null);

        int barY = composerY + 22;
        String sendLbl = I18n.format("jea.ui.send");
        int wSend = Math.max(42, Math.min(60, fontRendererObj.getStringWidth(sendLbl) + 12));
        this.buttonList.add(new FlatButton(314, padX + innerW - wSend, barY, wSend, 18, sendLbl, FlatButton.Style.ACCENT));

        int availW = innerW - wSend - 4;
        boolean showThink = JeaConfig.activeProvider != LlmProviderType.MCP_AGENT;
        int count = showThink ? 4 : 3;
        int gap = 3;
        int eachW = Math.max(38, (availW - gap * (count - 1)) / count);

        String lookLbl = I18n.format("jea.ui.look_target", attachLookTarget ? I18n.format("jea.ui.on") : I18n.format("jea.ui.off"));
        String clearHudLbl = I18n.format("jea.ui.clear_hud");
        String modeLbl = I18n.format("jea.mode.label", I18n.format(JeaConfig.actionMode.getLangKey()));

        int bx = padX;
        this.buttonList.add(new FlatButton(310, bx, barY, eachW, 18, lookLbl,
                attachLookTarget ? FlatButton.Style.ACTIVE : FlatButton.Style.NORMAL));
        bx += eachW + gap;
        this.buttonList.add(new FlatButton(311, bx, barY, eachW, 18, clearHudLbl, FlatButton.Style.NORMAL));
        bx += eachW + gap;
        if (showThink) {
            String thinkLbl = I18n.format("jea.thinking.label", I18n.format(JeaConfig.thinkingDepth.getLangKey()));
            this.buttonList.add(new FlatButton(312, bx, barY, eachW, 18, thinkLbl,
                    JeaConfig.thinkingDepth != LlmModels.ThinkingDepth.OFF ? FlatButton.Style.ACTIVE : FlatButton.Style.NORMAL));
            bx += eachW + gap;
        }
        FlatButton.Style modeStyle = JeaConfig.actionMode == ActionExecutionMode.TURBO
                ? FlatButton.Style.DANGER
                : (JeaConfig.actionMode == ActionExecutionMode.AUTO_SAFE ? FlatButton.Style.ACTIVE : FlatButton.Style.NORMAL);
        this.buttonList.add(new FlatButton(313, bx, barY, Math.max(38, (padX + availW) - bx), 18, modeLbl, modeStyle));
    }

    @SuppressWarnings("unchecked")
    private void initCraftTab(int padX, int innerW, int contentTop, String prevCraft, String prevQty) {
        String stockLbl = I18n.format("jea.ui.stock", subtractStorage ? I18n.format("jea.ui.on") : I18n.format("jea.ui.off"));
        String calcLbl = I18n.format("jea.ui.calculate");
        String graphLbl = I18n.format("jea.ui.view_graph");
        String taskLbl = I18n.format("jea.ui.set_task");

        int qtyW = 32;
        if (innerW >= 370) {
            craftCanvasOffsetY = 24;
            int btnW = Math.min(72, (innerW - 140) / 4);
            int itemW = innerW - qtyW - btnW * 4 - 18;
            int cx = padX;
            this.craftItemInput = new GuiTextField(fontRendererObj, cx, contentTop + 1, itemW, 16);
            cx += itemW + 3;
            this.craftCountInput = new GuiTextField(fontRendererObj, cx, contentTop + 1, qtyW, 16);
            cx += qtyW + 3;
            this.buttonList.add(new FlatButton(401, cx, contentTop, btnW, 18, stockLbl,
                    subtractStorage ? FlatButton.Style.ACTIVE : FlatButton.Style.NORMAL)); cx += btnW + 3;
            this.buttonList.add(new FlatButton(402, cx, contentTop, btnW, 18, calcLbl, FlatButton.Style.ACCENT)); cx += btnW + 3;
            this.buttonList.add(new FlatButton(403, cx, contentTop, btnW, 18, graphLbl, FlatButton.Style.SUCCESS)); cx += btnW + 3;
            this.buttonList.add(new FlatButton(404, cx, contentTop, innerW - (cx - padX), 18, taskLbl, FlatButton.Style.NORMAL));
        } else {
            craftCanvasOffsetY = 44;
            int itemW = innerW - qtyW - 4;
            this.craftItemInput = new GuiTextField(fontRendererObj, padX, contentTop + 1, itemW, 16);
            this.craftCountInput = new GuiTextField(fontRendererObj, padX + itemW + 4, contentTop + 1, qtyW, 16);

            int row2Y = contentTop + 21;
            int gap = 3;
            int btnW = (innerW - gap * 3) / 4;
            int cx = padX;
            this.buttonList.add(new FlatButton(401, cx, row2Y, btnW, 18, stockLbl,
                    subtractStorage ? FlatButton.Style.ACTIVE : FlatButton.Style.NORMAL)); cx += btnW + gap;
            this.buttonList.add(new FlatButton(402, cx, row2Y, btnW, 18, calcLbl, FlatButton.Style.ACCENT)); cx += btnW + gap;
            this.buttonList.add(new FlatButton(403, cx, row2Y, btnW, 18, graphLbl, FlatButton.Style.SUCCESS)); cx += btnW + gap;
            this.buttonList.add(new FlatButton(404, cx, row2Y, innerW - (cx - padX), 18, taskLbl, FlatButton.Style.NORMAL));
        }

        this.craftItemInput.setMaxStringLength(120);
        String defaultItem = !prevCraft.isEmpty() ? prevCraft : (initialCraftItem.isEmpty() ? "minecraft:piston" : initialCraftItem);
        this.craftItemInput.setText(defaultItem);
        this.craftCountInput.setText(prevQty.isEmpty() ? "1" : prevQty);
    }

    @SuppressWarnings("unchecked")
    private void initScriptsTab(int padX, int innerW, int contentTop) {
        List<PendingActionManager.PendingAction> actions = PendingActionManager.getInstance().listAll();
        if (selectedPendingIndex >= actions.size()) {
            selectedPendingIndex = Math.max(0, actions.size() - 1);
        }
        int cx = padX;
        this.buttonList.add(new FlatButton(350, cx, contentTop, 22, 18, "<", FlatButton.Style.NORMAL)); cx += 24;
        this.buttonList.add(new FlatButton(351, cx, contentTop, 22, 18, ">", FlatButton.Style.NORMAL)); cx += 26;

        if (!actions.isEmpty()) {
            int rem = innerW - (cx - padX);
            int gap = 3;
            int wCopy = Math.max(36, Math.min(44, rem / 6));
            int wReject = Math.max(42, Math.min(50, rem / 5));
            int wSave = Math.max(54, Math.min(64, rem / 4));
            int wApprove = Math.max(66, rem - wCopy - wReject - wSave - gap * 3);
            this.buttonList.add(new FlatButton(352, cx, contentTop, wCopy, 18, "Copy", FlatButton.Style.NORMAL)); cx += wCopy + gap;
            this.buttonList.add(new FlatButton(353, cx, contentTop, wApprove, 18, "Approve & Apply", FlatButton.Style.SUCCESS)); cx += wApprove + gap;
            this.buttonList.add(new FlatButton(354, cx, contentTop, wSave, 18, "Save Local", FlatButton.Style.NORMAL)); cx += wSave + gap;
            this.buttonList.add(new FlatButton(355, cx, contentTop, Math.max(36, (padX + innerW) - cx), 18, "Reject", FlatButton.Style.DANGER));
        }
    }

    @SuppressWarnings("unchecked")
    private void initSettingsTab(int padX, int innerW, int contentTop, int contentBottom) {
        LlmProviderType current = JeaConfig.activeProvider;
        String activeModelId = JeaConfig.resolveModel(current);
        LlmProviderType[] providers = LlmProviderType.values();
        int cols = 4;
        int btnW = (innerW - (cols - 1) * 3) / cols;
        int provRows = (providers.length + cols - 1) / cols;
        for (int i = 0; i < providers.length; i++) {
            int col = i % cols, row = i / cols;
            boolean active = providers[i] == current;
            this.buttonList.add(new FlatButton(500 + i, padX + col * (btnW + 3), contentTop + 12 + row * 20, btnW, 18,
                    providers[i].getDisplayName(), active ? FlatButton.Style.ACCENT : FlatButton.Style.NORMAL));
        }

        int labelW = 54;
        this.settingsModelY = contentTop + 14 + provRows * 20 + 2;
        int customBtnW = 62;
        int modelAreaW = innerW - labelW - customBtnW - 4;
        if (!customModelMode) {
            this.buttonList.add(new FlatButton(519, padX + labelW, settingsModelY, 18, 18, "<", FlatButton.Style.NORMAL));
            int midW = Math.max(40, modelAreaW - 40);
            String modelLbl = current.getModelDisplayLabel(activeModelId);
            this.buttonList.add(new FlatButton(520, padX + labelW + 20, settingsModelY, midW, 18, modelLbl, FlatButton.Style.NORMAL));
            this.buttonList.add(new FlatButton(521, padX + labelW + 20 + midW + 2, settingsModelY, 18, 18, ">", FlatButton.Style.NORMAL));
        } else {
            this.customModelInput = new GuiTextField(fontRendererObj, padX + labelW, settingsModelY + 1, modelAreaW, 16);
            this.customModelInput.setMaxStringLength(160);
            this.customModelInput.setText(activeModelId);
        }
        this.buttonList.add(new FlatButton(522, padX + innerW - customBtnW, settingsModelY, customBtnW, 18,
                customModelMode ? "Presets" : "Custom ID", FlatButton.Style.NORMAL));

        this.settingsCredY = settingsModelY + 21;
        int showBtnW = 44;
        String existingKey = JeaApiKeyStore.getApiKey(current);
        this.apiKeyInput = new GuiTextField(fontRendererObj, padX + labelW, settingsCredY + 1, innerW - labelW - showBtnW - 4, 16);
        this.apiKeyInput.setMaxStringLength(256);
        this.apiKeyInput.setText((revealApiKey || existingKey.isEmpty()) ? existingKey : maskKey(existingKey));
        this.buttonList.add(new FlatButton(525, padX + innerW - showBtnW, settingsCredY, showBtnW, 18,
                revealApiKey ? "Hide" : "Show", FlatButton.Style.NORMAL));

        this.settingsUrlY = settingsCredY + 21;
        if (current == LlmProviderType.CUSTOM_OPENAI || current == LlmProviderType.MCP_AGENT) {
            if (showingUrlWarning) {
                this.buttonList.add(new FlatButton(531, padX, settingsUrlY + 11, innerW, 18,
                        (urlRiskChecked ? "[x] " : "[ ] ") + "I understand untrusted URLs can receive prompts/tokens",
                        urlRiskChecked ? FlatButton.Style.ACTIVE : FlatButton.Style.DANGER));
                this.buttonList.add(new FlatButton(532, padX, settingsUrlY + 31, 98, 18, "Confirm Unlock", FlatButton.Style.DANGER));
                this.buttonList.add(new FlatButton(533, padX + 102, settingsUrlY + 31, 64, 18, "Cancel", FlatButton.Style.NORMAL));
            } else {
                int lockW = 68;
                int botW = current == LlmProviderType.MCP_AGENT ? 88 : 0;
                int urlW = Math.max(50, innerW - labelW - lockW - (botW > 0 ? botW + 4 : 0) - 4);
                this.baseUrlInput = new GuiTextField(fontRendererObj, padX + labelW, settingsUrlY + 1, urlW, 16);
                this.baseUrlInput.setMaxStringLength(256);
                this.baseUrlInput.setText(JeaConfig.resolveBaseUrl(current));
                this.baseUrlInput.setEnabled(endpointUrlUnlocked);
                int lx = padX + labelW + urlW + 4;
                this.buttonList.add(new FlatButton(530, lx, settingsUrlY, lockW, 18,
                        endpointUrlUnlocked ? "Lock URL" : "Unlock URL",
                        endpointUrlUnlocked ? FlatButton.Style.SUCCESS : FlatButton.Style.DANGER));
                if (current == LlmProviderType.MCP_AGENT) {
                    this.buttonList.add(new FlatButton(534, lx + lockW + 4, settingsUrlY, botW, 18,
                            "Copy Bot Prompt", FlatButton.Style.ACCENT));
                }
            }
        }

        this.settingsStepsY = settingsUrlY + 21;
        if (!showingUrlWarning) {
            int stepsBtnW = Math.min(130, Math.max(84, innerW - labelW));
            this.buttonList.add(new FlatButton(544, padX + labelW, settingsStepsY, stepsBtnW, 18,
                    "Max Steps: " + JeaConfig.maxAgentSteps, FlatButton.Style.NORMAL));
            int compressX = padX + labelW + stepsBtnW + 4;
            int compressAvailW = (padX + innerW) - compressX;
            String compressLbl = "Auto-Compress: " + (JeaConfig.autoCompressChat ? I18n.format("jea.ui.on") : I18n.format("jea.ui.off"));
            FlatButton.Style compressStyle = JeaConfig.autoCompressChat ? FlatButton.Style.ACTIVE : FlatButton.Style.NORMAL;
            if (compressAvailW >= 96) {
                this.buttonList.add(new FlatButton(545, compressX, settingsStepsY, Math.min(136, compressAvailW), 18,
                        compressLbl, compressStyle));
            } else if (settingsStepsY + 39 <= contentBottom - 22) {
                this.buttonList.add(new FlatButton(545, padX + labelW, settingsStepsY + 21, Math.min(136, innerW - labelW), 18,
                        compressLbl, compressStyle));
            }
        }

        int bottomY = contentBottom - 20;
        int gap = 3;
        int bw = (innerW - gap * 3) / 4;
        boolean mcpOn = LocalMcpServer.getInstance().isRunning();
        int bx = padX;
        this.buttonList.add(new FlatButton(540, bx, bottomY, bw, 18, mcpOn ? "MCP: ON" : "MCP: OFF",
                mcpOn ? FlatButton.Style.SUCCESS : FlatButton.Style.NORMAL)); bx += bw + gap;
        this.buttonList.add(new FlatButton(541, bx, bottomY, bw, 18, "Copy MCP JSON", FlatButton.Style.NORMAL)); bx += bw + gap;
        this.buttonList.add(new FlatButton(542, bx, bottomY, bw, 18, I18n.format("jea.ui.save"), FlatButton.Style.ACCENT)); bx += bw + gap;
        this.buttonList.add(new FlatButton(543, bx, bottomY, innerW - (bx - padX), 18, I18n.format("jea.ui.test_connection"), FlatButton.Style.NORMAL));
    }

    @SuppressWarnings("unchecked")
    private void initSkillsTab(int padX, int innerW, int contentTop) {
        Path gameDir = mc.mcDataDir.toPath();
        List<SkillManager.SkillEntry> skills = SkillManager.listSkills(gameDir);
        if (selectedSkillIndex >= skills.size()) {
            selectedSkillIndex = Math.max(0, skills.size() - 1);
        }
        SkillManager.SkillEntry cur = (!creatingNewSkill && !skills.isEmpty()) ? skills.get(selectedSkillIndex) : null;

        int cx = padX;
        this.buttonList.add(new FlatButton(650, cx, contentTop, 20, 18, "<", FlatButton.Style.NORMAL)); cx += 22;
        this.buttonList.add(new FlatButton(651, cx, contentTop, 20, 18, ">", FlatButton.Style.NORMAL)); cx += 23;
        this.buttonList.add(new FlatButton(652, cx, contentTop, 42, 18, "+ New", FlatButton.Style.ACCENT)); cx += 45;
        if (cur != null) {
            this.buttonList.add(new FlatButton(653, cx, contentTop, 36, 18, cur.enabled() ? "ON" : "OFF",
                    cur.enabled() ? FlatButton.Style.SUCCESS : FlatButton.Style.NORMAL));
        }

        int rx = padX + innerW;
        rx -= 46; this.buttonList.add(new FlatButton(656, rx, contentTop, 46, 18, "Folder", FlatButton.Style.NORMAL));
        if (cur != null) {
            rx -= 46; this.buttonList.add(new FlatButton(655, rx, contentTop, 44, 18, "Delete", FlatButton.Style.DANGER));
        }
        rx -= 44; this.buttonList.add(new FlatButton(654, rx, contentTop, 42, 18, "Save", FlatButton.Style.ACCENT));

        int nameY = contentTop + 23;
        this.skillNameInput = new GuiTextField(fontRendererObj, padX + 58, nameY, innerW - 58, 16);
        this.skillNameInput.setMaxStringLength(64);
        this.skillNameInput.setText(cur != null ? cur.id() : "new-skill");

        int bodyY = nameY + 21;
        this.skillContentInput = new GuiTextField(fontRendererObj, padX, bodyY, innerW, 16);
        this.skillContentInput.setMaxStringLength(4000);
        String bodyText = cur != null ? cur.content().replace("\r\n", " | ").replace("\n", " | ")
                : SkillManager.defaultTemplate("new-skill").replace("\n", " | ");
        this.skillContentInput.setText(bodyText);
    }

    @SuppressWarnings("unchecked")
    private void initGraphTab(int padX, int innerW, int contentTop) {
        int cx = padX;
        this.buttonList.add(new FlatButton(600, cx, contentTop, 20, 18, "<", FlatButton.Style.NORMAL)); cx += 22;
        this.buttonList.add(new FlatButton(603, cx, contentTop, 20, 18, ">", FlatButton.Style.NORMAL)); cx += 23;
        int wCraft = Math.min(90, Math.max(62, innerW - 210));
        this.buttonList.add(new FlatButton(601, cx, contentTop, wCraft, 18, "From Craft Tree", FlatButton.Style.ACCENT)); cx += wCraft + 3;
        this.buttonList.add(new FlatButton(602, cx, contentTop, 56, 18,
                "HUD: " + (JeaConfig.hudShowGraphWindow ? "ON" : "OFF"),
                JeaConfig.hudShowGraphWindow ? FlatButton.Style.ACTIVE : FlatButton.Style.NORMAL));

        int rx = padX + innerW;
        rx -= 40; this.buttonList.add(new FlatButton(607, rx, contentTop, 40, 18, "Clear", FlatButton.Style.DANGER));
        rx -= 42; this.buttonList.add(new FlatButton(606, rx, contentTop, 40, 18, "Reset", FlatButton.Style.NORMAL));
        rx -= 20; this.buttonList.add(new FlatButton(605, rx, contentTop, 18, 18, "+", FlatButton.Style.NORMAL));
        rx -= 20; this.buttonList.add(new FlatButton(604, rx, contentTop, 18, 18, "-", FlatButton.Style.NORMAL));
    }

    @SuppressWarnings("unchecked")
    private void initTutorialTab(int padX, int innerW, int contentBottom) {
        int btnY = contentBottom - 20;
        int gap = 4;
        int bw = (innerW - gap * 2) / 3;
        this.buttonList.add(new FlatButton(701, padX, btnY, bw, 18, I18n.format("jea.ui.open_settings"), FlatButton.Style.ACCENT));
        this.buttonList.add(new FlatButton(702, padX + bw + gap, btnY, bw, 18, I18n.format("jea.ui.back_to_chat"), FlatButton.Style.NORMAL));
        this.buttonList.add(new FlatButton(703, padX + (bw + gap) * 2, btnY, innerW - (bw + gap) * 2, 18,
                I18n.format("jea.ui.copy_mcp_prompt"), FlatButton.Style.SUCCESS));
    }

    @Override
    protected void actionPerformed(GuiButton btn) {
        int id = btn.id;
        if (id == 10) { mc.displayGuiScreen(returnScreen); return; }
        if (id == 9) { activeTab = 0; lastNonSettingsTab = 0; rebuildLayout(); return; }
        if (id == 11) { activeTab = 1; lastNonSettingsTab = 1; rebuildLayout(); return; }
        if (id == 12) { activeTab = 2; lastNonSettingsTab = 2; rebuildLayout(); return; }
        if (id == 13) { activeTab = (activeTab == 3 ? lastNonSettingsTab : 3); rebuildLayout(); return; }
        if (id == 14) { activeTab = 5; lastNonSettingsTab = 5; rebuildLayout(); return; }
        if (id == 15) { activeTab = (activeTab == 6 ? lastNonSettingsTab : 6); rebuildLayout(); return; }
        if (id == 16) { activeTab = 4; lastNonSettingsTab = 4; rebuildLayout(); return; }

        if (id == 100) { ClientSessionState.getInstance().createNewSession(); activeTab = 0; rebuildLayout(); return; }
        if (id == 101) { JeaConfig.hudEnabled = !JeaConfig.hudEnabled; JeaConfig.saveClient(); rebuildLayout(); return; }
        if (id == 102) { TaskTracker.getInstance().clearTask(); setStatus(I18n.format("jea.ui.task_cleared"), 0xF59E0B); rebuildLayout(); return; }
        if (id == 103) {
            JeaConfig.showThinking = !JeaConfig.showThinking;
            JeaConfig.saveClient();
            setStatus(I18n.format("jea.ui.show_thinking",
                    JeaConfig.showThinking ? I18n.format("jea.ui.on") : I18n.format("jea.ui.off")), 0x60A5FA);
            rebuildLayout();
            return;
        }
        if (id >= 200 && id < 250) {
            List<ClientSessionState.ChatSession> sessions = ClientSessionState.getInstance().getSessions();
            int idx = id - 200;
            if (idx < sessions.size()) {
                ClientSessionState.getInstance().selectSession(sessions.get(idx).id);
                activeTab = 0;
                rebuildLayout();
            }
            return;
        }
        if (id >= 250 && id < 300) {
            List<ClientSessionState.ChatSession> sessions = ClientSessionState.getInstance().getSessions();
            int idx = id - 250;
            if (idx < sessions.size()) {
                ClientSessionState.getInstance().deleteSession(sessions.get(idx).id);
                rebuildLayout();
            }
            return;
        }
        if (id == 800) {
            renamingSessionId = ClientSessionState.getInstance().getActiveSessionId();
            rebuildLayout();
            return;
        }
        if (id == 801) {
            confirmRenameChat();
            return;
        }

        if (id == 301 || id == 302) {
            List<PendingActionManager.PendingAction> list = PendingActionManager.getInstance().listAll();
            if (!list.isEmpty()) {
                PendingActionManager.PendingAction act = list.get(list.size() - 1);
                if (id == 301) approveAction(act);
                else { PendingActionManager.getInstance().reject(act.id()); setStatus("Rejected " + act.id(), 0xF59E0B); }
                rebuildLayout();
            }
            return;
        }
        if (id == 303) { activeTab = 2; rebuildLayout(); return; }
        if (id == 310) { attachLookTarget = !attachLookTarget; rebuildLayout(); return; }
        if (id == 311) { ClientSessionState.getInstance().dismissHudMessage(); return; }
        if (id == 312) {
            JeaConfig.thinkingDepth = JeaConfig.thinkingDepth.next();
            JeaConfig.saveClient();
            setStatus(I18n.format("jea.thinking.label", I18n.format(JeaConfig.thinkingDepth.getLangKey())), 0x60A5FA);
            rebuildLayout();
            return;
        }
        if (id == 313) {
            JeaConfig.actionMode = JeaConfig.actionMode.next();
            JeaConfig.saveClient();
            String tk = JeaConfig.actionMode == ActionExecutionMode.TURBO ? "jea.mode.toast_turbo"
                    : (JeaConfig.actionMode == ActionExecutionMode.AUTO_SAFE ? "jea.mode.toast_auto_safe" : "jea.mode.toast_ask");
            setStatus(I18n.format(tk), JeaConfig.actionMode == ActionExecutionMode.TURBO ? 0xF87171 : 0x60A5FA);
            rebuildLayout();
            return;
        }
        if (id == 314) { sendChatPrompt(); return; }
        if (id == 315) {
            ClientSessionState.getInstance().clearActiveSessionContent();
            scrollOffset = 0;
            setStatus("Chat cleared.", 0xF59E0B);
            rebuildLayout();
            return;
        }
        if (id >= 320 && id < 324) {
            String entry = DEFAULT_STARTERS.get(id - 320);
            int pipe = entry.indexOf('|');
            String prompt = pipe >= 0 ? entry.substring(pipe + 1).trim() : entry.trim();
            TargetInspector.TargetInfo target = attachLookTarget
                    ? TargetInspector.inspectPlayerLook(mc.thePlayer, JeaConfig.inspectReach, true) : null;
            ClientSessionState.getInstance().submitPromptAsync(prompt, target, false);
            rebuildLayout();
            return;
        }

        if (id >= 350 && id <= 355) {
            List<PendingActionManager.PendingAction> list = PendingActionManager.getInstance().listAll();
            if (list.isEmpty()) return;
            if (selectedPendingIndex >= list.size()) selectedPendingIndex = list.size() - 1;
            PendingActionManager.PendingAction sel = list.get(selectedPendingIndex);
            if (id == 350) { selectedPendingIndex = (selectedPendingIndex - 1 + list.size()) % list.size(); rebuildLayout(); }
            else if (id == 351) { selectedPendingIndex = (selectedPendingIndex + 1) % list.size(); rebuildLayout(); }
            else if (id == 352) { setClipboardString(sel.content()); setStatus("Copied " + sel.id() + " to clipboard.", 0x34D399); }
            else if (id == 353) { approveAction(sel); rebuildLayout(); }
            else if (id == 354) { setStatus(ActionExecutor.exportToClientSandbox(sel), 0x34D399); }
            else if (id == 355) { PendingActionManager.getInstance().reject(sel.id()); setStatus("Rejected " + sel.id(), 0xF59E0B); rebuildLayout(); }
            return;
        }

        if (id == 401) { subtractStorage = !subtractStorage; rebuildLayout(); return; }
        if (id == 402) { runCraftCalc(); return; }
        if (id == 403) {
            CraftingTreeResult res = ClientSessionState.getInstance().getLastCraftingResult();
            if (res == null) { runCraftCalc(); res = ClientSessionState.getInstance().getLastCraftingResult(); }
            if (res != null) { GraphModel.GraphStore.getInstance().addGraph(GraphModel.fromCraftingTree(res)); graphZoom = 1.0f; activeTab = 5; rebuildLayout(); }
            return;
        }
        if (id == 404) {
            CraftingTreeResult res = ClientSessionState.getInstance().getLastCraftingResult();
            if (res == null) { runCraftCalc(); res = ClientSessionState.getInstance().getLastCraftingResult(); }
            if (res != null) {
                TaskTracker.TaskDocument doc = TaskTracker.fromCraftingTree(res);
                TaskTracker.getInstance().setActiveTask(doc);
                setStatus("Pinned '" + doc.title() + "' to top-right Task HUD!", 0x34D399);
                rebuildLayout();
            }
            return;
        }

        if (id >= 500 && id < 515) {
            LlmProviderType[] all = LlmProviderType.values();
            int idx = id - 500;
            if (idx < all.length) {
                JeaConfig.activeProvider = all[idx];
                JeaConfig.modelOverride = "";
                customModelMode = false;
                revealApiKey = false;
                endpointUrlUnlocked = false;
                showingUrlWarning = false;
                JeaConfig.saveClient();
                rebuildLayout();
            }
            return;
        }
        if (id == 519) { cycleModel(-1); return; }
        if (id == 520 || id == 521) { cycleModel(1); return; }
        if (id == 522) {
            if (customModelMode && customModelInput != null) {
                JeaConfig.modelOverride = customModelInput.getText().trim();
                JeaConfig.saveClient();
            }
            customModelMode = !customModelMode;
            rebuildLayout();
            return;
        }
        if (id == 525) {
            if (revealApiKey && apiKeyInput != null && !isMasked(apiKeyInput.getText())) {
                JeaApiKeyStore.setApiKey(JeaConfig.activeProvider, apiKeyInput.getText().trim());
            }
            revealApiKey = !revealApiKey;
            rebuildLayout();
            return;
        }
        if (id == 530) {
            if (endpointUrlUnlocked) {
                syncEditableSettingsFields();
                JeaConfig.saveClient();
                endpointUrlUnlocked = false;
            } else {
                showingUrlWarning = true;
                urlRiskChecked = false;
            }
            rebuildLayout();
            return;
        }
        if (id == 531) { urlRiskChecked = !urlRiskChecked; rebuildLayout(); return; }
        if (id == 532) {
            if (!urlRiskChecked) { setStatus("Tick the risk confirmation checkbox first!", 0xF87171); return; }
            endpointUrlUnlocked = true; showingUrlWarning = false; rebuildLayout(); return;
        }
        if (id == 533) { showingUrlWarning = false; rebuildLayout(); return; }
        if (id == 534) {
            setClipboardString(LocalMcpServer.getInstance().buildStarterPromptText());
            setStatus("Copied MCP Bot starter prompt to clipboard!", 0x34D399);
            return;
        }
        if (id == 540) {
            if (LocalMcpServer.getInstance().isRunning()) {
                setStatus(LocalMcpServer.getInstance().stop(), 0xF59E0B);
                JeaConfig.mcpAutoStart = false;
            } else {
                setStatus(ClientSessionState.getInstance().startLocalMcpServer(), 0x34D399);
                JeaConfig.mcpAutoStart = LocalMcpServer.getInstance().isRunning();
            }
            JeaConfig.saveClient();
            rebuildLayout();
            return;
        }
        if (id == 541) {
            setClipboardString(LocalMcpServer.getInstance().buildClientConfigSnippet(JeaConfig.mcpPort, JeaApiKeyStore.getMcpServerAuthToken()));
            setStatus("Copied MCP JSON config to clipboard!", 0x34D399);
            return;
        }
        if (id == 542) { saveSettings(); return; }
        if (id == 543) { testConnectionAsync(); return; }
        if (id == 544) {
            int next = JeaConfig.cycleMaxAgentSteps();
            JeaConfig.saveClient();
            setStatus("Max tool steps set to " + next + " (saved to config).", 0x60A5FA);
            rebuildLayout();
            return;
        }
        if (id == 545) {
            JeaConfig.autoCompressChat = !JeaConfig.autoCompressChat;
            JeaConfig.saveClient();
            setStatus("Auto-Compress Chat: " + (JeaConfig.autoCompressChat ? "ON (80% handover)" : "OFF"), 0x60A5FA);
            rebuildLayout();
            return;
        }

        if (id == 600) { GraphModel.GraphStore.getInstance().stepActive(-1); rebuildLayout(); return; }
        if (id == 603) { GraphModel.GraphStore.getInstance().stepActive(1); rebuildLayout(); return; }
        if (id == 601) {
            CraftingTreeResult res = ClientSessionState.getInstance().getLastCraftingResult();
            if (res == null) setStatus("Calculate a Crafting Tree first (Craft tab or [C]).", 0xF59E0B);
            else { GraphModel.GraphStore.getInstance().addGraph(GraphModel.fromCraftingTree(res)); graphZoom = 1.0f; }
            return;
        }
        if (id == 602) { JeaConfig.hudShowGraphWindow = !JeaConfig.hudShowGraphWindow; JeaConfig.saveClient(); rebuildLayout(); return; }
        if (id == 604) { graphZoom = Math.max(0.4f, graphZoom - 0.15f); return; }
        if (id == 605) { graphZoom = Math.min(1.8f, graphZoom + 0.15f); return; }
        if (id == 606) { graphZoom = 1.0f; return; }
        if (id == 607) { GraphModel.GraphStore.getInstance().clear(); rebuildLayout(); return; }

        if (id >= 650 && id <= 656) {
            handleSkillAction(id);
            return;
        }

        if (id == 701) { activeTab = 3; rebuildLayout(); return; }
        if (id == 702) { activeTab = 0; rebuildLayout(); return; }
        if (id == 703) {
            setClipboardString(LocalMcpServer.getInstance().buildStarterPromptText());
            setStatus("Copied MCP starter prompt to clipboard!", 0x34D399);
        }
    }

    private void handleSkillAction(int id) {
        Path gameDir = mc.mcDataDir.toPath();
        List<SkillManager.SkillEntry> skills = SkillManager.listSkills(gameDir);
        SkillManager.SkillEntry cur = (!creatingNewSkill && !skills.isEmpty() && selectedSkillIndex < skills.size())
                ? skills.get(selectedSkillIndex) : null;
        if (id == 650 && !skills.isEmpty()) {
            creatingNewSkill = false;
            selectedSkillIndex = (selectedSkillIndex - 1 + skills.size()) % skills.size();
            rebuildLayout();
        } else if (id == 651 && !skills.isEmpty()) {
            creatingNewSkill = false;
            selectedSkillIndex = (selectedSkillIndex + 1) % skills.size();
            rebuildLayout();
        } else if (id == 652) {
            creatingNewSkill = true;
            rebuildLayout();
        } else if (id == 653 && cur != null) {
            SkillManager.setSkillEnabled(gameDir, cur.id(), !cur.enabled());
            setStatus("Skill '" + cur.id() + "' " + (!cur.enabled() ? "enabled" : "disabled") + ".", 0x60A5FA);
            rebuildLayout();
        } else if (id == 654) {
            String rawName = skillNameInput != null ? skillNameInput.getText().trim() : "new-skill";
            String body = skillContentInput != null ? skillContentInput.getText().replace(" | ", "\n") : "";
            try {
                SkillManager.saveSkill(gameDir, rawName, body);
                creatingNewSkill = false;
                setStatus("Saved " + SkillManager.sanitizeSkillId(rawName) + "/SKILL.md!", 0x34D399);
                rebuildLayout();
            } catch (Exception e) {
                setStatus("Save failed: " + e.getMessage(), 0xF87171);
            }
        } else if (id == 655 && cur != null) {
            SkillManager.deleteSkill(gameDir, cur.id());
            setStatus("Deleted skill '" + cur.id() + "'.", 0xF59E0B);
            rebuildLayout();
        } else if (id == 656) {
            try {
                Path root = SkillManager.skillsRoot(gameDir);
                Files.createDirectories(root);
                if (Desktop.isDesktopSupported()) Desktop.getDesktop().open(root.toFile());
                setStatus("Skills folder: " + root, 0x60A5FA);
            } catch (Exception e) {
                setStatus("Skills folder: " + SkillManager.skillsRoot(gameDir), 0x60A5FA);
            }
        }
    }

    private void approveAction(PendingActionManager.PendingAction act) {
        PendingActionManager.getInstance().consume(act.id());
        if (mc.isSingleplayer() || mc.getNetHandler() != null) {
            JeaNetwork.sendApproveToServer(act);
            setStatus("Approved & dispatched " + act.id(), 0x34D399);
        } else {
            setStatus(ActionExecutor.exportToClientSandbox(act), 0x34D399);
        }
    }

    private void cycleModel(int delta) {
        List<LlmProviderType.ModelOption> opts = JeaConfig.activeProvider.getPresetModels();
        if (opts.isEmpty()) return;
        String cur = JeaConfig.resolveModel(JeaConfig.activeProvider);
        int idx = 0;
        for (int i = 0; i < opts.size(); i++) if (opts.get(i).id().equals(cur)) { idx = i; break; }
        LlmProviderType.ModelOption next = opts.get((idx + delta + opts.size()) % opts.size());
        JeaConfig.modelOverride = next.id();
        JeaConfig.saveClient();
        setStatus("Model: " + next.label(), 0x34D399);
        rebuildLayout();
    }

    private void saveSettings() {
        if (apiKeyInput != null && !isMasked(apiKeyInput.getText())) {
            JeaApiKeyStore.setApiKey(JeaConfig.activeProvider, apiKeyInput.getText().trim());
        }
        if (customModelMode && customModelInput != null) {
            JeaConfig.modelOverride = customModelInput.getText().trim();
        }
        if (baseUrlInput != null && endpointUrlUnlocked) {
            if (JeaConfig.activeProvider == LlmProviderType.MCP_AGENT) JeaConfig.externalMcpUrl = baseUrlInput.getText().trim();
            else JeaConfig.customBaseUrl = baseUrlInput.getText().trim();
        }
        JeaConfig.saveClient();
        setStatus("Saved! Keys stored privately in <instance>/jeaApi_PRIVITE_DO_NOT_SHARE.", 0x34D399);
    }

    private void testConnectionAsync() {
        saveSettings();
        final LlmModels.LlmConfig cfg = ClientSessionState.getInstance().buildClientLlmConfig();
        if (cfg.providerType().requiresApiKey() && (cfg.apiKey() == null || cfg.apiKey().trim().isEmpty())) {
            setStatus(AgentOrchestrator.modelNotPluggedMessage(), 0xF87171);
            return;
        }
        setStatus("Testing " + cfg.providerType().getDisplayName() + "...", 0xFBBF24);
        CompletableFuture.runAsync(new Runnable() {
            @Override
            public void run() {
                try {
                    LlmClient client = LlmClientFactory.create(cfg.providerType());
                    LlmModels.LlmRequest req = new LlmModels.LlmRequest(cfg,
                            Collections.singletonList(LlmModels.ChatMessage.user("Reply OK")),
                            Collections.<LlmModels.ToolDefinition>emptyList());
                    LlmModels.LlmResponse resp = client.chat(req, null);
                    setStatus("Connected! Reply: " + resp.text().trim(), 0x34D399);
                } catch (Exception e) {
                    setStatus(LlmErrorTranslator.translate(cfg.providerType().getDisplayName(), e), 0xF87171);
                }
            }
        });
    }

    private void confirmRenameChat() {
        String targetId = renamingSessionId;
        String newTitle = renameChatInput != null ? renameChatInput.getText() : "";
        renamingSessionId = null;
        if (targetId != null && ClientSessionState.getInstance().renameSession(targetId, newTitle)) {
            setStatus("Renamed chat.", 0x34D399);
        }
        rebuildLayout();
    }

    private void cancelRenameChat() {
        renamingSessionId = null;
        rebuildLayout();
    }

    private void sendChatPrompt() {
        if (chatInput == null) return;
        String text = chatInput.getText().trim();
        if (text.isEmpty()) return;
        chatInput.setText("");
        ClientSessionState.getInstance().setDraftChatText("");
        TargetInspector.TargetInfo target = attachLookTarget
                ? TargetInspector.inspectPlayerLook(mc.thePlayer, JeaConfig.inspectReach, true) : null;
        ClientSessionState.getInstance().submitPromptAsync(text, target, false);
        rebuildLayout();
    }

    private void runCraftCalc() {
        if (craftItemInput == null) return;
        String id = craftItemInput.getText().trim();
        long qty = 1;
        try { qty = Math.max(1L, Long.parseLong(craftCountInput.getText().trim())); } catch (Exception ignored) {}
        ClientSessionState.getInstance().computeClientCraftingTree(id, qty, subtractStorage);
    }

    private void setStatus(String msg, int color) {
        this.statusBanner = msg == null ? "" : msg;
        this.statusColor = color;
    }

    private static String maskKey(String key) {
        if (key == null || key.length() <= 8) return "********";
        return key.substring(0, 4) + "********" + key.substring(key.length() - 4);
    }

    private static boolean isMasked(String text) {
        return text != null && text.contains("********");
    }

    @Override
    protected void keyTyped(char typedChar, int keyCode) {
        if (keyCode == Keyboard.KEY_ESCAPE) {
            if (renamingSessionId != null) {
                cancelRenameChat();
                return;
            }
            mc.displayGuiScreen(returnScreen);
            return;
        }
        if (keyCode == Keyboard.KEY_RETURN || keyCode == Keyboard.KEY_NUMPADENTER) {
            if (renamingSessionId != null && renameChatInput != null) {
                confirmRenameChat();
                return;
            }
            if (activeTab == 0 && chatInput != null && chatInput.isFocused()) { sendChatPrompt(); return; }
            if (activeTab == 1 && craftItemInput != null) { runCraftCalc(); return; }
        }
        if (System.currentTimeMillis() - openedAtMs < 150L) return;
        if (renameChatInput != null && renameChatInput.isFocused()) {
            renameChatInput.textboxKeyTyped(typedChar, keyCode);
            return;
        }
        if (chatInput != null) chatInput.textboxKeyTyped(typedChar, keyCode);
        if (craftItemInput != null) craftItemInput.textboxKeyTyped(typedChar, keyCode);
        if (craftCountInput != null) craftCountInput.textboxKeyTyped(typedChar, keyCode);
        if (apiKeyInput != null) apiKeyInput.textboxKeyTyped(typedChar, keyCode);
        if (customModelInput != null) customModelInput.textboxKeyTyped(typedChar, keyCode);
        if (baseUrlInput != null && endpointUrlUnlocked) baseUrlInput.textboxKeyTyped(typedChar, keyCode);
        if (skillNameInput != null) skillNameInput.textboxKeyTyped(typedChar, keyCode);
        if (skillContentInput != null) skillContentInput.textboxKeyTyped(typedChar, keyCode);
        saveUnsentDrafts();
    }

    @Override
    protected void mouseClicked(int mouseX, int mouseY, int mouseButton) {
        super.mouseClicked(mouseX, mouseY, mouseButton);
        if (chatInput != null) chatInput.mouseClicked(mouseX, mouseY, mouseButton);
        if (renameChatInput != null) renameChatInput.mouseClicked(mouseX, mouseY, mouseButton);
        if (craftItemInput != null) craftItemInput.mouseClicked(mouseX, mouseY, mouseButton);
        if (craftCountInput != null) craftCountInput.mouseClicked(mouseX, mouseY, mouseButton);
        if (apiKeyInput != null) apiKeyInput.mouseClicked(mouseX, mouseY, mouseButton);
        if (customModelInput != null) customModelInput.mouseClicked(mouseX, mouseY, mouseButton);
        if (baseUrlInput != null) baseUrlInput.mouseClicked(mouseX, mouseY, mouseButton);
        if (skillNameInput != null) skillNameInput.mouseClicked(mouseX, mouseY, mouseButton);
        if (skillContentInput != null) skillContentInput.mouseClicked(mouseX, mouseY, mouseButton);
    }

    @Override
    public void handleMouseInput() {
        super.handleMouseInput();
        int wheel = Mouse.getEventDWheel();
        if (wheel != 0) {
            if (activeTab == 5) {
                graphZoom = Math.max(0.4f, Math.min(1.8f, graphZoom + (wheel > 0 ? 0.1f : -0.1f)));
            } else {
                scrollOffset = Math.max(0, scrollOffset + (wheel > 0 ? 2 : -2));
            }
        }
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        drawDefaultBackground();
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);

        Gui.drawRect(left - 1, top - 1, left + boxW + 1, top + boxH + 1, COL_BORDER);
        Gui.drawRect(left, top, left + boxW, top + boxH, COL_WINDOW);
        Gui.drawRect(left, top, left + sidebarW, top + boxH, COL_SIDEBAR);
        Gui.drawRect(left + sidebarW - 1, top, left + sidebarW, top + boxH, COL_BORDER);
        Gui.drawRect(mainX, top, mainX + mainW, top + topBarH, COL_TOPBAR);
        Gui.drawRect(mainX, top + topBarH - 1, mainX + mainW, top + topBarH, COL_BORDER);

        Gui.drawRect(left + 6, top + 7, left + 28, top + 19, COL_ACCENT);
        fontRendererObj.drawStringWithShadow("JEA", left + 9, top + 9, 0xFFFFFF);
        fontRendererObj.drawStringWithShadow("1.7.10", left + 33, top + 9, COL_TEXT);
        fontRendererObj.drawString(fontRendererObj.trimStringToWidth(I18n.format("jea.ui.saved_chats"), sidebarW - 14),
                left + 7, top + 48, COL_MUTED);

        int padX = mainX + 8, innerW = mainW - 16;
        int contentTop = top + topBarH + 6, contentBottom = top + boxH - 16;
        int contentH = contentBottom - contentTop;

        if (activeTab == 0) renderChat(padX, contentTop, innerW, contentH);
        else if (activeTab == 1) renderCraft(padX, contentTop + craftCanvasOffsetY, innerW, contentH - craftCanvasOffsetY);
        else if (activeTab == 2) renderScripts(padX, contentTop + 24, innerW, contentH - 24);
        else if (activeTab == 3) renderSettings(padX, contentTop, innerW);
        else if (activeTab == 4) renderSkills(padX, contentTop, innerW, contentH);
        else if (activeTab == 5) renderGraph(padX, contentTop + 22, innerW, contentH - 22);
        else if (activeTab == 6) renderTutorial(padX, contentTop, innerW, contentH - 24);

        String asyncNotice = ClientSessionState.getInstance().consumeStatusNotice();
        if (!asyncNotice.isEmpty()) {
            setStatus(asyncNotice, 0xF59E0B);
        }

        int statusMaxW = innerW;
        if (activeTab == 0) {
            ClientSessionState tokState = ClientSessionState.getInstance();
            int usedTok = tokState.getActiveSessionUsedTokens();
            int maxTok = tokState.getActiveSessionMaxTokens();
            String tokLabel = ContextTokenTracker.formatUsageLabel(usedTok, maxTok);
            int tokW = fontRendererObj.getStringWidth(tokLabel);
            int tokColor = ContextTokenTracker.usageColor(usedTok, maxTok);
            int tokX = padX + innerW - tokW;
            fontRendererObj.drawString(tokLabel, tokX, top + boxH - 12, tokColor);

            int barW = 54;
            int barH = 6;
            int barX = tokX - barW - 5;
            int barY = top + boxH - 11;
            if (barX >= padX) {
                Gui.drawRect(barX, barY, barX + barW, barY + barH, COL_BORDER);
                Gui.drawRect(barX + 1, barY + 1, barX + barW - 1, barY + barH - 1, 0xFF0B101A);
                int innerTrackW = barW - 2;
                double ratio = maxTok > 0 ? Math.max(0.0, Math.min(1.0, (double) usedTok / (double) maxTok)) : 0.0;
                int fillW = (int) Math.round(innerTrackW * ratio);
                if (usedTok > 0 && fillW < 1) {
                    fillW = 1;
                }
                if (fillW > innerTrackW) {
                    fillW = innerTrackW;
                }
                if (fillW > 0) {
                    Gui.drawRect(barX + 1, barY + 1, barX + 1 + fillW, barY + barH - 1, 0xFF000000 | (tokColor & 0xFFFFFF));
                }
                if (JeaConfig.autoCompressChat) {
                    int tickX = barX + 1 + (int) Math.round(innerTrackW * ContextTokenTracker.AUTO_COMPRESS_THRESHOLD);
                    Gui.drawRect(tickX, barY + 1, tickX + 1, barY + barH - 1, 0x99F1F5F9);
                }
            }
            statusMaxW = Math.max(0, innerW - tokW - barW - 12);
        }

        if (!statusBanner.isEmpty() && statusMaxW > 12) {
            fontRendererObj.drawString(fontRendererObj.trimStringToWidth(statusBanner, statusMaxW), padX, top + boxH - 12, statusColor);
        }

        if (chatInput != null) chatInput.drawTextBox();
        if (renameChatInput != null) renameChatInput.drawTextBox();
        if (craftItemInput != null) craftItemInput.drawTextBox();
        if (craftCountInput != null) craftCountInput.drawTextBox();
        if (apiKeyInput != null) apiKeyInput.drawTextBox();
        if (customModelInput != null) customModelInput.drawTextBox();
        if (baseUrlInput != null) baseUrlInput.drawTextBox();
        if (skillNameInput != null) skillNameInput.drawTextBox();
        if (skillContentInput != null) skillContentInput.drawTextBox();

        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        super.drawScreen(mouseX, mouseY, partialTicks);
    }

    @SuppressWarnings("unchecked")
    private void renderChat(int x, int y, int w, int h) {
        int histH = Math.max(20, h - 48);
        Gui.drawRect(x, y, x + w, y + histH, 0xFF0E131E);
        ClientSessionState state = ClientSessionState.getInstance();
        List<LlmModels.ChatMessage> hist = state.getChatHistory();
        if (hist.isEmpty() && !state.isBusy()) {
            String g = fontRendererObj.trimStringToWidth(I18n.format("jea.ui.greeting"), w - 12);
            fontRendererObj.drawStringWithShadow(g, x + (w - fontRendererObj.getStringWidth(g)) / 2, y + 14, COL_TEXT);
            String s = fontRendererObj.trimStringToWidth(I18n.format("jea.ui.greeting_sub"), w - 12);
            fontRendererObj.drawString(s, x + (w - fontRendererObj.getStringWidth(s)) / 2, y + 28, COL_MUTED);
            return;
        }
        List<String> lines = new ArrayList<String>();
        for (LlmModels.ChatMessage m : hist) {
            if (m.role() == LlmModels.Role.USER) {
                lines.add("\u00A79\u00A7l[You]");
            } else if (m.role() == LlmModels.Role.SYSTEM) {
                lines.add("\u00A76\u00A7l[Handover]");
            } else {
                lines.add("\u00A7a\u00A7l[JEA]");
            }
            if (m.role() == LlmModels.Role.ASSISTANT && JeaConfig.showThinking && m.hasThinking()) {
                lines.add("\u00A78\u00A7o[Thinking]");
                for (String tLine : RichTextRenderer.formatAndWrap(fontRendererObj, m.thinking(), w - 16)) {
                    lines.add("\u00A77\u00A7o  " + tLine);
                }
                lines.add("\u00A78---");
            }
            lines.addAll(RichTextRenderer.formatAndWrap(fontRendererObj, m.content(), w - 12));
            lines.add("");
        }
        if (state.isBusy()) {
            if (JeaConfig.showThinking && state.getActiveThinking() != null && !state.getActiveThinking().trim().isEmpty()) {
                lines.add("\u00A78\u00A7o[Thinking...]");
                for (String tLine : RichTextRenderer.formatAndWrap(fontRendererObj, state.getActiveThinking(), w - 16)) {
                    lines.add("\u00A77\u00A7o  " + tLine);
                }
            }
            if (state.getActiveStatus() != null && !state.getActiveStatus().isEmpty()) {
                lines.add("\u00A7e" + state.getActiveStatus());
            }
        }
        drawScrollableRichLines(x + 6, y + 4, w - 12, histH - 8, lines);
    }

    @SuppressWarnings("unchecked")
    private void renderCraft(int x, int y, int w, int h) {
        Gui.drawRect(x, y, x + w, y + h, 0xFF0E131E);
        CraftingTreeResult res = ClientSessionState.getInstance().getLastCraftingResult();
        if (res == null) {
            fontRendererObj.drawString(fontRendererObj.trimStringToWidth(I18n.format("jea.ui.craft_empty"), w - 12), x + 6, y + 8, COL_MUTED);
            return;
        }
        List<String> lines = new ArrayList<String>();
        for (String raw : res.toAsciiSummary().split("\\r?\\n")) {
            lines.addAll(fontRendererObj.listFormattedStringToWidth(raw, w - 12));
        }
        drawScrollableLines(x + 6, y + 4, w - 12, h - 8, lines);
    }

    @SuppressWarnings("unchecked")
    private void renderScripts(int x, int y, int w, int h) {
        Gui.drawRect(x, y, x + w, y + h, 0xFF0E131E);
        List<PendingActionManager.PendingAction> list = PendingActionManager.getInstance().listAll();
        if (list.isEmpty()) {
            fontRendererObj.drawString("No pending commands or scripts.", x + 6, y + 8, COL_MUTED);
            return;
        }
        if (selectedPendingIndex >= list.size()) selectedPendingIndex = list.size() - 1;
        PendingActionManager.PendingAction a = list.get(selectedPendingIndex);
        List<String> lines = new ArrayList<String>();
        lines.add("[" + (selectedPendingIndex + 1) + "/" + list.size() + "] ID: " + a.id() + " | " + a.title());
        lines.add("Safety: " + a.safetyReport().formatSummary());
        lines.add("---");
        for (String r : a.content().split("\\r?\\n")) {
            lines.addAll(fontRendererObj.listFormattedStringToWidth(r, w - 12));
        }
        drawScrollableLines(x + 6, y + 4, w - 12, h - 8, lines);
    }

    private void renderSettings(int x, int y, int w) {
        fontRendererObj.drawStringWithShadow(I18n.format("jea.ui.provider_step"), x, y + 1, 0x93C5FD);
        fontRendererObj.drawStringWithShadow("2. Model", x, settingsModelY + 5, 0x93C5FD);
        fontRendererObj.drawStringWithShadow(JeaConfig.activeProvider == LlmProviderType.MCP_AGENT ? "3. Token" : "3. API Key",
                x, settingsCredY + 5, 0x93C5FD);
        if (JeaConfig.activeProvider == LlmProviderType.CUSTOM_OPENAI || JeaConfig.activeProvider == LlmProviderType.MCP_AGENT) {
            fontRendererObj.drawString(showingUrlWarning ? "WARNING: Untrusted URLs can leak data!" : "Base URL",
                    x, settingsUrlY + (showingUrlWarning ? 1 : 5), showingUrlWarning ? 0xF87171 : COL_TEXT);
        } else {
            fontRendererObj.drawString(fontRendererObj.trimStringToWidth("Private file: <instance>/jeaApi_PRIVITE_DO_NOT_SHARE (TLS 1.2/1.3 hardened)", w),
                    x, settingsUrlY + 5, COL_MUTED);
        }
        if (!showingUrlWarning) {
            fontRendererObj.drawStringWithShadow("4. Steps", x, settingsStepsY + 5, 0x93C5FD);
        }
    }

    @SuppressWarnings("unchecked")
    private void renderSkills(int x, int y, int w, int h) {
        fontRendererObj.drawStringWithShadow("Skill ID:", x, y + 27, 0x93C5FD);
        int previewY = y + 66;
        int previewH = Math.max(24, h - 66);
        Gui.drawRect(x, previewY, x + w, previewY + previewH, 0xFF0E131E);
        String body = skillContentInput != null ? skillContentInput.getText().replace(" | ", "\n") : "";
        List<String> lines = new ArrayList<String>();
        lines.add("Preview (use ' | ' for line breaks, or click Folder to edit SKILL.md):");
        for (String raw : body.split("\\r?\\n")) {
            lines.addAll(fontRendererObj.listFormattedStringToWidth(raw, w - 12));
        }
        drawScrollableLines(x + 6, previewY + 4, w - 12, previewH - 8, lines);
    }

    private void renderGraph(int x, int y, int w, int h) {
        Gui.drawRect(x, y, x + w, y + h, 0xFF0E131E);
        GraphModel.GraphDocument doc = GraphModel.GraphStore.getInstance().getActive();
        if (doc == null || doc.nodes().isEmpty()) {
            fontRendererObj.drawString(fontRendererObj.trimStringToWidth(
                    "No graph yet. Calculate a Craft Tree and click 'From Craft Tree'!", w - 12), x + 8, y + 10, COL_MUTED);
            return;
        }
        Map<String, GraphModel.NodeBox> layout = GraphModel.computeLayeredLayout(doc);
        if (layout.isEmpty()) return;

        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE;
        for (GraphModel.NodeBox b : layout.values()) {
            minX = Math.min(minX, b.x()); minY = Math.min(minY, b.y());
            maxX = Math.max(maxX, b.x() + b.width()); maxY = Math.max(maxY, b.y() + b.height());
        }
        float gw = Math.max(1f, (maxX - minX) + 20f);
        float gh = Math.max(1f, (maxY - minY) + 20f);
        float fitScale = Math.min(1.0f, Math.min((w - 12f) / gw, (h - 12f) / gh));
        float scale = fitScale * graphZoom;
        float ox = x + (w - (maxX - minX) * scale) / 2f - minX * scale;
        float oy = y + (h - (maxY - minY) * scale) / 2f - minY * scale;

        GL11.glPushMatrix();
        GL11.glTranslatef(ox, oy, 0f);
        GL11.glScalef(scale, scale, 1f);
        for (GraphModel.GraphEdge e : doc.edges()) {
            GraphModel.NodeBox f = layout.get(e.from()), t = layout.get(e.to());
            if (f == null || t == null) continue;
            int x1 = f.x() + f.width() / 2, y1 = f.y() + f.height();
            int x2 = t.x() + t.width() / 2, y2 = t.y();
            int midY = (y1 + y2) / 2;
            Gui.drawRect(x1 - 1, Math.min(y1, midY), x1 + 1, Math.max(y1, midY), 0xFF64748B);
            Gui.drawRect(Math.min(x1, x2), midY - 1, Math.max(x1, x2), midY + 1, 0xFF64748B);
            Gui.drawRect(x2 - 1, Math.min(midY, y2), x2 + 1, Math.max(midY, y2), 0xFF64748B);
        }
        for (GraphModel.NodeBox b : layout.values()) {
            Gui.drawRect(b.x() - 1, b.y() - 1, b.x() + b.width() + 1, b.y() + b.height() + 1, COL_BORDER);
            Gui.drawRect(b.x(), b.y(), b.x() + b.width(), b.y() + b.height(), COL_SURFACE);
            Gui.drawRect(b.x(), b.y(), b.x() + b.width(), b.y() + 3, b.node().category().getAccentColor());
            fontRendererObj.drawString(fontRendererObj.trimStringToWidth(b.node().label(), b.width() - 6), b.x() + 3, b.y() + 6, COL_TEXT);
            fontRendererObj.drawString(fontRendererObj.trimStringToWidth(b.node().subtitle(), b.width() - 6), b.x() + 3, b.y() + 18, COL_MUTED);
        }
        GL11.glPopMatrix();
    }

    @SuppressWarnings("unchecked")
    private void renderTutorial(int x, int y, int w, int h) {
        Gui.drawRect(x, y, x + w, y + h, 0xFF0E131E);
        String[] keys = {
                "jea.tutorial.title", "",
                "jea.tutorial.s1_title", "jea.tutorial.s1_b1", "jea.tutorial.s1_b2", "jea.tutorial.s1_b3", "jea.tutorial.s1_b4", "",
                "jea.tutorial.s2_title", "jea.tutorial.s2_b1", "jea.tutorial.s2_b2", "jea.tutorial.s2_b3", "",
                "jea.tutorial.s3_title", "jea.tutorial.s3_b1", "jea.tutorial.s3_b2", "jea.tutorial.s3_b3", "jea.tutorial.s3_b4", "",
                "jea.tutorial.s5_title", "jea.tutorial.s5_b1", "jea.tutorial.s5_b2", "jea.tutorial.s5_b3"
        };
        List<String> lines = new ArrayList<String>();
        for (String k : keys) {
            if (k.isEmpty()) lines.add("");
            else lines.addAll(fontRendererObj.listFormattedStringToWidth(I18n.format(k), w - 12));
        }
        drawScrollableLines(x + 6, y + 6, w - 12, h - 12, lines);
    }

    private void drawScrollableRichLines(int x, int y, int w, int h, List<String> lines) {
        int lineH = 11;
        int maxVis = Math.max(1, h / lineH);
        int maxScroll = Math.max(0, lines.size() - maxVis);
        if (scrollOffset > maxScroll) scrollOffset = maxScroll;
        int start = Math.max(0, maxScroll - scrollOffset);
        int dy = y;
        for (int i = start; i < Math.min(lines.size(), start + maxVis); i++) {
            RichTextRenderer.drawRichLine(mc, fontRendererObj, lines.get(i), x, dy, w, COL_TEXT);
            dy += lineH;
        }
    }

    private void drawScrollableLines(int x, int y, int w, int h, List<String> lines) {
        int maxVis = Math.max(1, h / 10);
        int maxScroll = Math.max(0, lines.size() - maxVis);
        if (scrollOffset > maxScroll) scrollOffset = maxScroll;
        int start = Math.max(0, maxScroll - scrollOffset);
        int dy = y;
        for (int i = start; i < Math.min(lines.size(), start + maxVis); i++) {
            fontRendererObj.drawString(lines.get(i), x, dy, COL_TEXT);
            dy += 10;
        }
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }
}
