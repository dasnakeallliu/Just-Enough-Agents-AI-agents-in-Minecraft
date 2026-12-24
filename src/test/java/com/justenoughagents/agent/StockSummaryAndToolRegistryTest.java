package com.justenoughagents.agent;

import com.justenoughagents.storage.StorageAggregator;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class StockSummaryAndToolRegistryTest {

    @Test
    void stockSummarySortsAndEnforcesHardCapOf60() {
        Map<String, Long> totals = new LinkedHashMap<>();
        Map<String, Map<String, Long>> bySource = new LinkedHashMap<>();
        for (int i = 1; i <= 100; i++) {
            String id = "minecraft:item_" + String.format("%03d", i);
            long count = i * 10L;
            totals.put(id, count);
            Map<String, Long> src = new LinkedHashMap<>();
            src.put(i % 2 == 0 ? "Applied Energistics 2" : "Player Inventory", count);
            bySource.put(id, src);
        }
        StorageAggregator.StorageSnapshot snap = new StorageAggregator.StorageSnapshot(
                totals,
                bySource,
                List.of("Player Inventory", "Applied Energistics 2")
        );

        // Requesting 200 must clamp to hard max 60
        String out = StorageAggregator.formatStockSummary(snap, "", "all", 200);
        assertTrue(out.contains("Showing top 60 of 100 unique item(s)"));
        assertTrue(out.contains("+40 more item type(s) omitted"));
        // Highest count item_100 (1000) should appear before item_099 (990)
        assertTrue(out.indexOf("minecraft:item_100: 1000") < out.indexOf("minecraft:item_099: 990"));

        // Source filter 'modded' should only include AE2 items (even numbers)
        String moddedOnly = StorageAggregator.formatStockSummary(snap, "", "modded", 10);
        assertTrue(moddedOnly.contains("minecraft:item_100: 1000 [Applied Energistics 2: 1000]"));
        assertFalse(moddedOnly.contains("Player Inventory:"));
    }

    @Test
    void toolRegistryHasZeroDuplicatesAndIncludesStockSummaryAndTypeInTextBar() {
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
            String name = t.definition().name().toLowerCase(Locale.ROOT);
            assertTrue(names.add(name), "Duplicate tool registered: " + name);
        }
        assertTrue(names.contains("stock_summary"), "stock_summary tool should be registered");
        assertFalse(names.contains("check_storage"), "legacy check_storage should not duplicate stock_summary");
        assertTrue(names.contains("type_in_text_bar"), "type_in_text_bar tool should be registered");
        assertTrue(names.contains("inspect_completed_quests"), "inspect_completed_quests tool should be registered");

        String prompt = AgentOrchestrator.DEFAULT_SYSTEM_PROMPT;
        assertTrue(prompt.contains("inspect_recipes"));
        assertTrue(prompt.contains("search_modpack_scripts"));
        assertTrue(prompt.contains("inspect_completed_quests"));
        assertTrue(prompt.contains("KubeJS"));
        assertTrue(prompt.contains("CraftTweaker"));
    }

    @Test
    void targetShortSummaryIsConciseAndOmitsRawNbt() {
        TargetInspector.TargetInfo info = new TargetInspector.TargetInfo(
                false,
                "minecraft:piston",
                "Piston",
                "minecraft",
                new BlockPos(10, 64, -5),
                Map.of("facing", "north", "extended", "false", "extra", "ignored"),
                List.of("#minecraft:mineable/pickaxe", "#forge:pistons"),
                "{HugeRawNbtKey:\"very_long_raw_nbt_dump_that_should_not_appear_in_short_summary\"}",
                null
        );
        String shortSummary = info.toShortSummary();
        assertTrue(shortSummary.contains("Piston"));
        assertTrue(shortSummary.contains("minecraft:piston"));
        assertTrue(shortSummary.length() <= 160);
        assertFalse(shortSummary.contains("HugeRawNbtKey"));
        assertFalse(shortSummary.contains("#minecraft:mineable/pickaxe"));

        // Deep context still has full NBT & tags for inspect_target
        String deep = info.toPromptContext();
        assertTrue(deep.contains("HugeRawNbtKey"));
        assertTrue(deep.contains("#minecraft:mineable/pickaxe"));
    }

    @Test
    void orchestratorMaxStepsCapIs20() {
        assertEquals(20, AgentOrchestrator.DEFAULT_MAX_STEPS);
        assertEquals(20, AgentOrchestrator.MAX_ALLOWED_STEPS);
    }
}
