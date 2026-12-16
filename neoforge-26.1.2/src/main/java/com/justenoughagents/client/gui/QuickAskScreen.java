package com.justenoughagents.client.gui;

import com.justenoughagents.agent.TargetInspector;
import com.justenoughagents.crafting.CraftingTreeResult;
import com.justenoughagents.network.ClientSessionState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/**
 * DeepSeek-harness-styled floating Quick-Ask popup anchored next to the player's crosshair (Keybind: K)
 * or centered over a hovered JEI/EMI/Inventory item.
 */
public class QuickAskScreen extends Screen {
    private static final int COL_BG = 0xF0121722;
    private static final int COL_SURFACE = 0xFF171E2E;
    private static final int COL_BORDER = 0xFF263147;
    private static final int COL_ACCENT = 0xFF4D6BFE;

    private final TargetInspector.TargetInfo target;
    private final Screen returnScreen;
    private final boolean openedFromItemHover;
    private EditBox promptBox;
    private int panelX;
    private int panelY;
    private final int panelWidth = 316;
    private final int panelHeight = 108;
    private final long openedAtMs = System.currentTimeMillis();

    public QuickAskScreen(TargetInspector.TargetInfo target) {
        this(target, null, false);
    }

    public QuickAskScreen(TargetInspector.TargetInfo target, Screen returnScreen, boolean openedFromItemHover) {
        super(Component.translatable("jea.screen.quick_ask"));
        this.target = target;
        this.returnScreen = returnScreen;
        this.openedFromItemHover = openedFromItemHover;
    }

    @Override
    protected void init() {
        if (openedFromItemHover) {
            this.panelX = (this.width - panelWidth) / 2;
            this.panelY = (this.height - panelHeight) / 2;
        } else {
            this.panelX = Math.min(this.width - panelWidth - 10, (this.width / 2) + 16);
            if (this.panelX < 10) this.panelX = (this.width - panelWidth) / 2;
            this.panelY = Math.max(12, (this.height / 2) - (panelHeight / 2));
        }

        this.promptBox = new EditBox(this.font, panelX + 12, panelY + 33, panelWidth - 68, 16, Component.translatable("jea.screen.quick_ask"));
        this.promptBox.setBordered(false);
        this.promptBox.setMaxLength(500);
        this.promptBox.setHint(target != null
                ? Component.translatable("jea.quick.hint_target", target.displayName())
                : Component.translatable("jea.quick.hint_default"));
        this.addRenderableWidget(this.promptBox);
        this.setInitialFocus(this.promptBox);

        this.addRenderableWidget(ModernButton.of(panelX + panelWidth - 48, panelY + 29, 40, 18,
                Component.translatable("jea.quick.ask").getString(), ModernButton.Style.PRIMARY, this::submitCustomPrompt));

        int chipY = panelY + 56;
        int innerW = panelWidth - 16;
        String explainLabel = Component.translatable(openedFromItemHover ? "jea.quick.uses" : "jea.quick.explain").getString();
        String explainPrompt = openedFromItemHover
                ? "What is this item used for in Minecraft / this mod? Explain how to obtain it and its main crafting or gameplay uses concisely."
                : "Explain what this block/entity is, what mod adds it, and its main uses in 3-4 concise sentences.";

        String craftLabel = Component.translatable("jea.tab.craft").getString();
        String whyLabel = Component.translatable("jea.quick.why_not_working").getString();
        String whyPrompt = "Diagnose why this block/machine isn't working using its live properties, NBT, Jade/Jade Addons info, and surrounding blocks. Check power (RF/FE/EU/SU), fuel, inputs/outputs, redstone, side config, or multiblock formation, and give a concise step-by-step fix.";

        boolean isMultiblockCore = !openedFromItemHover && com.justenoughagents.agent.MultiblockInspector.isLikelyMultiblockCore(target);
        boolean isFunctionalBlock = !openedFromItemHover && (isMultiblockCore
                || TargetInspector.isFunctionalOrMachineBlock(target, Minecraft.getInstance().level));

        if (isMultiblockCore) {
            String missingLabel = Component.translatable("jea.quick.multiblock_missing").getString();
            String missingPrompt = "This block is a multiblock controller/core (" + (target != null ? target.registryId() : "") + "). "
                    + "Call `inspect_multiblocks` for this multiblock AND `scan_nearby_blocks` around it, then compare the required multiblock pattern & block counts with the blocks currently placed nearby. Tell me concisely what blocks, hatches, casings, or layers are missing or misplaced so it will form!";

            int gap = 3;
            int w1 = Math.max(48, this.font.width(explainLabel) + 12);
            int w2 = Math.max(48, this.font.width(craftLabel) + 12);
            int rem = innerW - w1 - w2 - gap * 3;
            int w3 = Math.max(60, rem / 2);
            int w4 = Math.max(60, rem - w3);

            int cx = panelX + 8;
            this.addRenderableWidget(ModernButton.of(cx, chipY, w1, 18, explainLabel, ModernButton.Style.CHIP, () -> submitAndClose(explainPrompt)));
            cx += w1 + gap;
            this.addRenderableWidget(ModernButton.of(cx, chipY, w2, 18, craftLabel, ModernButton.Style.CHIP, this::triggerCraftTree));
            cx += w2 + gap;
            this.addRenderableWidget(ModernButton.of(cx, chipY, w3, 18, whyLabel, ModernButton.Style.CHIP, () -> submitAndClose(whyPrompt)));
            cx += w3 + gap;
            this.addRenderableWidget(ModernButton.of(cx, chipY, w4, 18, missingLabel, ModernButton.Style.PRIMARY, () -> submitAndClose(missingPrompt)));
        } else if (isFunctionalBlock) {
            int gap = 4;
            int w1 = Math.max(64, this.font.width(explainLabel) + 16);
            int w2 = Math.max(64, this.font.width(craftLabel) + 16);
            int w3 = Math.max(96, innerW - w1 - w2 - gap * 2);

            int cx = panelX + 8;
            this.addRenderableWidget(ModernButton.of(cx, chipY, w1, 18, explainLabel, ModernButton.Style.CHIP, () -> submitAndClose(explainPrompt)));
            cx += w1 + gap;
            this.addRenderableWidget(ModernButton.of(cx, chipY, w2, 18, craftLabel, ModernButton.Style.CHIP, this::triggerCraftTree));
            cx += w2 + gap;
            this.addRenderableWidget(ModernButton.of(cx, chipY, w3, 18, whyLabel, ModernButton.Style.CHIP, () -> submitAndClose(whyPrompt)));
        } else {
            int gap = 4;
            int halfW = (innerW - gap) / 2;
            int cx = panelX + 8;
            this.addRenderableWidget(ModernButton.of(cx, chipY, halfW, 18, explainLabel, ModernButton.Style.CHIP, () -> submitAndClose(explainPrompt)));
            this.addRenderableWidget(ModernButton.of(cx + halfW + gap, chipY, innerW - halfW - gap, 18, craftLabel, ModernButton.Style.CHIP, this::triggerCraftTree));
        }

        this.addRenderableWidget(ModernButton.of(panelX + 8, panelY + 80, panelWidth - 16, 18,
                Component.translatable("jea.quick.open_full").getString(), ModernButton.Style.SECONDARY, () ->
                        Minecraft.getInstance().setScreen(new JeaMainScreen())));
    }

    private void submitCustomPrompt() {
        String text = this.promptBox.getValue().trim();
        if (!text.isEmpty()) {
            submitAndClose(text);
        }
    }

    private void submitAndClose(String prompt) {
        ClientSessionState.getInstance().submitPromptAsync(prompt, target, true);
        if (openedFromItemHover) {
            Minecraft.getInstance().setScreen(new JeaMainScreen(0, ""));
        } else {
            this.onClose();
        }
    }

    private void triggerCraftTree() {
        if (target != null && !target.isEntity()) {
            CraftingTreeResult res = ClientSessionState.getInstance().computeClientCraftingTree(target.registryId(), 1, true);
            if (res != null) {
                ClientSessionState.getInstance().pushHudMessage("Craft: " + target.displayName(), res.toAsciiSummary());
                Minecraft.getInstance().setScreen(new JeaMainScreen(1, target.registryId()));
                return;
            }
        }
        Minecraft.getInstance().setScreen(new JeaMainScreen(1, ""));
    }

    @Override
    public void onClose() {
        Minecraft.getInstance().setScreen(returnScreen);
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        if (System.currentTimeMillis() - openedAtMs < 150L) {
            return true;
        }
        return super.charTyped(event);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int keyCode = event.key();
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
            submitCustomPrompt();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            this.onClose();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        // Prevent 26.1.2 Screen from blurring our Quick-Ask popup
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        if (openedFromItemHover) {
            g.fill(0, 0, this.width, this.height, 0x88000000);
        }

        // Card shell + cobalt left accent
        g.fill(panelX - 1, panelY - 1, panelX + panelWidth + 1, panelY + panelHeight + 1, COL_BORDER);
        g.fill(panelX, panelY, panelX + panelWidth, panelY + panelHeight, COL_BG);
        g.fill(panelX, panelY, panelX + 2, panelY + panelHeight, COL_ACCENT);

        // Input box surface
        int boxBorder = (promptBox != null && promptBox.isFocused()) ? COL_ACCENT : COL_BORDER;
        g.fill(panelX + 8, panelY + 28, panelX + panelWidth - 52, panelY + 48, boxBorder);
        g.fill(panelX + 9, panelY + 29, panelX + panelWidth - 53, panelY + 47, COL_SURFACE);

        int textX = panelX + 10;
        if (target != null && !target.iconStack().isEmpty()) {
            g.item(target.iconStack(), panelX + 8, panelY + 6);
            textX = panelX + 28;
        }

        String header = target != null
                ? target.displayName() + " (" + target.modId() + ")"
                : Component.translatable("jea.screen.quick_ask").getString();
        g.text(this.font, this.font.plainSubstrByWidth(header, panelWidth - (textX - panelX) - 8), textX, panelY + 10, 0xFFF1F5F9, true);

        super.extractRenderState(g, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
