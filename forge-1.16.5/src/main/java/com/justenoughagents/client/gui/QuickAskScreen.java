package com.justenoughagents.client.gui;

import com.justenoughagents.agent.MultiblockInspector;
import com.justenoughagents.agent.TargetInspector;
import com.justenoughagents.config.JeaClientConfig;
import com.justenoughagents.network.ClientSessionState;
import com.justenoughagents.util.Java8Compat;
import com.mojang.blaze3d.matrix.MatrixStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.AbstractGui;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.util.text.StringTextComponent;
import net.minecraft.util.text.TranslationTextComponent;
import org.lwjgl.glfw.GLFW;

public class QuickAskScreen extends Screen {
    private final TargetInspector.TargetInfo target;
    private TextFieldWidget questionBox;
    private int panelX, panelY, panelW, panelH;
    private long openedAtMs = 0L;

    public QuickAskScreen(TargetInspector.TargetInfo target) {
        super(new TranslationTextComponent("jea.screen.quick_ask"));
        this.target = target;
    }

    @Override
    protected void init() {
        this.openedAtMs = System.currentTimeMillis();
        this.panelW = Math.min(340, this.width - 24);
        Minecraft mc = Minecraft.getInstance();
        boolean isFunctional = target != null && mc.level != null && TargetInspector.isFunctionalOrMachineBlock(target, mc.level);
        boolean isMultiblock = target != null && MultiblockInspector.isLikelyMultiblockCore(target);
        this.panelH = (isFunctional || isMultiblock) ? 136 : 114;
        this.panelX = (this.width - this.panelW) / 2;
        this.panelY = (this.height - this.panelH) / 2;

        this.questionBox = new TextFieldWidget(this.font, panelX + 10, panelY + 34, panelW - 74, 20, new StringTextComponent("Ask"));
        this.questionBox.setMaxLength(512);
        this.questionBox.setFocus(true);
        this.children.add(this.questionBox);
        this.setInitialFocus(this.questionBox);

        this.addButton(new ModernButton(panelX + panelW - 60, panelY + 34, 50, 20,
                new TranslationTextComponent("jea.quick.ask"),
                b -> submitQuestion(questionBox.getValue()), ModernButton.Style.PRIMARY));

        int rowY = panelY + 60;
        int halfW = (panelW - 24) / 2;
        this.addButton(new ModernButton(panelX + 10, rowY, halfW, 20,
                new TranslationTextComponent("jea.quick.explain"),
                b -> submitQuestion("Explain what " + targetName() + " does and how to use it."),
                ModernButton.Style.SECONDARY));
        this.addButton(new ModernButton(panelX + 14 + halfW, rowY, halfW, 20,
                new TranslationTextComponent("jea.tab.craft"),
                b -> openCraftingTree(),
                ModernButton.Style.SECONDARY));

        int nextY = rowY + 24;
        if (isFunctional || isMultiblock) {
            if (isFunctional && isMultiblock) {
                this.addButton(new ModernButton(panelX + 10, nextY, halfW, 20,
                        new TranslationTextComponent("jea.quick.why_not_working"),
                        b -> submitQuestion("Why is " + targetName() + " not working? Inspect its block state, multiblock, power/items, and tell me what to fix."),
                        ModernButton.Style.SECONDARY));
                this.addButton(new ModernButton(panelX + 14 + halfW, nextY, halfW, 20,
                        new TranslationTextComponent("jea.quick.multiblock_missing"),
                        b -> submitQuestion("Inspect the multiblock structure at " + targetName() + " and list any missing or wrong blocks."),
                        ModernButton.Style.SECONDARY));
            } else if (isFunctional) {
                this.addButton(new ModernButton(panelX + 10, nextY, panelW - 20, 20,
                        new TranslationTextComponent("jea.quick.why_not_working"),
                        b -> submitQuestion("Why is " + targetName() + " not working? Inspect its state, power/inputs, and tell me what to fix."),
                        ModernButton.Style.SECONDARY));
            } else {
                this.addButton(new ModernButton(panelX + 10, nextY, panelW - 20, 20,
                        new TranslationTextComponent("jea.quick.multiblock_missing"),
                        b -> submitQuestion("Inspect the multiblock structure at " + targetName() + " and list any missing or wrong blocks."),
                        ModernButton.Style.SECONDARY));
            }
            nextY += 24;
        }

        this.addButton(new ModernButton(panelX + 10, nextY, panelW - 20, 18,
                new TranslationTextComponent("jea.quick.open_full"),
                b -> Minecraft.getInstance().setScreen(new JeaMainScreen(0, target != null ? target.registryId() : "", null)),
                ModernButton.Style.GHOST));
    }

    private String targetName() {
        return target != null ? target.displayName() + " (" + target.registryId() + ")" : "this block";
    }

    private void openCraftingTree() {
        String id = target != null ? target.registryId() : "";
        Minecraft.getInstance().setScreen(new JeaMainScreen(1, id, null));
    }

    private void submitQuestion(String q) {
        if (Java8Compat.isBlank(q)) return;
        ClientSessionState.getInstance().submitPromptAsync(q.trim(), target, JeaClientConfig.HUD_ENABLED.get());
        Minecraft.getInstance().setScreen(null);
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
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
            submitQuestion(questionBox.getValue());
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            Minecraft.getInstance().setScreen(null);
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void render(MatrixStack ms, int mouseX, int mouseY, float partialTicks) {
        AbstractGui.fill(ms, panelX, panelY, panelX + panelW, panelY + panelH, 0xEE111622);
        AbstractGui.fill(ms, panelX, panelY, panelX + panelW, panelY + 2, 0xFF4D6BFE);
        AbstractGui.fill(ms, panelX, panelY + panelH - 1, panelX + panelW, panelY + panelH, 0xFF29344D);
        AbstractGui.fill(ms, panelX, panelY, panelX + 1, panelY + panelH, 0xFF29344D);
        AbstractGui.fill(ms, panelX + panelW - 1, panelY, panelX + panelW, panelY + panelH, 0xFF29344D);

        int titleX = panelX + 10;
        if (target != null && !target.iconStack().isEmpty()) {
            Minecraft.getInstance().getItemRenderer().renderAndDecorateFakeItem(target.iconStack(), panelX + 10, panelY + 9);
            titleX = panelX + 30;
        }
        String header = target != null
                ? target.displayName() + " (" + target.modId() + ")"
                : new TranslationTextComponent("jea.screen.quick_ask").getString();
        this.font.draw(ms, header, titleX, panelY + 13, 0xFFFFFFFF);

        this.questionBox.render(ms, mouseX, mouseY, partialTicks);
        if (Java8Compat.isBlank(this.questionBox.getValue()) && !this.questionBox.isFocused()) {
            String ph = target != null
                    ? new TranslationTextComponent("jea.quick.hint_target", target.displayName()).getString()
                    : new TranslationTextComponent("jea.quick.hint_default").getString();
            this.font.draw(ms, ph, panelX + 14, panelY + 40, 0xFF6B7894);
        }
        super.render(ms, mouseX, mouseY, partialTicks);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
