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
import java.util.Map;

/**
 * Soft-dependency storage adapter for Occultism Dimensional Storage Actuator.
 * Only activates when ModList.get().isLoaded("occultism").
 */
public class OccultismStorageProvider implements StorageProvider {
    @Override
    public String getSourceName() {
        return "Occultism Storage";
    }

    @Override
    public boolean isAvailable() {
        return ModList.get().isLoaded("occultism");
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

        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -Math.min(r, 8); dy <= Math.min(r, 8); dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (!level.isLoaded(pos)) continue;
                    BlockEntity be = level.getBlockEntity(pos);
                    if (be == null || !be.getClass().getName().contains("occultism")) continue;

                    try {
                        Method getStacks = be.getClass().getMethod("getStacks");
                        Object result = getStacks.invoke(be);
                        if (result instanceof Collection<?> stacks) {
                            for (Object obj : stacks) {
                                if (obj instanceof ItemStack stack) {
                                    PlayerInventoryStorageProvider.addStack(counts, stack);
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return counts;
    }
}
