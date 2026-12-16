package com.justenoughagents.storage.compat;

import com.justenoughagents.storage.StorageProvider;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.core.registries.BuiltInRegistries;

import java.util.HashMap;
import java.util.Map;

/**
 * Always-on StorageProvider scanning the player's main inventory, hotbar, and offhand.
 */
public class PlayerInventoryStorageProvider implements StorageProvider {
    @Override
    public String getSourceName() {
        return "Inventory";
    }

    @Override
    public boolean isAvailable() {
        return true;
    }

    @Override
    public Map<String, Long> queryItems(Player player, int scanRadius) {
        Map<String, Long> counts = new HashMap<>();
        if (player == null) {
            return counts;
        }
        for (ItemStack stack : player.getInventory().items) {
            addStack(counts, stack);
        }
        for (ItemStack stack : player.getInventory().offhand) {
            addStack(counts, stack);
        }
        return counts;
    }

    public static void addStack(Map<String, Long> counts, ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        ResourceLocation key = BuiltInRegistries.ITEM.getKey(stack.getItem());
        if (key != null) {
            counts.merge(key.toString(), (long) stack.getCount(), Long::sum);
        }
    }
}
