package com.justenoughagents.client.hud;

import com.justenoughagents.agent.TaskTracker;
import com.justenoughagents.config.JeaClientConfig;
import com.justenoughagents.graph.GraphModel;
import com.justenoughagents.network.ClientSessionState;
import com.justenoughagents.network.JeaNetwork;
import com.justenoughagents.storage.StorageAggregator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraftforge.client.gui.overlay.ForgeGui;
import net.minecraftforge.client.gui.overlay.IGuiOverlay;

import java.util.List;
import java.util.Map;

/**
 * Dedicated corner HUD overlay windows:
 * 1. Top-Right Corner ("higher right angle"): Active Task Tracker with live material counts
 *    (Modded Storage Systems > Player Inventory > Nearby Chests, Lootr excluded) and step checklist.
 * 2. Bottom-Right Corner ("lower right angle"): Compact auto-fitted Mini Graph preview of the active
 *    JEA Graph (crafting tree / factory plan / tech tree).
 */
public final class CornerHudOverlay implements IGuiOverlay {
    public static final CornerHudOverlay INSTANCE = new CornerHudOverlay();

    private static final int COL_BG = 0xCC0D121D;
    private static final int COL_HEADER = 0xDD141B2B;
    private static final int COL_BORDER = 0xFF263147;
    private static final int COL_ACCENT = 0xFF4D6BFE;
    private static final int COL_GREEN = 0xFF34D399;
    private static final int COL_AMBER = 0xFFFBBF24;
    private static final int COL_TEXT = 0xFFF1F5F9;
    private static final int COL_MUTED = 0xFF94A3B8;

    private long lastStorageSyncMs = 0L;
    private StorageAggregator.StorageSnapshot cachedClientSnap = StorageAggregator.StorageSnapshot.empty();

    private CornerHudOverlay() {
    }

    @Override
    public void render(ForgeGui gui, GuiGraphics g, float partialTick, int screenWidth, int screenHeight) {
        if (!JeaClientConfig.HUD_ENABLED.get()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.options.hideGui || mc.screen != null) {
            return;
        }

        // 1. Top-Right Corner: Active Task Window
        TaskTracker.TaskDocument task = TaskTracker.getInstance().getActiveTask();
        if (task != null && JeaClientConfig.HUD_SHOW_TASK_WINDOW.get()) {
            renderTaskWindow(mc, g, task, screenWidth);
        }

        // 2. Bottom-Right Corner: Active Mini Graph Window
        GraphModel.GraphDocument graph = GraphModel.GraphStore.getInstance().getActive();
        if (graph != null && !graph.nodes().isEmpty() && JeaClientConfig.HUD_SHOW_GRAPH_WINDOW.get()) {
            renderMiniGraphWindow(mc, g, graph, screenWidth, screenHeight);
        }
    }

    private void renderTaskWindow(Minecraft mc, GuiGraphics g, TaskTracker.TaskDocument task, int screenWidth) {
        long now = System.currentTimeMillis();
        if (now - lastStorageSyncMs >= 1000L) {
            lastStorageSyncMs = now;
            try {
                if (mc.getConnection() != null) {
                    JeaNetwork.sendToServer(new JeaNetwork.StorageSyncRequestPacket());
                }
            } catch (Exception ignored) {
            }
            StorageAggregator.StorageSnapshot serverSnap = ClientSessionState.getInstance().getServerStorageSnapshot();
            if (serverSnap != null && !serverSnap.totals().isEmpty()) {
                cachedClientSnap = serverSnap;
            } else if (mc.player != null) {
                cachedClientSnap = StorageAggregator.collect(mc.player, 16);
            }
        }

        List<TaskTracker.MaterialProgress> materials = TaskTracker.evaluateProgress(task, cachedClientSnap);
        List<TaskTracker.StepGoal> steps = task.steps();

        int maxMatRows = Math.min(materials.size(), 7);
        int maxStepRows = Math.min(steps.size(), 4);
        int extraMat = Math.max(0, materials.size() - maxMatRows);
        int extraStep = Math.max(0, steps.size() - maxStepRows);

        int cardW = 198;
        int cardH = 26
                + (maxMatRows * 11) + (extraMat > 0 ? 10 : 0)
                + (maxStepRows > 0 ? 4 + (maxStepRows * 10) + (extraStep > 0 ? 10 : 0) : 0)
                + 4;
        int x = screenWidth - cardW - 6;
        int y = 6;

        // Card shell
        g.fill(x - 1, y - 1, x + cardW + 1, y + cardH + 1, COL_BORDER);
        g.fill(x, y, x + cardW, y + cardH, COL_BG);
        g.fill(x, y, x + cardW, y + 16, COL_HEADER);
        g.fill(x, y, x + cardW, y + 2, COL_ACCENT);

        Font font = mc.font;
        int doneCount = 0;
        int totalGoals = materials.size() + steps.size();
        for (TaskTracker.MaterialProgress mp : materials) {
            if (mp.isComplete()) doneCount++;
        }
        for (TaskTracker.StepGoal s : steps) {
            if (s.done()) doneCount++;
        }

        String ratio = totalGoals > 0 ? (doneCount + "/" + totalGoals) : "";
        int ratioW = font.width(ratio);
        String title = font.plainSubstrByWidth(task.title(), cardW - ratioW - 14);
        g.drawString(font, title, x + 5, y + 5, COL_TEXT, true);
        if (!ratio.isEmpty()) {
            g.drawString(font, ratio, x + cardW - ratioW - 5, y + 5,
                    doneCount == totalGoals ? COL_GREEN : COL_AMBER, false);
        }

        // Thin progress bar below header
        int barY = y + 18;
        int barW = cardW - 10;
        g.fill(x + 5, barY, x + 5 + barW, barY + 3, COL_BORDER);
        if (totalGoals > 0) {
            int fillW = (int) Math.round((double) barW * doneCount / totalGoals);
            g.fill(x + 5, barY, x + 5 + fillW, barY + 3, doneCount == totalGoals ? COL_GREEN : COL_ACCENT);
        }

        int rowY = y + 24;
        for (int i = 0; i < maxMatRows; i++) {
            TaskTracker.MaterialProgress mp = materials.get(i);
            boolean ok = mp.isComplete();
            String badge = mp.primarySourceBadge().isEmpty() ? "" : " [" + mp.primarySourceBadge() + "]";
            String countStr = mp.owned() + "/" + mp.goal().required() + badge;
            int countW = font.width(countStr);
            String prefix = ok ? "v " : "- ";
            String name = font.plainSubstrByWidth(prefix + mp.goal().label(), cardW - countW - 14);
            g.drawString(font, name, x + 5, rowY, ok ? COL_GREEN : COL_TEXT, false);
            g.drawString(font, countStr, x + cardW - countW - 5, rowY, ok ? COL_GREEN : COL_AMBER, false);
            rowY += 11;
        }
        if (extraMat > 0) {
            g.drawString(font, "+" + extraMat + " more items...", x + 5, rowY, COL_MUTED, false);
            rowY += 10;
        }

        if (maxStepRows > 0) {
            rowY += 3;
            for (int i = 0; i < maxStepRows; i++) {
                TaskTracker.StepGoal step = steps.get(i);
                String line = (step.done() ? "[x] " : "[ ] ") + step.text();
                g.drawString(font, font.plainSubstrByWidth(line, cardW - 10), x + 5, rowY,
                        step.done() ? COL_GREEN : COL_MUTED, false);
                rowY += 10;
            }
            if (extraStep > 0) {
                g.drawString(font, "+" + extraStep + " more steps...", x + 5, rowY, COL_MUTED, false);
            }
        }
    }

    private void renderMiniGraphWindow(Minecraft mc, GuiGraphics g, GraphModel.GraphDocument doc, int screenWidth, int screenHeight) {
        int cardW = 204;
        int cardH = 112;
        int x = screenWidth - cardW - 6;
        int y = screenHeight - cardH - 6;

        // Card shell
        g.fill(x - 1, y - 1, x + cardW + 1, y + cardH + 1, COL_BORDER);
        g.fill(x, y, x + cardW, y + cardH, COL_BG);
        g.fill(x, y, x + cardW, y + 16, COL_HEADER);
        g.fill(x, y, x + cardW, y + 2, COL_ACCENT);

        Font font = mc.font;
        String hint = "[J]";
        int hintW = font.width(hint);
        String graphPrefix = net.minecraft.network.chat.Component.translatable("jea.tab.graph").getString();
        String header = font.plainSubstrByWidth(graphPrefix + ": " + doc.title(), cardW - hintW - 14);
        g.drawString(font, header, x + 5, y + 5, COL_TEXT, true);
        g.drawString(font, hint, x + cardW - hintW - 5, y + 5, COL_MUTED, false);

        int canvasX = x + 3;
        int canvasY = y + 18;
        int canvasW = cardW - 6;
        int canvasH = cardH - 21;

        Map<String, GraphModel.NodeBox> layout = GraphModel.computeLayeredLayout(doc);
        if (layout.isEmpty()) return;

        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE;
        for (GraphModel.NodeBox box : layout.values()) {
            minX = Math.min(minX, box.x());
            minY = Math.min(minY, box.y());
            maxX = Math.max(maxX, box.x() + box.width());
            maxY = Math.max(maxY, box.y() + box.height());
        }
        float graphW = Math.max(1f, (maxX - minX) + 16f);
        float graphH = Math.max(1f, (maxY - minY) + 16f);
        float scale = Math.min(0.65f, Math.min(canvasW / graphW, canvasH / graphH));
        float offsetX = canvasX + (canvasW - (maxX - minX) * scale) / 2f - minX * scale;
        float offsetY = canvasY + (canvasH - (maxY - minY) * scale) / 2f - minY * scale;

        g.enableScissor(canvasX, canvasY, canvasX + canvasW, canvasY + canvasH);
        g.pose().pushPose();
        g.pose().translate(offsetX, offsetY, 0);
        g.pose().scale(scale, scale, 1.0f);

        // Draw edges
        for (GraphModel.GraphEdge edge : doc.edges()) {
            GraphModel.NodeBox from = layout.get(edge.from());
            GraphModel.NodeBox to = layout.get(edge.to());
            if (from == null || to == null) continue;
            int x1 = from.x() + from.width() / 2;
            int y1 = from.y() + from.height();
            int x2 = to.x() + to.width() / 2;
            int y2 = to.y();
            int midY = (y1 + y2) / 2;
            g.fill(x1 - 1, Math.min(y1, midY), x1 + 1, Math.max(y1, midY), 0xFF64748B);
            g.fill(Math.min(x1, x2), midY - 1, Math.max(x1, x2), midY + 1, 0xFF64748B);
            g.fill(x2 - 1, Math.min(midY, y2), x2 + 1, Math.max(midY, y2), 0xFF64748B);
        }

        // Draw compact node cards
        for (GraphModel.NodeBox box : layout.values()) {
            int nx = box.x();
            int ny = box.y();
            int nw = box.width();
            int nh = box.height();
            int accent = box.node().category().getAccentColor();
            g.fill(nx - 1, ny - 1, nx + nw + 1, ny + nh + 1, COL_BORDER);
            g.fill(nx, ny, nx + nw, ny + nh, 0xFF171E2E);
            g.fill(nx, ny, nx + nw, ny + 3, accent);
            String lbl = font.plainSubstrByWidth(box.node().label(), nw - 8);
            g.drawString(font, lbl, nx + 4, ny + 7, COL_TEXT, false);
        }

        g.pose().popPose();
        g.disableScissor();
    }
}
