package com.justenoughagents.agent;

import com.justenoughagents.storage.StorageAggregator;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class StockSummaryAndToolRegistryTest {

    @Test
    void stockSummaryPrioritizesModdedStorageOverChestsAndEnforcesHardMax60() {
        Map<String, Long> totals = new HashMap<>();
        Map<String, Map<String, Long>> bySource = new HashMap<>();

        // 2 player inventory items
        add(totals, bySource, "minecraft:diamond_pickaxe", "Player Inventory", 1);
        add(totals, bySource, "minecraft:torch", "Player Inventory", 64);

        // 40 modded storage items (AE2)
        for (int i = 0; i < 40; i++) {
            add(totals, bySource, "ae2:item_" + i, "AE2 ME Network", 100 + i);
        }

        // 40 nearby chest items
        for (int i = 0; i < 40; i++) {
            add(totals, bySource, "minecraft:chest_item_" + i, "Nearby Containers", 10 + i);
        }

        StorageAggregator.StorageSnapshot snap = new StorageAggregator.StorageSnapshot(
                totals, bySource, List.of("Player Inventory", "AE2 ME Network", "Nearby Containers")
        );

        // Default limit = 30
        String defaultSummary = StorageAggregator.formatStockSummary(snap, "", 0);
        assertTrue(defaultSummary.contains("cap: 30/60"));
        assertTrue(defaultSummary.contains("### Player Inventory"));
        assertTrue(defaultSummary.contains("### Modded Storage (Priority)"));
        assertTrue(defaultSummary.contains("omitted by strict cap of 30"));
        long defaultItemLines = defaultSummary.lines().filter(l -> l.startsWith(" - ") && !l.contains("cap reached")).count();
        assertEquals(30, defaultItemLines);

        // Requesting 500 must clamp to hard max 60
        String maxSummary = StorageAggregator.formatStockSummary(snap, "", 500);
        assertTrue(maxSummary.contains("cap: 60/60"));
        long maxItemLines = maxSummary.lines().filter(l -> l.startsWith(" - ") && !l.contains("cap reached")).count();
        assertEquals(60, maxItemLines);

        // Filter works
        String filtered = StorageAggregator.formatStockSummary(snap, "torch", 30);
        assertTrue(filtered.contains("minecraft:torch x64"));
        assertFalse(filtered.contains("ae2:item_0"));
    }

    @Test
    void orchestratorHas20StepCapAndRefinedPrompt() {
        assertEquals(20, AgentOrchestrator.DEFAULT_MAX_STEPS);
        assertEquals(20, AgentOrchestrator.HARD_MAX_STEPS);
        assertTrue(AgentOrchestrator.DEFAULT_SYSTEM_PROMPT.contains("26.1.2"));
        assertTrue(AgentOrchestrator.DEFAULT_SYSTEM_PROMPT.contains("stock_summary"));
        assertTrue(AgentOrchestrator.DEFAULT_SYSTEM_PROMPT.contains("Fair-Play"));
    }

    @Test
    void toolRegistryHasNoDuplicatesAndContainsStockSummaryAndTypeInTextBar() {
        List<AgentTool> tools = JeaToolRegistry.buildDefaultTools(
                () -> null,
                () -> null,
                () -> null,
                () -> null,
                16,
                25
        );
        Set<String> seen = new HashSet<>();
        for (AgentTool t : tools) {
            String name = t.definition().name();
            assertTrue(seen.add(name), "Duplicate tool name detected: " + name);
        }
        assertTrue(seen.contains("stock_summary"), "stock_summary tool must be registered");
        assertTrue(seen.contains("type_in_text_bar"), "type_in_text_bar tool must be registered");
    }

    @Test
    void targetShortSummaryIsConciseWhilePromptContextKeepsNbt() {
        TargetInspector.TargetInfo info = new TargetInspector.TargetInfo(
                false,
                "minecraft:furnace",
                "Furnace",
                "minecraft",
                new BlockPos(10, 64, -5),
                Map.of("facing", "north", "lit", "true"),
                List.of("#minecraft:mineable/pickaxe"),
                "{BurnTime:200,CookTime:15,Items:[{id:\"minecraft:iron_ore\"}]}",
                ItemStack.EMPTY
        );
        String shortSummary = info.toShortSummary();
        assertTrue(shortSummary.contains("Furnace"));
        assertTrue(shortSummary.contains("minecraft:furnace"));
        assertFalse(shortSummary.contains("BurnTime"), "Short summary must not dump raw NBT");

        String fullContext = info.toPromptContext();
        assertTrue(fullContext.contains("BurnTime"), "Full prompt context (for inspect_target) must keep NBT");
    }

    private static void add(
            Map<String, Long> totals,
            Map<String, Map<String, Long>> bySource,
            String itemId,
            String source,
            long count
    ) {
        totals.merge(itemId, count, Long::sum);
        bySource.computeIfAbsent(itemId, k -> new LinkedHashMap<>()).merge(source, count, Long::sum);
    }
}
