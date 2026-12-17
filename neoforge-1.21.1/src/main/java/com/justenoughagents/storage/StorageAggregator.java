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
     * Produces a bounded stock summary categorized into:
     * 1) Player Inventory, 2) Modded Storage (AE2/RS/Occultism/QIO/Addon > chests), 3) Nearby Chests (Lootr ignored).
     * Strictly caps total listed item entries to [1..MAX_STOCK_SUMMARY_LIMIT] (default 30, hard max 60).
     */
    public static String summarizeStock(StorageSnapshot snap, String filter, int requestedLimit) {
        int limit = Math.max(1, Math.min(MAX_STOCK_SUMMARY_LIMIT,
                requestedLimit <= 0 ? DEFAULT_STOCK_SUMMARY_LIMIT : requestedLimit));
        String f = filter == null ? "" : filter.trim().toLowerCase(java.util.Locale.ROOT);

        if (snap == null || snap.totals().isEmpty()) {
            return "=== Stock Summary ===\nActive sources: None\nNo accessible items found in Player Inventory, Modded Storage, or Nearby Chests.";
        }

        Map<String, Long> invItems = new HashMap<>();
        Map<String, Long> moddedItems = new HashMap<>();
        Map<String, Long> chestItems = new HashMap<>();
        List<String> moddedSourceNames = new ArrayList<>();

        for (String src : snap.activeSources()) {
            if (!"Player Inventory".equalsIgnoreCase(src) && !"Nearby Containers".equalsIgnoreCase(src)) {
                moddedSourceNames.add(src);
            }
        }

        for (Map.Entry<String, Map<String, Long>> entry : snap.byItemAndSource().entrySet()) {
            String itemId = entry.getKey();
            if (!f.isEmpty() && !itemId.toLowerCase(java.util.Locale.ROOT).contains(f)) {
                continue;
            }
            for (Map.Entry<String, Long> srcEntry : entry.getValue().entrySet()) {
                long count = srcEntry.getValue() == null ? 0L : srcEntry.getValue();
                if (count <= 0) continue;
                String src = srcEntry.getKey();
                if ("Player Inventory".equalsIgnoreCase(src)) {
                    invItems.merge(itemId, count, Long::sum);
                } else if ("Nearby Containers".equalsIgnoreCase(src)) {
                    chestItems.merge(itemId, count, Long::sum);
                } else {
                    moddedItems.merge(itemId, count, Long::sum);
                }
            }
        }

        // Fallback if snapshot only populated totals without byItemAndSource
        if (snap.byItemAndSource().isEmpty()) {
            for (Map.Entry<String, Long> e : snap.totals().entrySet()) {
                if (!f.isEmpty() && !e.getKey().toLowerCase(java.util.Locale.ROOT).contains(f)) continue;
                if (e.getValue() != null && e.getValue() > 0) {
                    invItems.merge(e.getKey(), e.getValue(), Long::sum);
                }
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("=== Stock Summary (limit=").append(limit);
        if (!f.isEmpty()) sb.append(", filter='").append(f).append("'");
        sb.append(") ===\n");
        sb.append("Sources: ").append(snap.activeSources().isEmpty() ? "None" : String.join(", ", snap.activeSources())).append("\n");

        int remaining = limit;
        int totalMatchedEntries = invItems.size() + moddedItems.size() + chestItems.size();
        if (totalMatchedEntries == 0) {
            sb.append("No matching items found.");
            return sb.toString();
        }

        // Allocate entries cleanly across non-empty buckets while respecting priority:
        // Player Inventory -> Modded Storage -> Nearby Chests (Lootr ignored)
        remaining = appendCategory(sb, "Player Inventory", invItems, remaining);
        String moddedHeader = moddedSourceNames.isEmpty()
                ? "Modded Storage"
                : "Modded Storage (" + String.join(", ", moddedSourceNames) + ")";
        remaining = appendCategory(sb, moddedHeader, moddedItems, remaining);
        remaining = appendCategory(sb, "Nearby Chests (Lootr ignored)", chestItems, remaining);

        int shown = limit - remaining;
        if (totalMatchedEntries > shown) {
            sb.append("... (").append(totalMatchedEntries - shown)
                    .append(" more item entries omitted; capped at ").append(limit)
                    .append("/").append(MAX_STOCK_SUMMARY_LIMIT).append(" — use `filter` or `check_storage` to narrow down)");
        }
        return sb.toString().trim();
    }

    private static int appendCategory(StringBuilder sb, String title, Map<String, Long> items, int remaining) {
        if (items.isEmpty()) {
            return remaining;
        }
        long totalCount = 0L;
        for (long v : items.values()) totalCount += v;
        sb.append("\n[").append(title).append(": ").append(items.size())
                .append(" unique, ").append(totalCount).append(" total]\n");
        if (remaining <= 0) {
            sb.append(" - (omitted due to entry cap)\n");
            return 0;
        }
        List<Map.Entry<String, Long>> sorted = new ArrayList<>(items.entrySet());
        sorted.sort((a, b) -> {
            int cmp = Long.compare(b.getValue(), a.getValue());
            return cmp != 0 ? cmp : a.getKey().compareToIgnoreCase(b.getKey());
        });
        int toShow = Math.min(remaining, sorted.size());
        for (int i = 0; i < toShow; i++) {
            Map.Entry<String, Long> e = sorted.get(i);
            sb.append(" - ").append(e.getKey()).append(": ").append(e.getValue()).append("\n");
        }
        if (sorted.size() > toShow) {
            sb.append(" - ... (+").append(sorted.size() - toShow).append(" more in ").append(title).append(")\n");
        }
        return remaining - toShow;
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
