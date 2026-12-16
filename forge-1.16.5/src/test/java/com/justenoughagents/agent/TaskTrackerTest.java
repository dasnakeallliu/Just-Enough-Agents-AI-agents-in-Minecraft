package com.justenoughagents.agent;

import com.justenoughagents.storage.StorageAggregator;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class TaskTrackerTest {
    @Test
    public void testSetEvaluateAndClearTask() {
        TaskTracker tracker = TaskTracker.getInstance();
        tracker.clearTask();
        assertNull(tracker.getActiveTask());

        TaskTracker.TaskDocument doc = TaskTracker.fromAgentJson(
                "Build Piston",
                "[{\"item\":\"minecraft:iron_ingot\",\"required\":10},{\"item\":\"minecraft:redstone\",\"required\":4}]",
                "[\"Gather iron\"]"
        );
        tracker.setActiveTask(doc);
        assertNotNull(tracker.getActiveTask());
        assertEquals("Build Piston", tracker.getActiveTask().title());
        assertEquals(2, tracker.getActiveTask().materials().size());

        Map<String, Long> totals = new LinkedHashMap<String, Long>();
        totals.put("minecraft:iron_ingot", 10L);
        Map<String, Map<String, Long>> bySource = new LinkedHashMap<String, Map<String, Long>>();
        Map<String, Long> ironSrc = new LinkedHashMap<String, Long>();
        ironSrc.put("AE2 Storage", 10L);
        bySource.put("minecraft:iron_ingot", ironSrc);

        StorageAggregator.StorageSnapshot snap = new StorageAggregator.StorageSnapshot(totals, bySource, Collections.singletonList("AE2 Storage"));
        List<TaskTracker.MaterialProgress> progress = TaskTracker.evaluateProgress(doc, snap);
        assertTrue(progress.get(0).isComplete());
        assertEquals("AE2", progress.get(0).primarySourceBadge());
        assertFalse(progress.get(1).isComplete());

        tracker.clearTask();
        assertNull(tracker.getActiveTask());
    }
}
