package com.justenoughagents.storage;

import com.justenoughagents.agent.AgentOrchestrator;
import com.justenoughagents.agent.AgentTool;
import com.justenoughagents.agent.JeaToolRegistry;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class StockSummaryAndToolRegistryTest {

    @Test
    void stockSummaryRespectsPriorityAndHardCap60() {
        Map<String, Long> totals = new HashMap<>();
        Map<String, Map<String, Long>> bySource = new LinkedHashMap<>();

        for (int i = 1; i <= 80; i++) {
            String item = "minecraft:item_" + i;
            String src = i <= 20 ? "Player Inventory" : (i <= 50 ? "AE2 ME Network" : "Nearby Containers");
            long count = 100L + i;
            totals.put(item, count);
            bySource.computeIfAbsent(item, k -> new LinkedHashMap<>()).put(src, count);
        }

        StorageAggregator.StorageSnapshot snap = new StorageAggregator.StorageSnapshot(
                totals,
                bySource,
                List.of("Player Inventory", "AE2 ME Network", "Nearby Containers")
        );

        // Requesting 500 must be hard-capped at 60
        String summary = StorageAggregator.summarizeStock(snap, "", 500);
        assertTrue(summary.contains("limit=60"));
        assertTrue(summary.contains("[Player Inventory:"));
        assertTrue(summary.contains("[Modded Storage (AE2 ME Network):"));
        assertTrue(summary.contains("[Nearby Chests (Lootr ignored):"));
        assertTrue(summary.contains("capped at 60/60"));

        // Default limit when <= 0 is 30
        String defaultSummary = StorageAggregator.summarizeStock(snap, "", 0);
        assertTrue(defaultSummary.contains("limit=30"));
        assertTrue(defaultSummary.contains("capped at 30/60"));

        // Filter narrows results cleanly
        String filtered = StorageAggregator.summarizeStock(snap, "item_10", 30);
        assertTrue(filtered.contains("minecraft:item_10"));
        assertFalse(filtered.contains("minecraft:item_9:"));
    }

    @Test
    void toolRegistryHasZeroDuplicatesAndIncludesStockSummaryAndTextBar() {
        List<AgentTool> tools = JeaToolRegistry.buildDefaultTools(
                () -> null,
                () -> null,
                () -> null,
                () -> null,
                16,
                25
        );
        Set<String> seen = new HashSet<>();
        for (AgentTool tool : tools) {
            String name = tool.definition().name().toLowerCase(Locale.ROOT);
            assertTrue(seen.add(name), "Duplicate tool name detected: " + name);
        }
        assertTrue(seen.contains("stock_summary"));
        assertTrue(seen.contains("check_storage"));
        assertTrue(seen.contains("type_in_text_bar"));
        assertEquals(20, AgentOrchestrator.DEFAULT_MAX_STEPS);
        assertEquals(20, AgentOrchestrator.MAX_ALLOWED_STEPS);
    }
}
