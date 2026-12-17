package com.justenoughagents.client.hud;

import com.justenoughagents.agent.TargetInspector;
import com.justenoughagents.client.compat.JadeCompat;
import com.justenoughagents.client.gui.RichTextRenderer;
import com.justenoughagents.config.JeaClientConfig;
import com.justenoughagents.network.ClientSessionState;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.LayeredDraw;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * Floating Sight HUD hovering next to the player's crosshair (NeoForge 1.21.1 LayeredDraw.Layer).
 */
public final class SightHudOverlay implements LayeredDraw.Layer {
    public static final SightHudOverlay INSTANCE = new SightHudOverlay();

    private static final int BG_COLOR = 0xCC12161F;
    private static final int BORDER_COLOR = 0xFF3B82F6;
    private static final int TITLE_COLOR = 0xFFFFFFFF;
    private static final int SUB_COLOR = 0xFF94A3B8;
    private static final int HINT_COLOR = 0xFF60A5FA;
    private static final int BODY_COLOR = 0xFFE2E8F0;

    private TargetInspector.TargetInfo cachedTarget = null;
    private long lastRaycastMs = 0L;

    private SightHudOverlay() {
    }

    @Override
    public void render(GuiGraphics g, DeltaTracker deltaTracker) {
        if (!JeaClientConfig.HUD_ENABLED.get()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.options.hideGui || mc.screen != null) {
            return;
        }
        int screenWidth = g.guiWidth();
        int screenHeight = g.guiHeight();

        boolean jadeHandlesTargetCard = JadeCompat.isJadeHudActive();
        Font font = mc.font;
        long now = System.currentTimeMillis();
        TargetInspector.TargetInfo target = null;
        if (!jadeHandlesTargetCard) {
            if (now - lastRaycastMs >= 100L) {
                cachedTarget = TargetInspector.inspectPlayerLook(mc.player, JeaClientConfig.INSPECT_REACH.get(), false);
                lastRaycastMs = now;
            }
            target = cachedTarget;
        }
        ClientSessionState state = ClientSessionState.getInstance();
        long ttlMs = JeaClientConfig.HUD_RESPONSE_TTL_SECONDS.get() * 1000L;
        boolean hasHudResponse = !state.getHudResponseText().isBlank()
                && (state.isBusy() || (now - state.getHudResponseTimestampMs()) < ttlMs);

        if (target == null && !hasHudResponse) {
            return;
        }

        int baseX = (screenWidth / 2) + JeaClientConfig.HUD_OFFSET_X.get();
        int baseY = (screenHeight / 2) + JeaClientConfig.HUD_OFFSET_Y.get();
        int cardWidth = 195;

        // Clamp on screen
        if (baseX + cardWidth > screenWidth - 6) {
            baseX = (screenWidth / 2) - cardWidth - 18;
        }
        if (baseY < 6) {
            baseY = 6;
        }

        int currentY = baseY;

        // 1. Target Info Card
        if (target != null) {
            int boxHeight = JeaClientConfig.HUD_SHOW_MOD_NAME.get() ? 40 : 30;
            drawCard(g, baseX, currentY, cardWidth, boxHeight, BORDER_COLOR);

            int textX = baseX + 6;
            if (!target.iconStack().isEmpty()) {
                g.renderItem(target.iconStack(), baseX + 4, currentY + 4);
                textX = baseX + 24;
            }

            String title = font.plainSubstrByWidth(target.displayName(), cardWidth - (textX - baseX) - 6);
            g.drawString(font, title, textX, currentY + 5, TITLE_COLOR, true);

            String hudHint = Component.translatable("jea.hud.hint").getString();
            if (JeaClientConfig.HUD_SHOW_MOD_NAME.get()) {
                String shortSub = target.modId();
                if (target.isEntity() && target.properties() != null && target.properties().containsKey("health")) {
                    shortSub = target.modId() + " · HP " + target.properties().get("health");
                }
                String modLine = font.plainSubstrByWidth(shortSub, cardWidth - (textX - baseX) - 6);
                g.drawString(font, modLine, textX, currentY + 16, SUB_COLOR, false);
                g.drawString(font, hudHint, baseX + 6, currentY + 28, HINT_COLOR, false);
            } else {
                g.drawString(font, hudHint, baseX + 6, currentY + 18, HINT_COLOR, false);
            }
            currentY += boxHeight + 4;
        }

        // 2. Inline Quick-Ask Answer Card (with Markdown, Emoji normalization & Inline ItemStack icons)
        if (hasHudResponse) {
            int maxRespWidth = 232;
            if (baseX + maxRespWidth > screenWidth - 6) {
                baseX = Math.max(6, screenWidth - maxRespWidth - 6);
            }
            List<RichTextRenderer.WrappedRichLine> wrapped = RichTextRenderer.layout(font, state.getHudResponseText(), maxRespWidth - 12, BODY_COLOR);
            int maxLines = Math.min(wrapped.size(), 10);
            int lineH = 11;
            int respHeight = 18 + (maxLines * lineH) + (wrapped.size() > maxLines ? 11 : 4);
            if (currentY + respHeight > screenHeight - 6) {
                currentY = Math.max(6, screenHeight - respHeight - 6);
            }

            drawCard(g, baseX, currentY, maxRespWidth, respHeight, state.isBusy() ? 0xFFF59E0B : 0xFF10B981);
            String header = (state.isBusy() ? "* " : "") + "JEA: " + state.getHudTitle();
            g.drawString(font, font.plainSubstrByWidth(header, maxRespWidth - 12), baseX + 6, currentY + 5, TITLE_COLOR, true);

            int lineY = currentY + 18;
            for (int i = 0; i < maxLines; i++) {
                RichTextRenderer.drawLine(g, font, wrapped.get(i), baseX + 6, lineY);
                lineY += lineH;
            }
            if (wrapped.size() > maxLines) {
                g.drawString(font, Component.translatable("jea.hud.more").getString(), baseX + 6, lineY, HINT_COLOR, false);
            }
        }
    }

    private static void drawCard(GuiGraphics g, int x, int y, int w, int h, int accentColor) {
        g.fill(x, y, x + w, y + h, BG_COLOR);
        g.fill(x, y, x + 2, y + h, accentColor);
        g.fill(x, y, x + w, y + 1, 0x66FFFFFF);
        g.fill(x, y + h - 1, x + w, y + h, 0x44000000);
    }
}
