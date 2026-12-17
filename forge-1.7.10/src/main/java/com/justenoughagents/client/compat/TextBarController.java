package com.justenoughagents.client.compat;

import com.justenoughagents.network.JeaNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiChat;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiTextField;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Allows the AI agent to type into 1.7.10 NEI search bar, an active GuiTextField,
 * or prefill GuiChat (never auto-sends). Pure Java 8, client-thread safe.
 */
public final class TextBarController {
    private TextBarController() {
    }

    public static String typeIntoBar(final String text, String target, final boolean append) {
        final String safeText = text == null ? "" : text;
        final String mode = (target == null || target.trim().isEmpty()) ? "auto" : target.trim().toLowerCase(Locale.ROOT);

        final CompletableFuture<String> future = new CompletableFuture<String>();
        JeaNetwork.runOnClientThread(new Runnable() {
            @Override
            public void run() {
                try {
                    future.complete(typeOnClientThread(safeText, mode, append));
                } catch (Throwable t) {
                    future.complete("Text bar typing failed: " + t.getMessage());
                }
            }
        });
        try {
            return future.get(3, TimeUnit.SECONDS);
        } catch (Throwable ignored) {
            return "Queued text bar typing (" + mode + "): " + safeText;
        }
    }

    private static String typeOnClientThread(String safeText, String mode, boolean append) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null) return "Minecraft client unavailable.";

        if ("field".equals(mode) || "screen".equals(mode)) {
            if (tryTypeIntoActiveGuiTextField(mc.currentScreen, safeText, append, false)) {
                return "Typed into active GuiTextField: " + safeText;
            }
            return "No active GuiTextField found on current screen.";
        }

        if ("nei".equals(mode)) {
            if (tryTypeIntoNei(safeText, append)) {
                return "Typed into NEI search bar: " + safeText;
            }
            return "NEI search bar not available.";
        }

        if ("auto".equals(mode)) {
            // 1. Prefer NEI search bar when available
            if (tryTypeIntoNei(safeText, append)) {
                return "Typed into NEI search bar: " + safeText;
            }
            // 2. Otherwise check a focused GuiTextField on the current screen
            if (tryTypeIntoActiveGuiTextField(mc.currentScreen, safeText, append, true)) {
                return "Typed into focused GuiTextField: " + safeText;
            }
        }

        // 3. Prefill GuiChat (never auto-sends!)
        if (mc.currentScreen instanceof GuiChat) {
            if (tryTypeIntoActiveGuiTextField(mc.currentScreen, safeText, append, false)) {
                return "Prefilled open Minecraft 1.7.10 chat bar (not sent): " + safeText;
            }
        }
        mc.displayGuiScreen(new GuiChat(safeText));
        return "Prefilled Minecraft 1.7.10 chat bar (not sent): " + safeText;
    }

    private static boolean tryTypeIntoActiveGuiTextField(GuiScreen screen, String text, boolean append, boolean requireFocused) {
        if (screen == null) return false;
        GuiTextField fallback = null;
        Class<?> cls = screen.getClass();
        while (cls != null && cls != Object.class) {
            Field[] fields = cls.getDeclaredFields();
            for (Field f : fields) {
                if (!GuiTextField.class.isAssignableFrom(f.getType())) continue;
                try {
                    f.setAccessible(true);
                    Object val = f.get(screen);
                    if (!(val instanceof GuiTextField)) continue;
                    GuiTextField tf = (GuiTextField) val;
                    if (!tf.getVisible()) continue;
                    if (tf.isFocused()) {
                        applyToTextField(tf, text, append);
                        return true;
                    }
                    if (!requireFocused && fallback == null) {
                        fallback = tf;
                    }
                } catch (Throwable ignored) {
                }
            }
            cls = cls.getSuperclass();
        }
        if (fallback != null) {
            applyToTextField(fallback, text, append);
            return true;
        }
        return false;
    }

    private static void applyToTextField(GuiTextField tf, String text, boolean append) {
        String existing = tf.getText();
        String next = (append && existing != null) ? (existing + text) : text;
        tf.setText(next);
        tf.setCursorPositionEnd();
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
