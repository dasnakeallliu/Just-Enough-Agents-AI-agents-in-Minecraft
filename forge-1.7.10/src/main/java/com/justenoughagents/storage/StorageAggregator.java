package com.justenoughagents.storage;

import com.justenoughagents.api.JeaApi;
import com.justenoughagents.api.JeaStorageAdapter;
import com.justenoughagents.compat.GregTech5MetaItemSupport;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Aggregates player inventory, modded storage adapters (higher priority), and nearby IInventory chests
 * in Minecraft 1.7.10 Forge (pure Java 8, metadata-aware for GT5 MetaItems).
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

        // 1. Player Inventory (1.7.10 ItemStack[] array)
        Map<String, Long> inv = new HashMap<String, Long>();
        if (player.inventory != null && player.inventory.mainInventory != null) {
            for (ItemStack s : player.inventory.mainInventory) addStack(inv, s);
        }
        mergeSource("Player Inventory", inv, totals, byItem, sources);

        // 2. Third-party modded storage adapters (AE2 / Logistics Pipes / etc. — higher priority than chests!)
        for (JeaStorageAdapter adapter : JeaApi.getRegisteredStorageAdapters()) {
            try {
                if (!adapter.isAvailable()) continue;
                Map<String, Long> items = adapter.queryItems(player, scanRadius);
                mergeSource(adapter.getSourceName(), items, totals, byItem, sources);
            } catch (Throwable ignored) {
            }
        }

        // 3. Nearby IInventory containers / chests (lowest priority)
        if (player.worldObj != null && !player.worldObj.isRemote) {
            Map<String, Long> chests = scanNearbyChests(player, scanRadius);
            mergeSource("Nearby Containers", chests, totals, byItem, sources);
        }

        return new StorageSnapshot(totals, byItem, sources);
    }

    private static Map<String, Long> scanNearbyChests(EntityPlayer player, int scanRadius) {
        Map<String, Long> counts = new HashMap<String, Long>();
        World world = player.worldObj;
        int r = Math.min(Math.max(scanRadius, 4), 20);
        int ox = (int) Math.floor(player.posX);
        int oy = (int) Math.floor(player.posY);
        int oz = (int) Math.floor(player.posZ);
        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -6; dy <= 6; dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    int x = ox + dx, y = oy + dy, z = oz + dz;
                    if (y < 0 || y > 255 || !world.blockExists(x, y, z)) continue;
                    TileEntity te = world.getTileEntity(x, y, z);
                    if (te instanceof IInventory && !isLootrTile(te)) {
                        IInventory inv = (IInventory) te;
                        int slots = inv.getSizeInventory();
                        for (int i = 0; i < slots; i++) {
                            addStack(counts, inv.getStackInSlot(i));
                        }
                    }
                }
            }
        }
        return counts;
    }

    private static boolean isLootrTile(TileEntity te) {
        return te != null && te.getClass().getName().toLowerCase().contains("lootr");
    }

    private static void addStack(Map<String, Long> counts, ItemStack stack) {
        if (GregTech5MetaItemSupport.isEmpty(stack)) return;
        String id = GregTech5MetaItemSupport.itemKey(stack);
        if (id.isEmpty()) return;
        Long prev = counts.get(id);
        counts.put(id, (prev == null ? 0L : prev) + stack.stackSize);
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
