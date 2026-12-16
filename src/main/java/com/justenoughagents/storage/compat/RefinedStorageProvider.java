package com.justenoughagents.storage.compat;

import com.justenoughagents.storage.StorageProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.fml.ModList;

import java.lang.reflect.Method;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Soft-dependency storage adapter for Refined Storage (1.20.1).
 * Only activates when ModList.get().isLoaded("refinedstorage").
 * Inspects nearby INetworkNode / INetwork -> getItemStorageCache().getList().getStacks().
 */
public class RefinedStorageProvider implements StorageProvider {
    @Override
    public String getSourceName() {
        return "Refined Storage";
    }

    @Override
    public boolean isAvailable() {
        return ModList.get().isLoaded("refinedstorage");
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
        Set<Object> visitedNetworks = new HashSet<>();

        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -Math.min(r, 8); dy <= Math.min(r, 8); dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (!level.isLoaded(pos)) continue;
                    BlockEntity be = level.getBlockEntity(pos);
                    if (be == null || !be.getClass().getName().contains("refinedstorage")) continue;

                    try {
                        Object network = extractNetwork(be);
                        if (network != null && visitedNetworks.add(network)) {
                            extractRsItems(network, counts);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return counts;
    }

    private Object extractNetwork(BlockEntity be) throws Exception {
        try {
            Method getNetwork = be.getClass().getMethod("getNetwork");
            Object net = getNetwork.invoke(be);
            if (net != null) return net;
        } catch (NoSuchMethodException ignored) {
        }
        try {
            Method getNode = be.getClass().getMethod("getNode");
            Object node = getNode.invoke(be);
            if (node != null) {
                Method getNet = node.getClass().getMethod("getNetwork");
                return getNet.invoke(node);
            }
        } catch (NoSuchMethodException ignored) {
        }
        return null;
    }

    private void extractRsItems(Object network, Map<String, Long> counts) throws Exception {
        Method getItemStorageCache = network.getClass().getMethod("getItemStorageCache");
        Object cache = getItemStorageCache.invoke(network);
        if (cache == null) return;

        Method getList = cache.getClass().getMethod("getList");
        Object stackList = getList.invoke(cache);
        if (stackList == null) return;

        Method getStacks = stackList.getClass().getMethod("getStacks");
        Object stacksObj = getStacks.invoke(stackList);
        if (!(stacksObj instanceof Collection<?> entries)) return;

        for (Object entry : entries) {
            if (entry instanceof ItemStack stack) {
                PlayerInventoryStorageProvider.addStack(counts, stack);
            } else {
                try {
                    Method getStack = entry.getClass().getMethod("getStack");
                    Object stackObj = getStack.invoke(entry);
                    if (stackObj instanceof ItemStack stack) {
                        PlayerInventoryStorageProvider.addStack(counts, stack);
                    }
                } catch (NoSuchMethodException ignored) {
                }
            }
        }
    }
}
