package com.justenoughagents.crafting;

import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.core.registries.BuiltInRegistries;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Bridges Minecraft 1.20.1's live RecipeManager (vanilla + modded recipes) into CraftingTreeSolver.
 */
public class MinecraftRecipeSource implements RecipeData.RecipeSource {
    private static final int MAX_CANDIDATES_PER_SLOT = 24;
    private static final Object CACHE_LOCK = new Object();
    private static RecipeManager cachedManager;
    private static int cachedRecipeCount = -1;
    private static MinecraftRecipeSource cachedInstance;

    private final Map<String, List<RecipeData.RecipeEntry>> byOutput = new HashMap<>();
    private final Map<String, List<RecipeData.RecipeEntry>> byIngredient = new HashMap<>();

    /**
     * Returns a cached MinecraftRecipeSource for the given RecipeManager so large modpacks
     * (like GregTech CEu with 100,000+ recipes) are indexed once instead of freezing on every query.
     */
    public static MinecraftRecipeSource getCached(RecipeManager recipeManager, RegistryAccess registryAccess) {
        if (recipeManager == null || registryAccess == null) {
            return new MinecraftRecipeSource(null, null);
        }
        int count = recipeManager.getRecipes().size();
        synchronized (CACHE_LOCK) {
            if (cachedInstance != null && cachedManager == recipeManager && cachedRecipeCount == count) {
                return cachedInstance;
            }
            MinecraftRecipeSource built = new MinecraftRecipeSource(recipeManager, registryAccess);
            cachedManager = recipeManager;
            cachedRecipeCount = count;
            cachedInstance = built;
            return built;
        }
    }

    public MinecraftRecipeSource(RecipeManager recipeManager, RegistryAccess registryAccess) {
        if (recipeManager == null || registryAccess == null) {
            return;
        }
        net.minecraft.util.context.ContextMap displayCtx = new net.minecraft.util.context.ContextMap.Builder()
                .withParameter(net.minecraft.world.item.crafting.display.SlotDisplayContext.REGISTRIES, registryAccess)
                .create(net.minecraft.world.item.crafting.display.SlotDisplayContext.CONTEXT);

        for (RecipeHolder<?> holder : recipeManager.getRecipes()) {
            try {
                Recipe<?> recipe = holder.value();
                ItemStack result = ItemStack.EMPTY;
                var displays = recipe.display();
                if (displays != null && !displays.isEmpty()) {
                    result = displays.get(0).result().resolveForFirstStack(displayCtx);
                }
                if (result.isEmpty()) {
                    continue;
                }
                Identifier outKey = BuiltInRegistries.ITEM.getKey(result.getItem());
                if (outKey == null) {
                    continue;
                }

                List<RecipeData.IngredientSlot> slots = new ArrayList<>();
                for (Ingredient ing : recipe.placementInfo().ingredients()) {
                    if (ing.isEmpty()) {
                        continue;
                    }
                    // Prioritize vanilla & early-tier items first and cap huge tag lists (e.g. GTCEu tool tags)
                    Set<String> vanillaIds = new LinkedHashSet<>();
                    Set<String> moddedIds = new LinkedHashSet<>();
                    ing.items().forEach(itemHolder -> {
                        Identifier key = BuiltInRegistries.ITEM.getKey(itemHolder.value());
                        if (key == null) return;
                        if ("minecraft".equals(key.getNamespace())) {
                            if (vanillaIds.size() < MAX_CANDIDATES_PER_SLOT) {
                                vanillaIds.add(key.toString());
                            }
                        } else if (moddedIds.size() < MAX_CANDIDATES_PER_SLOT) {
                            moddedIds.add(key.toString());
                        }
                    });
                    List<String> candidateIds = new ArrayList<>(Math.min(MAX_CANDIDATES_PER_SLOT, vanillaIds.size() + moddedIds.size()));
                    candidateIds.addAll(vanillaIds);
                    for (String m : moddedIds) {
                        if (candidateIds.size() >= MAX_CANDIDATES_PER_SLOT) break;
                        candidateIds.add(m);
                    }
                    if (!candidateIds.isEmpty()) {
                        slots.add(new RecipeData.IngredientSlot(
                                candidateIds,
                                1L,
                                candidateIds.get(0)
                        ));
                    }
                }
                if (slots.isEmpty()) {
                    continue;
                }

                RecipeData.RecipeCategory category = mapCategory(recipe.getType());
                Identifier typeKey = BuiltInRegistries.RECIPE_TYPE.getKey(recipe.getType());
                String typeLabel = typeKey != null ? typeKey.getPath() : category.name().toLowerCase();

                RecipeData.RecipeEntry entry = new RecipeData.RecipeEntry(
                        holder.id().identifier().toString(),
                        outKey.toString(),
                        Math.max(1, result.getCount()),
                        category,
                        typeKey != null ? typeKey.toString() : typeLabel,
                        slots
                );
                byOutput.computeIfAbsent(outKey.toString(), k -> new ArrayList<>()).add(entry);

                // Reverse index: cap indexed candidates per slot to avoid OOM in mega-packs
                Set<String> indexedInputs = new LinkedHashSet<>();
                for (RecipeData.IngredientSlot slot : slots) {
                    int idxLimit = Math.min(8, slot.candidateItemIds().size());
                    for (int i = 0; i < idxLimit; i++) {
                        String cand = slot.candidateItemIds().get(i);
                        if (indexedInputs.add(cand)) {
                            byIngredient.computeIfAbsent(cand, k -> new ArrayList<>()).add(entry);
                        }
                    }
                }
            } catch (Exception ignored) {
                // Some modded special recipes throw if queried without a real container; skip safely.
            }
        }
    }

    private static RecipeData.RecipeCategory mapCategory(RecipeType<?> type) {
        if (type == RecipeType.CRAFTING) return RecipeData.RecipeCategory.CRAFTING;
        if (type == RecipeType.SMELTING) return RecipeData.RecipeCategory.SMELTING;
        if (type == RecipeType.BLASTING) return RecipeData.RecipeCategory.BLASTING;
        if (type == RecipeType.SMOKING) return RecipeData.RecipeCategory.SMOKING;
        if (type == RecipeType.STONECUTTING) return RecipeData.RecipeCategory.STONECUTTING;
        if (type == RecipeType.SMITHING) return RecipeData.RecipeCategory.SMITHING;
        return RecipeData.RecipeCategory.MODDED_GENERIC;
    }

    @Override
    public List<RecipeData.RecipeEntry> findRecipesForOutput(String itemId) {
        return byOutput.getOrDefault(itemId, List.of());
    }

    public List<RecipeData.RecipeEntry> findRecipesUsingIngredient(String itemId) {
        return byIngredient.getOrDefault(itemId, List.of());
    }

    public String describeRecipesForOutput(String itemId, int limit) {
        List<RecipeData.RecipeEntry> recipes = findRecipesForOutput(itemId);
        if (recipes.isEmpty()) {
            return "No recipes in RecipeManager produce " + itemId + ".";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Recipes producing ").append(resolveDisplayName(itemId)).append(" (").append(itemId)
                .append(") [").append(recipes.size()).append(" total]:\n");
        int cap = Math.min(recipes.size(), Math.max(1, limit));
        for (int i = 0; i < cap; i++) {
            appendRecipeSummary(sb, recipes.get(i));
        }
        if (recipes.size() > cap) {
            sb.append("... and ").append(recipes.size() - cap).append(" more recipe(s).\n");
        }
        return sb.toString();
    }

    public String describeRecipesUsingIngredient(String itemId, int limit) {
        List<RecipeData.RecipeEntry> uses = findRecipesUsingIngredient(itemId);
        if (uses.isEmpty()) {
            return "No recipes in RecipeManager use " + itemId + " as an ingredient.";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Recipes USING ").append(resolveDisplayName(itemId)).append(" (").append(itemId)
                .append(") [").append(uses.size()).append(" total]:\n");
        int cap = Math.min(uses.size(), Math.max(1, limit));
        for (int i = 0; i < cap; i++) {
            appendRecipeSummary(sb, uses.get(i));
        }
        if (uses.size() > cap) {
            sb.append("... and ").append(uses.size() - cap).append(" more use(s).\n");
        }
        return sb.toString();
    }

    private void appendRecipeSummary(StringBuilder sb, RecipeData.RecipeEntry r) {
        sb.append(" - [").append(r.typeLabel()).append("] ").append(r.recipeId())
                .append(" -> ").append(r.outputItemId()).append(" x").append(r.outputCount()).append("\n   Inputs: ");
        Map<String, Long> grouped = new java.util.LinkedHashMap<>();
        for (RecipeData.IngredientSlot slot : r.ingredients()) {
            String label = slot.candidateItemIds().size() == 1
                    ? slot.candidateItemIds().get(0)
                    : slot.candidateItemIds().get(0) + " (+" + (slot.candidateItemIds().size() - 1) + " alts)";
            grouped.merge(label, slot.count(), Long::sum);
        }
        boolean first = true;
        for (Map.Entry<String, Long> e : grouped.entrySet()) {
            if (!first) sb.append(", ");
            sb.append(e.getKey()).append(" x").append(e.getValue());
            first = false;
        }
        sb.append("\n");
    }

    @Override
    public String resolveDisplayName(String itemId) {
        Identifier rl = Identifier.tryParse(itemId);
        if (rl != null) {
            Item item = BuiltInRegistries.ITEM.getValue(rl);
            if (item != null) {
                return new ItemStack(item).getHoverName().getString();
            }
        }
        return itemId;
    }

    public List<String> searchItemIds(String query, int limit) {
        String q = query == null ? "" : query.toLowerCase();
        List<String> matches = new ArrayList<>();
        for (Identifier key : BuiltInRegistries.ITEM.keySet()) {
            String id = key.toString();
            Item item = BuiltInRegistries.ITEM.getValue(key);
            String name = item != null ? new ItemStack(item).getHoverName().getString().toLowerCase() : "";
            if (q.isEmpty() || id.contains(q) || name.contains(q)) {
                matches.add(id);
                if (matches.size() >= limit) {
                    break;
                }
            }
        }
        return matches;
    }
}
