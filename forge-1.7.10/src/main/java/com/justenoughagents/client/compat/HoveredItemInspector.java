package com.justenoughagents.client.compat;

import com.justenoughagents.compat.GregTech5MetaItemSupport;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Inspects hovered ItemStack in Minecraft 1.7.10 GuiContainer and NEI (Not Enough Items) via safe reflection.
 */
public final class HoveredItemInspector {
    private HoveredItemInspector() {
    }

    public static ItemStack getHoveredItemStack(GuiScreen screen) {
        if (screen == null) return null;

        // 1. Try NEI (Not Enough Items) GuiContainerManager.getStackMouseOver(GuiContainer)
        if (screen instanceof GuiContainer) {
            try {
                Class<?> mgr = Class.forName("codechicken.nei.guihook.GuiContainerManager");
                Method m = mgr.getMethod("getStackMouseOver", GuiContainer.class);
                Object res = m.invoke(null, screen);
                if (res instanceof ItemStack && !GregTech5MetaItemSupport.isEmpty((ItemStack) res)) {
                    return (ItemStack) res;
                }
            } catch (Throwable ignored) {
            }

            // 2. Vanilla 1.7.10 GuiContainer hovered Slot (theSlot / field_147006_u)
            try {
                Class<?> c = screen.getClass();
                while (c != null && c != Object.class) {
                    for (Field f : c.getDeclaredFields()) {
                        if (Slot.class.isAssignableFrom(f.getType())) {
                            f.setAccessible(true);
                            Object slotObj = f.get(screen);
                            if (slotObj instanceof Slot) {
                                Slot slot = (Slot) slotObj;
                                if (slot.getHasStack() && !GregTech5MetaItemSupport.isEmpty(slot.getStack())) {
                                    return slot.getStack();
                                }
                            }
                        }
                    }
                    c = c.getSuperclass();
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }
}
