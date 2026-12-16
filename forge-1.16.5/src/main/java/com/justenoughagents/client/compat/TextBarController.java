package com.justenoughagents.client.compat;

import com.justenoughagents.util.Java8Compat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.IGuiEventListener;
import net.minecraft.client.gui.screen.ChatScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.TextFieldWidget;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Locale;

public final class TextBarController {
    private TextBarController() {
    }

    public static String typeIntoBar(String target, String text, boolean append, boolean openChatIfClosed) {
        final String normTarget = target == null ? "auto" : target.trim().toLowerCase(Locale.ROOT);
        final String safeText = text == null ? "" : text;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return "Minecraft client unavailable.";

        if ("jei".equals(normTarget) || "emi".equals(normTarget) || "jei_search".equals(normTarget)) {
            if (trySetJeiSearch(safeText, append)) {
                return "Typed into JEI search bar: " + safeText;
            }
            return "JEI search bar is not currently available.";
        }

        if ("chat".equals(normTarget)) {
            if (!(mc.screen instanceof ChatScreen)) {
                if (!openChatIfClosed) return "Chat screen is not open.";
                mc.setScreen(new ChatScreen(safeText));
                return "Opened chat bar with: " + safeText;
            }
            TextFieldWidget chatBox = findFirstTextField(mc.screen);
            if (chatBox != null) {
                setWidgetValue(chatBox, safeText, append);
                return "Typed into chat bar: " + safeText;
            }
            return "Could not locate chat input field.";
        }

        Screen current = mc.screen;
        if (current != null) {
            IGuiEventListener focused = current.getFocused();
            if (focused instanceof TextFieldWidget) {
                setWidgetValue((TextFieldWidget) focused, safeText, append);
                return "Typed into focused text bar: " + safeText;
            }
            TextFieldWidget first = findFirstTextField(current);
            if (first != null) {
                setWidgetValue(first, safeText, append);
                return "Typed into active screen text bar: " + safeText;
            }
            if (trySetJeiSearch(safeText, append)) {
                return "Typed into JEI search bar: " + safeText;
            }
        }

        if (openChatIfClosed) {
            mc.setScreen(new ChatScreen(safeText));
            return "Opened chat bar with: " + safeText;
        }
        return "No active text bar found.";
    }

    private static void setWidgetValue(TextFieldWidget box, String text, boolean append) {
        String updated = append ? box.getValue() + text : text;
        box.setValue(updated);
        box.setFocus(true);
    }

    private static TextFieldWidget findFirstTextField(Screen screen) {
        if (screen == null) return null;
        try {
            List<? extends IGuiEventListener> children = screen.children();
            for (IGuiEventListener child : children) {
                if (child instanceof TextFieldWidget) {
                    TextFieldWidget tf = (TextFieldWidget) child;
                    if (tf.isVisible()) return tf;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?> c = screen.getClass();
            while (c != null && c != Object.class) {
                for (Field f : c.getDeclaredFields()) {
                    if (TextFieldWidget.class.isAssignableFrom(f.getType())) {
                        f.setAccessible(true);
                        Object val = f.get(screen);
                        if (val instanceof TextFieldWidget) return (TextFieldWidget) val;
                    }
                }
                c = c.getSuperclass();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean trySetJeiSearch(String text, boolean append) {
        try {
            Class<?> internal = Class.forName("mezz.jei.Internal");
            Method getRuntime = internal.getMethod("getRuntime");
            Object runtime = getRuntime.invoke(null);
            if (runtime == null) return false;
            Method getFilter = runtime.getClass().getMethod("getIngredientFilter");
            Object filter = getFilter.invoke(runtime);
            if (filter == null) return false;
            String value = text;
            if (append) {
                try {
                    Method getText = filter.getClass().getMethod("getFilterText");
                    Object cur = getText.invoke(filter);
                    if (cur instanceof String && !Java8Compat.isBlank((String) cur)) {
                        value = cur + text;
                    }
                } catch (Throwable ignored) {
                }
            }
            Method setText = filter.getClass().getMethod("setFilterText", String.class);
            setText.invoke(filter, value);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
