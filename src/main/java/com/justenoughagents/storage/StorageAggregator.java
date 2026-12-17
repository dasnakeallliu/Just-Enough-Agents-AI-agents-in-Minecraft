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

    public static final int DEFAULT_STOCK_SUMMARY_LIMIT = 30;
    public static final int MAX_STOCK_SUMMARY_LIMIT = 60;

    /**
     * Produces a bounded, count-sorted stock summary across Player Inventory, Modded Storage
     * (AE2, Refined Storage, Occultism, Mekanism QIO, Addons — higher priority than chests),
     * and Nearby Containers (Lootr excluded). Hard-capped at 60 items to protect LLM context.
     */
    public static String formatStockSummary(StorageSnapshot snap, String filter, String sourceFilter, int requestedLimit) {
        if (snap == null) {
            return "No storage data available.";
        }
        int limit = Math.max(1, Math.min(requestedLimit <= 0 ? DEFAULT_STOCK_SUMMARY_LIMIT : requestedLimit, MAX_STOCK_SUMMARY_LIMIT));
        String f = filter == null ? "" : filter.trim().toLowerCase(java.util.Locale.ROOT);
        String sf = sourceFilter == null ? "all" : sourceFilter.trim().toLowerCase(java.util.Locale.ROOT);

        List<String> includedSources = new ArrayList<>();
        for (String src : snap.activeSources()) {
            if (matchesSourceFilter(src, sf)) {
                includedSources.add(src);
            }
        }

        // Aggregate filtered counts while preserving priority-ordered source breakdown
        Map<String, Long> filteredTotals = new LinkedHashMap<>();
        Map<String, Map<String, Long>> filteredSources = new LinkedHashMap<>();
        long grandTotalCount = 0L;

        for (Map.Entry<String, Long> entry : snap.totals().entrySet()) {
            String itemId = entry.getKey();
            if (!f.isEmpty() && !itemId.toLowerCase(java.util.Locale.ROOT).contains(f)) {
                continue;
            }
            Map<String, Long> perSrc = snap.byItemAndSource().get(itemId);
            long itemTotal = 0L;
            Map<String, Long> matchedSrcMap = new LinkedHashMap<>();
            if (perSrc != null && !perSrc.isEmpty()) {
                for (Map.Entry<String, Long> se : perSrc.entrySet()) {
                    if (matchesSourceFilter(se.getKey(), sf) && se.getValue() != null && se.getValue() > 0) {
                        itemTotal += se.getValue();
                        matchedSrcMap.put(se.getKey(), se.getValue());
                    }
                }
            } else if ("all".equals(sf)) {
                itemTotal = entry.getValue() != null ? entry.getValue() : 0L;
            }
            if (itemTotal > 0L) {
                filteredTotals.put(itemId, itemTotal);
                filteredSources.put(itemId, matchedSrcMap);
                grandTotalCount += itemTotal;
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("Stock Summary (priority: Player Inventory > Modded Storage > Nearby Chests; Lootr ignored)\n");
        sb.append("Active sources: ").append(includedSources.isEmpty() ? "None" : String.join(", ", includedSources)).append("\n");
        if (filteredTotals.isEmpty()) {
            sb.append("No matching items found");
            if (!f.isEmpty()) sb.append(" for filter '").append(f).append("'");
            if (!"all".equals(sf)) sb.append(" in source '").append(sf).append("'");
            sb.append(".");
            return sb.toString();
        }

        List<Map.Entry<String, Long>> sorted = new ArrayList<>(filteredTotals.entrySet());
        sorted.sort((a, b) -> {
            int cmp = Long.compare(b.getValue(), a.getValue());
            return cmp != 0 ? cmp : a.getKey().compareToIgnoreCase(b.getKey());
        });

        int shown = Math.min(limit, sorted.size());
        sb.append("Showing top ").append(shown).append(" of ").append(sorted.size())
                .append(" unique item(s) (total count: ").append(grandTotalCount).append("):\n");

        for (int i = 0; i < shown; i++) {
            Map.Entry<String, Long> e = sorted.get(i);
            sb.append(" - ").append(e.getKey()).append(": ").append(e.getValue());
            Map<String, Long> srcMap = filteredSources.get(e.getKey());
            if (srcMap != null && !srcMap.isEmpty()) {
                sb.append(" [");
                int idx = 0;
                for (Map.Entry<String, Long> se : srcMap.entrySet()) {
                    if (idx++ > 0) sb.append(", ");
                    sb.append(se.getKey()).append(": ").append(se.getValue());
                }
                sb.append("]");
            }
            sb.append("\n");
        }

        int omitted = sorted.size() - shown;
        if (omitted > 0) {
            sb.append("... (+").append(omitted).append(" more item type(s) omitted; pass 'filter' or 'source' to narrow).");
        }
        return sb.toString().trim();
    }

    private static boolean matchesSourceFilter(String sourceName, String sourceFilter) {
        if (sourceFilter == null || sourceFilter.isEmpty() || "all".equals(sourceFilter)) {
            return true;
        }
        String lower = sourceName == null ? "" : sourceName.toLowerCase(java.util.Locale.ROOT);
        return switch (sourceFilter) {
            case "inventory", "player" -> lower.contains("player inventory");
            case "chests", "chest", "containers", "nearby" -> lower.contains("nearby");
            case "modded", "network", "ae2", "rs", "qio" -> !lower.contains("player inventory") && !lower.contains("nearby");
            default -> lower.contains(sourceFilter);
        };
    }
}
