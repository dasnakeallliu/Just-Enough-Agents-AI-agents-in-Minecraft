package com.justenoughagents.crafting;

import java.util.Collections;
import java.util.List;
import java.util.Map;

public final class CraftingTreeResult {
    public static final class CraftingNode {
        private final String itemId;
        private final String displayName;
        private final long totalNeeded;
        private final long fromStorage;
        private final long fromSurplus;
        private final long toCraft;
        private final long batches;
        private final String recipeType;
        private final boolean cycleDetected;
        private final List<CraftingNode> children;

        public CraftingNode(String itemId, String displayName, long totalNeeded, long fromStorage,
                            long fromSurplus, long toCraft, long batches, String recipeType,
                            boolean cycleDetected, List<CraftingNode> children) {
            this.itemId = itemId;
            this.displayName = displayName;
            this.totalNeeded = totalNeeded;
            this.fromStorage = fromStorage;
            this.fromSurplus = fromSurplus;
            this.toCraft = toCraft;
            this.batches = batches;
            this.recipeType = recipeType;
            this.cycleDetected = cycleDetected;
            this.children = children == null ? Collections.<CraftingNode>emptyList() : children;
        }

        public String itemId() { return itemId; }
        public String displayName() { return displayName; }
        public long totalNeeded() { return totalNeeded; }
        public long fromStorage() { return fromStorage; }
        public long fromSurplus() { return fromSurplus; }
        public long toCraft() { return toCraft; }
        public long batches() { return batches; }
        public String recipeType() { return recipeType; }
        public boolean cycleDetected() { return cycleDetected; }
        public List<CraftingNode> children() { return children; }
        public boolean isRawMaterial() { return children.isEmpty(); }
    }

    public static final class RawMaterialLine {
        private final String itemId;
        private final String displayName;
        private final long totalRequired;
        private final long availableInStorage;
        private final long missing;
        private final Map<String, Long> storageSources;

        public RawMaterialLine(String itemId, String displayName, long totalRequired,
                               long availableInStorage, long missing, Map<String, Long> storageSources) {
            this.itemId = itemId;
            this.displayName = displayName;
            this.totalRequired = totalRequired;
            this.availableInStorage = availableInStorage;
            this.missing = missing;
            this.storageSources = storageSources == null ? Collections.<String, Long>emptyMap() : storageSources;
        }

        public String itemId() { return itemId; }
        public String displayName() { return displayName; }
        public long totalRequired() { return totalRequired; }
        public long availableInStorage() { return availableInStorage; }
        public long missing() { return missing; }
        public Map<String, Long> storageSources() { return storageSources; }
    }

    private final CraftingNode root;
    private final List<RawMaterialLine> rawMaterials;
    private final Map<String, Long> leftovers;

    public CraftingTreeResult(CraftingNode root, List<RawMaterialLine> rawMaterials, Map<String, Long> leftovers) {
        this.root = root;
        this.rawMaterials = rawMaterials;
        this.leftovers = leftovers;
    }

    public CraftingNode getRoot() { return root; }
    public List<RawMaterialLine> getRawMaterials() { return rawMaterials; }
    public Map<String, Long> getLeftovers() { return leftovers; }

    public String toAsciiSummary() {
        StringBuilder sb = new StringBuilder();
        sb.append("=== Crafting Tree: ").append(root.displayName()).append(" x").append(root.totalNeeded()).append(" ===\n");
        appendNode(sb, root, "", true);
        if (!rawMaterials.isEmpty()) {
            sb.append("\n=== Raw Materials Needed ===\n");
            for (RawMaterialLine line : rawMaterials) {
                sb.append(line.missing() == 0 ? "[OK] " : "[MISSING] ")
                        .append(line.displayName()).append(" (").append(line.itemId()).append("): ")
                        .append("need ").append(line.totalRequired())
                        .append(", have ").append(line.availableInStorage())
                        .append(", missing ").append(line.missing()).append("\n");
            }
        }
        return sb.toString().trim();
    }

    private void appendNode(StringBuilder sb, CraftingNode node, String prefix, boolean isLast) {
        sb.append(prefix).append(isLast ? "\\- " : "|- ")
                .append(node.displayName());
        if (node.itemId() != null && !node.itemId().equals(node.displayName())
                && com.justenoughagents.compat.GregTech5MetaItemSupport.isGregTechOrAddonKey(node.itemId())) {
            sb.append(" (").append(node.itemId()).append(")");
        }
        sb.append(" x").append(node.totalNeeded())
                .append(" [").append(node.recipeType()).append("]");
        if (node.fromStorage() > 0) sb.append(" (stock:").append(node.fromStorage()).append(")");
        if (node.cycleDetected()) sb.append(" (cycle)");
        sb.append("\n");
        String childPrefix = prefix + (isLast ? "   " : "|  ");
        for (int i = 0; i < node.children().size(); i++) {
            appendNode(sb, node.children().get(i), childPrefix, i == node.children().size() - 1);
        }
    }
}
