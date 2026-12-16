package com.justenoughagents.client.compat;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;

/**
 * Soft-dependency hovered-item detector supporting:
 * 1. Vanilla & modded container screens (AbstractContainerScreen.getSlotUnderMouse)
 * 2. JEI (Ingredient list overlay, Bookmark overlay, Recipes GUI) via reflection
 * 3. EMI (EmiApi / EmiScreenManager) via reflection
 *
 * Also checks whether a search bar or text box currently has keyboard focus so
 * pressing K or C while typing never hijacks input.
 */
public final class HoveredItemInspector {
    private HoveredItemInspector() {
    }

    public static boolean isTypingInTextField(Screen screen) {
        if (screen == null) return false;
        if (screen.getFocused() instanceof EditBox box && box.canConsumeInput()) {
            return true;
        }
        // Check JEI search bar focus
        if (ModList.get().isLoaded("jei") && isJeiSearchFocused()) {
            return true;
        }
        // Check EMI search bar focus
        if (ModList.get().isLoaded("emi") && isEmiSearchFocused()) {
            return true;
        }
        return false;
    }

    public static ItemStack getHoveredItemStack(Screen screen) {
        if (screen == null) return ItemStack.EMPTY;

        // 1. Vanilla / modded inventory slot under mouse
        if (screen instanceof AbstractContainerScreen<?> containerScreen) {
            Slot slot = containerScreen.getSlotUnderMouse();
            if (slot != null && slot.hasItem()) {
                return slot.getItem().copy();
            }
        }

        // 2. JEI (ingredient list, bookmarks, recipes GUI)
        if (ModList.get().isLoaded("jei")) {
            ItemStack jeiStack = getJeiHoveredItem();
            if (!jeiStack.isEmpty()) {
                return jeiStack;
            }
        }

        // 3. EMI (sidebar, recipe tree, recipe view)
        if (ModList.get().isLoaded("emi")) {
            ItemStack emiStack = getEmiHoveredItem();
            if (!emiStack.isEmpty()) {
                return emiStack;
            }
        }

        return ItemStack.EMPTY;
    }

    private static boolean isJeiSearchFocused() {
        try {
            Object runtime = getJeiRuntime();
            if (runtime == null) return false;
            Method getOverlay = runtime.getClass().getMethod("getIngredientListOverlay");
            Object overlay = getOverlay.invoke(runtime);
            if (overlay == null) return false;
            Method hasFocus = overlay.getClass().getMethod("hasKeyboardFocus");
            Object res = hasFocus.invoke(overlay);
            return Boolean.TRUE.equals(res);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Object getJeiRuntime() {
        try {
            Class<?> internal = Class.forName("mezz.jei.common.Internal");
            Method getOpt = internal.getMethod("getOptionalJeiRuntime");
            Object opt = getOpt.invoke(null);
            if (opt instanceof Optional<?> optional && optional.isPresent()) {
                return optional.get();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static ItemStack getJeiHoveredItem() {
        try {
            Object runtime = getJeiRuntime();
            if (runtime == null) return ItemStack.EMPTY;

            // a) Ingredient List Overlay
            Object listOverlay = runtime.getClass().getMethod("getIngredientListOverlay").invoke(runtime);
            if (listOverlay != null) {
                ItemStack s = extractFromJeiTypedOptional(listOverlay.getClass().getMethod("getIngredientUnderMouse").invoke(listOverlay));
                if (!s.isEmpty()) return s;
            }

            // b) Bookmark Overlay
            Object bookmarkOverlay = runtime.getClass().getMethod("getBookmarkOverlay").invoke(runtime);
            if (bookmarkOverlay != null) {
                try {
                    Object stackObj = bookmarkOverlay.getClass().getMethod("getItemStackUnderMouse").invoke(bookmarkOverlay);
                    if (stackObj instanceof ItemStack stack && !stack.isEmpty()) {
                        return stack.copy();
                    }
                } catch (NoSuchMethodException ignored) {
                    ItemStack s = extractFromJeiTypedOptional(bookmarkOverlay.getClass().getMethod("getIngredientUnderMouse").invoke(bookmarkOverlay));
                    if (!s.isEmpty()) return s;
                }
            }

            // c) Recipes GUI (requires VanillaTypes.ITEM_STACK)
            Object recipesGui = runtime.getClass().getMethod("getRecipesGui").invoke(runtime);
            if (recipesGui != null) {
                Class<?> vanillaTypes = Class.forName("mezz.jei.api.constants.VanillaTypes");
                Field itemStackTypeField = vanillaTypes.getField("ITEM_STACK");
                Object itemStackType = itemStackTypeField.get(null);
                Class<?> iIngType = Class.forName("mezz.jei.api.ingredients.IIngredientType");
                Method getUnderMouse = recipesGui.getClass().getMethod("getIngredientUnderMouse", iIngType);
                Object opt = getUnderMouse.invoke(recipesGui, itemStackType);
                if (opt instanceof Optional<?> optional && optional.isPresent() && optional.get() instanceof ItemStack stack && !stack.isEmpty()) {
                    return stack.copy();
                }
            }
        } catch (Throwable ignored) {
        }
        return ItemStack.EMPTY;
    }

    private static ItemStack extractFromJeiTypedOptional(Object optObj) {
        if (!(optObj instanceof Optional<?> opt) || opt.isEmpty()) {
            return ItemStack.EMPTY;
        }
        Object typedIngredient = opt.get();
        try {
            Method getItemStack = typedIngredient.getClass().getMethod("getItemStack");
            Object itemOpt = getItemStack.invoke(typedIngredient);
            if (itemOpt instanceof Optional<?> io && io.isPresent() && io.get() instanceof ItemStack stack && !stack.isEmpty()) {
                return stack.copy();
            }
        } catch (Throwable ignored) {
        }
        try {
            Method getIng = typedIngredient.getClass().getMethod("getIngredient");
            Object raw = getIng.invoke(typedIngredient);
            if (raw instanceof ItemStack stack && !stack.isEmpty()) {
                return stack.copy();
            }
        } catch (Throwable ignored) {
        }
        return ItemStack.EMPTY;
    }

    private static boolean isEmiSearchFocused() {
        try {
            Class<?> mgr = Class.forName("dev.emi.emi.screen.EmiScreenManager");
            Field searchField = mgr.getField("search");
            Object search = searchField.get(null);
            if (search != null) {
                Method isFocused = search.getClass().getMethod("isFocused");
                return Boolean.TRUE.equals(isFocused.invoke(search));
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static ItemStack getEmiHoveredItem() {
        try {
            Minecraft mc = Minecraft.getInstance();
            int mouseX = (int) (mc.mouseHandler.xpos() * mc.getWindow().getGuiScaledWidth() / Math.max(1, mc.getWindow().getScreenWidth()));
            int mouseY = (int) (mc.mouseHandler.ypos() * mc.getWindow().getGuiScaledHeight() / Math.max(1, mc.getWindow().getScreenHeight()));

            Class<?> emiApi = Class.forName("dev.emi.emi.api.EmiApi");
            Method getHovered = emiApi.getMethod("getHoveredStack", int.class, int.class, boolean.class);
            Object interaction = getHovered.invoke(null, mouseX, mouseY, true);
            if (interaction == null) return ItemStack.EMPTY;

            Method getStack = interaction.getClass().getMethod("getStack");
            Object emiIngredient = getStack.invoke(interaction);
            if (emiIngredient == null) return ItemStack.EMPTY;

            Method getEmiStacks = emiIngredient.getClass().getMethod("getEmiStacks");
            Object listObj = getEmiStacks.invoke(emiIngredient);
            if (listObj instanceof List<?> stacks && !stacks.isEmpty()) {
                Object first = stacks.get(0);
                Method getItemStack = first.getClass().getMethod("getItemStack");
                Object stackObj = getItemStack.invoke(first);
                if (stackObj instanceof ItemStack stack && !stack.isEmpty()) {
                    return stack.copy();
                }
            }
        } catch (Throwable ignored) {
        }
        return ItemStack.EMPTY;
    }
}
