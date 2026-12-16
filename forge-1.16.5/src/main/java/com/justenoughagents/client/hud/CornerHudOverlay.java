package com.justenoughagents.client.hud;

import com.justenoughagents.agent.TaskTracker;
import com.justenoughagents.config.JeaClientConfig;
import com.justenoughagents.graph.GraphModel;
import com.justenoughagents.network.ClientSessionState;
import com.justenoughagents.storage.StorageAggregator;
import com.mojang.blaze3d.matrix.MatrixStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.AbstractGui;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.util.text.TranslationTextComponent;

import java.util.List;
import java.util.Map;

public final class CornerHudOverlay {
    private static long lastSnapMs = 0L;
    private static StorageAggregator.StorageSnapshot cachedSnap = StorageAggregator.StorageSnapshot.empty();

    private CornerHudOverlay() {
    }

    public static void render(MatrixStack ms, int screenW, int screenH) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.options.hideGui) return;
        if (mc.screen != null) return;

        FontRenderer font = mc.font;
        if (JeaClientConfig.HUD_SHOW_TASK_WINDOW.get()) {
            renderTaskPanelTopRight(ms, font, screenW, mc);
        }
        if (JeaClientConfig.HUD_SHOW_GRAPH_WINDOW.get()) {
            renderMiniGraphBottomRight(ms, font, screenW, screenH);
        }
    }

    private static void renderTaskPanelTopRight(MatrixStack ms, FontRenderer font, int screenW, Minecraft mc) {
        TaskTracker.TaskDocument task = TaskTracker.getInstance().getActiveTask();
        if (task == null || task.materials().isEmpty()) return;

        long now = System.currentTimeMillis();
        if (now - lastSnapMs > 2000L) {
            lastSnapMs = now;
            StorageAggregator.StorageSnapshot srv = ClientSessionState.getInstance().getServerStorageSnapshot();
            cachedSnap = !srv.totals().isEmpty() ? srv : StorageAggregator.collect(mc.player, 16);
        }

        List<TaskTracker.MaterialProgress> progress = TaskTracker.evaluateProgress(task, cachedSnap);
        int completeCount = 0;
        for (TaskTracker.MaterialProgress mp : progress) {
            if (mp.isComplete()) completeCount++;
        }
        int pctNum = progress.isEmpty() ? 100 : (int) Math.round((completeCount * 100.0) / progress.size());

        int maxRows = Math.min(progress.size(), 8);
        int boxW = 204;
        int boxH = 26 + maxRows * 12 + (progress.size() > maxRows ? 10 : 4);
        int x = screenW - boxW - 8;
        int y = 8;

        AbstractGui.fill(ms, x, y, x + boxW, y + boxH, 0xCC0F1420);
        AbstractGui.fill(ms, x, y, x + boxW, y + 2, 0xFF34D399);
        AbstractGui.fill(ms, x, y + boxH - 1, x + boxW, y + boxH, 0xFF28334B);
        AbstractGui.fill(ms, x, y, x + 1, y + boxH, 0xFF28334B);
        AbstractGui.fill(ms, x + boxW - 1, y, x + boxW, y + boxH, 0xFF28334B);

        String header = "Task: " + trim(font, task.title(), boxW - 56);
        font.draw(ms, header, x + 6, y + 6, 0xFF34D399);
        String pct = pctNum + "%";
        font.draw(ms, pct, x + boxW - font.width(pct) - 6, y + 6, 0xFFFFFFFF);

        int ry = y + 20;
        for (int i = 0; i < maxRows; i++) {
            TaskTracker.MaterialProgress mp = progress.get(i);
            String badge = mp.primarySourceBadge().isEmpty() ? "" : (" [" + mp.primarySourceBadge() + "]");
            String countStr = mp.owned() + "/" + mp.goal().required() + badge;
            int color = mp.isComplete() ? 0xFF34D399 : (mp.owned() > 0 ? 0xFFFBBF24 : 0xFFE6ECF7);
            font.draw(ms, trim(font, mp.goal().label(), boxW - font.width(countStr) - 14), x + 6, ry, color);
            font.draw(ms, countStr, x + boxW - font.width(countStr) - 6, ry, color);
            ry += 12;
        }
        if (progress.size() > maxRows) {
            font.draw(ms, "+" + (progress.size() - maxRows) + " more...", x + 6, ry, 0xFF8C9BB8);
        }
    }

    private static void renderMiniGraphBottomRight(MatrixStack ms, FontRenderer font, int screenW, int screenH) {
        GraphModel.GraphDocument graph = GraphModel.GraphStore.getInstance().getActive();
        if (graph == null || graph.nodes().isEmpty()) return;

        int boxW = 204;
        int boxH = 114;
        int x = screenW - boxW - 8;
        int y = screenH - boxH - 8;

        AbstractGui.fill(ms, x, y, x + boxW, y + boxH, 0xCC0F1420);
        AbstractGui.fill(ms, x, y, x + boxW, y + 2, 0xFF4D6BFE);
        AbstractGui.fill(ms, x, y + boxH - 1, x + boxW, y + boxH, 0xFF28334B);
        AbstractGui.fill(ms, x, y, x + 1, y + boxH, 0xFF28334B);
        AbstractGui.fill(ms, x + boxW - 1, y, x + boxW, y + boxH, 0xFF28334B);

        String title = "Graph: " + trim(font, graph.title(), boxW - 44);
        font.draw(ms, title, x + 6, y + 6, 0xFF7B95FF);

        Map<String, GraphModel.NodeBox> layout = GraphModel.computeLayeredLayout(graph);
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
        for (GraphModel.NodeBox b : layout.values()) {
            if (b.x() < minX) minX = b.x();
            if (b.x() + b.width() > maxX) maxX = b.x() + b.width();
            if (b.y() < minY) minY = b.y();
            if (b.y() + b.height() > maxY) maxY = b.y() + b.height();
        }
        float spanX = Math.max(1f, (float) (maxX - minX));
        float spanY = Math.max(1f, (float) (maxY - minY));
        int innerX = x + 8;
        int innerY = y + 22;
        int innerW = boxW - 16;
        int innerH = boxH - 28;

        int drawn = 0;
        for (GraphModel.NodeBox b : layout.values()) {
            if (drawn++ >= 18) break;
            int nx = innerX + (int) (((b.x() - minX) / spanX) * Math.max(1, innerW - 28));
            int ny = innerY + (int) (((b.y() - minY) / spanY) * Math.max(1, innerH - 12));
            int color = b.node().category().getAccentColor();
            AbstractGui.fill(ms, nx, ny, nx + 28, ny + 10, color);
            font.draw(ms, trim(font, b.node().label(), 26), nx + 2, ny + 1, 0xFFFFFFFF);
        }
    }

    private static String trim(FontRenderer font, String text, int maxW) {
        if (text == null) return "";
        if (font.width(text) <= maxW) return text;
        return font.plainSubstrByWidth(text, Math.max(4, maxW - 6)) + "..";
    }
}
