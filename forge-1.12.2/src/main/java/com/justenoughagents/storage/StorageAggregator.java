package com.justenoughagents.storage;

import com.justenoughagents.api.JeaApi;
import com.justenoughagents.api.JeaStorageAdapter;
import com.justenoughagents.compat.GregTechMetaItemSupport;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraftforge.items.CapabilityItemHandler;
import net.minecraftforge.items.IItemHandler;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Aggregates player inventory, modded storage adapters (higher priority), and nearby chests
 * (ignoring Lootr containers) in Minecraft 1.12.2 Forge (pure Java 8).
 */
public final class StorageAggregator {
    public static final class StorageSnapshot {
        private final Map<String, Long> totals;
        private final Map<String, Map<String, Long>> byItemAndSource;
        private final List<String> activeSources;

        public StorageSnapshot(Map<String, Long> totals, Map<String, Map<String, Long>> byItemAndSource, List<String> activeSources) {
            this.totals = totals;
            this.byItemAndSource = byItemAndSource;
            this.activeSources = activeSources;
        }

        public Map<String, Long> totals() { return totals; }
        public Map<String, Map<String, Long>> byItemAndSource() { return byItemAndSource; }
        public List<String> activeSources() { return activeSources; }

        public static StorageSnapshot empty() {
            return new StorageSnapshot(Collections.<String, Long>emptyMap(),
                    Collections.<String, Map<String, Long>>emptyMap(),
                    Collections.<String>emptyList());
        }
    }

    private StorageAggregator() {
    }

    public static StorageSnapshot collect(EntityPlayer player, int scanRadius) {
        if (player == null) return StorageSnapshot.empty();
        Map<String, Long> totals = new HashMap<String, Long>();
        Map<String, Map<String, Long>> byItem = new HashMap<String, Map<String, Long>>();
        List<String> sources = new ArrayList<String>();

        // 1. Player Inventory
        Map<String, Long> inv = new HashMap<String, Long>();
        for (ItemStack s : player.inventory.mainInventory) addStack(inv, s);
        for (ItemStack s : player.inventory.offHandInventory) addStack(inv, s);
        mergeSource("Player Inventory", inv, totals, byItem, sources);

        // 2. Third-party modded storage adapters (higher priority than chests!)
        for (JeaStorageAdapter adapter : JeaApi.getRegisteredStorageAdapters()) {
            try {
                if (!adapter.isAvailable()) continue;
                Map<String, Long> items = adapter.queryItems(player, scanRadius);
                mergeSource(adapter.getSourceName(), items, totals, byItem, sources);
            } catch (Throwable ignored) {
            }
        }

        // 3. Nearby containers / chests (lowest priority, Lootr excluded)
        if (!player.world.isRemote) {
            Map<String, Long> chests = scanNearbyChests(player, scanRadius);
            mergeSource("Nearby Containers", chests, totals, byItem, sources);
        }

        return new StorageSnapshot(totals, byItem, sources);
    }

    private static Map<String, Long> scanNearbyChests(EntityPlayer player, int scanRadius) {
        Map<String, Long> counts = new HashMap<String, Long>();
        World world = player.world;
        int r = Math.min(Math.max(scanRadius, 4), 20);
        BlockPos origin = player.getPosition();
        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -6; dy <= 6; dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    BlockPos pos = origin.add(dx, dy, dz);
                    if (!world.isBlockLoaded(pos)) continue;
                    TileEntity te = world.getTileEntity(pos);
                    if (te == null || isLootrTile(te)) continue;
                    if (te.hasCapability(CapabilityItemHandler.ITEM_HANDLER_CAPABILITY, null)) {
                        IItemHandler handler = te.getCapability(CapabilityItemHandler.ITEM_HANDLER_CAPABILITY, null);
                        if (handler != null) {
                            int slots = handler.getSlots();
                            for (int i = 0; i < slots; i++) {
                                addStack(counts, handler.getStackInSlot(i));
                            }
                        }
                    }
                }
            }
        }
        return counts;
    }

    private static boolean isLootrTile(TileEntity te) {
        if (te == null) return false;
        if (te.getClass().getName().toLowerCase().contains("lootr")) return true;
        try {
            ResourceLocation key = te.getBlockType().getRegistryName();
            if (key != null && "lootr".equalsIgnoreCase(key.getNamespace())) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void addStack(Map<String, Long> counts, ItemStack stack) {
        if (stack == null || stack.isEmpty()) return;
        String id = GregTechMetaItemSupport.itemKey(stack);
        if (id.isEmpty()) return;
        Long prev = counts.get(id);
        counts.put(id, (prev == null ? 0L : prev) + stack.getCount());
    }

    public static final int DEFAULT_STOCK_SUMMARY_LIMIT = 30;
    public static final int MAX_STOCK_SUMMARY_LIMIT = 60;

    /**
     * Formats a bounded, priority-ordered stock summary (Player Inventory, Modded Storage AE2/RS > Nearby Chests)
     * sorted by descending item quantity with a strict upper cap (default 30, hard max 60).
     */
    public static String formatStockSummary(StorageSnapshot snap, String filter, int requestedLimit) {
        if (snap == null || snap.totals().isEmpty()) {
            return "Stock Summary: No items found in Player Inventory, Modded Storage, or Nearby Containers (Lootr ignored).";
        }
        int limit = requestedLimit <= 0 ? DEFAULT_STOCK_SUMMARY_LIMIT
                : Math.max(1, Math.min(MAX_STOCK_SUMMARY_LIMIT, requestedLimit));
        String f = filter == null ? "" : filter.trim().toLowerCase(Locale.ROOT);

        List<Map.Entry<String, Long>> matched = new ArrayList<Map.Entry<String, Long>>();
        for (Map.Entry<String, Long> e : snap.totals().entrySet()) {
            if (e.getValue() == null || e.getValue().longValue() <= 0L) continue;
            if (!f.isEmpty() && !e.getKey().toLowerCase(Locale.ROOT).contains(f)) continue;
            matched.add(e);
        }
        Collections.sort(matched, new Comparator<Map.Entry<String, Long>>() {
            @Override
            public int compare(Map.Entry<String, Long> a, Map.Entry<String, Long> b) {
                int cmp = Long.compare(b.getValue().longValue(), a.getValue().longValue());
                return cmp != 0 ? cmp : a.getKey().compareTo(b.getKey());
            }
        });

        StringBuilder sb = new StringBuilder();
        sb.append("Stock Summary (Sources: ").append(snap.activeSources())
                .append(" | Matched: ").append(matched.size())
                .append(" | Showing up to ").append(limit).append("):\n");
        if (matched.isEmpty()) {
            sb.append("No matching items for filter '").append(f).append("'.");
            return sb.toString();
        }
        int shown = Math.min(limit, matched.size());
        for (int i = 0; i < shown; i++) {
            Map.Entry<String, Long> e = matched.get(i);
            sb.append(" - ").append(e.getKey()).append(": ").append(e.getValue());
            Map<String, Long> bySrc = snap.byItemAndSource().get(e.getKey());
            if (bySrc != null && !bySrc.isEmpty()) {
                sb.append(" [");
                int idx = 0;
                for (Map.Entry<String, Long> se : bySrc.entrySet()) {
                    if (idx++ > 0) sb.append(", ");
                    sb.append(shortSourceLabel(se.getKey())).append(": ").append(se.getValue());
                }
                sb.append("]");
            }
            sb.append("\n");
        }
        if (matched.size() > shown) {
            sb.append("... and ").append(matched.size() - shown)
                    .append(" more item types (narrow with filter or increase limit up to ")
                    .append(MAX_STOCK_SUMMARY_LIMIT).append(").");
        }
        return sb.toString().trim();
    }

    private static String shortSourceLabel(String src) {
        if (src == null) return "Storage";
        String lower = src.toLowerCase(Locale.ROOT);
        if (lower.contains("player")) return "Inv";
        if (lower.contains("ae2") || lower.contains("applied")) return "AE2";
        if (lower.contains("refined")) return "RS";
        if (lower.contains("nearby") || lower.contains("chest") || lower.contains("container")) return "Chests";
        return src;
    }

    private static void mergeSource(String srcName, Map<String, Long> items,
                                    Map<String, Long> totals,
                                    Map<String, Map<String, Long>> byItem,
                                    List<String> sources) {
        if (items == null || items.isEmpty()) return;
        String safeName = srcName == null ? "Storage" : srcName;
        sources.add(safeName);
        for (Map.Entry<String, Long> e : items.entrySet()) {
            if (e.getValue() == null || e.getValue() <= 0) continue;
            Long prev = totals.get(e.getKey());
            totals.put(e.getKey(), (prev == null ? 0L : prev) + e.getValue());
            Map<String, Long> srcMap = byItem.get(e.getKey());
            if (srcMap == null) {
                srcMap = new LinkedHashMap<String, Long>();
                byItem.put(e.getKey(), srcMap);
            }
            Long sp = srcMap.get(safeName);
            srcMap.put(safeName, (sp == null ? 0L : sp) + e.getValue());
        }
    }
}
