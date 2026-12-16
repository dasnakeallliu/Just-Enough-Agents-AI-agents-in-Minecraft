package com.justenoughagents.graph;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.justenoughagents.crafting.CraftingTreeResult;
import com.justenoughagents.util.Java8Compat;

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

public final class GraphModel {
    private static final JsonParser PARSER = new JsonParser();

    public enum NodeCategory {
        GOAL(0xFF4D6BFE),
        STEP(0xFF60A5FA),
        MACHINE(0xFFA78BFA),
        RESOURCE(0xFFFBBF24),
        DONE(0xFF34D399),
        WARNING(0xFFF59E0B),
        MISSING(0xFFF87171);

        private final int accentColor;

        NodeCategory(int accentColor) {
            this.accentColor = accentColor;
        }

        public int getAccentColor() { return accentColor; }

        public static NodeCategory parse(String raw) {
            if (Java8Compat.isBlank(raw)) return STEP;
            String norm = raw.trim().toUpperCase(Locale.ROOT);
            for (NodeCategory c : values()) {
                if (c.name().equals(norm)) return c;
            }
            return STEP;
        }
    }

    public static final class GraphNode {
        private final String id, label, subtitle;
        private final NodeCategory category;

        public GraphNode(String id, String label, String subtitle, NodeCategory category) {
            this.id = id; this.label = label; this.subtitle = subtitle == null ? "" : subtitle; this.category = category;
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
            this.id = id; this.title = title;
            this.nodes = Collections.unmodifiableList(new ArrayList<GraphNode>(nodes));
            this.edges = Collections.unmodifiableList(new ArrayList<GraphEdge>(edges));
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
            if (graphs.size() > 20) graphs.remove(0);
            activeIndex = graphs.size() - 1;
        }

        public synchronized List<GraphDocument> getAll() {
            return Collections.unmodifiableList(new ArrayList<GraphDocument>(graphs));
        }

        public synchronized GraphDocument getActive() {
            if (graphs.isEmpty()) return null;
            if (activeIndex < 0 || activeIndex >= graphs.size()) activeIndex = graphs.size() - 1;
            return graphs.get(activeIndex);
        }

        public synchronized int getActiveIndex() { return activeIndex; }

        public synchronized void stepActive(int delta) {
            if (graphs.isEmpty()) return;
            activeIndex = (activeIndex + delta + graphs.size()) % graphs.size();
        }

        public synchronized void removeActive() {
            if (graphs.isEmpty()) return;
            graphs.remove(activeIndex);
            if (activeIndex >= graphs.size()) activeIndex = Math.max(0, graphs.size() - 1);
        }
    }

    private GraphModel() {
    }

    public static GraphDocument fromCraftingTree(CraftingTreeResult res) {
        List<GraphNode> nodes = new ArrayList<GraphNode>();
        List<GraphEdge> edges = new ArrayList<GraphEdge>();
        int[] seq = new int[]{0};
        addCraftNode(res.getRoot(), null, nodes, edges, seq, 0);
        return new GraphDocument("craft-" + UUID.randomUUID().toString().substring(0, 6),
                "Craft: " + res.getRoot().displayName() + " x" + res.getRoot().totalNeeded(), nodes, edges);
    }

    private static void addCraftNode(CraftingTreeResult.CraftingNode cn, String parentId,
                                     List<GraphNode> nodes, List<GraphEdge> edges, int[] seq, int depth) {
        if (seq[0] >= 40 || depth > 6) return;
        String id = "c" + (seq[0]++);
        NodeCategory cat;
        if (parentId == null) cat = NodeCategory.GOAL;
        else if (cn.toCraft() <= 0) cat = NodeCategory.DONE;
        else if (cn.isRawMaterial()) cat = NodeCategory.RESOURCE;
        else cat = NodeCategory.STEP;
        String sub = "x" + cn.totalNeeded() + (cn.fromStorage() > 0 ? " (stock:" + cn.fromStorage() + ")" : "");
        nodes.add(new GraphNode(id, cn.displayName(), sub, cat));
        if (parentId != null) {
            edges.add(new GraphEdge(id, parentId, ""));
        }
        for (CraftingTreeResult.CraftingNode child : cn.children()) {
            addCraftNode(child, id, nodes, edges, seq, depth + 1);
        }
    }

    public static GraphDocument fromAgentJson(String title, String nodesJson, String edgesJson) {
        List<GraphNode> nodes = new ArrayList<GraphNode>();
        List<GraphEdge> edges = new ArrayList<GraphEdge>();
        Set<String> validIds = new HashSet<String>();

        JsonArray nArr = PARSER.parse(nodesJson).getAsJsonArray();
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
        if (!Java8Compat.isBlank(edgesJson)) {
            JsonArray eArr = PARSER.parse(edgesJson).getAsJsonArray();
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
        String safeTitle = Java8Compat.isBlank(title) ? "Agent Graph" : title.trim();
        return new GraphDocument("g-" + UUID.randomUUID().toString().substring(0, 6), safeTitle, nodes, edges);
    }

    public static Map<String, NodeBox> computeLayeredLayout(GraphDocument doc) {
        Map<String, NodeBox> boxes = new LinkedHashMap<String, NodeBox>();
        if (doc == null || doc.nodes().isEmpty()) return boxes;

        int nodeW = 112, nodeH = 34, gapX = 22, gapY = 32;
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
                int candLayer = Math.min(curLayer + 1, 12);
                if (!layerOf.containsKey(nxt) || candLayer > layerOf.get(nxt)) {
                    layerOf.put(nxt, candLayer);
                    q.add(nxt);
                }
            }
        }
        for (GraphNode n : doc.nodes()) {
            if (!layerOf.containsKey(n.id())) layerOf.put(n.id(), 0);
        }

        Map<Integer, List<GraphNode>> byLayer = new LinkedHashMap<Integer, List<GraphNode>>();
        int maxLayer = 0;
        for (GraphNode n : doc.nodes()) {
            int l = layerOf.get(n.id());
            if (l > maxLayer) maxLayer = l;
            byLayer.computeIfAbsent(l, k -> new ArrayList<GraphNode>()).add(n);
        }
        for (int l = 0; l <= maxLayer; l++) {
            List<GraphNode> row = byLayer.get(l);
            if (row == null) continue;
            int rowW = row.size() * nodeW + Math.max(0, row.size() - 1) * gapX;
            int startX = -rowW / 2;
            int y = l * (nodeH + gapY);
            for (int i = 0; i < row.size(); i++) {
                GraphNode n = row.get(i);
                boxes.put(n.id(), new NodeBox(n, startX + i * (nodeW + gapX), y, nodeW, nodeH));
            }
        }
        return boxes;
    }
}
