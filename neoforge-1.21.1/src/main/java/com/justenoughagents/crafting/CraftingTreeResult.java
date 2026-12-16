package com.justenoughagents.crafting;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Output of the CraftingTreeSolver: hierarchical tree + flattened raw materials & storage breakdown.
 */
public final class CraftingTreeResult {
    public record CraftingNode(
            String itemId,
            String displayName,
            long totalNeeded,
            long fromStorage,
            long fromSurplus,
            long toCraft,
            long batches,
            String recipeType,
            boolean cycleDetected,
            List<CraftingNode> children
    ) {
        public boolean isRawMaterial() {
            return children.isEmpty();
        }
    }

    public record RawMaterialLine(
            String itemId,
            String displayName,
            long totalRequired,
            long availableInStorage,
            long missing,
            Map<String, Long> storageSources
    ) {
    }

    private final CraftingNode root;
    private final List<RawMaterialLine> rawMaterials;
    private final Map<String, Long> leftovers;

    public CraftingTreeResult(CraftingNode root, List<RawMaterialLine> rawMaterials, Map<String, Long> leftovers) {
        this.root = root;
        this.rawMaterials = List.copyOf(rawMaterials);
        this.leftovers = new LinkedHashMap<>(leftovers);
    }

    public CraftingNode getRoot() {
        return root;
    }

    public List<RawMaterialLine> getRawMaterials() {
        return rawMaterials;
    }

    public Map<String, Long> getLeftovers() {
        return leftovers;
    }

    public String toAsciiSummary() {
        StringBuilder sb = new StringBuilder();
        sb.append("=== Crafting Tree: ").append(root.displayName()).append(" x").append(root.totalNeeded()).append(" ===\n");
        appendNode(sb, root, "", true);

        sb.append("\n=== Raw Materials Summary ===\n");
        List<RawMaterialLine> sorted = new ArrayList<>(rawMaterials);
        sorted.sort(Comparator.comparingLong(RawMaterialLine::missing).reversed()
                .thenComparing(RawMaterialLine::displayName));
        for (RawMaterialLine line : sorted) {
            sb.append(String.format(" - %s (%s): need %d | have %d | missing %d",
                    line.displayName(), line.itemId(), line.totalRequired(), line.availableInStorage(), line.missing()));
            if (!line.storageSources().isEmpty()) {
                sb.append(" [");
                boolean first = true;
                for (Map.Entry<String, Long> src : line.storageSources().entrySet()) {
                    if (!first) sb.append(", ");
                    sb.append(src.getKey()).append(": ").append(src.getValue());
                    first = false;
                }
                sb.append("]");
            }
            sb.append("\n");
        }

        if (!leftovers.isEmpty()) {
            sb.append("\n=== Surplus Leftovers ===\n");
            for (Map.Entry<String, Long> entry : leftovers.entrySet()) {
                if (entry.getValue() > 0) {
                    sb.append(" - ").append(entry.getKey()).append(" x").append(entry.getValue()).append("\n");
                }
            }
        }
        return sb.toString();
    }

    private void appendNode(StringBuilder sb, CraftingNode node, String prefix, boolean isTail) {
        sb.append(prefix).append(isTail ? "\\- " : "|- ");
        sb.append(node.displayName()).append(" x").append(node.totalNeeded());
        if (node.fromStorage() > 0) {
            sb.append(" [storage: ").append(node.fromStorage()).append("]");
        }
        if (node.fromSurplus() > 0) {
            sb.append(" [surplus: ").append(node.fromSurplus()).append("]");
        }
        if (node.toCraft() > 0 && !node.children().isEmpty()) {
            sb.append(" (craft ").append(node.toCraft()).append(" via ").append(node.recipeType()).append(")");
        } else if (node.cycleDetected()) {
            sb.append(" [cycle stopped - raw]");
        } else if (node.toCraft() > 0) {
            sb.append(" [raw missing: ").append(node.toCraft()).append("]");
        }
        sb.append("\n");

        List<CraftingNode> kids = node.children();
        for (int i = 0; i < kids.size(); i++) {
            appendNode(sb, kids.get(i), prefix + (isTail ? "   " : "|  "), i == kids.size() - 1);
        }
    }
}
