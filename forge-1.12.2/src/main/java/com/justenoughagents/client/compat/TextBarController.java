package com.justenoughagents.client.compat;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiChat;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiTextField;
import net.minecraftforge.fml.common.Loader;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Allows AI models & MCP agents to type into 1.12.2 JEI search bar, active screen text fields,
 * or prefill Minecraft chat (never auto-sends) in pure Java 8.
 */
public final class TextBarController {
    private TextBarController() {
    }

    public static String typeIntoBar(String text, String target, boolean append) {
        if (text == null) return "Error: text must not be null.";
        final String sanitized = text.length() > 256 ? text.substring(0, 256) : text;
        final String mode = (target == null || target.trim().isEmpty()) ? "auto" : target.trim().toLowerCase(Locale.ROOT);
        try {
            final Minecraft mc = Minecraft.getMinecraft();
            if (mc == null) return "Client unavailable.";
            return mc.addScheduledTask(() -> executeOnClientThread(mc, sanitized, mode, append)).get(3, TimeUnit.SECONDS);
        } catch (Throwable t) {
            return "Failed to type in text bar: " + t.getMessage();
        }
    }

    private static String executeOnClientThread(Minecraft mc, String text, String mode, boolean append) {
        if ("screen".equals(mode)) {
            if (trySetActiveScreenTextField(mc.currentScreen, text, append)) {
                return "Typed '" + text + "' into active screen text bar.";
            }
            return "No active text field found on current screen.";
        }
        if ("jei".equals(mode)) {
            if (Loader.isModLoaded("jei") && trySetJeiFilter(text, append)) {
                return "Typed '" + text + "' into JEI search bar.";
            }
            return "JEI search bar unavailable.";
        }
        if ("auto".equals(mode)) {
            if (mc.currentScreen != null && !(mc.currentScreen instanceof GuiChat)
                    && trySetActiveScreenTextField(mc.currentScreen, text, append)) {
                return "Typed '" + text + "' into active screen text bar.";
            }
            if (Loader.isModLoaded("jei") && trySetJeiFilter(text, append)) {
                return "Typed '" + text + "' into JEI search bar.";
            }
        }
        // "chat" mode or "auto" fallback: prefill GuiChat (never auto-sends)
        if (append && mc.currentScreen instanceof GuiChat && trySetActiveScreenTextField(mc.currentScreen, text, true)) {
            return "Appended '" + text + "' to Minecraft chat bar (press Enter to send).";
        }
        mc.displayGuiScreen(new GuiChat(text));
        return "Opened Minecraft chat prefilled with '" + text + "' (press Enter to send).";
    }

    private static boolean trySetActiveScreenTextField(GuiScreen screen, String text, boolean append) {
        if (screen == null) return false;
        GuiTextField focused = null;
        GuiTextField firstVisible = null;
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
                        focused = tf;
                        break;
                    }
                    if (firstVisible == null) {
                        firstVisible = tf;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (focused != null) break;
            cls = cls.getSuperclass();
        }
        GuiTextField targetField = focused != null ? focused : firstVisible;
        if (targetField == null) return false;
        String nextVal = append ? (targetField.getText() + text) : text;
        targetField.setText(nextVal);
        targetField.setFocused(true);
        return true;
    }

    private static boolean trySetJeiFilter(String text, boolean append) {
        try {
            Class<?> internal = Class.forName("mezz.jei.Internal");
            Object runtime = internal.getMethod("getRuntime").invoke(null);
            if (runtime == null) return false;
            Object filter = runtime.getClass().getMethod("getIngredientFilter").invoke(runtime);
            if (filter == null) return false;
            String val = text;
            if (append) {
                Object prev = filter.getClass().getMethod("getFilterText").invoke(filter);
                if (prev instanceof String) val = ((String) prev) + text;
            }
            Method setFilter = filter.getClass().getMethod("setFilterText", String.class);
            setFilter.invoke(filter, val);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
