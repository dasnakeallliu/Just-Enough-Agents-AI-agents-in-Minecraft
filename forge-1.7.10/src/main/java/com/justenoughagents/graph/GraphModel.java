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
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;

/**
 * Interactive visual node-and-edge flowchart model & layered layout engine (pure Java 8).
 */
public final class GraphModel {
    private GraphModel() {
    }

    public enum NodeCategory {
        GOAL(0xFF4D6BFE),
        STEP(0xFF60A5FA),
        MACHINE(0xFFA78BFA),
        RESOURCE(0xFF34D399),
        DONE(0xFF10B981),
        WARNING(0xFFFBBF24),
        MISSING(0xFFF87171);

        private final int accentColor;
        NodeCategory(int accentColor) { this.accentColor = accentColor; }
        public int getAccentColor() { return accentColor; }

        public static NodeCategory parse(String raw) {
            if (raw == null) return STEP;
            String u = raw.trim().toUpperCase();
            for (NodeCategory c : values()) {
                if (c.name().equals(u)) return c;
            }
            return STEP;
        }
    }

    public static final class GraphNode {
        private final String id, label, subtitle;
        private final NodeCategory category;
        public GraphNode(String id, String label, String subtitle, NodeCategory category) {
            this.id = id; this.label = label; this.subtitle = subtitle == null ? "" : subtitle;
            this.category = category == null ? NodeCategory.STEP : category;
        }
        public String id() { return id; }
        public String label() { return label; }
        public String subtitle() { return subtitle; }
        public NodeCategory category() { return category; }
    }

    public static final class GraphEdge {
        private final String from, to, label;
        public GraphEdge(String from, String to, String label) {
            this.from = from; this.to = to; this.label = label == null ? "" : label;
        }
        public String from() { return from; }
        public String to() { return to; }
        public String label() { return label; }
    }

    public static final class GraphDocument {
        private final String id, title;
        private final List<GraphNode> nodes;
        private final List<GraphEdge> edges;
        public GraphDocument(String id, String title, List<GraphNode> nodes, List<GraphEdge> edges) {
            this.id = id; this.title = title; this.nodes = nodes; this.edges = edges;
        }
        public String id() { return id; }
        public String title() { return title; }
        public List<GraphNode> nodes() { return nodes; }
        public List<GraphEdge> edges() { return edges; }
    }

    public static final class NodeBox {
        private final GraphNode node;
        private final int x, y, width, height;
        public NodeBox(GraphNode node, int x, int y, int width, int height) {
            this.node = node; this.x = x; this.y = y; this.width = width; this.height = height;
        }
        public GraphNode node() { return node; }
        public int x() { return x; }
        public int y() { return y; }
        public int width() { return width; }
        public int height() { return height; }
    }

    public static final class GraphStore {
        private static final GraphStore INSTANCE = new GraphStore();
        private final List<GraphDocument> graphs = new ArrayList<GraphDocument>();
        private int activeIndex = 0;

        public static GraphStore getInstance() { return INSTANCE; }

        public synchronized void addGraph(GraphDocument doc) {
            if (doc == null) return;
            graphs.add(doc);
            activeIndex = graphs.size() - 1;
        }

        public synchronized GraphDocument getActive() {
            if (graphs.isEmpty()) return null;
            if (activeIndex < 0 || activeIndex >= graphs.size()) activeIndex = graphs.size() - 1;
            return graphs.get(activeIndex);
        }

        public synchronized int getActiveIndex() { return activeIndex; }
        public synchronized List<GraphDocument> listAll() { return Collections.unmodifiableList(new ArrayList<GraphDocument>(graphs)); }

        public synchronized void stepActive(int delta) {
            if (graphs.isEmpty()) return;
            activeIndex = (activeIndex + delta + graphs.size()) % graphs.size();
        }

        public synchronized void clear() {
            graphs.clear();
            activeIndex = 0;
        }
    }

    public static GraphDocument fromAgentJson(String title, String nodesJson, String edgesJson) {
        List<GraphNode> nodes = new ArrayList<GraphNode>();
        List<GraphEdge> edges = new ArrayList<GraphEdge>();
        Set<String> validIds = new HashSet<String>();
        JsonArray nArr = new JsonParser().parse(nodesJson).getAsJsonArray();
        for (int i = 0; i < nArr.size(); i++) {
            JsonElement el = nArr.get(i);
            if (!el.isJsonObject()) continue;
            JsonObject o = el.getAsJsonObject();
            String id = o.has("id") ? o.get("id").getAsString().trim() : "n" + i;
            String label = o.has("label") ? o.get("label").getAsString().trim() : id;
            String sub = o.has("subtitle") && !o.get("subtitle").isJsonNull() ? o.get("subtitle").getAsString().trim() : "";
            NodeCategory cat = NodeCategory.parse(o.has("category") && !o.get("category").isJsonNull() ? o.get("category").getAsString() : "step");
            if (validIds.add(id)) nodes.add(new GraphNode(id, label, sub, cat));
        }
        if (edgesJson != null && !edgesJson.trim().isEmpty()) {
            JsonArray eArr = new JsonParser().parse(edgesJson).getAsJsonArray();
            for (int i = 0; i < eArr.size(); i++) {
                JsonElement el = eArr.get(i);
                if (!el.isJsonObject()) continue;
                JsonObject o = el.getAsJsonObject();
                String from = o.has("from") ? o.get("from").getAsString().trim() : "";
                String to = o.has("to") ? o.get("to").getAsString().trim() : "";
                String lbl = o.has("label") && !o.get("label").isJsonNull() ? o.get("label").getAsString().trim() : "";
                if (validIds.contains(from) && validIds.contains(to) && !from.equals(to)) {
                    edges.add(new GraphEdge(from, to, lbl));
                }
            }
        }
        String safeTitle = (title == null || title.trim().isEmpty()) ? "Agent Graph" : title.trim();
        return new GraphDocument("g-" + UUID.randomUUID().toString().substring(0, 6), safeTitle, nodes, edges);
    }

    public static GraphDocument fromCraftingTree(CraftingTreeResult res) {
        List<GraphNode> nodes = new ArrayList<GraphNode>();
        List<GraphEdge> edges = new ArrayList<GraphEdge>();
        int[] seq = new int[]{0};
        collectCraftNodes(res.getRoot(), null, nodes, edges, seq);
        return new GraphDocument("craft-" + seq[0], "Craft: " + res.getRoot().displayName(), nodes, edges);
    }

    private static void collectCraftNodes(CraftingTreeResult.CraftingNode cur, String parentId,
                                          List<GraphNode> nodes, List<GraphEdge> edges, int[] seq) {
        if (nodes.size() >= 36) return;
        String id = "c" + (seq[0]++);
        NodeCategory cat = parentId == null ? NodeCategory.GOAL
                : (cur.toCraft() == 0 ? NodeCategory.DONE : (cur.isRawMaterial() ? NodeCategory.RESOURCE : NodeCategory.STEP));
        nodes.add(new GraphNode(id, cur.displayName(), "x" + cur.totalNeeded() + " [" + cur.recipeType() + "]", cat));
        if (parentId != null) edges.add(new GraphEdge(parentId, id, ""));
        for (CraftingTreeResult.CraftingNode child : cur.children()) {
            collectCraftNodes(child, id, nodes, edges, seq);
        }
    }

    public static Map<String, NodeBox> computeLayeredLayout(GraphDocument doc) {
        Map<String, NodeBox> boxes = new LinkedHashMap<String, NodeBox>();
        if (doc == null || doc.nodes().isEmpty()) return boxes;

        int nodeW = 110, nodeH = 32, gapX = 20, gapY = 30;
        Map<String, List<String>> outgoing = new HashMap<String, List<String>>();
        Map<String, Integer> inDegree = new HashMap<String, Integer>();
        for (GraphNode n : doc.nodes()) {
            outgoing.put(n.id(), new ArrayList<String>());
            inDegree.put(n.id(), 0);
        }
        for (GraphEdge e : doc.edges()) {
            if (outgoing.containsKey(e.from()) && inDegree.containsKey(e.to())) {
                outgoing.get(e.from()).add(e.to());
                inDegree.put(e.to(), inDegree.get(e.to()) + 1);
            }
        }
        Map<String, Integer> layerOf = new HashMap<String, Integer>();
        Queue<String> q = new ArrayDeque<String>();
        for (GraphNode n : doc.nodes()) {
            if (inDegree.get(n.id()) == 0) {
                layerOf.put(n.id(), 0);
                q.add(n.id());
            }
        }
        while (!q.isEmpty()) {
            String cur = q.poll();
            int curLayer = layerOf.get(cur);
            for (String nxt : outgoing.get(cur)) {
                int cand = curLayer + 1;
                if (!layerOf.containsKey(nxt) || layerOf.get(nxt) < cand) {
                    layerOf.put(nxt, Math.min(cand, 12));
                    q.add(nxt);
                }
            }
        }
        Map<Integer, List<GraphNode>> byLayer = new LinkedHashMap<Integer, List<GraphNode>>();
        for (GraphNode n : doc.nodes()) {
            int l = layerOf.containsKey(n.id()) ? layerOf.get(n.id()) : 0;
            List<GraphNode> list = byLayer.get(l);
            if (list == null) {
                list = new ArrayList<GraphNode>();
                byLayer.put(l, list);
            }
            list.add(n);
        }
        List<Integer> sortedLayers = new ArrayList<Integer>(byLayer.keySet());
        Collections.sort(sortedLayers);
        for (int rowIdx = 0; rowIdx < sortedLayers.size(); rowIdx++) {
            List<GraphNode> row = byLayer.get(sortedLayers.get(rowIdx));
            int totalW = row.size() * nodeW + Math.max(0, row.size() - 1) * gapX;
            int startX = -totalW / 2;
            int y = rowIdx * (nodeH + gapY);
            for (int col = 0; col < row.size(); col++) {
                GraphNode n = row.get(col);
                boxes.put(n.id(), new NodeBox(n, startX + col * (nodeW + gapX), y, nodeW, nodeH));
            }
        }
        return boxes;
    }
}
