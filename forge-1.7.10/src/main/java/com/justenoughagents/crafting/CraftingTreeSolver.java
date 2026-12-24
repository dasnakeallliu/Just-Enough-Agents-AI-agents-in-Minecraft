package com.justenoughagents.crafting;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic DAG crafting tree solver with GregTech-safe node budget (MAX_NODES = 250),
 * recycling/endgame recipe filtering, reusable crafting tool leaves, and tier-aware candidate selection (Java 8).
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
        Map<String, Long> remainingStorage = new HashMap<String, Long>();
        if (availableStorage != null) {
            for (Map.Entry<String, Long> e : availableStorage.entrySet()) {
                if (e.getValue() != null && e.getValue() > 0) {
                    remainingStorage.put(e.getKey(), e.getValue());
                }
            }
        }
        Map<String, Long> surplusPool = new HashMap<String, Long>();
        Map<String, Long> rawNeededTotal = new LinkedHashMap<String, Long>();
        Map<String, Long> rawUsedFromStorage = new HashMap<String, Long>();
        Set<String> activePath = new HashSet<String>();
        int[] nodeCounter = new int[]{0};

        CraftingTreeResult.CraftingNode root = expandNode(
                targetItemId, safeQty, 0, activePath, remainingStorage, surplusPool,
                rawNeededTotal, rawUsedFromStorage, nodeCounter, true
        );

        List<CraftingTreeResult.RawMaterialLine> rawLines = new ArrayList<CraftingTreeResult.RawMaterialLine>();
        for (Map.Entry<String, Long> entry : rawNeededTotal.entrySet()) {
            String itemId = entry.getKey();
            long totalReq = entry.getValue();
            long haveTotal = availableStorage != null && availableStorage.containsKey(itemId) ? availableStorage.get(itemId) : 0L;
            long usedFromStorage = rawUsedFromStorage.containsKey(itemId) ? rawUsedFromStorage.get(itemId) : 0L;
            long missing = Math.max(0L, totalReq - usedFromStorage);
            Map<String, Long> sources = storageSourceBreakdown != null && storageSourceBreakdown.containsKey(itemId)
                    ? storageSourceBreakdown.get(itemId) : Collections.<String, Long>emptyMap();
            rawLines.add(new CraftingTreeResult.RawMaterialLine(
                    itemId, recipeSource.resolveDisplayName(itemId), totalReq, haveTotal, missing, sources
            ));
        }

        Map<String, Long> nonZeroLeftovers = new LinkedHashMap<String, Long>();
        for (Map.Entry<String, Long> e : surplusPool.entrySet()) {
            if (e.getValue() > 0) nonZeroLeftovers.put(e.getKey(), e.getValue());
        }
        return new CraftingTreeResult(root, rawLines, nonZeroLeftovers);
    }

    private CraftingTreeResult.CraftingNode expandNode(
            String itemId, long needed, int depth, Set<String> activePath,
            Map<String, Long> remainingStorage, Map<String, Long> surplusPool,
            Map<String, Long> rawNeededTotal, Map<String, Long> rawUsedFromStorage,
            int[] nodeCounter, boolean isRoot
    ) {
        String displayName = recipeSource.resolveDisplayName(itemId);
        nodeCounter[0]++;

        long usedSurplus = 0;
        long stillNeeded = needed;
        if (!isRoot) {
            long availSurplus = surplusPool.containsKey(itemId) ? surplusPool.get(itemId) : 0L;
            if (availSurplus > 0) {
                usedSurplus = Math.min(availSurplus, stillNeeded);
                surplusPool.put(itemId, availSurplus - usedSurplus);
                stillNeeded -= usedSurplus;
            }
        }

        long usedStorage = 0;
        if (!isRoot && stillNeeded > 0) {
            long availStock = remainingStorage.containsKey(itemId) ? remainingStorage.get(itemId) : 0L;
            if (availStock > 0) {
                usedStorage = Math.min(availStock, stillNeeded);
                remainingStorage.put(itemId, availStock - usedStorage);
                stillNeeded -= usedStorage;
            }
        }

        if (stillNeeded <= 0) {
            if (usedStorage > 0 && recipeSource.findRecipesForOutput(itemId).isEmpty()) {
                addLong(rawNeededTotal, itemId, usedStorage);
                addLong(rawUsedFromStorage, itemId, usedStorage);
            }
            return new CraftingTreeResult.CraftingNode(
                    itemId, displayName, needed, usedStorage, usedSurplus, 0, 0, "stock", false,
                    Collections.<CraftingTreeResult.CraftingNode>emptyList()
            );
        }

        boolean cycle = activePath.contains(itemId);
        boolean isTool = !isRoot && isReusableCraftingTool(itemId);
        if (cycle || depth >= MAX_DEPTH || nodeCounter[0] >= MAX_NODES || isTool) {
            addLong(rawNeededTotal, itemId, stillNeeded + usedStorage);
            addLong(rawUsedFromStorage, itemId, usedStorage);
            return new CraftingTreeResult.CraftingNode(
                    itemId, displayName, needed, usedStorage, usedSurplus, stillNeeded, 0,
                    isTool ? "tool" : "raw", cycle, Collections.<CraftingTreeResult.CraftingNode>emptyList()
            );
        }

        RecipeData.RecipeEntry bestRecipe = selectBestRecipe(itemId, activePath);
        if (bestRecipe == null || bestRecipe.ingredients().isEmpty()) {
            addLong(rawNeededTotal, itemId, stillNeeded + usedStorage);
            addLong(rawUsedFromStorage, itemId, usedStorage);
            return new CraftingTreeResult.CraftingNode(
                    itemId, displayName, needed, usedStorage, usedSurplus, stillNeeded, 0, "raw", false,
                    Collections.<CraftingTreeResult.CraftingNode>emptyList()
            );
        }

        int outCount = Math.max(1, bestRecipe.outputCount());
        long batches = (stillNeeded + outCount - 1L) / outCount;
        long excess = (batches * outCount) - stillNeeded;
        if (excess > 0) addLong(surplusPool, itemId, excess);

        Map<String, Long> mergedIngredients = new LinkedHashMap<String, Long>();
        for (RecipeData.IngredientSlot slot : bestRecipe.ingredients()) {
            String chosen = chooseCandidate(slot.candidateItemIds(), remainingStorage, activePath);
            if (chosen != null) addLong(mergedIngredients, chosen, slot.count() * batches);
        }

        activePath.add(itemId);
        List<CraftingTreeResult.CraftingNode> children = new ArrayList<CraftingTreeResult.CraftingNode>();
        for (Map.Entry<String, Long> ing : mergedIngredients.entrySet()) {
            children.add(expandNode(
                    ing.getKey(), ing.getValue(), depth + 1, activePath,
                    remainingStorage, surplusPool, rawNeededTotal, rawUsedFromStorage, nodeCounter, false
            ));
        }
        activePath.remove(itemId);

        return new CraftingTreeResult.CraftingNode(
                itemId, displayName, needed, usedStorage, usedSurplus, stillNeeded, batches,
                bestRecipe.typeLabel(), false, children
        );
    }

    private RecipeData.RecipeEntry selectBestRecipe(final String itemId, final Set<String> activePath) {
        List<RecipeData.RecipeEntry> candidates = recipeSource.findRecipesForOutput(itemId);
        if (candidates == null || candidates.isEmpty()) return null;

        final boolean outputIsVanilla = itemId != null && itemId.startsWith("minecraft:");
        final boolean outputIsGt = com.justenoughagents.compat.GregTech5MetaItemSupport.isGregTechOrAddonKey(itemId);
        List<RecipeData.RecipeEntry> valid = new ArrayList<RecipeData.RecipeEntry>();
        for (RecipeData.RecipeEntry r : candidates) {
            if (r.ingredients() == null || r.ingredients().isEmpty() || isRecyclingOrEndgameRecipe(r)) {
                continue;
            }
            if (outputIsGt && !com.justenoughagents.compat.GregTech5MetaItemSupport.keysMatchForGt(itemId, r.outputItemId())) {
                continue;
            }
            valid.add(r);
        }
        if (valid.isEmpty()) return null;

        Collections.sort(valid, new Comparator<RecipeData.RecipeEntry>() {
            @Override
            public int compare(RecipeData.RecipeEntry a, RecipeData.RecipeEntry b) {
                int c = Integer.compare(introducesImmediateCycle(a, itemId, activePath) ? 1 : 0,
                        introducesImmediateCycle(b, itemId, activePath) ? 1 : 0);
                if (c != 0) return c;
                c = Integer.compare(a.category().getPriority(), b.category().getPriority());
                if (c != 0) return c;
                c = Integer.compare((outputIsVanilla && a.recipeId().startsWith("minecraft:")) ? 0 : 1,
                        (outputIsVanilla && b.recipeId().startsWith("minecraft:")) ? 0 : 1);
                if (c != 0) return c;
                c = Integer.compare(isDecompressionRecipe(a) ? 1 : 0, isDecompressionRecipe(b) ? 1 : 0);
                if (c != 0) return c;
                c = Integer.compare(a.ingredients().size(), b.ingredients().size());
                if (c != 0) return c;
                return a.recipeId().compareTo(b.recipeId());
            }
        });
        return valid.get(0);
    }

    private boolean introducesImmediateCycle(RecipeData.RecipeEntry recipe, String selfItem, Set<String> activePath) {
        for (RecipeData.IngredientSlot slot : recipe.ingredients()) {
            if (slot.candidateItemIds().size() == 1) {
                String only = slot.candidateItemIds().get(0);
                if (only.equals(selfItem) || activePath.contains(only)) return true;
            }
        }
        return false;
    }

    private boolean isDecompressionRecipe(RecipeData.RecipeEntry recipe) {
        return recipe.outputCount() >= 9 && recipe.ingredients().size() == 1;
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
        if (com.justenoughagents.compat.GregTech5MetaItemSupport.isGregTechCraftingTool(itemId)) return true;
        String l = itemId.toLowerCase();
        int brace = l.indexOf('{');
        if (brace > 0) l = l.substring(0, brace);
        int at = l.indexOf('@');
        if (at > 0) l = l.substring(0, at);
        if (!l.contains("gregtech:") && !l.contains("gtceu:") && !l.contains("immersiveengineering:")) return false;
        return l.endsWith("_hammer") || l.endsWith("_wrench") || l.endsWith("_file")
                || l.endsWith("_saw") || l.endsWith("_screwdriver") || l.endsWith("_wire_cutter")
                || l.endsWith("_mortar") || l.endsWith("_mallet") || l.endsWith("_knife")
                || l.endsWith("_crowbar");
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
                || l.contains("copper") || l.contains("bronze") || l.contains("steel")) return 5;
        return 15;
    }

    private String chooseCandidate(List<String> candidates, Map<String, Long> remainingStorage, Set<String> activePath) {
        if (candidates == null || candidates.isEmpty()) return null;
        String bestInStock = null;
        long bestStockCount = 0;
        for (String c : candidates) {
            if (activePath.contains(c)) continue;
            long count = remainingStorage.containsKey(c) ? remainingStorage.get(c) : 0L;
            if (count > bestStockCount) {
                bestStockCount = count;
                bestInStock = c;
            }
        }
        if (bestInStock != null) return bestInStock;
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

    private static void addLong(Map<String, Long> map, String key, long delta) {
        Long prev = map.get(key);
        map.put(key, (prev == null ? 0L : prev) + delta);
    }
}
