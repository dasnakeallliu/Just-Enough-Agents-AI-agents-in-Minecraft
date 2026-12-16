package com.justenoughagents.client.compat;

import com.justenoughagents.network.JeaNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiChat;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Allows the AI agent to type into 1.7.10 NEI search bar or prefill GuiChat (never auto-sends).
 */
public final class TextBarController {
    private TextBarController() {
    }

    public static String typeIntoBar(final String text, String target, final boolean append) {
        final String safeText = text == null ? "" : text;
        final String mode = (target == null || target.trim().isEmpty()) ? "auto" : target.trim().toLowerCase();
        if ("auto".equals(mode) || "nei".equals(mode)) {
            if (tryTypeIntoNei(safeText, append)) {
                return "Typed into NEI search bar: " + safeText;
            }
            if ("nei".equals(mode)) return "NEI search bar not available.";
        }
        JeaNetwork.runOnClientThread(new Runnable() {
            @Override
            public void run() {
                Minecraft.getMinecraft().displayGuiScreen(new GuiChat(safeText));
            }
        });
        return "Prefilled Minecraft 1.7.10 chat bar (not sent): " + safeText;
    }

    private static boolean tryTypeIntoNei(String text, boolean append) {
        try {
            Class<?> lm = Class.forName("codechicken.nei.LayoutManager");
            Field sf = lm.getField("searchField");
            Object searchField = sf.get(null);
            if (searchField == null) return false;
            String value = text;
            if (append) {
                Method getText = searchField.getClass().getMethod("text");
                Object cur = getText.invoke(searchField);
                if (cur != null) value = cur.toString() + text;
            }
            Method setText = searchField.getClass().getMethod("setText", String.class);
            setText.invoke(searchField, value);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
