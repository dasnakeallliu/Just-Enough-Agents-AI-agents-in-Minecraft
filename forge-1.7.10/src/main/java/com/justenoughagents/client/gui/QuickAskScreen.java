package com.justenoughagents.client.gui;

import com.justenoughagents.agent.TargetInspector;
import com.justenoughagents.compat.GregTech5MetaItemSupport;
import com.justenoughagents.crafting.CraftingTreeResult;
import com.justenoughagents.network.ClientSessionState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.renderer.entity.RenderItem;
import net.minecraft.client.resources.I18n;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.GL11;

/**
 * Floating Quick-Ask popup for Minecraft 1.7.10 Forge with contextual machine/multiblock buttons
 * and stray-hotkey-char protection (pure Java 8 + GL11).
 */
public class QuickAskScreen extends GuiScreen {
    private static final int BTN_ASK = 1;
    private static final int BTN_EXPLAIN = 2;
    private static final int BTN_CRAFT = 3;
    private static final int BTN_WHY = 4;
    private static final int BTN_MISSING = 5;
    private static final int BTN_FULL = 6;

    private static final RenderItem ITEM_RENDERER = new RenderItem();

    private final TargetInspector.TargetInfo target;
    private final GuiScreen returnScreen;
    private final boolean openedFromItemHover;
    private final long openedAtMs = System.currentTimeMillis();

    private GuiTextField promptBox;
    private String draftPrompt = "";
    private int panelX, panelY;
    private final int panelWidth = 316;
    private final int panelHeight = 108;

    public QuickAskScreen(TargetInspector.TargetInfo target, GuiScreen returnScreen, boolean openedFromItemHover) {
        this.target = target;
        this.returnScreen = returnScreen;
        this.openedFromItemHover = openedFromItemHover;
    }

    @Override
    @SuppressWarnings("unchecked")
    public void initGui() {
        Keyboard.enableRepeatEvents(true);
        this.buttonList.clear();
        if (openedFromItemHover) {
            this.panelX = (this.width - panelWidth) / 2;
            this.panelY = (this.height - panelHeight) / 2;
        } else {
            this.panelX = Math.min(this.width - panelWidth - 10, (this.width / 2) + 16);
            if (this.panelX < 10) this.panelX = (this.width - panelWidth) / 2;
            this.panelY = Math.max(12, (this.height / 2) - (panelHeight / 2));
        }

        if (this.promptBox != null) {
            this.draftPrompt = this.promptBox.getText();
        }
        this.promptBox = new GuiTextField(this.fontRendererObj, panelX + 10, panelY + 30, panelWidth - 68, 16);
        this.promptBox.setMaxStringLength(500);
        this.promptBox.setText(this.draftPrompt);
        this.promptBox.setFocused(true);

        this.buttonList.add(new FlatButton(BTN_ASK, panelX + panelWidth - 52, panelY + 29, 44, 18,
                I18n.format("jea.quick.ask"), FlatButton.Style.ACCENT));

        int chipY = panelY + 54;
        int innerW = panelWidth - 16;
        String explainLbl = I18n.format(openedFromItemHover ? "jea.quick.uses" : "jea.quick.explain");
        String craftLbl = I18n.format("jea.tab.craft");
        String whyLbl = I18n.format("jea.quick.why_not_working");

        boolean isMultiblock = !openedFromItemHover
                && TargetInspector.isLikelyMultiblockCore(target, Minecraft.getMinecraft().theWorld);
        boolean isFunctional = !openedFromItemHover && (isMultiblock
                || TargetInspector.isFunctionalOrMachineBlock(target, Minecraft.getMinecraft().theWorld));

        if (isMultiblock) {
            String missLbl = I18n.format("jea.quick.multiblock_missing");
            int gap = 3;
            int w1 = Math.max(46, fontRendererObj.getStringWidth(explainLbl) + 12);
            int w2 = Math.max(46, fontRendererObj.getStringWidth(craftLbl) + 12);
            int rem = innerW - w1 - w2 - gap * 3;
            int w3 = Math.max(60, rem / 2);
            int w4 = Math.max(60, rem - w3);
            int cx = panelX + 8;
            this.buttonList.add(new FlatButton(BTN_EXPLAIN, cx, chipY, w1, 18, explainLbl)); cx += w1 + gap;
            this.buttonList.add(new FlatButton(BTN_CRAFT, cx, chipY, w2, 18, craftLbl)); cx += w2 + gap;
            this.buttonList.add(new FlatButton(BTN_WHY, cx, chipY, w3, 18, whyLbl)); cx += w3 + gap;
            this.buttonList.add(new FlatButton(BTN_MISSING, cx, chipY, w4, 18, missLbl));
        } else if (isFunctional) {
            int gap = 4;
            int w1 = Math.max(60, fontRendererObj.getStringWidth(explainLbl) + 14);
            int w2 = Math.max(60, fontRendererObj.getStringWidth(craftLbl) + 14);
            int w3 = Math.max(96, innerW - w1 - w2 - gap * 2);
            int cx = panelX + 8;
            this.buttonList.add(new FlatButton(BTN_EXPLAIN, cx, chipY, w1, 18, explainLbl)); cx += w1 + gap;
            this.buttonList.add(new FlatButton(BTN_CRAFT, cx, chipY, w2, 18, craftLbl)); cx += w2 + gap;
            this.buttonList.add(new FlatButton(BTN_WHY, cx, chipY, w3, 18, whyLbl));
        } else {
            int gap = 4;
            int half = (innerW - gap) / 2;
            this.buttonList.add(new FlatButton(BTN_EXPLAIN, panelX + 8, chipY, half, 18, explainLbl));
            this.buttonList.add(new FlatButton(BTN_CRAFT, panelX + 8 + half + gap, chipY, innerW - half - gap, 18, craftLbl));
        }

        this.buttonList.add(new FlatButton(BTN_FULL, panelX + 8, panelY + 78, innerW, 18,
                I18n.format("jea.quick.open_full"), FlatButton.Style.GHOST));
    }

    @Override
    public void onGuiClosed() {
        Keyboard.enableRepeatEvents(false);
    }

    @Override
    public void updateScreen() {
        super.updateScreen();
        if (this.promptBox != null) this.promptBox.updateCursorCounter();
    }

    @Override
    protected void actionPerformed(GuiButton button) {
        switch (button.id) {
            case BTN_ASK: {
                String txt = promptBox.getText().trim();
                if (!txt.isEmpty()) submitAndClose(txt);
                break;
            }
            case BTN_EXPLAIN:
                submitAndClose(openedFromItemHover
                        ? "What is this item used for in Minecraft 1.7.10 / this mod? Explain concisely."
                        : "Explain what this block/entity is, what mod adds it, and its main uses in 3-4 concise sentences.");
                break;
            case BTN_CRAFT:
                if (target != null && !target.isEntity()) {
                    CraftingTreeResult res = ClientSessionState.getInstance().computeClientCraftingTree(target.registryId(), 1, true);
                    if (res != null) {
                        ClientSessionState.getInstance().pushHudMessage("Craft: " + target.displayName(), res.toAsciiSummary());
                    }
                    mc.displayGuiScreen(new JeaMainScreen(1, target.registryId(), returnScreen));
                } else {
                    mc.displayGuiScreen(new JeaMainScreen(1, "", returnScreen));
                }
                break;
            case BTN_WHY:
                submitAndClose("Diagnose why this block/machine isn't working using its live NBT, OreDict, and nearby blocks. Give a concise step-by-step fix.");
                break;
            case BTN_MISSING:
                submitAndClose("This block is a multiblock core (" + (target != null ? target.displayName() + " / " + target.registryId() : "")
                        + "). Call inspect_multiblock and tell me concisely what casings, coils, hatches, or maintenance blocks are missing so it forms.");
                break;
            case BTN_FULL:
                mc.displayGuiScreen(new JeaMainScreen(0, "", returnScreen));
                break;
        }
    }

    private void submitAndClose(String prompt) {
        ClientSessionState.getInstance().submitPromptAsync(prompt, target, true);
        if (openedFromItemHover) {
            mc.displayGuiScreen(new JeaMainScreen(0, "", returnScreen));
        } else {
            mc.displayGuiScreen(returnScreen);
        }
    }

    @Override
    protected void keyTyped(char typedChar, int keyCode) {
        if (keyCode == Keyboard.KEY_ESCAPE) {
            mc.displayGuiScreen(returnScreen);
            return;
        }
        if (keyCode == Keyboard.KEY_RETURN || keyCode == Keyboard.KEY_NUMPADENTER) {
            String txt = promptBox.getText().trim();
            if (!txt.isEmpty()) submitAndClose(txt);
            return;
        }
        if (System.currentTimeMillis() - openedAtMs < 150L) {
            return;
        }
        this.promptBox.textboxKeyTyped(typedChar, keyCode);
        this.draftPrompt = this.promptBox.getText();
    }

    @Override
    protected void mouseClicked(int mouseX, int mouseY, int mouseButton) {
        super.mouseClicked(mouseX, mouseY, mouseButton);
        this.promptBox.mouseClicked(mouseX, mouseY, mouseButton);
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        if (openedFromItemHover) {
            Gui.drawRect(0, 0, this.width, this.height, 0x88000000);
        }
        Gui.drawRect(panelX - 1, panelY - 1, panelX + panelWidth + 1, panelY + panelHeight + 1, 0xFF263147);
        Gui.drawRect(panelX, panelY, panelX + panelWidth, panelY + panelHeight, 0xF0121722);
        Gui.drawRect(panelX, panelY, panelX + 2, panelY + panelHeight, 0xFF4D6BFE);

        int textX = panelX + 10;
        if (target != null && !GregTech5MetaItemSupport.isEmpty(target.iconStack())) {
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            RenderHelper.enableGUIStandardItemLighting();
            try {
                ITEM_RENDERER.renderItemAndEffectIntoGUI(fontRendererObj, mc.getTextureManager(), target.iconStack(), panelX + 8, panelY + 6);
            } catch (Throwable ignored) {
            }
            RenderHelper.disableStandardItemLighting();
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
            textX = panelX + 28;
        }
        String hdr = target != null ? target.displayName() + " (" + target.modId() + ")" : I18n.format("jea.screen.quick_ask");
        this.fontRendererObj.drawStringWithShadow(fontRendererObj.trimStringToWidth(hdr, panelWidth - 36), textX, panelY + 10, 0xFFF1F5F9);

        this.promptBox.drawTextBox();
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        super.drawScreen(mouseX, mouseY, partialTicks);
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }
}
