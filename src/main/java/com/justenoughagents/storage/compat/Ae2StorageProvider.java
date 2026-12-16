package com.justenoughagents.storage.compat;

import com.justenoughagents.storage.StorageProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Soft-dependency storage adapter for Applied Energistics 2 (AE2).
 * Only activates when ModList.get().isLoaded("ae2").
 * Inspects nearby AE2 grid nodes (IGridNode -> IGrid -> IStorageService -> getInventory().getAvailableStacks()).
 */
public class Ae2StorageProvider implements StorageProvider {
    @Override
    public String getSourceName() {
        return "AE2 ME Network";
    }

    @Override
    public boolean isAvailable() {
        return ModList.get().isLoaded("ae2");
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
        Set<Object> visitedGrids = new HashSet<>();

        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -Math.min(r, 8); dy <= Math.min(r, 8); dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (!level.isLoaded(pos)) continue;
                    BlockEntity be = level.getBlockEntity(pos);
                    if (be == null || !be.getClass().getName().startsWith("appeng.")) continue;

                    try {
                        Object grid = extractGrid(be);
                        if (grid != null && visitedGrids.add(grid)) {
                            extractAe2GridItems(grid, counts);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return counts;
    }

    private Object extractGrid(BlockEntity be) throws Exception {
        for (String methodName : new String[]{"getGridNode", "getActionableNode"}) {
            try {
                Method m = be.getClass().getMethod(methodName);
                Object node = m.invoke(be);
                if (node != null) {
                    Method getGrid = node.getClass().getMethod("getGrid");
                    Object grid = getGrid.invoke(node);
                    if (grid != null) return grid;
                }
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }

    private void extractAe2GridItems(Object grid, Map<String, Long> counts) throws Exception {
        Method getStorageService = grid.getClass().getMethod("getStorageService");
        Object storageService = getStorageService.invoke(grid);
        if (storageService == null) return;

        Method getInventory = storageService.getClass().getMethod("getInventory");
        Object meStorage = getInventory.invoke(storageService);
        if (meStorage == null) return;

        Method getAvailableStacks = meStorage.getClass().getMethod("getAvailableStacks");
        Object keyCounter = getAvailableStacks.invoke(meStorage);
        if (!(keyCounter instanceof Iterable<?> iterable)) return;

        for (Object entry : iterable) {
            Method getKey = entry.getClass().getMethod("getKey");
            Method getLongValue = entry.getClass().getMethod("getLongValue");
            Object aeKey = getKey.invoke(entry);
            long amount = ((Number) getLongValue.invoke(entry)).longValue();
            if (aeKey != null && amount > 0 && aeKey.getClass().getSimpleName().contains("ItemKey")) {
                Method getItem = aeKey.getClass().getMethod("getItem");
                Object itemObj = getItem.invoke(aeKey);
                if (itemObj instanceof Item item) {
                    ResourceLocation rl = ForgeRegistries.ITEMS.getKey(item);
                    if (rl != null) {
                        counts.merge(rl.toString(), amount, Long::sum);
                    }
                }
            }
        }
    }
}
