package com.justenoughagents.crafting;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic DAG crafting tree solver with:
 * - Cycle detection (prevents infinite recursion on reversible recipes like Ingot <-> Block <-> Nugget)
 * - Recipe-type priority (CRAFTING > SMELTING > BLASTING > SMOKING > STONECUTTING > SMITHING > MODDED_GENERIC)
 * - Tag/candidate resolution favoring items already present in storage
 * - Surplus pool reuse across sibling branches
 * - Storage subtraction with per-source attribution
 */
public class CraftingTreeSolver {
    private static final int MAX_DEPTH = 10;
    private static final int MAX_NODES = 250;

    private final RecipeData.RecipeSource recipeSource;

    public CraftingTreeSolver(RecipeData.RecipeSource recipeSource) {
        this.recipeSource = recipeSource;
    }

    public CraftingTreeResult solve(
            String targetItemId,
            long quantity,
            Map<String, Long> availableStorage,
            Map<String, Map<String, Long>> storageSourceBreakdown
    ) {
        long safeQty = Math.max(1L, quantity);
        Map<String, Long> remainingStorage = new HashMap<>();
        if (availableStorage != null) {
            for (Map.Entry<String, Long> e : availableStorage.entrySet()) {
                if (e.getValue() != null && e.getValue() > 0) {
                    remainingStorage.put(e.getKey(), e.getValue());
                }
            }
        }
        Map<String, Long> surplusPool = new HashMap<>();
        Map<String, Long> rawNeededTotal = new LinkedHashMap<>();
        Map<String, Long> rawUsedFromStorage = new HashMap<>();
        Set<String> activePath = new HashSet<>();
        int[] nodeCounter = new int[]{0};

        CraftingTreeResult.CraftingNode root = expandNode(
                targetItemId,
                safeQty,
                0,
                activePath,
                remainingStorage,
                surplusPool,
                rawNeededTotal,
                rawUsedFromStorage,
                nodeCounter,
                true
        );

        List<CraftingTreeResult.RawMaterialLine> rawLines = new ArrayList<>();
        for (Map.Entry<String, Long> entry : rawNeededTotal.entrySet()) {
            String itemId = entry.getKey();
            long totalReq = entry.getValue();
            long haveTotal = availableStorage != null ? availableStorage.getOrDefault(itemId, 0L) : 0L;
            long usedFromStorage = rawUsedFromStorage.getOrDefault(itemId, 0L);
            long missing = Math.max(0L, totalReq - usedFromStorage);
            Map<String, Long> sources = storageSourceBreakdown != null
                    ? storageSourceBreakdown.getOrDefault(itemId, Map.of())
                    : Map.of();
            rawLines.add(new CraftingTreeResult.RawMaterialLine(
                    itemId,
                    recipeSource.resolveDisplayName(itemId),
                    totalReq,
                    haveTotal,
                    missing,
                    sources
            ));
        }

        Map<String, Long> nonZeroLeftovers = new LinkedHashMap<>();
        for (Map.Entry<String, Long> e : surplusPool.entrySet()) {
            if (e.getValue() > 0) {
                nonZeroLeftovers.put(e.getKey(), e.getValue());
            }
        }
        return new CraftingTreeResult(root, rawLines, nonZeroLeftovers);
    }

    private CraftingTreeResult.CraftingNode expandNode(
            String itemId,
            long needed,
            int depth,
            Set<String> activePath,
            Map<String, Long> remainingStorage,
            Map<String, Long> surplusPool,
            Map<String, Long> rawNeededTotal,
            Map<String, Long> rawUsedFromStorage,
            int[] nodeCounter,
            boolean isRoot
    ) {
        String displayName = recipeSource.resolveDisplayName(itemId);
        nodeCounter[0]++;

        // 1. Consume from surplus pool first
        long usedSurplus = 0;
        long stillNeeded = needed;
        if (!isRoot) {
            long availSurplus = surplusPool.getOrDefault(itemId, 0L);
            if (availSurplus > 0) {
                usedSurplus = Math.min(availSurplus, stillNeeded);
                surplusPool.put(itemId, availSurplus - usedSurplus);
                stillNeeded -= usedSurplus;
            }
        }

        // 2. Consume from available storage (for non-root items; for root, we show full craft unless user wants stock subtracted)
        long usedStorage = 0;
        if (!isRoot && stillNeeded > 0) {
            long availStock = remainingStorage.getOrDefault(itemId, 0L);
            if (availStock > 0) {
                usedStorage = Math.min(availStock, stillNeeded);
                remainingStorage.put(itemId, availStock - usedStorage);
                stillNeeded -= usedStorage;
            }
        }

        if (stillNeeded <= 0) {
            if (usedStorage > 0 && recipeSource.findRecipesForOutput(itemId).isEmpty()) {
                rawNeededTotal.merge(itemId, usedStorage, Long::sum);
                rawUsedFromStorage.merge(itemId, usedStorage, Long::sum);
            }
            return new CraftingTreeResult.CraftingNode(
                    itemId, displayName, needed, usedStorage, usedSurplus, 0, 0, "stock", false, List.of()
            );
        }

        // 3. Cycle, depth, node-budget, and reusable crafting-tool guard (prevents GregTech tree explosions!)
        boolean cycle = activePath.contains(itemId);
        if (cycle || depth >= MAX_DEPTH || nodeCounter[0] >= MAX_NODES || (!isRoot && isReusableCraftingTool(itemId))) {
            rawNeededTotal.merge(itemId, stillNeeded + usedStorage, Long::sum);
            rawUsedFromStorage.merge(itemId, usedStorage, Long::sum);
            return new CraftingTreeResult.CraftingNode(
                    itemId, displayName, needed, usedStorage, usedSurplus, stillNeeded, 0,
                    (!isRoot && isReusableCraftingTool(itemId)) ? "tool" : "raw", cycle, List.of()
            );
        }

        // 4. Pick best recipe
        RecipeData.RecipeEntry bestRecipe = selectBestRecipe(itemId, activePath);
        if (bestRecipe == null || bestRecipe.ingredients().isEmpty()) {
            rawNeededTotal.merge(itemId, stillNeeded + usedStorage, Long::sum);
            rawUsedFromStorage.merge(itemId, usedStorage, Long::sum);
            return new CraftingTreeResult.CraftingNode(
                    itemId, displayName, needed, usedStorage, usedSurplus, stillNeeded, 0, "raw", false, List.of()
            );
        }

        int outCount = Math.max(1, bestRecipe.outputCount());
        long batches = (stillNeeded + outCount - 1L) / outCount;
        long produced = batches * outCount;
        long excess = produced - stillNeeded;
        if (excess > 0) {
            surplusPool.merge(itemId, excess, Long::sum);
        }

        // 5. Merge identical ingredient slots within this recipe
        Map<String, Long> mergedIngredients = new LinkedHashMap<>();
        for (RecipeData.IngredientSlot slot : bestRecipe.ingredients()) {
            String chosen = chooseCandidate(slot.candidateItemIds(), remainingStorage, activePath);
            if (chosen != null) {
                mergedIngredients.merge(chosen, slot.count() * batches, Long::sum);
            }
        }

        activePath.add(itemId);
        List<CraftingTreeResult.CraftingNode> children = new ArrayList<>();
        for (Map.Entry<String, Long> ing : mergedIngredients.entrySet()) {
            children.add(expandNode(
                    ing.getKey(),
                    ing.getValue(),
                    depth + 1,
                    activePath,
                    remainingStorage,
                    surplusPool,
                    rawNeededTotal,
                    rawUsedFromStorage,
                    nodeCounter,
                    false
            ));
        }
        activePath.remove(itemId);

        return new CraftingTreeResult.CraftingNode(
                itemId,
                displayName,
                needed,
                usedStorage,
                usedSurplus,
                stillNeeded,
                batches,
                bestRecipe.typeLabel(),
                false,
                children
        );
    }

    private RecipeData.RecipeEntry selectBestRecipe(String itemId, Set<String> activePath) {
        List<RecipeData.RecipeEntry> candidates = recipeSource.findRecipesForOutput(itemId);
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        boolean outputIsVanilla = itemId != null && itemId.startsWith("minecraft:");
        return candidates.stream()
                .filter(r -> r.ingredients() != null && !r.ingredients().isEmpty())
                .filter(r -> !isRecyclingOrEndgameRecipe(r))
                .sorted(Comparator
                        .comparingInt((RecipeData.RecipeEntry r) -> introducesImmediateCycle(r, itemId, activePath) ? 1 : 0)
                        .thenComparingInt(r -> r.category().getPriority())
                        // For vanilla items (like minecraft:piston), prefer vanilla minecraft: recipes over modded GTCEu overrides
                        .thenComparingInt(r -> (outputIsVanilla && r.recipeId().startsWith("minecraft:")) ? 0 : 1)
                        .thenComparingInt(r -> isDecompressionRecipe(r) ? 1 : 0)
                        .thenComparingInt(r -> r.ingredients().size())
                        .thenComparing(RecipeData.RecipeEntry::recipeId))
                .findFirst()
                .orElse(null);
    }

    private boolean isRecyclingOrEndgameRecipe(RecipeData.RecipeEntry recipe) {
        String id = (recipe.recipeId() + " " + recipe.typeLabel()).toLowerCase();
        if (id.contains("macerat") || id.contains("arc_furnace") || id.contains("recycle")
                || id.contains("disassembl") || id.contains("uncraft") || id.contains("salvage")
                || id.contains("fusion") || id.contains("neutronium") || id.contains("creative")) {
            return true;
        }
        for (RecipeData.IngredientSlot slot : recipe.ingredients()) {
            if (slot.candidateItemIds().size() == 1 && isEndgameMaterial(slot.candidateItemIds().get(0))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isReusableCraftingTool(String itemId) {
        if (itemId == null) return false;
        String l = itemId.toLowerCase();
        if (!l.contains("gtceu:") && !l.contains("gregtech:") && !l.contains("immersiveengineering:")) {
            return false;
        }
        return l.endsWith("_hammer") || l.endsWith("_wrench") || l.endsWith("_file")
                || l.endsWith("_saw") || l.endsWith("_screwdriver") || l.endsWith("_wire_cutter")
                || l.endsWith("_mortar") || l.endsWith("_mallet") || l.endsWith("_crowbar")
                || l.endsWith("_knife") || l.endsWith("_plunger") || l.endsWith("_butchery_knife");
    }

    private static boolean isEndgameMaterial(String itemId) {
        if (itemId == null) return false;
        String l = itemId.toLowerCase();
        return l.contains("neutronium") || l.contains("darmstadtium") || l.contains("naquadria")
                || l.contains("naquadah") || l.contains("tritanium") || l.contains("americium")
                || l.contains("europium") || l.contains("infinity") || l.contains("creative")
                || l.contains("draconium") || l.contains("chaotic");
    }

    private static int candidateTierScore(String itemId) {
        if (itemId == null) return 100;
        String l = itemId.toLowerCase();
        if (l.startsWith("minecraft:")) return 0;
        if (isEndgameMaterial(l)) return 50;
        if (l.contains("iron") || l.contains("flint") || l.contains("stone") || l.contains("wood")
                || l.contains("copper") || l.contains("bronze") || l.contains("wrought_iron") || l.contains("steel")) {
            return 5;
        }
        return 15;
    }

    private boolean introducesImmediateCycle(RecipeData.RecipeEntry recipe, String selfItem, Set<String> activePath) {
        for (RecipeData.IngredientSlot slot : recipe.ingredients()) {
            if (slot.candidateItemIds().size() == 1) {
                String only = slot.candidateItemIds().get(0);
                if (only.equals(selfItem) || activePath.contains(only)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Avoids preferring "9 ingots from 1 block" over "smelt ore" when both exist and the player doesn't have blocks,
     * unless it's the only option.
     */
    private boolean isDecompressionRecipe(RecipeData.RecipeEntry recipe) {
        return recipe.outputCount() >= 9 && recipe.ingredients().size() == 1;
    }

    private String chooseCandidate(List<String> candidates, Map<String, Long> remainingStorage, Set<String> activePath) {
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        // Prefer candidate currently in storage that isn't in activePath
        String bestInStock = null;
        long bestStockCount = 0;
        for (String c : candidates) {
            if (activePath.contains(c)) continue;
            long count = remainingStorage.getOrDefault(c, 0L);
            if (count > bestStockCount) {
                bestStockCount = count;
                bestInStock = c;
            }
        }
        if (bestInStock != null) {
            return bestInStock;
        }
        // Otherwise pick lowest-tier non-cyclic candidate (prefers vanilla/iron over GTCEu Neutronium!)
        String bestFallback = null;
        int bestScore = Integer.MAX_VALUE;
        for (String c : candidates) {
            if (activePath.contains(c)) continue;
            int score = candidateTierScore(c);
            if (score < bestScore) {
                bestScore = score;
                bestFallback = c;
                if (score == 0) break;
            }
        }
        return bestFallback != null ? bestFallback : candidates.get(0);
    }
}
