package com.justenoughagents.api;

import net.minecraft.world.entity.player.Player;

import java.util.Map;

/**
 * Public interface for storage mods / addons to integrate with JEA's crafting tree solver.
 * Registered adapters are queried by {@code StorageAggregator} so missing-ingredient calculations
 * automatically subtract items stored in your mod's networks or containers.
 */
public interface JeaStorageAdapter {
    /**
     * Display name shown in crafting tree attribution (e.g. "Tom's Storage", "Sophisticated Storage").
     */
    String getSourceName();

    /**
     * Whether this storage integration is currently active/available.
     */
    default boolean isAvailable() {
        return true;
    }

    /**
     * Returns item counts keyed by registry ID (e.g. "minecraft:iron_ingot" -> 128L).
     */
    Map<String, Long> queryItems(Player player, int scanRadius);
}
