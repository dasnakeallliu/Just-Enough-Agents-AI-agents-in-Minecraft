package com.justenoughagents.storage.compat;

import com.justenoughagents.storage.StorageProvider;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraftforge.items.CapabilityItemHandler;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.HashMap;
import java.util.Map;

public class NearbyContainerStorageProvider implements StorageProvider {
    @Override
    public String getSourceName() { return "Nearby Containers"; }

    @Override
    public boolean isAvailable() { return true; }

    @Override
    public Map<String, Long> queryItems(PlayerEntity player, int scanRadius) {
        Map<String, Long> counts = new HashMap<String, Long>();
        if (player == null || player.level.isClientSide) return counts;
        World level = player.level;
        int r = Math.min(Math.max(scanRadius, 4), 24);
        BlockPos origin = player.blockPosition();

        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -Math.min(r, 8); dy <= Math.min(r, 8); dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (!level.isLoaded(pos)) continue;
                    TileEntity te = level.getBlockEntity(pos);
                    if (te == null || isLootrContainer(te)) continue;
                    te.getCapability(CapabilityItemHandler.ITEM_HANDLER_CAPABILITY).ifPresent(handler -> {
                        int slots = handler.getSlots();
                        for (int i = 0; i < slots; i++) {
                            PlayerInventoryStorageProvider.addStack(counts, handler.getStackInSlot(i));
                        }
                    });
                }
            }
        }
        return counts;
    }

    public static boolean isLootrContainer(TileEntity te) {
        if (te == null) return false;
        if (te.getClass().getName().toLowerCase().contains("lootr")) return true;
        try {
            ResourceLocation blockKey = ForgeRegistries.BLOCKS.getKey(te.getBlockState().getBlock());
            if (blockKey != null && "lootr".equalsIgnoreCase(blockKey.getNamespace())) return true;
            ResourceLocation teKey = ForgeRegistries.TILE_ENTITIES.getKey(te.getType());
            if (teKey != null && "lootr".equalsIgnoreCase(teKey.getNamespace())) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }
}
