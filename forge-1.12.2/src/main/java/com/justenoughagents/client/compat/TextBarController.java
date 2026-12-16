package com.justenoughagents.client.compat;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiChat;
import net.minecraftforge.fml.common.Loader;

import java.lang.reflect.Method;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Allows AI models & MCP agents to type into 1.12.2 JEI search bar or prefill Minecraft chat (Java 8).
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
        if ("jei".equals(mode) || ("auto".equals(mode) && Loader.isModLoaded("jei"))) {
            if (trySetJeiFilter(text, append)) {
                return "Typed '" + text + "' into JEI search bar.";
            }
            if ("jei".equals(mode)) return "JEI search bar unavailable.";
        }
        mc.displayGuiScreen(new GuiChat(text));
        return "Opened Minecraft chat prefilled with '" + text + "' (press Enter to send).";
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
