package com.justenoughagents.client.hud;

import com.justenoughagents.agent.TargetInspector;
import com.justenoughagents.config.JeaClientConfig;
import com.justenoughagents.network.ClientSessionState;
import com.justenoughagents.util.Java8Compat;
import com.mojang.blaze3d.matrix.MatrixStack;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.AbstractGui;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.util.IReorderingProcessor;
import net.minecraft.util.text.StringTextComponent;
import net.minecraft.util.text.TranslationTextComponent;
import net.minecraftforge.fml.ModList;

import java.util.List;

public final class SightHudOverlay {
    private static final long RESPONSE_DISPLAY_MS = 25000L;

    private SightHudOverlay() {
    }

    public static void render(MatrixStack ms, int screenW, int screenH) {
        if (!JeaClientConfig.HUD_ENABLED.get()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.options.hideGui) return;
        if (mc.screen != null) return;

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.color4f(1.0F, 1.0F, 1.0F, 1.0F);

        FontRenderer font = mc.font;
        ClientSessionState state = ClientSessionState.getInstance();
        String responseText = state.getHudResponseText();
        long ageMs = System.currentTimeMillis() - state.getHudResponseTimestampMs();

        if (!Java8Compat.isBlank(responseText) && ageMs < RESPONSE_DISPLAY_MS) {
            renderResponseCard(ms, font, screenW, state.getHudTitle(), responseText);
            return;
        }

        TargetInspector.TargetInfo target = TargetInspector.inspectPlayerLook(mc.player, JeaClientConfig.INSPECT_REACH.get());
        if (target == null) return;

        boolean hasJadeOrTop = ModList.get().isLoaded("jade")
                || ModList.get().isLoaded("waila")
                || ModList.get().isLoaded("hwyla")
                || ModList.get().isLoaded("theoneprobe");

        int yOffset = hasJadeOrTop ? 56 : 10;
        String title = target.displayName() + " (" + target.modId() + ")";
        String hint = new TranslationTextComponent("jea.hud.hint").getString();
        int boxW = Math.min(260, Math.max(font.width(title), font.width(hint)) + 34);
        int boxH = 30;
        int x = (screenW - boxW) / 2;

        AbstractGui.fill(ms, x, yOffset, x + boxW, yOffset + boxH, 0xCC101521);
        AbstractGui.fill(ms, x, yOffset, x + boxW, yOffset + 2, 0xFF4D6BFE);
        AbstractGui.fill(ms, x, yOffset + boxH - 1, x + boxW, yOffset + boxH, 0xFF28334B);
        AbstractGui.fill(ms, x, yOffset, x + 1, yOffset + boxH, 0xFF28334B);
        AbstractGui.fill(ms, x + boxW - 1, yOffset, x + boxW, yOffset + boxH, 0xFF28334B);

        int tx = x + 8;
        if (!target.iconStack().isEmpty()) {
            mc.getItemRenderer().renderAndDecorateFakeItem(target.iconStack(), x + 6, yOffset + 7);
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.color4f(1.0F, 1.0F, 1.0F, 1.0F);
            tx = x + 26;
        }
        font.draw(ms, title, tx, yOffset + 6, 0xFFFFFFFF);
        font.draw(ms, hint, tx, yOffset + 17, 0xFF9FB2D4);
    }

    private static void renderResponseCard(MatrixStack ms, FontRenderer font, int screenW, String title, String text) {
        int boxW = Math.min(340, screenW - 40);
        List<IReorderingProcessor> lines = font.split(new StringTextComponent(text), boxW - 16);
        int maxLines = Math.min(lines.size(), 9);
        int boxH = 22 + maxLines * 10 + 8;
        int x = (screenW - boxW) / 2;
        int y = 10;

        AbstractGui.fill(ms, x, y, x + boxW, y + boxH, 0xDD101521);
        AbstractGui.fill(ms, x, y, x + boxW, y + 2, 0xFF4D6BFE);
        AbstractGui.fill(ms, x, y + boxH - 1, x + boxW, y + boxH, 0xFF28334B);
        AbstractGui.fill(ms, x, y, x + 1, y + boxH, 0xFF28334B);
        AbstractGui.fill(ms, x + boxW - 1, y, x + boxW, y + boxH, 0xFF28334B);

        font.draw(ms, "JEA | " + (title == null ? "AI Agent" : title), x + 8, y + 6, 0xFF7B95FF);
        int cy = y + 20;
        for (int i = 0; i < maxLines; i++) {
            font.draw(ms, lines.get(i), x + 8, cy, 0xFFE6ECF7);
            cy += 10;
        }
        if (lines.size() > maxLines) {
            font.draw(ms, new TranslationTextComponent("jea.hud.more").getString(), x + 8, cy - 2, 0xFF8C9BB8);
        }
    }
}
