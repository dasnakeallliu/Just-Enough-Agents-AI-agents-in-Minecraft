package com.justenoughagents.client.compat;

import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fml.common.Loader;

import java.lang.reflect.Method;

/**
 * Soft-dependency hovered-item detector for Minecraft 1.12.2 Forge (GuiContainer + JEI 4.x reflection).
 */
public final class HoveredItemInspector {
    private HoveredItemInspector() {
    }

    public static ItemStack getHoveredItemStack(GuiScreen screen) {
        if (screen == null) return ItemStack.EMPTY;
        if (screen instanceof GuiContainer) {
            Slot slot = ((GuiContainer) screen).getSlotUnderMouse();
            if (slot != null && slot.getHasStack()) {
                return slot.getStack().copy();
            }
        }
        if (Loader.isModLoaded("jei")) {
            ItemStack jeiStack = getJeiHoveredItem();
            if (!jeiStack.isEmpty()) return jeiStack;
        }
        return ItemStack.EMPTY;
    }

    private static ItemStack getJeiHoveredItem() {
        try {
            Class<?> internal = Class.forName("mezz.jei.Internal");
            Method getRuntime = internal.getMethod("getRuntime");
            Object runtime = getRuntime.invoke(null);
            if (runtime == null) return ItemStack.EMPTY;
            Method getOverlay = runtime.getClass().getMethod("getIngredientListOverlay");
            Object overlay = getOverlay.invoke(runtime);
            if (overlay == null) return ItemStack.EMPTY;
            Method underMouse = overlay.getClass().getMethod("getIngredientUnderMouse");
            Object ing = underMouse.invoke(overlay);
            if (ing instanceof ItemStack) {
                return ((ItemStack) ing).copy();
            }
        } catch (Throwable ignored) {
        }
        return ItemStack.EMPTY;
    }
}
