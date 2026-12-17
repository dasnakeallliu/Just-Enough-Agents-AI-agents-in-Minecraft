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
    public static final int HARD_MAX_STOCK_SUMMARY_LIMIT = 60;

    /**
     * Produces a bounded, categorized summary of Player Inventory, Modded Storage (AE2/RS/Occultism/QIO/etc.,
     * prioritized above chests), and Nearby Chests (Lootr already excluded) with a strict upper limit
     * (default 30, hard max 60).
     */
    public static String formatStockSummary(StorageSnapshot snap, String filter, int requestedLimit) {
        int limit = requestedLimit <= 0
                ? DEFAULT_STOCK_SUMMARY_LIMIT
                : Math.min(HARD_MAX_STOCK_SUMMARY_LIMIT, Math.max(1, requestedLimit));
        String f = filter == null ? "" : filter.trim().toLowerCase(java.util.Locale.ROOT);

        if (snap == null || snap.totals().isEmpty()) {
            return "No items found in accessible storage (Player Inventory, Modded Storage, or Nearby Chests; Lootr ignored).";
        }

        Map<String, Long> playerInv = new HashMap<>();
        Map<String, Long> moddedStorage = new HashMap<>();
        Map<String, Long> nearbyChests = new HashMap<>();
        Map<String, String> moddedSourceLabels = new HashMap<>();

        for (Map.Entry<String, Map<String, Long>> entry : snap.byItemAndSource().entrySet()) {
            String itemId = entry.getKey();
            if (!f.isEmpty() && !itemId.toLowerCase(java.util.Locale.ROOT).contains(f)) {
                continue;
            }
            for (Map.Entry<String, Long> srcEntry : entry.getValue().entrySet()) {
                String src = srcEntry.getKey();
                long count = srcEntry.getValue() != null ? srcEntry.getValue() : 0L;
                if (count <= 0) continue;
                if ("Player Inventory".equalsIgnoreCase(src)) {
                    playerInv.merge(itemId, count, Long::sum);
                } else if ("Nearby Containers".equalsIgnoreCase(src)) {
                    nearbyChests.merge(itemId, count, Long::sum);
                } else {
                    moddedStorage.merge(itemId, count, Long::sum);
                    moddedSourceLabels.merge(itemId, src, (a, b) -> a.contains(b) ? a : a + ", " + b);
                }
            }
        }

        int totalMatched = playerInv.size() + moddedStorage.size() + nearbyChests.size();
        if (totalMatched == 0) {
            return "No storage items matched filter '" + f + "' (Lootr chests ignored).";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("Stock Summary (cap: ").append(limit).append("/").append(HARD_MAX_STOCK_SUMMARY_LIMIT);
        if (!f.isEmpty()) {
            sb.append(", filter: '").append(f).append("'");
        }
        sb.append(" | sources: ")
                .append(snap.activeSources().isEmpty() ? "None" : String.join(", ", snap.activeSources()))
                .append(" | Lootr ignored)\n");

        int[] remaining = {limit};
        int[] omitted = {0};

        appendSection(sb, "Player Inventory", playerInv, null, remaining, omitted);
        appendSection(sb, "Modded Storage (Priority)", moddedStorage, moddedSourceLabels, remaining, omitted);
        appendSection(sb, "Nearby Chests (Non-Lootr)", nearbyChests, null, remaining, omitted);

        if (omitted[0] > 0) {
            sb.append("... (").append(omitted[0])
                    .append(" more entries omitted by strict cap of ").append(limit)
                    .append("; pass a `filter` to narrow results)\n");
        }
        return sb.toString().trim();
    }

    private static void appendSection(
            StringBuilder sb,
            String title,
            Map<String, Long> items,
            Map<String, String> sourceTags,
            int[] remaining,
            int[] omitted
    ) {
        if (items.isEmpty()) {
            return;
        }
        List<Map.Entry<String, Long>> sorted = new ArrayList<>(items.entrySet());
        sorted.sort((a, b) -> {
            int cmp = Long.compare(b.getValue(), a.getValue());
            return cmp != 0 ? cmp : a.getKey().compareToIgnoreCase(b.getKey());
        });

        sb.append("### ").append(title).append(" (").append(sorted.size()).append(" types)\n");
        if (remaining[0] <= 0) {
            omitted[0] += sorted.size();
            sb.append(" - (cap reached)\n");
            return;
        }
        int shown = 0;
        for (Map.Entry<String, Long> e : sorted) {
            if (remaining[0] <= 0) {
                omitted[0] += (sorted.size() - shown);
                break;
            }
            sb.append(" - ").append(e.getKey()).append(" x").append(e.getValue());
            if (sourceTags != null && sourceTags.containsKey(e.getKey())) {
                sb.append(" [").append(sourceTags.get(e.getKey())).append("]");
            }
            sb.append("\n");
            remaining[0]--;
            shown++;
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
