package com.justenoughagents.client.hud;

import com.justenoughagents.agent.TargetInspector;
import com.justenoughagents.agent.TaskTracker;
import com.justenoughagents.client.gui.RichTextRenderer;
import com.justenoughagents.compat.GregTech5MetaItemSupport;
import com.justenoughagents.config.JeaConfig;
import com.justenoughagents.graph.GraphModel;
import com.justenoughagents.network.ClientSessionState;
import com.justenoughagents.network.JeaNetwork;
import com.justenoughagents.storage.StorageAggregator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.renderer.entity.RenderItem;
import net.minecraft.client.resources.I18n;
import org.lwjgl.opengl.GL11;

import java.util.List;
import java.util.Map;

/**
 * Unified Minecraft 1.7.10 HUD overlay rendering (GL11):
 * 1. Crosshair Sight HUD + Inline Quick-Ask Answer Card
 * 2. Top-Right Corner: Live Task Tracker HUD
 * 3. Bottom-Right Corner: Mini Graph Preview HUD
 */
public final class SightAndCornerHudOverlay {
    private static final int COL_BG = 0xCC0D121D;
    private static final int COL_HEADER = 0xDD141B2B;
    private static final int COL_BORDER = 0xFF263147;
    private static final int COL_ACCENT = 0xFF4D6BFE;
    private static final int COL_GREEN = 0xFF34D399;
    private static final int COL_AMBER = 0xFFFBBF24;
    private static final int COL_TEXT = 0xFFF1F5F9;
    private static final int COL_MUTED = 0xFF94A3B8;

    private static final RenderItem ITEM_RENDERER = new RenderItem();
    private static TargetInspector.TargetInfo cachedTarget;
    private static long lastRaycastMs = 0L;
    private static long lastStorageSyncMs = 0L;
    private static StorageAggregator.StorageSnapshot cachedSnap = StorageAggregator.StorageSnapshot.empty();

    private SightAndCornerHudOverlay() {
    }

    @SuppressWarnings("unchecked")
    public static void render(Minecraft mc, ScaledResolution res) {
        if (!JeaConfig.hudEnabled || mc.thePlayer == null || mc.theWorld == null || mc.gameSettings.hideGUI || mc.currentScreen != null) {
            return;
        }
        int sw = res.getScaledWidth();
        int sh = res.getScaledHeight();
        FontRenderer font = mc.fontRenderer;
        long now = System.currentTimeMillis();

        GL11.glPushMatrix();
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);

        if (now - lastRaycastMs >= 100L) {
            cachedTarget = TargetInspector.inspectPlayerLook(mc.thePlayer, JeaConfig.inspectReach, false);
            lastRaycastMs = now;
        }
        ClientSessionState state = ClientSessionState.getInstance();
        boolean hasResp = !state.getHudResponseText().trim().isEmpty()
                && (state.isBusy() || (now - state.getHudResponseTimestampMs()) < JeaConfig.hudResponseTtlSeconds * 1000L);

        int baseX = (sw / 2) + JeaConfig.hudOffsetX;
        int currentY = Math.max(6, (sh / 2) + JeaConfig.hudOffsetY);
        int cardW = 195;
        if (baseX + cardW > sw - 6) baseX = (sw / 2) - cardW - 18;

        if (cachedTarget != null) {
            int boxH = 40;
            drawCard(baseX, currentY, cardW, boxH, COL_ACCENT);
            int textX = baseX + 6;
            if (!GregTech5MetaItemSupport.isEmpty(cachedTarget.iconStack())) {
                GL11.glEnable(GL11.GL_DEPTH_TEST);
                RenderHelper.enableGUIStandardItemLighting();
                try {
                    ITEM_RENDERER.renderItemAndEffectIntoGUI(font, mc.getTextureManager(), cachedTarget.iconStack(), baseX + 4, currentY + 4);
                } catch (Throwable ignored) {
                }
                RenderHelper.disableStandardItemLighting();
                GL11.glDisable(GL11.GL_LIGHTING);
                GL11.glDisable(GL11.GL_DEPTH_TEST);
                GL11.glEnable(GL11.GL_BLEND);
                GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
                textX = baseX + 24;
            }
            font.drawStringWithShadow(font.trimStringToWidth(cachedTarget.displayName(), cardW - (textX - baseX) - 6),
                    textX, currentY + 5, 0xFFFFFF);
            if (!cachedTarget.isEntity()) {
                font.drawString(font.trimStringToWidth(cachedTarget.registryId(), cardW - (textX - baseX) - 6),
                        textX, currentY + 16, COL_MUTED);
            }
            font.drawString(I18n.format("jea.hud.hint"), baseX + 6, currentY + 28, 0x60A5FA);
            currentY += boxH + 4;
        }

        if (hasResp) {
            int respW = 224;
            if (baseX + respW > sw - 6) baseX = Math.max(6, sw - respW - 6);
            List<String> wrapped = RichTextRenderer.formatAndWrap(font, state.getHudResponseText(), respW - 12);
            int maxLines = Math.min(wrapped.size(), 9);
            int respH = 18 + (maxLines * 11) + (wrapped.size() > maxLines ? 12 : 4);
            if (currentY + respH > sh - 6) currentY = Math.max(6, sh - respH - 6);
            drawCard(baseX, currentY, respW, respH, state.isBusy() ? COL_AMBER : COL_GREEN);
            String hdr = (state.isBusy() ? "* " : "") + "JEA: " + state.getHudTitle();
            font.drawStringWithShadow(font.trimStringToWidth(hdr, respW - 12), baseX + 6, currentY + 5, 0xFFFFFF);
            int ly = currentY + 17;
            for (int i = 0; i < maxLines; i++) {
                RichTextRenderer.drawRichLine(mc, font, wrapped.get(i), baseX + 6, ly, respW - 12, 0xE2E8F0);
                ly += 11;
            }
            if (wrapped.size() > maxLines) {
                font.drawString(I18n.format("jea.hud.more"), baseX + 6, ly, 0x60A5FA);
            }
        }

        TaskTracker.TaskDocument task = TaskTracker.getInstance().getActiveTask();
        if (task != null && JeaConfig.hudShowTaskWindow) {
            renderTaskWindow(mc, font, task, sw, now);
        }

        GraphModel.GraphDocument graph = GraphModel.GraphStore.getInstance().getActive();
        if (graph != null && !graph.nodes().isEmpty() && JeaConfig.hudShowGraphWindow) {
            renderMiniGraphWindow(font, graph, sw, sh);
        }

        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glPopMatrix();
    }

    private static void renderTaskWindow(Minecraft mc, FontRenderer font, TaskTracker.TaskDocument task, int sw, long now) {
        if (now - lastStorageSyncMs >= 1000L) {
            lastStorageSyncMs = now;
            JeaNetwork.requestStorageSync();
            StorageAggregator.StorageSnapshot sSnap = ClientSessionState.getInstance().getServerStorageSnapshot();
            cachedSnap = (sSnap != null && !sSnap.totals().isEmpty()) ? sSnap : StorageAggregator.collect(mc.thePlayer, 16);
        }
        List<TaskTracker.MaterialProgress> mats = TaskTracker.evaluateProgress(task, cachedSnap);
        List<TaskTracker.StepGoal> steps = task.steps();
        int maxMats = Math.min(mats.size(), 7);
        int maxSteps = Math.min(steps.size(), 4);
        int cardW = 198;
        int cardH = 26 + (maxMats * 11) + (maxSteps > 0 ? 4 + (maxSteps * 10) : 0) + 4;
        int x = sw - cardW - 6;
        int y = 6;

        Gui.drawRect(x - 1, y - 1, x + cardW + 1, y + cardH + 1, COL_BORDER);
        Gui.drawRect(x, y, x + cardW, y + cardH, COL_BG);
        Gui.drawRect(x, y, x + cardW, y + 16, COL_HEADER);
        Gui.drawRect(x, y, x + cardW, y + 2, COL_ACCENT);

        int done = 0;
        int total = mats.size() + steps.size();
        for (TaskTracker.MaterialProgress mp : mats) if (mp.isComplete()) done++;
        for (TaskTracker.StepGoal s : steps) if (s.done()) done++;

        String ratio = total > 0 ? (done + "/" + total) : "";
        int rw = font.getStringWidth(ratio);
        font.drawStringWithShadow(font.trimStringToWidth(task.title(), cardW - rw - 14), x + 5, y + 5, COL_TEXT);
        if (!ratio.isEmpty()) font.drawString(ratio, x + cardW - rw - 5, y + 5, done == total ? COL_GREEN : COL_AMBER);

        int barY = y + 18, barW = cardW - 10;
        Gui.drawRect(x + 5, barY, x + 5 + barW, barY + 3, COL_BORDER);
        if (total > 0) {
            int fillW = (int) Math.round((double) barW * done / total);
            Gui.drawRect(x + 5, barY, x + 5 + fillW, barY + 3, done == total ? COL_GREEN : COL_ACCENT);
        }

        int rowY = y + 24;
        for (int i = 0; i < maxMats; i++) {
            TaskTracker.MaterialProgress mp = mats.get(i);
            boolean ok = mp.isComplete();
            String badge = mp.primarySourceBadge().isEmpty() ? "" : " [" + mp.primarySourceBadge() + "]";
            String cnt = mp.owned() + "/" + mp.goal().required() + badge;
            int cw = font.getStringWidth(cnt);
            font.drawString(font.trimStringToWidth((ok ? "v " : "- ") + mp.goal().label(), cardW - cw - 14),
                    x + 5, rowY, ok ? COL_GREEN : COL_TEXT);
            font.drawString(cnt, x + cardW - cw - 5, rowY, ok ? COL_GREEN : COL_AMBER);
            rowY += 11;
        }
        if (maxSteps > 0) {
            rowY += 3;
            for (int i = 0; i < maxSteps; i++) {
                TaskTracker.StepGoal s = steps.get(i);
                font.drawString(font.trimStringToWidth((s.done() ? "[x] " : "[ ] ") + s.text(), cardW - 10),
                        x + 5, rowY, s.done() ? COL_GREEN : COL_MUTED);
                rowY += 10;
            }
        }
    }

    private static void renderMiniGraphWindow(FontRenderer font, GraphModel.GraphDocument doc, int sw, int sh) {
        int cardW = 204, cardH = 112;
        int x = sw - cardW - 6;
        int y = sh - cardH - 6;

        Gui.drawRect(x - 1, y - 1, x + cardW + 1, y + cardH + 1, COL_BORDER);
        Gui.drawRect(x, y, x + cardW, y + cardH, COL_BG);
        Gui.drawRect(x, y, x + cardW, y + 16, COL_HEADER);
        Gui.drawRect(x, y, x + cardW, y + 2, COL_ACCENT);

        String prefix = I18n.format("jea.tab.graph");
        font.drawStringWithShadow(font.trimStringToWidth(prefix + ": " + doc.title(), cardW - 28), x + 5, y + 5, COL_TEXT);
        font.drawString("[J]", x + cardW - 20, y + 5, COL_MUTED);

        Map<String, GraphModel.NodeBox> layout = GraphModel.computeLayeredLayout(doc);
        if (layout.isEmpty()) return;

        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE;
        for (GraphModel.NodeBox b : layout.values()) {
            minX = Math.min(minX, b.x()); minY = Math.min(minY, b.y());
            maxX = Math.max(maxX, b.x() + b.width()); maxY = Math.max(maxY, b.y() + b.height());
        }
        int canvasX = x + 4, canvasY = y + 18, canvasW = cardW - 8, canvasH = cardH - 22;
        float gw = Math.max(1f, (maxX - minX) + 16f);
        float gh = Math.max(1f, (maxY - minY) + 16f);
        float scale = Math.min(0.60f, Math.min(canvasW / gw, canvasH / gh));
        float ox = canvasX + (canvasW - (maxX - minX) * scale) / 2f - minX * scale;
        float oy = canvasY + (canvasH - (maxY - minY) * scale) / 2f - minY * scale;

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
            Gui.drawRect(b.x(), b.y(), b.x() + b.width(), b.y() + b.height(), 0xFF171E2E);
            Gui.drawRect(b.x(), b.y(), b.x() + b.width(), b.y() + 3, b.node().category().getAccentColor());
            font.drawString(font.trimStringToWidth(b.node().label(), b.width() - 8), b.x() + 4, b.y() + 7, COL_TEXT);
        }
        GL11.glPopMatrix();
    }

    private static void drawCard(int x, int y, int w, int h, int accent) {
        Gui.drawRect(x, y, x + w, y + h, COL_BG);
        Gui.drawRect(x, y, x + 2, y + h, accent);
        Gui.drawRect(x, y, x + w, y + 1, 0x66FFFFFF);
        Gui.drawRect(x, y + h - 1, x + w, y + h, 0x44000000);
    }
}
