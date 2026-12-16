package com.justenoughagents.agent;

import com.justenoughagents.storage.StorageAggregator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TaskTrackerTest {

    @AfterEach
    void cleanup() {
        TaskTracker.getInstance().clearTask();
    }

    @Test
    void parsesTaskJsonAndPrioritizesModdedStorageOverChests() {
        TaskTracker.TaskDocument doc = TaskTracker.fromAgentJson(
                "Build Blast Furnace",
                "[{\"item\":\"minecraft:iron_ingot\",\"label\":\"Iron Ingot\",\"required\":64},{\"item\":\"diamond\",\"required\":4}]",
                "[{\"text\":\"Place controller\",\"done\":false},{\"text\":\"Add energy hatch\",\"done\":false}]"
        );
        TaskTracker.getInstance().setActiveTask(doc);
        assertEquals(2, doc.materials().size());
        assertEquals("minecraft:diamond", doc.materials().get(1).itemId());
        assertEquals(2, doc.steps().size());

        // Simulate storage with Nearby Containers (chests), Player Inventory, AND Applied Energistics 2
        Map<String, Long> ironSources = new LinkedHashMap<>();
        ironSources.put("Nearby Containers", 20L);
        ironSources.put("Applied Energistics 2", 40L);
        ironSources.put("Player Inventory", 10L);

        StorageAggregator.StorageSnapshot snap = new StorageAggregator.StorageSnapshot(
                Map.of("minecraft:iron_ingot", 70L, "minecraft:diamond", 2L),
                Map.of("minecraft:iron_ingot", ironSources, "minecraft:diamond", Map.of("Nearby Containers", 2L)),
                List.of("Player Inventory", "Applied Energistics 2", "Nearby Containers")
        );

        List<TaskTracker.MaterialProgress> progress = TaskTracker.evaluateProgress(doc, snap);
        assertEquals(2, progress.size());

        TaskTracker.MaterialProgress iron = progress.get(0);
        assertTrue(iron.isComplete());
        assertEquals(70L, iron.owned());
        assertEquals("AE2", iron.primarySourceBadge(), "Modded storage (AE2) must take priority over chests");
        assertEquals("Applied Energistics 2", iron.sourceBreakdown().keySet().iterator().next());

        TaskTracker.MaterialProgress diamond = progress.get(1);
        assertFalse(diamond.isComplete());
        assertEquals(2L, diamond.owned());
        assertEquals("Chest", diamond.primarySourceBadge());

        assertTrue(TaskTracker.getInstance().markStepDone(1, true));
        assertTrue(TaskTracker.getInstance().getActiveTask().steps().get(0).done());
    }
}
