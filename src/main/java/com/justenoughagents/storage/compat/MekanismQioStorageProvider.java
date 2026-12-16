package com.justenoughagents.storage.compat;

import com.justenoughagents.storage.StorageProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.fml.ModList;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Soft-dependency storage adapter for Mekanism QIO (Quantum Item Orchestration).
 * Only activates when ModList.get().isLoaded("mekanism").
 * Inspects nearby QIO TileEntities (Drive Array, Dashboard, Importer/Exporter) -> getQIOFrequency() -> getItemMap().
 */
public class MekanismQioStorageProvider implements StorageProvider {
    @Override
    public String getSourceName() {
        return "Mekanism QIO";
    }

    @Override
    public boolean isAvailable() {
        return ModList.get().isLoaded("mekanism");
    }

    @Override
    public Map<String, Long> queryItems(Player player, int scanRadius) {
        Map<String, Long> counts = new HashMap<>();
        if (!isAvailable() || player == null || player.level().isClientSide()) {
            return counts;
        }
        Level level = player.level();
        BlockPos origin = player.blockPosition();
        int r = Math.min(Math.max(scanRadius, 4), 24);
        Set<Object> visitedFrequencies = new HashSet<>();

        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -Math.min(r, 8); dy <= Math.min(r, 8); dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (!level.isLoaded(pos)) continue;
                    BlockEntity be = level.getBlockEntity(pos);
                    if (be == null || !be.getClass().getName().contains("mekanism")) continue;

                    try {
                        Method getFreq = be.getClass().getMethod("getQIOFrequency");
                        Object freq = getFreq.invoke(be);
                        if (freq != null && visitedFrequencies.add(freq)) {
                            extractQioItems(freq, counts);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return counts;
    }

    private void extractQioItems(Object qioFrequency, Map<String, Long> counts) throws Exception {
        Method getItemMap = qioFrequency.getClass().getMethod("getItemMap");
        Object mapObj = getItemMap.invoke(qioFrequency);
        if (!(mapObj instanceof Map<?, ?> itemMap)) return;

        for (Map.Entry<?, ?> entry : itemMap.entrySet()) {
            Object hashedItem = entry.getKey();
            Object data = entry.getValue();
            if (hashedItem == null || data == null) continue;

            Method getStack = hashedItem.getClass().getMethod("getInternalStack");
            Object stackObj = getStack.invoke(hashedItem);
            if (!(stackObj instanceof ItemStack stack) || stack.isEmpty()) continue;

            long amount = 0;
            try {
                Method getCount = data.getClass().getMethod("getCount");
                amount = ((Number) getCount.invoke(data)).longValue();
            } catch (NoSuchMethodException e) {
                if (data instanceof Number n) {
                    amount = n.longValue();
                }
            }
            if (amount > 0) {
                ItemStack copy = stack.copy();
                copy.setCount(1);
                var key = net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(copy.getItem());
                if (key != null) {
                    counts.merge(key.toString(), amount, Long::sum);
                }
            }
        }
    }
}
