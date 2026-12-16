package com.justenoughagents.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.justenoughagents.crafting.CraftingTreeResult;
import com.justenoughagents.storage.StorageAggregator;
import com.justenoughagents.util.Java8Compat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class TaskTracker {
    private static final JsonParser PARSER = new JsonParser();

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

        public MaterialProgress(MaterialGoal goal, long owned, String primarySourceBadge, Map<String, Long> sourceBreakdown) {
            this.goal = goal; this.owned = owned; this.primarySourceBadge = primarySourceBadge; this.sourceBreakdown = sourceBreakdown;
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
            this.title = title;
            this.materials = Collections.unmodifiableList(new ArrayList<MaterialGoal>(materials));
            this.steps = Collections.unmodifiableList(new ArrayList<StepGoal>(steps));
            this.createdAtMs = createdAtMs;
        }
        public String title() { return title; }
        public List<MaterialGoal> materials() { return materials; }
        public List<StepGoal> steps() { return steps; }
        public long createdAtMs() { return createdAtMs; }
    }

    private static final TaskTracker INSTANCE = new TaskTracker();
    private TaskDocument activeTask;

    private TaskTracker() {
    }

    public static TaskTracker getInstance() { return INSTANCE; }
    public synchronized TaskDocument getActiveTask() { return activeTask; }
    public synchronized void setActiveTask(TaskDocument doc) { this.activeTask = doc; }
    public synchronized void clearTask() { this.activeTask = null; }

    public synchronized boolean markStepDone(int oneBasedIndex, boolean done) {
        if (activeTask == null || oneBasedIndex < 1 || oneBasedIndex > activeTask.steps().size()) return false;
        List<StepGoal> updated = new ArrayList<StepGoal>(activeTask.steps());
        StepGoal old = updated.get(oneBasedIndex - 1);
        updated.set(oneBasedIndex - 1, new StepGoal(old.text(), done));
        this.activeTask = new TaskDocument(activeTask.title(), activeTask.materials(), updated, activeTask.createdAtMs());
        return true;
    }

    public static TaskDocument fromAgentJson(String title, String materialsJson, String stepsJson) {
        String cleanTitle = Java8Compat.isBlank(title) ? "Active Task" : title.trim();
        List<MaterialGoal> materials = new ArrayList<MaterialGoal>();
        List<StepGoal> steps = new ArrayList<StepGoal>();

        if (!Java8Compat.isBlank(materialsJson)) {
            JsonElement el = PARSER.parse(materialsJson);
            if (el.isJsonArray()) {
                JsonArray arr = el.getAsJsonArray();
                for (JsonElement itemEl : arr) {
                    if (!itemEl.isJsonObject()) continue;
                    JsonObject o = itemEl.getAsJsonObject();
                    String rawId = o.has("item") ? o.get("item").getAsString().trim()
                            : (o.has("item_id") ? o.get("item_id").getAsString().trim() : "");
                    if (rawId.isEmpty()) continue;
                    String itemId = rawId.contains(":") ? rawId : "minecraft:" + rawId;
                    String label = o.has("label") && !Java8Compat.isBlank(o.get("label").getAsString())
                            ? o.get("label").getAsString().trim() : prettyName(itemId);
                    long required = o.has("required") ? Math.max(1L, o.get("required").getAsLong())
                            : (o.has("count") ? Math.max(1L, o.get("count").getAsLong()) : 1L);
                    materials.add(new MaterialGoal(itemId, label, required));
                }
            }
        }
        if (!Java8Compat.isBlank(stepsJson)) {
            JsonElement el = PARSER.parse(stepsJson);
            if (el.isJsonArray()) {
                for (JsonElement sEl : el.getAsJsonArray()) {
                    if (sEl.isJsonPrimitive()) {
                        String t = sEl.getAsString().trim();
                        if (!t.isEmpty()) steps.add(new StepGoal(t, false));
                    } else if (sEl.isJsonObject()) {
                        JsonObject o = sEl.getAsJsonObject();
                        String t = o.has("text") ? o.get("text").getAsString().trim() : "";
                        boolean done = o.has("done") && o.get("done").getAsBoolean();
                        if (!t.isEmpty()) steps.add(new StepGoal(t, done));
                    }
                }
            }
        }
        return new TaskDocument(cleanTitle, materials, steps, System.currentTimeMillis());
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
        return new TaskDocument(title, mats, Collections.<StepGoal>emptyList(), System.currentTimeMillis());
    }

    public static List<MaterialProgress> evaluateProgress(TaskDocument doc, StorageAggregator.StorageSnapshot snap) {
        List<MaterialProgress> out = new ArrayList<MaterialProgress>();
        if (doc == null) return out;
        StorageAggregator.StorageSnapshot safeSnap = snap != null ? snap : StorageAggregator.StorageSnapshot.empty();

        for (MaterialGoal goal : doc.materials()) {
            long total = safeSnap.totals().containsKey(goal.itemId()) ? safeSnap.totals().get(goal.itemId()) : 0L;
            Map<String, Long> rawSources = safeSnap.byItemAndSource().containsKey(goal.itemId())
                    ? safeSnap.byItemAndSource().get(goal.itemId()) : Collections.<String, Long>emptyMap();

            Map<String, Long> ordered = new LinkedHashMap<String, Long>();
            String primaryBadge = "";
            long moddedSum = 0L;
            String topModdedSource = "";

            for (Map.Entry<String, Long> e : rawSources.entrySet()) {
                String src = e.getKey();
                long cnt = e.getValue() == null ? 0L : e.getValue();
                if (cnt <= 0) continue;
                if (!"Player Inventory".equals(src) && !"Nearby Containers".equals(src)) {
                    ordered.put(src, cnt);
                    moddedSum += cnt;
                    if (topModdedSource.isEmpty()) topModdedSource = shortSourceLabel(src);
                }
            }
            if (rawSources.containsKey("Player Inventory") && rawSources.get("Player Inventory") > 0) {
                ordered.put("Player Inventory", rawSources.get("Player Inventory"));
            }
            if (rawSources.containsKey("Nearby Containers") && rawSources.get("Nearby Containers") > 0) {
                ordered.put("Nearby Containers", rawSources.get("Nearby Containers"));
            }

            if (moddedSum > 0) primaryBadge = topModdedSource;
            else if (ordered.containsKey("Player Inventory")) primaryBadge = "Inv";
            else if (ordered.containsKey("Nearby Containers")) primaryBadge = "Chest";

            out.add(new MaterialProgress(goal, total, primaryBadge, ordered));
        }
        return out;
    }

    public static String formatProgressSummary(TaskDocument doc, StorageAggregator.StorageSnapshot snap) {
        if (doc == null) return "No active task.";
        StringBuilder sb = new StringBuilder();
        sb.append("Task: ").append(doc.title()).append("\n");
        List<MaterialProgress> progress = evaluateProgress(doc, snap);
        for (MaterialProgress mp : progress) {
            sb.append(mp.isComplete() ? "  [OK] " : "  [ ] ")
                    .append(mp.goal().label()).append(" (").append(mp.goal().itemId()).append("): ")
                    .append(mp.owned()).append("/").append(mp.goal().required()).append("\n");
        }
        return sb.toString().trim();
    }

    private static String shortSourceLabel(String src) {
        String l = src.toLowerCase();
        if (l.contains("applied") || l.contains("ae2")) return "AE2";
        if (l.contains("refined")) return "RS";
        if (l.contains("qio") || l.contains("mekanism")) return "QIO";
        if (l.contains("occultism")) return "Occult";
        return src.length() > 8 ? src.substring(0, 8) : src;
    }

    private static String prettyName(String itemId) {
        if (itemId == null) return "";
        String path = itemId.contains(":") ? itemId.substring(itemId.indexOf(':') + 1) : itemId;
        String[] parts = path.split("_");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(p.charAt(0))).append(p.substring(1));
        }
        return sb.toString();
    }
}
