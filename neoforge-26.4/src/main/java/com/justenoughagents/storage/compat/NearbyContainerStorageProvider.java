package com.justenoughagents.storage.compat;

import com.justenoughagents.storage.StorageProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.transfer.ResourceHandler;
import net.neoforged.neoforge.transfer.item.ItemResource;

import java.util.HashMap;
import java.util.Map;

/**
 * Scans nearby Forge IItemHandler block entities (chests, barrels, drawers, modded storage blocks)
 * on the server side within scanRadius.
 */
public class NearbyContainerStorageProvider implements StorageProvider {
    @Override
    public String getSourceName() {
        return "Nearby Containers";
    }

    @Override
    public boolean isAvailable() {
        return true;
    }

    @Override
    public Map<String, Long> queryItems(Player player, int scanRadius) {
        Map<String, Long> counts = new HashMap<>();
        if (player == null || player.level().isClientSide()) {
            return counts;
        }
        Level level = player.level();
        int r = Math.min(Math.max(scanRadius, 4), 24);
        BlockPos origin = player.blockPosition();

        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -Math.min(r, 8); dy <= Math.min(r, 8); dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (!level.isLoaded(pos)) continue;
                    BlockEntity be = level.getBlockEntity(pos);
                    if (be == null || isLootrContainer(be)) continue;
                    ResourceHandler<ItemResource> handler = level.getCapability(Capabilities.Item.BLOCK, pos, null);
                    if (handler != null) {
                        int slots = handler.size();
                        for (int i = 0; i < slots; i++) {
                            ItemResource res = handler.getResource(i);
                            long amt = handler.getAmountAsLong(i);
                            if (res != null && !res.isEmpty() && amt > 0) {
                                Identifier key = BuiltInRegistries.ITEM.getKey(res.getItem());
                                if (key != null) {
                                    counts.merge(key.toString(), amt, Long::sum);
                                }
                            }
                        }
                    }
                }
            }
        }
        return counts;
    }

    /**
     * Ignores Lootr chests/barrels/shulkers/carts so dungeon Lootr containers are never counted
     * as player-owned storage or crafting/task materials.
     */
    public static boolean isLootrContainer(BlockEntity be) {
        if (be == null) return false;
        String cls = be.getClass().getName().toLowerCase();
        if (cls.contains("lootr")) {
            return true;
        }
        try {
            var blockKey = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(be.getBlockState().getBlock());
            if (blockKey != null && "lootr".equalsIgnoreCase(blockKey.getNamespace())) {
                return true;
            }
            var beKey = net.minecraft.core.registries.BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.getType());
            if (beKey != null && "lootr".equalsIgnoreCase(beKey.getNamespace())) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
}
