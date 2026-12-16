package com.justenoughagents.storage.compat;

import com.justenoughagents.storage.StorageProvider;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.HashMap;
import java.util.Map;

public class PlayerInventoryStorageProvider implements StorageProvider {
    @Override
    public String getSourceName() { return "Player Inventory"; }

    @Override
    public boolean isAvailable() { return true; }

    @Override
    public Map<String, Long> queryItems(PlayerEntity player, int scanRadius) {
        Map<String, Long> counts = new HashMap<String, Long>();
        if (player == null) return counts;
        for (int i = 0; i < player.inventory.getContainerSize(); i++) {
            addStack(counts, player.inventory.getItem(i));
        }
        return counts;
    }

    public static void addStack(Map<String, Long> counts, ItemStack stack) {
        if (stack == null || stack.isEmpty()) return;
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
        if (key != null) {
            counts.merge(key.toString(), (long) stack.getCount(), Long::sum);
        }
    }
}
