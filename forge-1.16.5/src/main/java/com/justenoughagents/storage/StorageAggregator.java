package com.justenoughagents.storage;

import com.justenoughagents.api.JeaApi;
import com.justenoughagents.api.JeaStorageAdapter;
import com.justenoughagents.storage.compat.NearbyContainerStorageProvider;
import com.justenoughagents.storage.compat.PlayerInventoryStorageProvider;
import net.minecraft.entity.player.PlayerEntity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Aggregates item counts across Player Inventory, Modded Storage Systems (via JeaStorageAdapter),
 * and Nearby Chests (lowest priority, Lootr excluded).
 */
public final class StorageAggregator {
    public static final class StorageSnapshot {
        private final Map<String, Long> totals;
        private final Map<String, Map<String, Long>> byItemAndSource;
        private final List<String> activeSources;

        public StorageSnapshot(Map<String, Long> totals, Map<String, Map<String, Long>> byItemAndSource, List<String> activeSources) {
            this.totals = totals == null ? Collections.<String, Long>emptyMap() : totals;
            this.byItemAndSource = byItemAndSource == null ? Collections.<String, Map<String, Long>>emptyMap() : byItemAndSource;
            this.activeSources = activeSources == null ? Collections.<String>emptyList() : activeSources;
        }

        public Map<String, Long> totals() { return totals; }
        public Map<String, Map<String, Long>> byItemAndSource() { return byItemAndSource; }
        public List<String> activeSources() { return activeSources; }

        public static StorageSnapshot empty() {
            return new StorageSnapshot(Collections.<String, Long>emptyMap(),
                    Collections.<String, Map<String, Long>>emptyMap(), Collections.<String>emptyList());
        }
    }

    private static final List<StorageProvider> PROVIDERS = new ArrayList<StorageProvider>();

    static {
        PROVIDERS.add(new PlayerInventoryStorageProvider());
        PROVIDERS.add(new NearbyContainerStorageProvider());
    }

    private StorageAggregator() {
    }

    public static void registerProvider(StorageProvider provider) {
        if (provider != null) PROVIDERS.add(provider);
    }

    public static StorageSnapshot collect(PlayerEntity player, int scanRadius) {
        if (player == null) return StorageSnapshot.empty();
        Map<String, Long> totals = new HashMap<String, Long>();
        Map<String, Map<String, Long>> byItemAndSource = new HashMap<String, Map<String, Long>>();
        List<String> activeSources = new ArrayList<String>();

        StorageProvider chestFallback = null;
        for (StorageProvider provider : PROVIDERS) {
            if (provider instanceof NearbyContainerStorageProvider) {
                chestFallback = provider;
                continue;
            }
            collectFromProvider(provider, player, scanRadius, totals, byItemAndSource, activeSources);
        }

        // Modded storage adapters (higher priority than nearby chests)
        for (JeaStorageAdapter adapter : JeaApi.getRegisteredStorageAdapters()) {
            try {
                if (!adapter.isAvailable()) continue;
                Map<String, Long> items = adapter.queryItems(player, scanRadius);
                if (items != null && !items.isEmpty()) {
                    String srcName = adapter.getSourceName() != null ? adapter.getSourceName() : "Addon Storage";
                    activeSources.add(srcName);
                    for (Map.Entry<String, Long> e : items.entrySet()) {
                        if (e.getValue() == null || e.getValue() <= 0) continue;
                        totals.merge(e.getKey(), e.getValue(), Long::sum);
                        byItemAndSource.computeIfAbsent(e.getKey(), k -> new LinkedHashMap<String, Long>())
                                .merge(srcName, e.getValue(), Long::sum);
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        if (chestFallback != null) {
            collectFromProvider(chestFallback, player, scanRadius, totals, byItemAndSource, activeSources);
        }
        return new StorageSnapshot(totals, byItemAndSource, activeSources);
    }

    private static void collectFromProvider(StorageProvider provider, PlayerEntity player, int scanRadius,
                                            Map<String, Long> totals, Map<String, Map<String, Long>> byItemAndSource,
                                            List<String> activeSources) {
        try {
            if (!provider.isAvailable()) return;
            Map<String, Long> items = provider.queryItems(player, scanRadius);
            if (items != null && !items.isEmpty()) {
                activeSources.add(provider.getSourceName());
                for (Map.Entry<String, Long> e : items.entrySet()) {
                    if (e.getValue() == null || e.getValue() <= 0) continue;
                    totals.merge(e.getKey(), e.getValue(), Long::sum);
                    byItemAndSource.computeIfAbsent(e.getKey(), k -> new LinkedHashMap<String, Long>())
                            .merge(provider.getSourceName(), e.getValue(), Long::sum);
                }
            }
        } catch (Throwable ignored) {
        }
    }
}
