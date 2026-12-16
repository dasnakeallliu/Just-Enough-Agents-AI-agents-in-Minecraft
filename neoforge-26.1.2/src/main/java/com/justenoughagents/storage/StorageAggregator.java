package com.justenoughagents.storage;

import com.justenoughagents.storage.compat.Ae2StorageProvider;
import com.justenoughagents.storage.compat.MekanismQioStorageProvider;
import com.justenoughagents.storage.compat.NearbyContainerStorageProvider;
import com.justenoughagents.storage.compat.OccultismStorageProvider;
import com.justenoughagents.storage.compat.PlayerInventoryStorageProvider;
import com.justenoughagents.storage.compat.RefinedStorageProvider;
import net.minecraft.world.entity.player.Player;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Aggregates item counts across all active StorageProviders and preserves per-source attribution.
 */
public final class StorageAggregator {
    public record StorageSnapshot(
            Map<String, Long> totals,
            Map<String, Map<String, Long>> byItemAndSource,
            List<String> activeSources
    ) {
        public static StorageSnapshot empty() {
            return new StorageSnapshot(Map.of(), Map.of(), List.of());
        }
    }

    private static final List<StorageProvider> PROVIDERS = new ArrayList<>();

    static {
        // Priority order: 1. Player Inventory -> 2. Modded Storage Systems (AE2, RS, Occultism, QIO) -> 3. Nearby Chests
        PROVIDERS.add(new PlayerInventoryStorageProvider());
        PROVIDERS.add(new Ae2StorageProvider());
        PROVIDERS.add(new RefinedStorageProvider());
        PROVIDERS.add(new OccultismStorageProvider());
        PROVIDERS.add(new MekanismQioStorageProvider());
        PROVIDERS.add(new NearbyContainerStorageProvider());
    }

    private StorageAggregator() {
    }

    public static void registerProvider(StorageProvider provider) {
        if (provider != null) {
            PROVIDERS.add(provider);
        }
    }

    public static StorageSnapshot collect(Player player, int scanRadius) {
        if (player == null) {
            return StorageSnapshot.empty();
        }
        Map<String, Long> totals = new HashMap<>();
        Map<String, Map<String, Long>> byItemAndSource = new HashMap<>();
        List<String> activeSources = new ArrayList<>();

        // Priority: 1) Player Inventory + Modded Storage Systems (AE2, RS, Occultism, Mekanism QIO),
        //           2) Third-party Addon Storage Adapters (modded storage),
        //           3) Nearby Chests / Containers (lowest priority, Lootr excluded).
        StorageProvider chestFallback = null;
        for (StorageProvider provider : PROVIDERS) {
            if (provider instanceof NearbyContainerStorageProvider) {
                chestFallback = provider;
                continue;
            }
            collectFromProvider(provider, player, scanRadius, totals, byItemAndSource, activeSources);
        }

        // Query third-party addon storage adapters registered via JeaApi (higher priority than chests)
        for (com.justenoughagents.api.JeaStorageAdapter adapter : com.justenoughagents.api.JeaApi.getRegisteredStorageAdapters()) {
            try {
                if (!adapter.isAvailable()) {
                    continue;
                }
                Map<String, Long> items = adapter.queryItems(player, scanRadius);
                if (items != null && !items.isEmpty()) {
                    String srcName = adapter.getSourceName() != null ? adapter.getSourceName() : "Addon Storage";
                    activeSources.add(srcName);
                    for (Map.Entry<String, Long> e : items.entrySet()) {
                        if (e.getValue() == null || e.getValue() <= 0) {
                            continue;
                        }
                        totals.merge(e.getKey(), e.getValue(), Long::sum);
                        byItemAndSource
                                .computeIfAbsent(e.getKey(), k -> new LinkedHashMap<>())
                                .merge(srcName, e.getValue(), Long::sum);
                    }
                }
            } catch (Throwable ignored) {
                // Isolate third-party storage adapter errors
            }
        }

        // Finally query nearby chests/containers (lowest priority, Lootr chests ignored)
        if (chestFallback != null) {
            collectFromProvider(chestFallback, player, scanRadius, totals, byItemAndSource, activeSources);
        }
        return new StorageSnapshot(totals, byItemAndSource, activeSources);
    }

    private static void collectFromProvider(
            StorageProvider provider,
            Player player,
            int scanRadius,
            Map<String, Long> totals,
            Map<String, Map<String, Long>> byItemAndSource,
            List<String> activeSources
    ) {
        try {
            if (!provider.isAvailable()) {
                return;
            }
            Map<String, Long> items = provider.queryItems(player, scanRadius);
            if (items != null && !items.isEmpty()) {
                activeSources.add(provider.getSourceName());
                for (Map.Entry<String, Long> e : items.entrySet()) {
                    if (e.getValue() == null || e.getValue() <= 0) {
                        continue;
                    }
                    totals.merge(e.getKey(), e.getValue(), Long::sum);
                    byItemAndSource
                            .computeIfAbsent(e.getKey(), k -> new LinkedHashMap<>())
                            .merge(provider.getSourceName(), e.getValue(), Long::sum);
                }
            }
        } catch (Throwable ignored) {
            // Never let a soft-dependency mod integration crash crafting or agent queries.
        }
    }

    public static List<String> getInstalledStorageModNames() {
        List<String> names = new ArrayList<>();
        for (StorageProvider p : PROVIDERS) {
            if (p.isAvailable()) {
                names.add(p.getSourceName());
            }
        }
        for (com.justenoughagents.api.JeaStorageAdapter adapter : com.justenoughagents.api.JeaApi.getRegisteredStorageAdapters()) {
            try {
                if (adapter.isAvailable() && adapter.getSourceName() != null) {
                    names.add(adapter.getSourceName());
                }
            } catch (Throwable ignored) {
            }
        }
        return names;
    }
}
