package com.justenoughagents.agent;

import com.justenoughagents.storage.StorageAggregator;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class StockSummaryAndToolsTest {

    @Test
    void stockSummaryEnforcesDefault30AndHardMax60() {
        Map<String, Long> totals = new HashMap<>();
        Map<String, Map<String, Long>> bySource = new HashMap<>();
        for (int i = 1; i <= 80; i++) {
            String id = String.format("minecraft:item_%02d", i);
            long count = i * 10L;
            totals.put(id, count);
            Map<String, Long> src = new LinkedHashMap<>();
            src.put("AE2 ME Network", count - 2);
            src.put("Player Inventory", 2L);
            bySource.put(id, src);
        }
        StorageAggregator.StorageSnapshot snap = new StorageAggregator.StorageSnapshot(
                totals,
                bySource,
                List.of("Player Inventory", "AE2 ME Network", "Nearby Containers")
        );

        String defaultSummary = StorageAggregator.formatStockSummary(snap, "", 0);
        assertTrue(defaultSummary.contains("Showing top 30 of 80"));
        assertTrue(defaultSummary.contains("AE2 ME Network"));
        assertTrue(defaultSummary.contains("Lootr ignored"));
        assertTrue(defaultSummary.contains("50 more item type(s) omitted"));

        String cappedSummary = StorageAggregator.formatStockSummary(snap, "", 999);
        assertTrue(cappedSummary.contains("Showing top 60 of 80"));
        assertTrue(cappedSummary.contains("cap=60"));
        assertTrue(cappedSummary.contains("20 more item type(s) omitted"));

        String filtered = StorageAggregator.formatStockSummary(snap, "item_7", 30);
        assertTrue(filtered.contains("minecraft:item_79"));
        assertFalse(filtered.contains("minecraft:item_01"));
    }

    @Test
    void toolRegistryHasNoDuplicatesAndIncludesStockSummaryAndTypeInTextBar() {
        List<AgentTool> tools = JeaToolRegistry.buildDefaultTools(
                () -> null,
                () -> null,
                () -> null,
                () -> null,
                16,
                25
        );
        Set<String> names = new HashSet<>();
        for (AgentTool t : tools) {
            String name = t.definition().name();
            assertTrue(names.add(name), "Duplicate tool registered: " + name);
        }
        assertTrue(names.contains("stock_summary"), "Missing stock_summary tool");
        assertTrue(names.contains("type_in_text_bar"), "Missing type_in_text_bar tool");
        assertTrue(names.contains("inspect_target"), "Missing inspect_target tool");
    }

    @Test
    void orchestratorMaxStepsAndSystemPromptConfigured() {
        assertEquals(20, AgentOrchestrator.DEFAULT_MAX_STEPS);
        assertEquals(20, AgentOrchestrator.HARD_MAX_STEPS);
        assertTrue(AgentOrchestrator.DEFAULT_SYSTEM_PROMPT.contains("26.4"));
        assertTrue(AgentOrchestrator.DEFAULT_SYSTEM_PROMPT.contains("stock_summary"));
        assertTrue(AgentOrchestrator.DEFAULT_SYSTEM_PROMPT.contains("Fair-Play"));
    }

    @Test
    void targetInfoShortSummaryIsConciseAndOmitsRawNbt() {
        TargetInspector.TargetInfo info = new TargetInspector.TargetInfo(
                false,
                "minecraft:furnace",
                "Furnace",
                "minecraft",
                new BlockPos(10, 64, -5),
                Map.of("facing", "north", "lit", "true"),
                List.of("#minecraft:mineable/pickaxe"),
                "{BurnTime:200,Items:[{Slot:0b,id:\"minecraft:coal\"}]}",
                null
        );
        String shortSummary = info.toShortSummary();
        assertTrue(shortSummary.contains("Furnace"));
        assertTrue(shortSummary.contains("minecraft:furnace"));
        assertTrue(shortSummary.contains("[10, 64, -5]"));
        assertFalse(shortSummary.contains("BurnTime"), "Short summary must not include raw NBT");
        assertTrue(info.toPromptContext().contains("BurnTime"), "Full prompt context keeps NBT for inspect_target");
    }
}
