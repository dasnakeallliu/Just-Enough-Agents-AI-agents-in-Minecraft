package com.justenoughagents.storage;

import net.minecraft.world.entity.player.Player;

import java.util.Map;

/**
 * SPI for querying available item counts across Player Inventory, nearby containers,
 * and optional modded storage networks (AE2, Refined Storage, Occultism, Mekanism QIO).
 */
public interface StorageProvider {
    /**
     * Human-readable label shown in crafting tree breakdowns (e.g., "Inventory", "AE2 ME Network").
     */
    String getSourceName();

    /**
     * Returns true if this provider is active in the current mod environment.
     */
    boolean isAvailable();

    /**
     * Collects item counts (keyed by item registry ID, e.g. "minecraft:iron_ingot") accessible to the player.
     */
    Map<String, Long> queryItems(Player player, int scanRadius);
}
