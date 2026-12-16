package com.justenoughagents.client.compat;

import com.justenoughagents.agent.TargetInspector;
import net.minecraft.client.gui.IGuiEventListener;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.inventory.ContainerScreen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.inventory.container.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.registries.ForgeRegistries;

import java.lang.reflect.Method;
import java.util.Collections;

public final class HoveredItemInspector {
    private static volatile ItemStack lastTooltipStack = ItemStack.EMPTY;
    private static volatile long lastTooltipTimestampMs = 0L;

    private HoveredItemInspector() {
    }

    public static void recordTooltipHover(ItemStack stack) {
        if (stack != null && !stack.isEmpty()) {
            lastTooltipStack = stack.copy();
            lastTooltipTimestampMs = System.currentTimeMillis();
        }
    }

    public static boolean isTypingInTextField(Screen screen) {
        if (screen == null) return false;
        IGuiEventListener focused = screen.getFocused();
        if (focused instanceof TextFieldWidget) {
            TextFieldWidget tf = (TextFieldWidget) focused;
            if (tf.canConsumeInput()) return true;
        }
        return false;
    }

    public static ItemStack getHoveredItem(Screen screen) {
        if (screen instanceof ContainerScreen) {
            Slot slot = ((ContainerScreen<?>) screen).getSlotUnderMouse();
            if (slot != null && slot.hasItem()) {
                return slot.getItem().copy();
            }
        }
        ItemStack jeiStack = tryGetJeiHoveredItem();
        if (!jeiStack.isEmpty()) return jeiStack;

        if (!lastTooltipStack.isEmpty() && (System.currentTimeMillis() - lastTooltipTimestampMs) < 1200L) {
            return lastTooltipStack.copy();
        }
        return ItemStack.EMPTY;
    }

    public static TargetInspector.TargetInfo toTargetInfo(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return null;
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
        String regId = key != null ? key.toString() : "minecraft:air";
        String modId = key != null ? key.getNamespace() : "minecraft";
        String display = stack.getHoverName().getString();
        return new TargetInspector.TargetInfo(
                false,
                regId,
                display,
                modId,
                null,
                Collections.<String, String>emptyMap(),
                Collections.<String>emptyList(),
                "Hovered item stack x" + stack.getCount(),
                stack.copy()
        );
    }

    private static ItemStack tryGetJeiHoveredItem() {
        try {
            Class<?> internal = Class.forName("mezz.jei.Internal");
            Method getRuntime = internal.getMethod("getRuntime");
            Object runtime = getRuntime.invoke(null);
            if (runtime == null) return ItemStack.EMPTY;
            Method getOverlay = runtime.getClass().getMethod("getIngredientListOverlay");
            Object overlay = getOverlay.invoke(runtime);
            if (overlay != null) {
                Method getUnderMouse = overlay.getClass().getMethod("getIngredientUnderMouse");
                Object ing = getUnderMouse.invoke(overlay);
                if (ing instanceof ItemStack) {
                    return ((ItemStack) ing).copy();
                }
            }
            Method getBookmark = runtime.getClass().getMethod("getBookmarkOverlay");
            Object bookmark = getBookmark.invoke(runtime);
            if (bookmark != null) {
                Method getUnderMouse = bookmark.getClass().getMethod("getIngredientUnderMouse");
                Object ing = getUnderMouse.invoke(bookmark);
                if (ing instanceof ItemStack) {
                    return ((ItemStack) ing).copy();
                }
            }
        } catch (Throwable ignored) {
        }
        return ItemStack.EMPTY;
    }
}
