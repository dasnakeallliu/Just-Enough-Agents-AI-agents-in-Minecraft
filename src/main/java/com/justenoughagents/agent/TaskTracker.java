package com.justenoughagents.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.justenoughagents.crafting.CraftingTreeResult;
import com.justenoughagents.storage.StorageAggregator;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Tracks the active player/AI task checklist with live material counting across:
 * 1. Player Inventory
 * 2. Modded Storage Systems (AE2, Refined Storage, Occultism, Mekanism QIO, Addon adapters — higher priority than chests!)
 * 3. Nearby Chests / Containers (Lootr chests ignored)
 */
public final class TaskTracker {
    public record MaterialGoal(String itemId, String label, long required) {
    }

    public record StepGoal(String text, boolean done) {
    }

    public record MaterialProgress(
            MaterialGoal goal,
            long owned,
            String primarySourceBadge,
            Map<String, Long> sourceBreakdown
    ) {
        public boolean isComplete() {
            return owned >= goal.required();
        }
    }

    public record TaskDocument(
            String title,
            List<MaterialGoal> materials,
            List<StepGoal> steps,
            long createdAtMs
    ) {
    }

    private static final TaskTracker INSTANCE = new TaskTracker();
    private TaskDocument activeTask;

    private TaskTracker() {
    }

    public static TaskTracker getInstance() {
        return INSTANCE;
    }

    public synchronized TaskDocument getActiveTask() {
        return activeTask;
    }

    public synchronized void setActiveTask(TaskDocument doc) {
        this.activeTask = doc;
    }

    public synchronized void clearTask() {
        this.activeTask = null;
    }

    public synchronized boolean markStepDone(int oneBasedIndex, boolean done) {
        if (activeTask == null || oneBasedIndex < 1 || oneBasedIndex > activeTask.steps().size()) {
            return false;
        }
        List<StepGoal> updated = new ArrayList<>(activeTask.steps());
        StepGoal old = updated.get(oneBasedIndex - 1);
        updated.set(oneBasedIndex - 1, new StepGoal(old.text(), done));
        this.activeTask = new TaskDocument(activeTask.title(), activeTask.materials(), List.copyOf(updated), activeTask.createdAtMs());
        return true;
    }

    public static TaskDocument fromAgentJson(String title, String materialsJson, String stepsJson) {
        String cleanTitle = (title == null || title.isBlank()) ? "Active Task" : title.trim();
        List<MaterialGoal> materials = new ArrayList<>();
        List<StepGoal> steps = new ArrayList<>();

        if (materialsJson != null && !materialsJson.isBlank()) {
            JsonElement el = JsonParser.parseString(materialsJson);
            if (el.isJsonArray()) {
                JsonArray arr = el.getAsJsonArray();
                for (JsonElement itemEl : arr) {
                    if (!itemEl.isJsonObject()) continue;
                    JsonObject o = itemEl.getAsJsonObject();
                    String rawId = o.has("item") ? o.get("item").getAsString().trim()
                            : (o.has("item_id") ? o.get("item_id").getAsString().trim() : "");
                    if (rawId.isEmpty()) continue;
                    String itemId = rawId.contains(":") ? rawId : "minecraft:" + rawId;
                    String label = o.has("label") && !o.get("label").getAsString().isBlank()
                            ? o.get("label").getAsString().trim()
                            : prettyName(itemId);
                    long required = o.has("required") ? Math.max(1L, o.get("required").getAsLong())
                            : (o.has("count") ? Math.max(1L, o.get("count").getAsLong()) : 1L);
                    materials.add(new MaterialGoal(itemId, label, required));
                }
            }
        }

        if (stepsJson != null && !stepsJson.isBlank()) {
            JsonElement el = JsonParser.parseString(stepsJson);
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

        return new TaskDocument(cleanTitle, List.copyOf(materials), List.copyOf(steps), System.currentTimeMillis());
    }

    public static TaskDocument fromCraftingTree(CraftingTreeResult res) {
        CraftingTreeResult.CraftingNode root = res.getRoot();
        String title = "Craft " + root.totalNeeded() + "x " + root.displayName();
        List<MaterialGoal> mats = new ArrayList<>();
        for (CraftingTreeResult.RawMaterialLine line : res.getRawMaterials()) {
            if (line.totalRequired() > 0) {
                mats.add(new MaterialGoal(line.itemId(), line.displayName(), line.totalRequired()));
            }
        }
        return new TaskDocument(title, List.copyOf(mats), List.of(), System.currentTimeMillis());
    }

    /**
     * Evaluates each material goal against a StorageSnapshot, preserving storage priority:
     * Modded Storage Systems (AE2 / RS / Occultism / Mekanism QIO / Addons) > Player Inventory > Nearby Chests.
     */
    public static List<MaterialProgress> evaluateProgress(TaskDocument doc, StorageAggregator.StorageSnapshot snap) {
        List<MaterialProgress> out = new ArrayList<>();
        if (doc == null) return out;
        StorageAggregator.StorageSnapshot safeSnap = snap != null ? snap : StorageAggregator.StorageSnapshot.empty();

        for (MaterialGoal goal : doc.materials()) {
            long total = safeSnap.totals().getOrDefault(goal.itemId(), 0L);
            Map<String, Long> rawSources = safeSnap.byItemAndSource().getOrDefault(goal.itemId(), Map.of());

            // Prioritize modded storage systems over nearby chests in the display badge & breakdown
            Map<String, Long> ordered = new LinkedHashMap<>();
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

            if (moddedSum > 0) {
                primaryBadge = topModdedSource;
            } else if (ordered.containsKey("Player Inventory")) {
                primaryBadge = "Inv";
            } else if (ordered.containsKey("Nearby Containers")) {
                primaryBadge = "Chest";
            }

            out.add(new MaterialProgress(goal, total, primaryBadge, ordered));
        }
        return out;
    }

    public static String formatProgressSummary(TaskDocument doc, StorageAggregator.StorageSnapshot snap) {
        if (doc == null) return "No active task.";
        StringBuilder sb = new StringBuilder();
        sb.append("Task: ").append(doc.title()).append("\n");
        List<MaterialProgress> progress = evaluateProgress(doc, snap);
        if (!progress.isEmpty()) {
            sb.append("Materials:\n");
            for (MaterialProgress mp : progress) {
                sb.append(mp.isComplete() ? "  [OK] " : "  [ ] ")
                        .append(mp.goal().label()).append(" (").append(mp.goal().itemId()).append("): ")
                        .append(mp.owned()).append("/").append(mp.goal().required());
                if (!mp.sourceBreakdown().isEmpty()) {
                    sb.append(" ").append(mp.sourceBreakdown());
                }
                sb.append("\n");
            }
        }
        if (!doc.steps().isEmpty()) {
            sb.append("Steps:\n");
            for (int i = 0; i < doc.steps().size(); i++) {
                StepGoal s = doc.steps().get(i);
                sb.append("  ").append(i + 1).append(". ").append(s.done() ? "[x] " : "[ ] ").append(s.text()).append("\n");
            }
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
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(Character.toUpperCase(p.charAt(0))).append(p.substring(1));
        }
        return sb.toString();
    }
}
