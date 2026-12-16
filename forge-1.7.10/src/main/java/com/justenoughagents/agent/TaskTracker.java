package com.justenoughagents.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.justenoughagents.crafting.CraftingTreeResult;
import com.justenoughagents.storage.StorageAggregator;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Live HUD Task Tracker with prioritized storage counting (Modded Storage > Inventory > Chests, Lootr excluded) in pure Java 8.
 */
public final class TaskTracker {
    public static final class MaterialGoal {
        private final String itemId, label;
        private final long required;
        public MaterialGoal(String itemId, String label, long required) {
            this.itemId = itemId; this.label = label; this.required = required;
        }
        public String itemId() { return itemId; }
        public String label() { return label; }
        public long required() { return required; }
    }

    public static final class StepGoal {
        private final String text;
        private final boolean done;
        public StepGoal(String text, boolean done) { this.text = text; this.done = done; }
        public String text() { return text; }
        public boolean done() { return done; }
    }

    public static final class MaterialProgress {
        private final MaterialGoal goal;
        private final long owned;
        private final String primarySourceBadge;
        private final Map<String, Long> sourceBreakdown;
        public MaterialProgress(MaterialGoal goal, long owned, String badge, Map<String, Long> breakdown) {
            this.goal = goal; this.owned = owned; this.primarySourceBadge = badge; this.sourceBreakdown = breakdown;
        }
        public MaterialGoal goal() { return goal; }
        public long owned() { return owned; }
        public String primarySourceBadge() { return primarySourceBadge; }
        public Map<String, Long> sourceBreakdown() { return sourceBreakdown; }
        public boolean isComplete() { return owned >= goal.required(); }
    }

    public static final class TaskDocument {
        private final String title;
        private final List<MaterialGoal> materials;
        private final List<StepGoal> steps;
        private final long createdAtMs;
        public TaskDocument(String title, List<MaterialGoal> materials, List<StepGoal> steps, long createdAtMs) {
            this.title = title; this.materials = materials; this.steps = steps; this.createdAtMs = createdAtMs;
        }
        public String title() { return title; }
        public List<MaterialGoal> materials() { return materials; }
        public List<StepGoal> steps() { return steps; }
        public long createdAtMs() { return createdAtMs; }
    }

    private static final TaskTracker INSTANCE = new TaskTracker();
    private TaskDocument activeTask;

    public static TaskTracker getInstance() { return INSTANCE; }
    public synchronized TaskDocument getActiveTask() { return activeTask; }
    public synchronized void setActiveTask(TaskDocument doc) { this.activeTask = doc; }
    public synchronized void clearTask() { this.activeTask = null; }

    public synchronized boolean markStepDone(int oneBasedIndex, boolean done) {
        if (activeTask == null || oneBasedIndex < 1 || oneBasedIndex > activeTask.steps().size()) return false;
        List<StepGoal> updated = new ArrayList<StepGoal>(activeTask.steps());
        StepGoal old = updated.get(oneBasedIndex - 1);
        updated.set(oneBasedIndex - 1, new StepGoal(old.text(), done));
        this.activeTask = new TaskDocument(activeTask.title(), activeTask.materials(),
                Collections.unmodifiableList(updated), activeTask.createdAtMs());
        return true;
    }

    public static TaskDocument fromAgentJson(String title, String materialsJson, String stepsJson) {
        String cleanTitle = (title == null || title.trim().isEmpty()) ? "Active Task" : title.trim();
        List<MaterialGoal> mats = new ArrayList<MaterialGoal>();
        List<StepGoal> steps = new ArrayList<StepGoal>();
        if (materialsJson != null && !materialsJson.trim().isEmpty()) {
            JsonElement el = new JsonParser().parse(materialsJson);
            if (el.isJsonArray()) {
                JsonArray arr = el.getAsJsonArray();
                for (int i = 0; i < arr.size(); i++) {
                    JsonElement itemEl = arr.get(i);
                    if (!itemEl.isJsonObject()) continue;
                    JsonObject o = itemEl.getAsJsonObject();
                    String rawId = o.has("item") ? o.get("item").getAsString().trim()
                            : (o.has("item_id") ? o.get("item_id").getAsString().trim() : "");
                    if (rawId.isEmpty()) continue;
                    String itemId = rawId.contains(":") ? rawId : "minecraft:" + rawId;
                    String label = o.has("label") && !o.get("label").getAsString().trim().isEmpty()
                            ? o.get("label").getAsString().trim() : itemId;
                    long req = o.has("required") ? Math.max(1L, o.get("required").getAsLong())
                            : (o.has("count") ? Math.max(1L, o.get("count").getAsLong()) : 1L);
                    mats.add(new MaterialGoal(itemId, label, req));
                }
            }
        }
        if (stepsJson != null && !stepsJson.trim().isEmpty()) {
            JsonElement el = new JsonParser().parse(stepsJson);
            if (el.isJsonArray()) {
                JsonArray arr = el.getAsJsonArray();
                for (int i = 0; i < arr.size(); i++) {
                    JsonElement sEl = arr.get(i);
                    if (sEl.isJsonPrimitive()) {
                        String t = sEl.getAsString().trim();
                        if (!t.isEmpty()) steps.add(new StepGoal(t, false));
                    } else if (sEl.isJsonObject()) {
                        JsonObject o = sEl.getAsJsonObject();
                        String t = o.has("text") ? o.get("text").getAsString().trim() : "";
                        boolean d = o.has("done") && o.get("done").getAsBoolean();
                        if (!t.isEmpty()) steps.add(new StepGoal(t, d));
                    }
                }
            }
        }
        return new TaskDocument(cleanTitle, Collections.unmodifiableList(mats),
                Collections.unmodifiableList(steps), System.currentTimeMillis());
    }

    public static TaskDocument fromCraftingTree(CraftingTreeResult res) {
        CraftingTreeResult.CraftingNode root = res.getRoot();
        String title = "Craft " + root.totalNeeded() + "x " + root.displayName();
        List<MaterialGoal> mats = new ArrayList<MaterialGoal>();
        for (CraftingTreeResult.RawMaterialLine line : res.getRawMaterials()) {
            if (line.totalRequired() > 0) {
                mats.add(new MaterialGoal(line.itemId(), line.displayName(), line.totalRequired()));
            }
        }
        return new TaskDocument(title, Collections.unmodifiableList(mats),
                Collections.<StepGoal>emptyList(), System.currentTimeMillis());
    }

    public static List<MaterialProgress> evaluateProgress(TaskDocument doc, StorageAggregator.StorageSnapshot snap) {
        List<MaterialProgress> out = new ArrayList<MaterialProgress>();
        if (doc == null) return out;
        StorageAggregator.StorageSnapshot safe = snap != null ? snap : StorageAggregator.StorageSnapshot.empty();
        for (MaterialGoal goal : doc.materials()) {
            long total = safe.totals().containsKey(goal.itemId()) ? safe.totals().get(goal.itemId()) : 0L;
            Map<String, Long> rawSources = safe.byItemAndSource().containsKey(goal.itemId())
                    ? safe.byItemAndSource().get(goal.itemId()) : Collections.<String, Long>emptyMap();
            Map<String, Long> ordered = new LinkedHashMap<String, Long>();
            long moddedSum = 0L;
            String topModded = "";
            for (Map.Entry<String, Long> e : rawSources.entrySet()) {
                long cnt = e.getValue() == null ? 0L : e.getValue();
                if (cnt <= 0) continue;
                if (!"Player Inventory".equals(e.getKey()) && !"Nearby Containers".equals(e.getKey())) {
                    ordered.put(e.getKey(), cnt);
                    moddedSum += cnt;
                    if (topModded.isEmpty()) topModded = shortLabel(e.getKey());
                }
            }
            if (rawSources.containsKey("Player Inventory") && rawSources.get("Player Inventory") > 0) {
                ordered.put("Player Inventory", rawSources.get("Player Inventory"));
            }
            if (rawSources.containsKey("Nearby Containers") && rawSources.get("Nearby Containers") > 0) {
                ordered.put("Nearby Containers", rawSources.get("Nearby Containers"));
            }
            String badge = moddedSum > 0 ? topModded
                    : (ordered.containsKey("Player Inventory") ? "Inv"
                    : (ordered.containsKey("Nearby Containers") ? "Chest" : ""));
            out.add(new MaterialProgress(goal, total, badge, ordered));
        }
        return out;
    }

    public static String formatProgressSummary(TaskDocument doc, StorageAggregator.StorageSnapshot snap) {
        if (doc == null) return "No active task.";
        StringBuilder sb = new StringBuilder("Task: ").append(doc.title()).append("\n");
        for (MaterialProgress mp : evaluateProgress(doc, snap)) {
            sb.append(mp.isComplete() ? "  [OK] " : "  [ ] ").append(mp.goal().label())
                    .append(": ").append(mp.owned()).append("/").append(mp.goal().required()).append("\n");
        }
        return sb.toString().trim();
    }

    private static String shortLabel(String s) {
        String l = s.toLowerCase();
        if (l.contains("applied") || l.contains("ae2")) return "AE2";
        if (l.contains("refined")) return "RS";
        return s.length() > 8 ? s.substring(0, 8) : s;
    }
}
