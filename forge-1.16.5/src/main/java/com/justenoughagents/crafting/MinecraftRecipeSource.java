package com.justenoughagents.crafting;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.item.crafting.IRecipeType;
import net.minecraft.item.crafting.Ingredient;
import net.minecraft.item.crafting.RecipeManager;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Bridges Minecraft 1.16.5's live RecipeManager (vanilla + modded recipes) into CraftingTreeSolver
 * with caching and candidate capping for large modpacks.
 */
public class MinecraftRecipeSource implements RecipeData.RecipeSource {
    private static final int MAX_CANDIDATES_PER_SLOT = 24;
    private static final Object CACHE_LOCK = new Object();
    private static RecipeManager cachedManager;
    private static int cachedRecipeCount = -1;
    private static MinecraftRecipeSource cachedInstance;

    private final Map<String, List<RecipeData.RecipeEntry>> byOutput = new HashMap<String, List<RecipeData.RecipeEntry>>();
    private final Map<String, List<RecipeData.RecipeEntry>> byIngredient = new HashMap<String, List<RecipeData.RecipeEntry>>();

    public static MinecraftRecipeSource getCached(RecipeManager recipeManager) {
        if (recipeManager == null) {
            return new MinecraftRecipeSource(null);
        }
        int count = recipeManager.getRecipes().size();
        synchronized (CACHE_LOCK) {
            if (cachedInstance != null && cachedManager == recipeManager && cachedRecipeCount == count) {
                return cachedInstance;
            }
            MinecraftRecipeSource built = new MinecraftRecipeSource(recipeManager);
            cachedManager = recipeManager;
            cachedRecipeCount = count;
            cachedInstance = built;
            return built;
        }
    }

    public MinecraftRecipeSource(RecipeManager recipeManager) {
        if (recipeManager == null) return;
        for (IRecipe<?> recipe : recipeManager.getRecipes()) {
            try {
                ItemStack result = recipe.getResultItem();
                if (result.isEmpty()) continue;
                ResourceLocation outKey = ForgeRegistries.ITEMS.getKey(result.getItem());
                if (outKey == null) continue;

                List<RecipeData.IngredientSlot> slots = new ArrayList<RecipeData.IngredientSlot>();
                for (Ingredient ing : recipe.getIngredients()) {
                    if (ing.isEmpty()) continue;
                    ItemStack[] matching = ing.getItems();
                    if (matching.length == 0) continue;

                    Set<String> vanillaIds = new LinkedHashSet<String>();
                    Set<String> moddedIds = new LinkedHashSet<String>();
                    for (ItemStack stack : matching) {
                        if (stack.isEmpty()) continue;
                        ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
                        if (key == null) continue;
                        if ("minecraft".equals(key.getNamespace())) {
                            if (vanillaIds.size() < MAX_CANDIDATES_PER_SLOT) vanillaIds.add(key.toString());
                        } else if (moddedIds.size() < MAX_CANDIDATES_PER_SLOT) {
                            moddedIds.add(key.toString());
                        }
                        if (vanillaIds.size() >= MAX_CANDIDATES_PER_SLOT) break;
                    }
                    List<String> candidateIds = new ArrayList<String>();
                    candidateIds.addAll(vanillaIds);
                    for (String m : moddedIds) {
                        if (candidateIds.size() >= MAX_CANDIDATES_PER_SLOT) break;
                        candidateIds.add(m);
                    }
                    if (!candidateIds.isEmpty()) {
                        slots.add(new RecipeData.IngredientSlot(candidateIds, 1L, candidateIds.get(0)));
                    }
                }
                if (slots.isEmpty()) continue;

                RecipeData.RecipeCategory category = mapCategory(recipe.getType());
                String typeLabel = recipe.getType().toString();
                RecipeData.RecipeEntry entry = new RecipeData.RecipeEntry(
                        recipe.getId().toString(), outKey.toString(), Math.max(1, result.getCount()),
                        category, typeLabel, slots
                );
                byOutput.computeIfAbsent(outKey.toString(), k -> new ArrayList<RecipeData.RecipeEntry>()).add(entry);

                Set<String> indexedInputs = new LinkedHashSet<String>();
                for (RecipeData.IngredientSlot slot : slots) {
                    int idxLimit = Math.min(8, slot.candidateItemIds().size());
                    for (int i = 0; i < idxLimit; i++) {
                        String cand = slot.candidateItemIds().get(i);
                        if (indexedInputs.add(cand)) {
                            byIngredient.computeIfAbsent(cand, k -> new ArrayList<RecipeData.RecipeEntry>()).add(entry);
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static RecipeData.RecipeCategory mapCategory(IRecipeType<?> type) {
        if (type == IRecipeType.CRAFTING) return RecipeData.RecipeCategory.CRAFTING;
        if (type == IRecipeType.SMELTING) return RecipeData.RecipeCategory.SMELTING;
        if (type == IRecipeType.BLASTING) return RecipeData.RecipeCategory.BLASTING;
        if (type == IRecipeType.SMOKING) return RecipeData.RecipeCategory.SMOKING;
        if (type == IRecipeType.STONECUTTING) return RecipeData.RecipeCategory.STONECUTTING;
        if (type == IRecipeType.SMITHING) return RecipeData.RecipeCategory.SMITHING;
        return RecipeData.RecipeCategory.MODDED_GENERIC;
    }

    @Override
    public List<RecipeData.RecipeEntry> findRecipesForOutput(String itemId) {
        List<RecipeData.RecipeEntry> list = byOutput.get(itemId);
        return list == null ? Collections.<RecipeData.RecipeEntry>emptyList() : list;
    }

    public List<RecipeData.RecipeEntry> findRecipesUsingIngredient(String itemId) {
        List<RecipeData.RecipeEntry> list = byIngredient.get(itemId);
        return list == null ? Collections.<RecipeData.RecipeEntry>emptyList() : list;
    }

    @Override
    public String resolveDisplayName(String itemId) {
        try {
            ResourceLocation rl = ResourceLocation.tryParse(itemId);
            if (rl != null && ForgeRegistries.ITEMS.containsKey(rl)) {
                Item item = ForgeRegistries.ITEMS.getValue(rl);
                if (item != null) return new ItemStack(item).getHoverName().getString();
            }
        } catch (Throwable ignored) {
        }
        return itemId;
    }

    public String describeRecipesForOutput(String itemId, int limit) {
        List<RecipeData.RecipeEntry> recipes = findRecipesForOutput(itemId);
        if (recipes.isEmpty()) return "No recipes in RecipeManager produce " + itemId + ".";
        StringBuilder sb = new StringBuilder();
        sb.append("Recipes producing ").append(resolveDisplayName(itemId)).append(" (").append(itemId)
                .append(") [").append(recipes.size()).append(" total]:\n");
        int cap = Math.min(recipes.size(), Math.max(1, limit));
        for (int i = 0; i < cap; i++) appendRecipeSummary(sb, recipes.get(i));
        return sb.toString();
    }

    public String describeRecipesUsingIngredient(String itemId, int limit) {
        List<RecipeData.RecipeEntry> uses = findRecipesUsingIngredient(itemId);
        if (uses.isEmpty()) return "No recipes in RecipeManager use " + itemId + " as an ingredient.";
        StringBuilder sb = new StringBuilder();
        sb.append("Recipes USING ").append(resolveDisplayName(itemId)).append(" (").append(itemId)
                .append(") [").append(uses.size()).append(" total]:\n");
        int cap = Math.min(uses.size(), Math.max(1, limit));
        for (int i = 0; i < cap; i++) appendRecipeSummary(sb, uses.get(i));
        return sb.toString();
    }

    private void appendRecipeSummary(StringBuilder sb, RecipeData.RecipeEntry r) {
        sb.append(" - [").append(r.typeLabel()).append("] ").append(r.recipeId())
                .append(" -> ").append(r.outputItemId()).append(" x").append(r.outputCount()).append("\n   Inputs: ");
        Map<String, Long> grouped = new LinkedHashMap<String, Long>();
        for (RecipeData.IngredientSlot slot : r.ingredients()) {
            String key = slot.candidateItemIds().isEmpty() ? slot.displayName() : slot.candidateItemIds().get(0);
            grouped.merge(key, slot.count(), Long::sum);
        }
        int idx = 0;
        for (Map.Entry<String, Long> e : grouped.entrySet()) {
            if (idx++ > 0) sb.append(", ");
            sb.append(e.getValue()).append("x ").append(e.getKey());
        }
        sb.append("\n");
    }
}
