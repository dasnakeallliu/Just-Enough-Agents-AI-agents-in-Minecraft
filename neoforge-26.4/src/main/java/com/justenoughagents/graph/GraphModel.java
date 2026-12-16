package com.justenoughagents.graph;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.justenoughagents.crafting.CraftingTreeResult;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;

/**
 * Pure-Java data model, CraftingTree converter, cycle-safe layered DAG layout engine,
 * and session store for interactive in-game visual graphs (crafting trees, factory plans, progression).
 */
public final class GraphModel {
    public enum NodeCategory {
        GOAL(0xFF4D6BFE),      // Cobalt blue
        STEP(0xFF3B82F6),      // Sky blue
        MACHINE(0xFFA855F7),   // Purple
        RESOURCE(0xFF14B8A6),  // Teal
        DONE(0xFF10B981),      // Emerald
        WARNING(0xFFF59E0B),   // Amber
        MISSING(0xFFEF4444);   // Red

        private final int accentColor;

        NodeCategory(int accentColor) {
            this.accentColor = accentColor;
        }

        public int getAccentColor() {
            return accentColor;
        }

        public static NodeCategory parse(String raw) {
            if (raw == null || raw.isBlank()) return STEP;
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "goal", "target", "root" -> GOAL;
                case "machine", "process", "factory" -> MACHINE;
                case "resource", "item", "input", "raw" -> RESOURCE;
                case "done", "stocked", "ok", "complete" -> DONE;
                case "warning", "warn", "cycle", "note" -> WARNING;
                case "missing", "error", "danger", "need" -> MISSING;
                default -> STEP;
            };
        }
    }

    public record GraphNode(String id, String label, String subtitle, NodeCategory category) {
    }

    public record GraphEdge(String from, String to, String label) {
    }

    public record GraphDocument(String id, String title, List<GraphNode> nodes, List<GraphEdge> edges) {
    }

    public record NodeBox(GraphNode node, int x, int y, int width, int height) {
        public int centerX() {
            return x + width / 2;
        }

        public int bottomY() {
            return y + height;
        }
    }

    public static final class GraphStore {
        private static final GraphStore INSTANCE = new GraphStore();
        private final List<GraphDocument> graphs = Collections.synchronizedList(new ArrayList<>());
        private volatile int activeIndex = 0;

        private GraphStore() {
        }

        public static GraphStore getInstance() {
            return INSTANCE;
        }

        public synchronized void addGraph(GraphDocument doc) {
            if (doc == null) return;
            graphs.add(doc);
            if (graphs.size() > 20) {
                graphs.remove(0);
            }
            activeIndex = graphs.size() - 1;
        }

        public synchronized List<GraphDocument> listAll() {
            return new ArrayList<>(graphs);
        }

        public synchronized GraphDocument getActive() {
            if (graphs.isEmpty()) return null;
            if (activeIndex < 0 || activeIndex >= graphs.size()) {
                activeIndex = graphs.size() - 1;
            }
            return graphs.get(activeIndex);
        }

        public synchronized int getActiveIndex() {
            return activeIndex;
        }

        public synchronized void stepActive(int delta) {
            if (graphs.isEmpty()) return;
            activeIndex = (activeIndex + delta + graphs.size()) % graphs.size();
        }

        public synchronized void clear() {
            graphs.clear();
            activeIndex = 0;
        }
    }

    private GraphModel() {
    }

    /**
     * Converts a CraftingTreeResult into a color-coded visual GraphDocument.
     */
    public static GraphDocument fromCraftingTree(CraftingTreeResult result) {
        List<GraphNode> nodes = new ArrayList<>();
        List<GraphEdge> edges = new ArrayList<>();
        int[] counter = {0};
        buildCraftNodes(result.getRoot(), null, true, nodes, edges, counter);
        String title = "Craft: " + result.getRoot().displayName() + " x" + result.getRoot().totalNeeded();
        return new GraphDocument("craft-" + UUID.randomUUID().toString().substring(0, 6), title, nodes, edges);
    }

    private static void buildCraftNodes(
            CraftingTreeResult.CraftingNode cn,
            String parentId,
            boolean isRoot,
            List<GraphNode> nodes,
            List<GraphEdge> edges,
            int[] counter
    ) {
        if (nodes.size() >= 60) return; // keep graph clean & legible
        String nodeId = "n" + (counter[0]++);

        NodeCategory cat;
        String sub;
        if (isRoot) {
            cat = NodeCategory.GOAL;
            sub = cn.toCraft() > 0 ? "craft " + cn.toCraft() + " (" + cn.recipeType() + ")" : "ready";
        } else if (cn.cycleDetected()) {
            cat = NodeCategory.WARNING;
            sub = "cycle stopped (raw)";
        } else if (cn.toCraft() <= 0) {
            cat = NodeCategory.DONE;
            sub = cn.fromStorage() > 0 ? "in storage (" + cn.fromStorage() + ")" : "surplus (" + cn.fromSurplus() + ")";
        } else if (cn.isRawMaterial()) {
            cat = NodeCategory.MISSING;
            sub = "need " + cn.toCraft() + (cn.fromStorage() > 0 ? " (have " + cn.fromStorage() + ")" : "");
        } else {
            cat = NodeCategory.STEP;
            sub = cn.recipeType() + " x" + cn.batches();
        }

        nodes.add(new GraphNode(nodeId, cn.displayName() + " x" + cn.totalNeeded(), sub, cat));
        if (parentId != null) {
            edges.add(new GraphEdge(parentId, nodeId, "x" + cn.totalNeeded()));
        }

        for (CraftingTreeResult.CraftingNode child : cn.children()) {
            buildCraftNodes(child, nodeId, false, nodes, edges, counter);
        }
    }

    /**
     * Parses AI-provided JSON strings for nodes and edges into a validated GraphDocument.
     */
    public static GraphDocument fromAgentJson(String title, String nodesJson, String edgesJson) {
        List<GraphNode> nodes = new ArrayList<>();
        List<GraphEdge> edges = new ArrayList<>();
        Set<String> validIds = new HashSet<>();

        JsonArray nArr = JsonParser.parseString(nodesJson).getAsJsonArray();
        for (JsonElement el : nArr) {
            if (!el.isJsonObject()) continue;
            JsonObject o = el.getAsJsonObject();
            String id = o.has("id") ? o.get("id").getAsString().trim() : "n" + nodes.size();
            String label = o.has("label") ? o.get("label").getAsString().trim() : id;
            String sub = o.has("subtitle") && !o.get("subtitle").isJsonNull() ? o.get("subtitle").getAsString().trim() : "";
            NodeCategory cat = NodeCategory.parse(o.has("category") && !o.get("category").isJsonNull() ? o.get("category").getAsString() : "step");
            if (validIds.add(id)) {
                nodes.add(new GraphNode(id, label, sub, cat));
            }
        }

        if (edgesJson != null && !edgesJson.isBlank()) {
            JsonArray eArr = JsonParser.parseString(edgesJson).getAsJsonArray();
            for (JsonElement el : eArr) {
                if (!el.isJsonObject()) continue;
                JsonObject o = el.getAsJsonObject();
                String from = o.has("from") ? o.get("from").getAsString().trim() : "";
                String to = o.has("to") ? o.get("to").getAsString().trim() : "";
                String label = o.has("label") && !o.get("label").isJsonNull() ? o.get("label").getAsString().trim() : "";
                if (validIds.contains(from) && validIds.contains(to) && !from.equals(to)) {
                    edges.add(new GraphEdge(from, to, label));
                }
            }
        }

        String safeTitle = (title == null || title.isBlank()) ? "Agent Graph" : title.trim();
        return new GraphDocument("g-" + UUID.randomUUID().toString().substring(0, 6), safeTitle, nodes, edges);
    }

    /**
     * Computes a clean, cycle-safe top-down layered layout with centered rows and zero overlapping boxes.
     */
    public static Map<String, NodeBox> computeLayeredLayout(GraphDocument doc) {
        Map<String, NodeBox> boxes = new LinkedHashMap<>();
        if (doc == null || doc.nodes().isEmpty()) return boxes;

        int nodeW = 112;
        int nodeH = 34;
        int gapX = 22;
        int gapY = 32;

        Map<String, List<String>> outgoing = new HashMap<>();
        Map<String, Integer> inDegree = new HashMap<>();
        for (GraphNode n : doc.nodes()) {
            outgoing.put(n.id(), new ArrayList<>());
            inDegree.put(n.id(), 0);
        }
        for (GraphEdge e : doc.edges()) {
            if (outgoing.containsKey(e.from()) && inDegree.containsKey(e.to())) {
                outgoing.get(e.from()).add(e.to());
                inDegree.merge(e.to(), 1, Integer::sum);
            }
        }

        // BFS layering from zero-in-degree roots (fallback to first node if cyclic)
        Map<String, Integer> depth = new HashMap<>();
        Queue<String> queue = new ArrayDeque<>();
        for (GraphNode n : doc.nodes()) {
            if (inDegree.getOrDefault(n.id(), 0) == 0) {
                depth.put(n.id(), 0);
                queue.add(n.id());
            }
        }
        if (queue.isEmpty()) {
            String first = doc.nodes().get(0).id();
            depth.put(first, 0);
            queue.add(first);
        }

        while (!queue.isEmpty()) {
            String cur = queue.poll();
            int curD = depth.get(cur);
            for (String next : outgoing.getOrDefault(cur, List.of())) {
                if (!depth.containsKey(next)) {
                    depth.put(next, Math.min(curD + 1, 16));
                    queue.add(next);
                }
            }
        }

        // Assign any disconnected components
        for (GraphNode n : doc.nodes()) {
            depth.putIfAbsent(n.id(), 0);
        }

        Map<Integer, List<GraphNode>> byLevel = new LinkedHashMap<>();
        for (GraphNode n : doc.nodes()) {
            byLevel.computeIfAbsent(depth.get(n.id()), k -> new ArrayList<>()).add(n);
        }

        List<Integer> sortedLevels = new ArrayList<>(byLevel.keySet());
        Collections.sort(sortedLevels);

        for (int lvl : sortedLevels) {
            List<GraphNode> row = byLevel.get(lvl);
            int rowWidth = row.size() * nodeW + Math.max(0, row.size() - 1) * gapX;
            int startX = -rowWidth / 2;
            int y = lvl * (nodeH + gapY);
            for (int i = 0; i < row.size(); i++) {
                GraphNode n = row.get(i);
                int x = startX + i * (nodeW + gapX);
                boxes.put(n.id(), new NodeBox(n, x, y, nodeW, nodeH));
            }
        }

        return boxes;
    }
}
