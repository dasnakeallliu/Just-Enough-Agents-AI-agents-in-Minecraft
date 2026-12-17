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

    public static final int DEFAULT_STOCK_SUMMARY_LIMIT = 30;
    public static final int MAX_STOCK_SUMMARY_LIMIT = 60;

    /**
     * Produces a bounded, player-friendly summary of Player Inventory, Modded Storage
     * (AE2/RS/Occultism/QIO prioritized over chests), and Nearby Chests (Lootr ignored).
     * Enforces a strict upper limit (default 30, hard max 60).
     */
    public static String formatStockSummary(StorageSnapshot snap, String filter, int requestedLimit) {
        int limit = requestedLimit <= 0
                ? DEFAULT_STOCK_SUMMARY_LIMIT
                : Math.min(MAX_STOCK_SUMMARY_LIMIT, requestedLimit);
        String f = filter == null ? "" : filter.trim().toLowerCase(java.util.Locale.ROOT);

        if (snap == null || snap.totals().isEmpty()) {
            return "No items found in accessible storage (Player Inventory, Modded Storage, or Nearby Chests; Lootr chests are ignored).";
        }

        List<String> playerSources = new ArrayList<>();
        List<String> moddedSources = new ArrayList<>();
        List<String> chestSources = new ArrayList<>();
        for (String src : snap.activeSources()) {
            if ("Player Inventory".equalsIgnoreCase(src)) {
                playerSources.add(src);
            } else if ("Nearby Containers".equalsIgnoreCase(src)) {
                chestSources.add(src);
            } else {
                moddedSources.add(src);
            }
        }

        List<Map.Entry<String, Long>> matched = new ArrayList<>();
        long totalUnits = 0L;
        for (Map.Entry<String, Long> e : snap.totals().entrySet()) {
            if (!f.isEmpty() && !e.getKey().toLowerCase(java.util.Locale.ROOT).contains(f)) {
                continue;
            }
            matched.add(e);
            totalUnits += e.getValue();
        }
        matched.sort((a, b) -> {
            int cmp = Long.compare(b.getValue(), a.getValue());
            return cmp != 0 ? cmp : a.getKey().compareToIgnoreCase(b.getKey());
        });

        StringBuilder sb = new StringBuilder();
        sb.append("=== Stock Summary ===\n");
        sb.append("Sources (Priority: Player Inventory > Modded Storage > Nearby Chests [Lootr ignored]):\n");
        sb.append(" - Player Inventory: ").append(playerSources.isEmpty() ? "Empty" : "Active").append("\n");
        sb.append(" - Modded Storage: ").append(moddedSources.isEmpty() ? "None detected" : String.join(", ", moddedSources)).append("\n");
        sb.append(" - Nearby Chests (Lootr ignored): ").append(chestSources.isEmpty() ? "None nearby" : "Active").append("\n");

        if (matched.isEmpty()) {
            sb.append("No items matched filter '").append(f).append("'.");
            return sb.toString();
        }

        int shown = Math.min(matched.size(), limit);
        sb.append("Showing top ").append(shown).append(" of ").append(matched.size())
                .append(" distinct item(s) (").append(totalUnits).append(" total units, cap=").append(limit).append("):\n");

        for (int i = 0; i < shown; i++) {
            Map.Entry<String, Long> e = matched.get(i);
            sb.append(" - ").append(e.getKey()).append(": ").append(e.getValue());
            Map<String, Long> sources = snap.byItemAndSource().get(e.getKey());
            if (sources != null && !sources.isEmpty()) {
                List<String> parts = new ArrayList<>();
                sources.forEach((src, cnt) -> parts.add(src + "=" + cnt));
                sb.append(" [").append(String.join(", ", parts)).append("]");
            }
            sb.append("\n");
        }
        if (matched.size() > shown) {
            sb.append("... and ").append(matched.size() - shown)
                    .append(" more item type(s) omitted (hard max ").append(MAX_STOCK_SUMMARY_LIMIT)
                    .append("; pass a `filter` to inspect specific items).");
        }
        return sb.toString().trim();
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
