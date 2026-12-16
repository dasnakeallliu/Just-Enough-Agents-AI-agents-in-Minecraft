package com.justenoughagents.client.gui;

import com.justenoughagents.agent.SkillManager;
import com.justenoughagents.agent.TargetInspector;
import com.justenoughagents.agent.TaskTracker;
import com.justenoughagents.config.JeaApiKeyStore;
import com.justenoughagents.config.JeaClientConfig;
import com.justenoughagents.crafting.CraftingTreeResult;
import com.justenoughagents.graph.GraphModel;
import com.justenoughagents.llm.LlmClientFactory;
import com.justenoughagents.llm.LlmModels;
import com.justenoughagents.llm.LlmProviderType;
import com.justenoughagents.mcp.LocalMcpServer;
import com.justenoughagents.network.ClientSessionState;
import com.justenoughagents.network.JeaNetwork;
import com.justenoughagents.safety.ActionExecutionMode;
import com.justenoughagents.safety.PendingActionManager;
import com.justenoughagents.util.Java8Compat;
import com.mojang.blaze3d.matrix.MatrixStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.AbstractGui;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.util.IReorderingProcessor;
import net.minecraft.util.text.StringTextComponent;
import net.minecraft.util.text.TranslationTextComponent;
import net.minecraftforge.fml.loading.FMLPaths;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class JeaMainScreen extends Screen {
    private static final int TAB_CHAT = 0;
    private static final int TAB_CRAFT = 1;
    private static final int TAB_SCRIPTS = 2;
    private static final int TAB_SETTINGS = 3;
    private static final int TAB_GRAPH = 4;
    private static final int TAB_SKILLS = 5;
    private static final int TAB_HELP = 6;

    private final Screen parentScreen;
    private int activeTab;
    private String initialItemId;
    private long openedAtMs = 0L;

    // Layout bounds
    private int winX, winY, winW, winH;
    private int sideW = 112;
    private int contentX, contentY, contentW, contentH;

    // Chat state
    private TextFieldWidget chatInput;
    private boolean includeLookTarget = true;
    private int chatScroll = 0;

    // Craft state
    private TextFieldWidget craftItemBox;
    private TextFieldWidget craftQtyBox;
    private boolean subtractStorage = true;
    private int craftScroll = 0;

    // Graph state
    private float graphPanX = 0f, graphPanY = 0f, graphZoom = 1.0f;
    private boolean draggingGraph = false;
    private double lastMouseX, lastMouseY;

    // Skills state
    private TextFieldWidget skillNameBox;
    private TextFieldWidget skillBodyBox;
    private String selectedSkillId = "";
    private String skillStatus = "";

    // Settings state
    private LlmProviderType editProvider;
    private int editModelIdx = 0;
    private boolean customModelMode = false;
    private TextFieldWidget customModelBox;
    private TextFieldWidget apiKeyBox;
    private TextFieldWidget baseUrlBox;
    private TextFieldWidget mcpPortBox;
    private boolean urlUnlocked = false;
    private boolean urlRiskConfirmed = false;
    private boolean showUrlUnlockDialog = false;
    private String settingsStatus = "";

    // Model dropdown
    private boolean showModelMenu = false;

    public JeaMainScreen(int initialTab, String initialItemId, Screen parentScreen) {
        super(new TranslationTextComponent("jea.screen.title"));
        this.activeTab = initialTab;
        this.initialItemId = initialItemId == null ? "" : initialItemId;
        this.parentScreen = parentScreen;
        this.editProvider = JeaClientConfig.ACTIVE_PROVIDER.get();
        syncModelIndexFromConfig();
    }

    private void syncModelIndexFromConfig() {
        String current = JeaClientConfig.resolveModel(editProvider);
        List<LlmProviderType.ModelOption> presets = editProvider.getPresetModels();
        editModelIdx = 0;
        customModelMode = false;
        for (int i = 0; i < presets.size(); i++) {
            if (presets.get(i).id().equalsIgnoreCase(current)) {
                editModelIdx = i;
                return;
            }
        }
        if (!Java8Compat.isBlank(current) && !presets.isEmpty()) {
            customModelMode = true;
        }
    }

    private static Path gameDir() {
        return FMLPaths.GAMEDIR.get();
    }

    @Override
    protected void init() {
        this.openedAtMs = System.currentTimeMillis();
        this.buttons.clear();
        this.children.clear();

        this.winW = Math.min(540, Math.max(360, this.width - 24));
        this.winH = Math.min(340, Math.max(230, this.height - 24));
        this.winX = (this.width - this.winW) / 2;
        this.winY = (this.height - this.winH) / 2;

        this.sideW = Math.min(116, Math.max(88, this.winW / 5));
        this.contentX = winX + sideW + 8;
        this.contentY = winY + 30;
        this.contentW = winW - sideW - 16;
        this.contentH = winH - 38;

        buildSidebar();
        buildTopBar();

        if (activeTab == TAB_CHAT) buildChatTab();
        else if (activeTab == TAB_CRAFT) buildCraftTab();
        else if (activeTab == TAB_SCRIPTS) buildScriptsTab();
        else if (activeTab == TAB_GRAPH) buildGraphTab();
        else if (activeTab == TAB_SKILLS) buildSkillsTab();
        else if (activeTab == TAB_SETTINGS) buildSettingsTab();
        else if (activeTab == TAB_HELP) buildHelpTab();
    }

    private void buildSidebar() {
        int sx = winX + 6;
        int sw = sideW - 12;
        this.addButton(new ModernButton(sx, winY + 26, sw, 18,
                new TranslationTextComponent("jea.ui.new_chat"),
                b -> {
                    ClientSessionState.getInstance().createNewSession();
                    activeTab = TAB_CHAT;
                    chatScroll = 0;
                    init();
                }, ModernButton.Style.PRIMARY));

        List<ClientSessionState.ChatSession> sessions = ClientSessionState.getInstance().getSessions();
        String activeId = ClientSessionState.getInstance().getActiveSessionId();
        int maxVisible = Math.max(1, (winH - 134) / 20);
        int sy = winY + 58;
        for (int i = 0; i < Math.min(sessions.size(), maxVisible); i++) {
            final ClientSessionState.ChatSession s = sessions.get(i);
            boolean isSel = s.id.equals(activeId);
            this.addButton(new ModernButton(sx, sy, sw - 16, 18,
                    new StringTextComponent(s.title),
                    b -> {
                        ClientSessionState.getInstance().selectSession(s.id);
                        activeTab = TAB_CHAT;
                        chatScroll = 0;
                        init();
                    }, isSel ? ModernButton.Style.PRIMARY : ModernButton.Style.GHOST));
            this.addButton(new ModernButton(sx + sw - 14, sy, 14, 18,
                    new StringTextComponent("x"),
                    b -> {
                        ClientSessionState.getInstance().deleteSession(s.id);
                        init();
                    }, ModernButton.Style.GHOST));
            sy += 20;
        }

        int bottomY = winY + winH - 22;
        boolean hudOn = JeaClientConfig.HUD_ENABLED.get();
        String onOff = new TranslationTextComponent(hudOn ? "jea.ui.on" : "jea.ui.off").getString();
        this.addButton(new ModernButton(sx, bottomY, sw, 16,
                new TranslationTextComponent("jea.ui.sight_hud", onOff),
                b -> {
                    JeaClientConfig.HUD_ENABLED.set(!JeaClientConfig.HUD_ENABLED.get());
                    JeaClientConfig.SPEC.save();
                    init();
                }, ModernButton.Style.SECONDARY));

        if (TaskTracker.getInstance().getActiveTask() != null) {
            this.addButton(new ModernButton(sx, bottomY - 20, sw, 16,
                    new TranslationTextComponent("jea.ui.clear_task"),
                    b -> {
                        TaskTracker.getInstance().clearTask();
                        init();
                    }, ModernButton.Style.DANGER));
        }
    }

    private void buildTopBar() {
        int ty = winY + 6;
        int tx = contentX;

        LlmProviderType activeProv = JeaClientConfig.ACTIVE_PROVIDER.get();
        String activeModel = JeaClientConfig.resolveModel(activeProv);
        String pillLabel = activeProv.getDisplayName() + " \u00B7 " + activeModel + " v";

        int rightButtonsW = 248;
        int pillW = Math.max(80, contentW - rightButtonsW - 6);
        this.addButton(new ModernButton(tx, ty, pillW, 18,
                new StringTextComponent(pillLabel),
                b -> {
                    showModelMenu = !showModelMenu;
                    init();
                }, ModernButton.Style.SECONDARY));

        int bx = tx + pillW + 6;
        this.addButton(new ModernButton(bx, ty, 34, 18, new TranslationTextComponent("jea.tab.chat"),
                b -> switchTab(TAB_CHAT), ModernButton.Style.SECONDARY).setSelected(activeTab == TAB_CHAT));
        bx += 36;
        this.addButton(new ModernButton(bx, ty, 36, 18, new TranslationTextComponent("jea.tab.craft"),
                b -> switchTab(TAB_CRAFT), ModernButton.Style.SECONDARY).setSelected(activeTab == TAB_CRAFT));
        bx += 38;
        this.addButton(new ModernButton(bx, ty, 38, 18, new TranslationTextComponent("jea.tab.graph"),
                b -> switchTab(TAB_GRAPH), ModernButton.Style.SECONDARY).setSelected(activeTab == TAB_GRAPH));
        bx += 40;
        this.addButton(new ModernButton(bx, ty, 42, 18, new TranslationTextComponent("jea.tab.scripts"),
                b -> switchTab(TAB_SCRIPTS), ModernButton.Style.SECONDARY).setSelected(activeTab == TAB_SCRIPTS));
        bx += 44;
        this.addButton(new ModernButton(bx, ty, 36, 18, new TranslationTextComponent("jea.tab.skills"),
                b -> switchTab(TAB_SKILLS), ModernButton.Style.SECONDARY).setSelected(activeTab == TAB_SKILLS));
        bx += 38;
        this.addButton(new ModernButton(bx, ty, 16, 18, new StringTextComponent("?"),
                b -> switchTab(TAB_HELP), ModernButton.Style.SECONDARY).setSelected(activeTab == TAB_HELP));
        bx += 18;
        this.addButton(new ModernButton(bx, ty, 16, 18, new StringTextComponent("\u2699"),
                b -> switchTab(TAB_SETTINGS), ModernButton.Style.SECONDARY).setSelected(activeTab == TAB_SETTINGS));
        bx += 18;
        this.addButton(new ModernButton(bx, ty, 16, 18, new StringTextComponent("X"),
                b -> closeScreen(), ModernButton.Style.GHOST));

        if (showModelMenu) {
            int my = ty + 20;
            int mw = Math.min(220, contentW);
            LlmProviderType[] providers = LlmProviderType.values();
            for (int i = 0; i < providers.length; i++) {
                final LlmProviderType p = providers[i];
                this.addButton(new ModernButton(tx, my + i * 18, mw, 17,
                        new StringTextComponent(p.getDisplayName() + " (" + p.getDefaultModel() + ")"),
                        b -> {
                            JeaClientConfig.ACTIVE_PROVIDER.set(p);
                            JeaClientConfig.MODEL_OVERRIDE.set("");
                            JeaClientConfig.SPEC.save();
                            editProvider = p;
                            syncModelIndexFromConfig();
                            showModelMenu = false;
                            init();
                        }, p == activeProv ? ModernButton.Style.PRIMARY : ModernButton.Style.SECONDARY));
            }
        }
    }

    private void switchTab(int tab) {
        this.activeTab = tab;
        this.showModelMenu = false;
        this.showUrlUnlockDialog = false;
        init();
    }

    private void buildChatTab() {
        int composerH = 44;
        int cy = contentY + contentH - composerH;

        String prev = chatInput != null ? chatInput.getValue() : "";
        chatInput = new TextFieldWidget(this.font, contentX + 4, cy + 4, contentW - 8, 16, new StringTextComponent("Chat"));
        chatInput.setMaxLength(1024);
        chatInput.setValue(prev);
        chatInput.setFocus(true);
        this.children.add(chatInput);
        this.setInitialFocus(chatInput);

        int rowY = cy + 24;
        this.addButton(new ModernButton(contentX + 4, rowY, 72, 16,
                new StringTextComponent("Target:" + (includeLookTarget ? "ON" : "OFF")),
                b -> { includeLookTarget = !includeLookTarget; init(); }, ModernButton.Style.SECONDARY));

        LlmModels.ThinkingDepth td = JeaClientConfig.THINKING_DEPTH.get();
        this.addButton(new ModernButton(contentX + 80, rowY, 74, 16,
                new TranslationTextComponent("jea.thinking.label", new TranslationTextComponent(td.getLangKey()).getString()),
                b -> {
                    JeaClientConfig.THINKING_DEPTH.set(td.next());
                    JeaClientConfig.SPEC.save();
                    init();
                }, ModernButton.Style.SECONDARY));

        ActionExecutionMode mode = JeaClientConfig.getActionExecutionMode();
        this.addButton(new ModernButton(contentX + 158, rowY, 74, 16,
                new TranslationTextComponent("jea.mode.label", new TranslationTextComponent(mode.getLangKey()).getString()),
                b -> {
                    JeaClientConfig.ACTION_MODE.set(mode.next());
                    JeaClientConfig.SPEC.save();
                    init();
                }, mode == ActionExecutionMode.TURBO ? ModernButton.Style.DANGER
                : (mode == ActionExecutionMode.AUTO_SAFE ? ModernButton.Style.SUCCESS : ModernButton.Style.SECONDARY)));

        this.addButton(new ModernButton(contentX + contentW - 108, rowY, 54, 16,
                new TranslationTextComponent("jea.ui.clear_hud"),
                b -> ClientSessionState.getInstance().dismissHudMessage(), ModernButton.Style.GHOST));

        this.addButton(new ModernButton(contentX + contentW - 50, rowY, 46, 16,
                new TranslationTextComponent("jea.ui.send"),
                b -> sendChat(), ModernButton.Style.PRIMARY));
    }

    private void sendChat() {
        if (chatInput == null) return;
        String text = chatInput.getValue().trim();
        if (Java8Compat.isBlank(text)) return;
        chatInput.setValue("");
        TargetInspector.TargetInfo target = null;
        if (includeLookTarget && Minecraft.getInstance().player != null) {
            target = TargetInspector.inspectPlayerLook(Minecraft.getInstance().player, JeaClientConfig.INSPECT_REACH.get());
        }
        ClientSessionState.getInstance().submitPromptAsync(text, target, JeaClientConfig.HUD_ENABLED.get());
        chatScroll = 0;
    }

    private void buildCraftTab() {
        String prevItem = craftItemBox != null ? craftItemBox.getValue()
                : (!Java8Compat.isBlank(initialItemId) ? initialItemId : "minecraft:piston");
        String prevQty = craftQtyBox != null ? craftQtyBox.getValue() : "1";

        int boxW = Math.max(90, contentW - 238);
        craftItemBox = new TextFieldWidget(this.font, contentX, contentY, boxW, 18, new StringTextComponent("Item"));
        craftItemBox.setMaxLength(128);
        craftItemBox.setValue(prevItem);
        this.children.add(craftItemBox);

        craftQtyBox = new TextFieldWidget(this.font, contentX + boxW + 4, contentY, 30, 18, new StringTextComponent("Qty"));
        craftQtyBox.setMaxLength(6);
        craftQtyBox.setValue(prevQty);
        this.children.add(craftQtyBox);

        int bx = contentX + boxW + 38;
        this.addButton(new ModernButton(bx, contentY, 52, 18,
                new StringTextComponent("Stock:" + (subtractStorage ? "ON" : "OFF")),
                b -> { subtractStorage = !subtractStorage; init(); }, ModernButton.Style.SECONDARY));
        bx += 54;
        this.addButton(new ModernButton(bx, contentY, 48, 18,
                new TranslationTextComponent("jea.ui.calculate"),
                b -> runCraftCalculation(), ModernButton.Style.PRIMARY));
        bx += 50;
        this.addButton(new ModernButton(bx, contentY, 46, 18,
                new TranslationTextComponent("jea.ui.set_task"),
                b -> setCraftAsTask(), ModernButton.Style.SUCCESS));
        bx += 48;
        this.addButton(new ModernButton(bx, contentY, 46, 18,
                new TranslationTextComponent("jea.ui.view_graph"),
                b -> {
                    CraftingTreeResult res = ClientSessionState.getInstance().getLastCraftingResult();
                    if (res == null) {
                        runCraftCalculation();
                        res = ClientSessionState.getInstance().getLastCraftingResult();
                    }
                    if (res != null) {
                        GraphModel.GraphStore.getInstance().addGraph(GraphModel.fromCraftingTree(res));
                        switchTab(TAB_GRAPH);
                    }
                }, ModernButton.Style.SECONDARY));
    }

    private void runCraftCalculation() {
        if (craftItemBox == null) return;
        String id = craftItemBox.getValue().trim();
        long qty = 1L;
        try { qty = Math.max(1L, Long.parseLong(craftQtyBox.getValue().trim())); } catch (Exception ignored) {}
        ClientSessionState.getInstance().computeClientCraftingTree(id, qty, subtractStorage);
        craftScroll = 0;
    }

    private void setCraftAsTask() {
        CraftingTreeResult res = ClientSessionState.getInstance().getLastCraftingResult();
        if (res == null) {
            runCraftCalculation();
            res = ClientSessionState.getInstance().getLastCraftingResult();
        }
        if (res != null) {
            TaskTracker.getInstance().setActiveTask(TaskTracker.fromCraftingTree(res));
            init();
        }
    }

    private void buildGraphTab() {
        this.addButton(new ModernButton(contentX, contentY, 64, 16,
                new StringTextComponent("Reset View"),
                b -> { graphPanX = 0f; graphPanY = 0f; graphZoom = 1.0f; }, ModernButton.Style.SECONDARY));
        this.addButton(new ModernButton(contentX + 68, contentY, 48, 16,
                new StringTextComponent("Clear"),
                b -> GraphModel.GraphStore.getInstance().removeActive(), ModernButton.Style.DANGER));
    }

    private void buildScriptsTab() {
        List<PendingActionManager.PendingAction> list = PendingActionManager.getInstance().listAll();
        int ry = contentY + 18;
        int maxRows = Math.max(1, (contentH - 22) / 34);
        for (int i = 0; i < Math.min(list.size(), maxRows); i++) {
            final PendingActionManager.PendingAction act = list.get(i);
            this.addButton(new ModernButton(contentX + contentW - 108, ry + 6, 50, 18,
                    new StringTextComponent("Approve"),
                    b -> {
                        JeaNetwork.sendToServer(new JeaNetwork.ApproveActionPacket(
                                act.id(), act.type().name(), act.title(), act.targetPathOrComputerId(), act.content()));
                        PendingActionManager.getInstance().consume(act.id());
                        init();
                    }, ModernButton.Style.SUCCESS));
            this.addButton(new ModernButton(contentX + contentW - 54, ry + 6, 50, 18,
                    new StringTextComponent("Reject"),
                    b -> {
                        PendingActionManager.getInstance().reject(act.id());
                        init();
                    }, ModernButton.Style.DANGER));
            ry += 34;
        }
    }

    private void buildSkillsTab() {
        List<SkillManager.SkillEntry> skills = SkillManager.listSkills(gameDir());
        int listW = 104;
        int sy = contentY + 20;
        this.addButton(new ModernButton(contentX, contentY, listW, 16,
                new StringTextComponent("+ New Skill"),
                b -> {
                    selectedSkillId = "new-skill";
                    if (skillNameBox != null) skillNameBox.setValue(selectedSkillId);
                    if (skillBodyBox != null) skillBodyBox.setValue(SkillManager.defaultTemplate(selectedSkillId));
                }, ModernButton.Style.PRIMARY));

        for (int i = 0; i < Math.min(skills.size(), 9); i++) {
            final SkillManager.SkillEntry sf = skills.get(i);
            this.addButton(new ModernButton(contentX, sy, listW, 16,
                    new StringTextComponent(sf.id()),
                    b -> {
                        selectedSkillId = sf.id();
                        skillNameBox.setValue(sf.id());
                        skillBodyBox.setValue(sf.content());
                        skillStatus = "Loaded " + sf.id();
                    }, sf.id().equals(selectedSkillId) ? ModernButton.Style.PRIMARY : ModernButton.Style.SECONDARY));
            sy += 18;
        }

        int ex = contentX + listW + 8;
        int ew = contentW - listW - 8;
        String prevName = skillNameBox != null ? skillNameBox.getValue() : (Java8Compat.isBlank(selectedSkillId) ? "my-skill" : selectedSkillId);
        String prevBody = skillBodyBox != null ? skillBodyBox.getValue() : "";

        skillNameBox = new TextFieldWidget(this.font, ex, contentY, ew - 96, 16, new StringTextComponent("Skill Name"));
        skillNameBox.setMaxLength(64);
        skillNameBox.setValue(prevName);
        this.children.add(skillNameBox);

        this.addButton(new ModernButton(ex + ew - 92, contentY, 44, 16,
                new StringTextComponent("Save"),
                b -> {
                    try {
                        SkillManager.saveSkill(gameDir(), skillNameBox.getValue(), skillBodyBox.getValue());
                        selectedSkillId = SkillManager.sanitizeSkillId(skillNameBox.getValue());
                        skillStatus = "Saved " + selectedSkillId;
                    } catch (Exception ex2) {
                        skillStatus = "Save failed: " + ex2.getMessage();
                    }
                    init();
                }, ModernButton.Style.SUCCESS));

        this.addButton(new ModernButton(ex + ew - 44, contentY, 44, 16,
                new StringTextComponent("Delete"),
                b -> {
                    SkillManager.deleteSkill(gameDir(), skillNameBox.getValue());
                    selectedSkillId = "";
                    skillStatus = "Deleted skill.";
                    init();
                }, ModernButton.Style.DANGER));

        skillBodyBox = new TextFieldWidget(this.font, ex, contentY + 22, ew, 18, new StringTextComponent("Skill Body"));
        skillBodyBox.setMaxLength(4096);
        skillBodyBox.setValue(prevBody);
        this.children.add(skillBodyBox);
    }

    private void buildSettingsTab() {
        int y = contentY + 12;
        LlmProviderType[] providers = LlmProviderType.values();
        int cols = 4;
        int btnW = (contentW - (cols - 1) * 4) / cols;
        for (int i = 0; i < providers.length; i++) {
            final LlmProviderType p = providers[i];
            int r = i / cols;
            int c = i % cols;
            this.addButton(new ModernButton(contentX + c * (btnW + 4), y + r * 20, btnW, 18,
                    new StringTextComponent(p.getDisplayName()),
                    b -> {
                        editProvider = p;
                        syncModelIndexFromConfig();
                        init();
                    }, p == editProvider ? ModernButton.Style.PRIMARY : ModernButton.Style.SECONDARY));
        }
        y += 46;

        // Model selector row
        List<LlmProviderType.ModelOption> presets = editProvider.getPresetModels();
        if (!presets.isEmpty() && !customModelMode) {
            if (editModelIdx >= presets.size()) editModelIdx = 0;
            this.addButton(new ModernButton(contentX + 46, y, 16, 18, new StringTextComponent("<"),
                    b -> { editModelIdx = (editModelIdx - 1 + presets.size()) % presets.size(); init(); }, ModernButton.Style.SECONDARY));
            int midW = Math.max(80, contentW - 134);
            this.addButton(new ModernButton(contentX + 64, y, midW, 18,
                    new StringTextComponent(presets.get(editModelIdx).label()),
                    b -> { editModelIdx = (editModelIdx + 1) % presets.size(); init(); }, ModernButton.Style.SECONDARY));
            this.addButton(new ModernButton(contentX + 66 + midW, y, 16, 18, new StringTextComponent(">"),
                    b -> { editModelIdx = (editModelIdx + 1) % presets.size(); init(); }, ModernButton.Style.SECONDARY));
            this.addButton(new ModernButton(contentX + 84 + midW, y, 48, 18, new StringTextComponent("Custom"),
                    b -> { customModelMode = true; init(); }, ModernButton.Style.GHOST));
        } else {
            customModelBox = new TextFieldWidget(this.font, contentX + 46, y, contentW - 100, 18, new StringTextComponent("Model"));
            customModelBox.setMaxLength(128);
            customModelBox.setValue(JeaClientConfig.resolveModel(editProvider));
            this.children.add(customModelBox);
            if (!presets.isEmpty()) {
                this.addButton(new ModernButton(contentX + contentW - 50, y, 50, 18, new StringTextComponent("Presets"),
                        b -> { customModelMode = false; init(); }, ModernButton.Style.GHOST));
            }
        }
        y += 24;

        // API Key row (stored in jeaApi_PRIVITE_DO_NOT_SHARE)
        if (editProvider != LlmProviderType.MCP_AGENT) {
            apiKeyBox = new TextFieldWidget(this.font, contentX + 54, y, contentW - 54, 18, new StringTextComponent("API Key"));
            apiKeyBox.setMaxLength(256);
            apiKeyBox.setValue(JeaClientConfig.resolveApiKey(editProvider));
            this.children.add(apiKeyBox);
            y += 24;
        }

        // Base URL row with Security Lock
        if (editProvider == LlmProviderType.CUSTOM_OPENAI || editProvider == LlmProviderType.OPENAI || editProvider == LlmProviderType.MCP_AGENT) {
            baseUrlBox = new TextFieldWidget(this.font, contentX + 54, y, contentW - 116, 18, new StringTextComponent("URL"));
            baseUrlBox.setMaxLength(256);
            baseUrlBox.setValue(JeaClientConfig.resolveBaseUrl(editProvider));
            baseUrlBox.setEditable(urlUnlocked);
            this.children.add(baseUrlBox);
            this.addButton(new ModernButton(contentX + contentW - 58, y, 58, 18,
                    new StringTextComponent(urlUnlocked ? "Lock URL" : "Unlock"),
                    b -> {
                        if (urlUnlocked) {
                            urlUnlocked = false;
                            urlRiskConfirmed = false;
                            showUrlUnlockDialog = false;
                        } else {
                            showUrlUnlockDialog = !showUrlUnlockDialog;
                        }
                        init();
                    }, urlUnlocked ? ModernButton.Style.SUCCESS : ModernButton.Style.DANGER));
            y += 24;

            if (showUrlUnlockDialog && !urlUnlocked) {
                this.addButton(new ModernButton(contentX, y, contentW - 76, 18,
                        new StringTextComponent((urlRiskConfirmed ? "[X] " : "[ ] ") + "I understand changing URL may leak API keys"),
                        b -> { urlRiskConfirmed = !urlRiskConfirmed; init(); }, ModernButton.Style.SECONDARY));
                this.addButton(new ModernButton(contentX + contentW - 72, y, 72, 18,
                        new StringTextComponent("Confirm"),
                        b -> {
                            if (urlRiskConfirmed) {
                                urlUnlocked = true;
                                showUrlUnlockDialog = false;
                                init();
                            }
                        }, urlRiskConfirmed ? ModernButton.Style.DANGER : ModernButton.Style.GHOST));
                y += 22;
            }
        }

        // Local MCP Server controls
        if (editProvider == LlmProviderType.MCP_AGENT) {
            mcpPortBox = new TextFieldWidget(this.font, contentX + 54, y, 58, 18, new StringTextComponent("Port"));
            mcpPortBox.setMaxLength(6);
            mcpPortBox.setValue(String.valueOf(JeaClientConfig.MCP_PORT.get()));
            this.children.add(mcpPortBox);

            boolean running = LocalMcpServer.getInstance().isRunning();
            this.addButton(new ModernButton(contentX + 118, y, 74, 18,
                    new StringTextComponent(running ? "Stop MCP" : "Start MCP"),
                    b -> {
                        if (LocalMcpServer.getInstance().isRunning()) {
                            LocalMcpServer.getInstance().stop();
                            JeaClientConfig.MCP_AUTO_START.set(false);
                            JeaClientConfig.SPEC.save();
                            settingsStatus = "Local MCP stopped.";
                        } else {
                            try {
                                int port = Integer.parseInt(mcpPortBox.getValue().trim());
                                JeaClientConfig.MCP_PORT.set(Math.max(1024, Math.min(65535, port)));
                            } catch (Exception ignored) {}
                            JeaClientConfig.MCP_AUTO_START.set(true);
                            JeaClientConfig.SPEC.save();
                            settingsStatus = ClientSessionState.getInstance().startLocalMcpServer();
                        }
                        init();
                    }, running ? ModernButton.Style.DANGER : ModernButton.Style.SUCCESS));

            this.addButton(new ModernButton(contentX + 196, y, 108, 18,
                    new StringTextComponent("Copy MCP Config"),
                    b -> {
                        String url = "http://127.0.0.1:" + JeaClientConfig.MCP_PORT.get() + "/mcp";
                        String tok = JeaApiKeyStore.getMcpServerAuthToken();
                        String snippet = "{\"url\":\"" + url + "\",\"headers\":{\"Authorization\":\"Bearer " + tok + "\"}}";
                        Minecraft.getInstance().keyboardHandler.setClipboard(snippet);
                        settingsStatus = "Copied MCP JSON config to clipboard!";
                    }, ModernButton.Style.SECONDARY));
            y += 24;
        }

        // Bottom save / test row
        int bottomY = contentY + contentH - 22;
        this.addButton(new ModernButton(contentX, bottomY, 82, 18,
                new TranslationTextComponent("jea.ui.save"),
                b -> saveSettings(), ModernButton.Style.PRIMARY));
        this.addButton(new ModernButton(contentX + 86, bottomY, 94, 18,
                new TranslationTextComponent("jea.ui.test_connection"),
                b -> testConnection(), ModernButton.Style.SECONDARY));
    }

    private void saveSettings() {
        JeaClientConfig.ACTIVE_PROVIDER.set(editProvider);
        String chosenModel;
        List<LlmProviderType.ModelOption> presets = editProvider.getPresetModels();
        if (!presets.isEmpty() && !customModelMode) {
            chosenModel = presets.get(Math.min(editModelIdx, presets.size() - 1)).id();
        } else {
            chosenModel = customModelBox != null ? customModelBox.getValue().trim() : editProvider.getDefaultModel();
        }
        JeaClientConfig.MODEL_OVERRIDE.set(chosenModel);
        if (apiKeyBox != null) {
            JeaClientConfig.setApiKey(editProvider, apiKeyBox.getValue().trim());
        }
        if (baseUrlBox != null && urlUnlocked) {
            String url = baseUrlBox.getValue().trim();
            if (editProvider == LlmProviderType.MCP_AGENT) {
                JeaClientConfig.EXTERNAL_MCP_URL.set(url);
            } else {
                JeaClientConfig.CUSTOM_BASE_URL.set(url);
            }
        }
        JeaClientConfig.SPEC.save();
        settingsStatus = "Saved! Keys stored safely in jeaApi_PRIVITE_DO_NOT_SHARE.";
    }

    private void testConnection() {
        saveSettings();
        settingsStatus = "Testing connection...";
        final LlmModels.LlmConfig cfg = ClientSessionState.getInstance().buildClientLlmConfig();
        java.util.concurrent.CompletableFuture.runAsync(() -> {
            try {
                LlmModels.LlmResponse resp = LlmClientFactory.create(cfg.providerType()).chat(
                        new LlmModels.LlmRequest(cfg, java.util.Collections.singletonList(LlmModels.ChatMessage.user("Reply with OK.")), java.util.Collections.<LlmModels.ToolDefinition>emptyList()),
                        null);
                settingsStatus = "Connected! (" + (resp.text() == null ? "OK" : resp.text().trim()) + ")";
            } catch (Exception err) {
                settingsStatus = "Failed: " + err.getMessage();
            }
        });
    }

    private void buildHelpTab() {
        this.addButton(new ModernButton(contentX, contentY + contentH - 20, 100, 18,
                new TranslationTextComponent("jea.ui.open_settings"),
                b -> switchTab(TAB_SETTINGS), ModernButton.Style.PRIMARY));
    }

    private void closeScreen() {
        Minecraft.getInstance().setScreen(parentScreen);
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
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            closeScreen();
            return true;
        }
        if (activeTab == TAB_CHAT && (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER)) {
            if (chatInput != null && chatInput.isFocused()) {
                sendChat();
                return true;
            }
        }
        if (activeTab == TAB_CRAFT && (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER)) {
            runCraftCalculation();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (activeTab == TAB_CHAT) {
            chatScroll = Math.max(0, chatScroll + (int) (delta * 16));
            return true;
        }
        if (activeTab == TAB_CRAFT) {
            craftScroll = Math.max(0, craftScroll - (int) (delta * 14));
            return true;
        }
        if (activeTab == TAB_GRAPH) {
            graphZoom = Math.max(0.4f, Math.min(2.5f, graphZoom + (float) delta * 0.1f));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (activeTab == TAB_GRAPH && button == 0
                && mouseX >= contentX && mouseX <= contentX + contentW
                && mouseY >= contentY + 20 && mouseY <= contentY + contentH) {
            draggingGraph = true;
            lastMouseX = mouseX;
            lastMouseY = mouseY;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        draggingGraph = false;
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (draggingGraph && activeTab == TAB_GRAPH) {
            graphPanX += (float) (mouseX - lastMouseX);
            graphPanY += (float) (mouseY - lastMouseY);
            lastMouseX = mouseX;
            lastMouseY = mouseY;
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public void render(MatrixStack ms, int mouseX, int mouseY, float partialTicks) {
        this.renderBackground(ms);

        // Main window container
        AbstractGui.fill(ms, winX, winY, winX + winW, winY + winH, 0xF20D111A);
        AbstractGui.fill(ms, winX, winY, winX + sideW, winY + winH, 0xFF101522);
        AbstractGui.fill(ms, winX, winY, winX + winW, winY + 2, 0xFF4D6BFE);
        AbstractGui.fill(ms, winX + sideW, winY, winX + sideW + 1, winY + winH, 0xFF232C42);
        AbstractGui.fill(ms, winX, winY + winH - 1, winX + winW, winY + winH, 0xFF232C42);
        AbstractGui.fill(ms, winX, winY, winX + 1, winY + winH, 0xFF232C42);
        AbstractGui.fill(ms, winX + winW - 1, winY, winX + winW, winY + winH, 0xFF232C42);

        // Brand badge
        AbstractGui.fill(ms, winX + 6, winY + 7, winX + 26, winY + 19, 0xFF4D6BFE);
        this.font.draw(ms, "JEA", winX + 8, winY + 9, 0xFFFFFFFF);
        this.font.draw(ms, "Agents", winX + 30, winY + 9, 0xFFE6ECF7);
        this.font.draw(ms, new TranslationTextComponent("jea.ui.saved_chats").getString(), winX + 6, winY + 48, 0xFF7B8BA8);

        if (activeTab == TAB_CHAT) renderChatBody(ms, mouseX, mouseY, partialTicks);
        else if (activeTab == TAB_CRAFT) renderCraftBody(ms, mouseX, mouseY, partialTicks);
        else if (activeTab == TAB_GRAPH) renderGraphBody(ms);
        else if (activeTab == TAB_SCRIPTS) renderScriptsBody(ms);
        else if (activeTab == TAB_SKILLS) renderSkillsBody(ms, mouseX, mouseY, partialTicks);
        else if (activeTab == TAB_SETTINGS) renderSettingsBody(ms, mouseX, mouseY, partialTicks);
        else if (activeTab == TAB_HELP) renderHelpBody(ms);

        super.render(ms, mouseX, mouseY, partialTicks);
    }

    private void renderChatBody(MatrixStack ms, int mouseX, int mouseY, float partialTicks) {
        int composerH = 44;
        int areaH = contentH - composerH - 4;
        AbstractGui.fill(ms, contentX, contentY, contentX + contentW, contentY + areaH, 0xFF0B0F17);

        List<LlmModels.ChatMessage> history = ClientSessionState.getInstance().getChatHistory();
        List<String> flatLines = new ArrayList<String>();
        List<Integer> lineColors = new ArrayList<Integer>();

        for (LlmModels.ChatMessage m : history) {
            boolean isUser = m.role() == LlmModels.Role.USER;
            flatLines.add(isUser ? "You:" : "JEA:");
            lineColors.add(isUser ? 0xFF7B95FF : 0xFF34D399);
            List<IReorderingProcessor> wrapped = this.font.split(new StringTextComponent(m.content()), contentW - 16);
            for (IReorderingProcessor p : wrapped) {
                flatLines.add(extractText(p));
                lineColors.add(isUser ? 0xFFDCE4F5 : 0xFFE6ECF7);
            }
            flatLines.add("");
            lineColors.add(0xFF000000);
        }
        if (ClientSessionState.getInstance().isBusy()) {
            flatLines.add("[" + ClientSessionState.getInstance().getActiveStatus() + "]");
            lineColors.add(0xFFFBBF24);
        }

        int lineH = 10;
        int maxLines = Math.max(1, (areaH - 8) / lineH);
        int start = Math.max(0, flatLines.size() - maxLines - (chatScroll / lineH));
        int end = Math.min(flatLines.size(), start + maxLines);
        int y = contentY + 4;
        for (int i = start; i < end; i++) {
            this.font.draw(ms, flatLines.get(i), contentX + 6, y, lineColors.get(i));
            y += lineH;
        }

        int cy = contentY + contentH - composerH;
        AbstractGui.fill(ms, contentX, cy, contentX + contentW, cy + composerH, 0xFF141A29);
        AbstractGui.fill(ms, contentX, cy, contentX + contentW, cy + 1, 0xFF2B354B);
        if (chatInput != null) {
            chatInput.render(ms, mouseX, mouseY, partialTicks);
        }
    }

    private void renderCraftBody(MatrixStack ms, int mouseX, int mouseY, float partialTicks) {
        if (craftItemBox != null) craftItemBox.render(ms, mouseX, mouseY, partialTicks);
        if (craftQtyBox != null) craftQtyBox.render(ms, mouseX, mouseY, partialTicks);

        int ay = contentY + 24;
        int ah = contentH - 24;
        AbstractGui.fill(ms, contentX, ay, contentX + contentW, ay + ah, 0xFF0B0F17);

        CraftingTreeResult res = ClientSessionState.getInstance().getLastCraftingResult();
        if (res == null) {
            this.font.draw(ms, new TranslationTextComponent("jea.ui.craft_empty").getString(),
                    contentX + 8, ay + 10, 0xFF8C9BB8);
            return;
        }

        String text = res.toAsciiSummary();
        List<IReorderingProcessor> lines = this.font.split(new StringTextComponent(text), contentW - 14);
        int lineH = 10;
        int start = Math.min(Math.max(0, craftScroll / lineH), Math.max(0, lines.size() - 1));
        int maxLines = Math.max(1, (ah - 8) / lineH);
        int y = ay + 6;
        for (int i = start; i < Math.min(lines.size(), start + maxLines); i++) {
            this.font.draw(ms, lines.get(i), contentX + 6, y, 0xFFE6ECF7);
            y += lineH;
        }
    }

    private void renderGraphBody(MatrixStack ms) {
        int gy = contentY + 20;
        int gh = contentH - 20;
        AbstractGui.fill(ms, contentX, gy, contentX + contentW, gy + gh, 0xFF0B0F17);

        GraphModel.GraphDocument graph = GraphModel.GraphStore.getInstance().getActive();
        if (graph == null || graph.nodes().isEmpty()) {
            this.font.draw(ms, "No graph yet. Ask the AI to draw a graph or click 'View Graph' in Craft tab.",
                    contentX + 10, gy + 14, 0xFF8C9BB8);
            return;
        }

        this.font.draw(ms, graph.title() + " (" + graph.nodes().size() + " nodes)", contentX + 124, contentY + 4, 0xFF7B95FF);
        int cx = contentX + contentW / 2 + (int) graphPanX;
        int cy = gy + 24 + (int) graphPanY;

        Map<String, GraphModel.NodeBox> layout = GraphModel.computeLayeredLayout(graph);
        for (GraphModel.NodeBox b : layout.values()) {
            int nx = cx + (int) (b.x() * graphZoom);
            int ny = cy + (int) (b.y() * graphZoom);
            int nw = Math.max(48, (int) (b.width() * graphZoom));
            int nh = Math.max(16, (int) (b.height() * graphZoom));
            if (nx + nw < contentX || nx > contentX + contentW || ny + nh < gy || ny > gy + gh) continue;
            int col = b.node().category().getAccentColor();
            AbstractGui.fill(ms, nx, ny, nx + nw, ny + nh, 0xEE171E2E);
            AbstractGui.fill(ms, nx, ny, nx + nw, ny + 2, col);
            this.font.draw(ms, this.font.plainSubstrByWidth(b.node().label(), nw - 6), nx + 3, ny + 4, 0xFFFFFFFF);
            if (!Java8Compat.isBlank(b.node().subtitle()) && nh >= 22) {
                this.font.draw(ms, this.font.plainSubstrByWidth(b.node().subtitle(), nw - 6), nx + 3, ny + 14, 0xFF9FB2D4);
            }
        }
    }

    private void renderScriptsBody(MatrixStack ms) {
        List<PendingActionManager.PendingAction> list = PendingActionManager.getInstance().listAll();
        this.font.draw(ms, "Pending AI Actions (" + list.size() + ") | Mode: " + JeaClientConfig.getActionExecutionMode().getShortLabel(),
                contentX, contentY + 4, 0xFF7B95FF);
        if (list.isEmpty()) {
            this.font.draw(ms, "No pending actions awaiting approval.", contentX, contentY + 24, 0xFF8C9BB8);
            return;
        }
        int ry = contentY + 18;
        int maxRows = Math.max(1, (contentH - 22) / 34);
        for (int i = 0; i < Math.min(list.size(), maxRows); i++) {
            PendingActionManager.PendingAction act = list.get(i);
            AbstractGui.fill(ms, contentX, ry, contentX + contentW, ry + 30, 0xFF151C2B);
            this.font.draw(ms, act.title() + " [" + act.safetyReport().riskLevel().getLabel() + "]", contentX + 6, ry + 5, 0xFFFFFFFF);
            this.font.draw(ms, this.font.plainSubstrByWidth(act.content().replace('\n', ' '), contentW - 122),
                    contentX + 6, ry + 17, 0xFF9FB2D4);
            ry += 34;
        }
    }

    private void renderSkillsBody(MatrixStack ms, int mouseX, int mouseY, float partialTicks) {
        if (skillNameBox != null) skillNameBox.render(ms, mouseX, mouseY, partialTicks);
        if (skillBodyBox != null) skillBodyBox.render(ms, mouseX, mouseY, partialTicks);
        if (!Java8Compat.isBlank(skillStatus)) {
            this.font.draw(ms, skillStatus, contentX + 112, contentY + 46, 0xFF34D399);
        }
    }

    private void renderSettingsBody(MatrixStack ms, int mouseX, int mouseY, float partialTicks) {
        this.font.draw(ms, "1. AI Provider", contentX, contentY + 1, 0xFF7B95FF);
        this.font.draw(ms, "Model:", contentX, contentY + 62, 0xFFE6ECF7);
        if (customModelBox != null) customModelBox.render(ms, mouseX, mouseY, partialTicks);
        if (apiKeyBox != null) {
            this.font.draw(ms, "API Key:", contentX, contentY + 86, 0xFFE6ECF7);
            apiKeyBox.render(ms, mouseX, mouseY, partialTicks);
        }
        if (baseUrlBox != null) {
            int urlY = editProvider == LlmProviderType.MCP_AGENT ? contentY + 86 : contentY + 110;
            this.font.draw(ms, "Base URL:", contentX, urlY, 0xFFE6ECF7);
            baseUrlBox.render(ms, mouseX, mouseY, partialTicks);
        }
        if (mcpPortBox != null) {
            this.font.draw(ms, "MCP Port:", contentX, contentY + 110, 0xFFE6ECF7);
            mcpPortBox.render(ms, mouseX, mouseY, partialTicks);
            String mcpInfo = LocalMcpServer.getInstance().isRunning()
                    ? "Running on http://127.0.0.1:" + LocalMcpServer.getInstance().getActivePort() + "/mcp"
                    : "Stopped (127.0.0.1 localhost only)";
            this.font.draw(ms, mcpInfo, contentX, contentY + 134, 0xFF34D399);
        }
        if (!Java8Compat.isBlank(settingsStatus)) {
            this.font.draw(ms, this.font.plainSubstrByWidth(settingsStatus, contentW), contentX, contentY + contentH - 36, 0xFFFBBF24);
        }
    }

    private void renderHelpBody(MatrixStack ms) {
        String[] keys = new String[]{
                "jea.tutorial.title",
                "jea.tutorial.s1_title",
                "jea.tutorial.s1_b1",
                "jea.tutorial.s1_b3",
                "jea.tutorial.s2_title",
                "jea.tutorial.s2_b1",
                "jea.tutorial.s2_b2",
                "jea.tutorial.s5_title",
                "jea.tutorial.s5_b1",
                "jea.tutorial.s5_b3"
        };
        int y = contentY + 4;
        for (int k = 0; k < keys.length; k++) {
            String txt = new TranslationTextComponent(keys[k]).getString();
            int color = (k == 0 || k == 1 || k == 4 || k == 7) ? 0xFF7B95FF : 0xFFE6ECF7;
            List<IReorderingProcessor> lines = this.font.split(new StringTextComponent(txt), contentW - 8);
            for (IReorderingProcessor line : lines) {
                if (y > contentY + contentH - 26) break;
                this.font.draw(ms, line, contentX + 4, y, color);
                y += 10;
            }
            y += 2;
        }
    }

    private static String extractText(IReorderingProcessor proc) {
        final StringBuilder sb = new StringBuilder();
        proc.accept((index, style, codePoint) -> {
            sb.appendCodePoint(codePoint);
            return true;
        });
        return sb.toString();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
