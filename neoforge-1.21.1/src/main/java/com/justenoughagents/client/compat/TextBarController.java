package com.justenoughagents.client.compat;

import com.justenoughagents.client.gui.JeaMainScreen;
import com.justenoughagents.client.gui.QuickAskScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.neoforged.fml.ModList;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Client-side helper allowing AI models & MCP agents to assist the player by typing text into
 * JEI's search bar, EMI's search bar, active screen EditBoxes (Creative search, AE2/RS terminals,
 * anvils, etc.), or prefilling Minecraft's chat bar (never auto-sending).
 */
public final class TextBarController {
    private TextBarController() {
    }

    public static String typeIntoBar(String text, String target, boolean append) {
        if (text == null) {
            return "Error: text must not be null.";
        }
        String sanitized = text.length() > 256 ? text.substring(0, 256) : text;
        String mode = (target == null || target.isBlank()) ? "auto" : target.trim().toLowerCase(Locale.ROOT);

        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null) {
                return "Client text bars are unavailable on a dedicated server.";
            }
            if (mc.isSameThread()) {
                return executeOnClientThread(mc, sanitized, mode, append);
            }
            return mc.submit(() -> executeOnClientThread(mc, sanitized, mode, append)).get(3, TimeUnit.SECONDS);
        } catch (Throwable t) {
            return "Failed to type in text bar: " + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
        }
    }

    private static String executeOnClientThread(Minecraft mc, String text, String mode, boolean append) {
        return switch (mode) {
            case "jei" -> trySetJeiSearch(text, append)
                    ? "Typed '" + text + "' into the JEI search bar."
                    : "JEI is not loaded or its search filter is currently unavailable.";
            case "emi" -> trySetEmiSearch(text, append)
                    ? "Typed '" + text + "' into the EMI search bar."
                    : "EMI is not loaded or its search bar is currently unavailable.";
            case "screen" -> tryTypeInActiveScreenBox(mc.screen, text, append, false);
            case "chat" -> {
                mc.setScreen(new ChatScreen(text));
                yield "Opened Minecraft chat bar prefilled with '" + text + "' (not sent — press Enter to send).";
            }
            default -> {
                // Auto mode: 1) active non-JEA screen EditBox -> 2) JEI search -> 3) EMI search -> 4) Chat bar prefill
                if (mc.screen != null && !(mc.screen instanceof JeaMainScreen) && !(mc.screen instanceof QuickAskScreen)) {
                    String screenRes = tryTypeInActiveScreenBox(mc.screen, text, append, true);
                    if (screenRes != null) {
                        yield screenRes;
                    }
                }
                if (trySetJeiSearch(text, append)) {
                    yield "Typed '" + text + "' into the JEI search bar.";
                }
                if (trySetEmiSearch(text, append)) {
                    yield "Typed '" + text + "' into the EMI search bar.";
                }
                mc.setScreen(new ChatScreen(text));
                yield "Opened Minecraft chat bar prefilled with '" + text + "' (not sent — press Enter to send).";
            }
        };
    }

    private static String tryTypeInActiveScreenBox(Screen screen, String text, boolean append, boolean returnNullOnMiss) {
        if (screen == null) {
            return returnNullOnMiss ? null : "No active screen with a text box is currently open.";
        }
        EditBox targetBox = null;
        if (screen.getFocused() instanceof EditBox focused && focused.isVisible()) {
            targetBox = focused;
        } else {
            for (GuiEventListener child : screen.children()) {
                if (child instanceof EditBox box && box.isVisible()) {
                    targetBox = box;
                    break;
                }
            }
        }
        if (targetBox == null) {
            return returnNullOnMiss ? null : "No visible text input box found on " + screen.getClass().getSimpleName() + ".";
        }
        String nextVal = append ? (targetBox.getValue() + text) : text;
        targetBox.setValue(nextVal);
        targetBox.setFocused(true);
        return "Typed '" + nextVal + "' into text box on " + screen.getClass().getSimpleName() + ".";
    }

    private static boolean trySetJeiSearch(String text, boolean append) {
        try {
            if (ModList.get() == null || !ModList.get().isLoaded("jei")) {
                return false;
            }
            Class<?> internal = Class.forName("mezz.jei.common.Internal");
            Object runtime = null;
            try {
                Method getOpt = internal.getMethod("getOptionalJeiRuntime");
                Object opt = getOpt.invoke(null);
                if (opt instanceof Optional<?> optional && optional.isPresent()) {
                    runtime = optional.get();
                }
            } catch (NoSuchMethodException ignored) {
                Method getRt = internal.getMethod("getJeiRuntime");
                runtime = getRt.invoke(null);
            }
            if (runtime == null) {
                return false;
            }
            Method getFilter = runtime.getClass().getMethod("getIngredientFilter");
            Object filter = getFilter.invoke(runtime);
            if (filter == null) return false;

            String finalVal = text;
            if (append) {
                try {
                    Method getText = filter.getClass().getMethod("getFilterText");
                    Object prev = getText.invoke(filter);
                    if (prev instanceof String s) finalVal = s + text;
                } catch (Throwable ignored) {
                }
            }
            Method setFilter = filter.getClass().getMethod("setFilterText", String.class);
            setFilter.invoke(filter, finalVal);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean trySetEmiSearch(String text, boolean append) {
        try {
            if (ModList.get() == null || !ModList.get().isLoaded("emi")) {
                return false;
            }
            Class<?> mgr = Class.forName("dev.emi.emi.screen.EmiScreenManager");
            Field searchField = mgr.getField("search");
            Object search = searchField.get(null);
            if (search == null) return false;

            String finalVal = text;
            if (append) {
                try {
                    Method getVal = search.getClass().getMethod("getValue");
                    Object prev = getVal.invoke(search);
                    if (prev instanceof String s) finalVal = s + text;
                } catch (Throwable ignored) {
                }
            }
            Method setVal = search.getClass().getMethod("setValue", String.class);
            setVal.invoke(search, finalVal);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
