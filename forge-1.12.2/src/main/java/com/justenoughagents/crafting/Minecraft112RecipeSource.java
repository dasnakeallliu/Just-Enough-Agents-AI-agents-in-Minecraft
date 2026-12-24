package com.justenoughagents.crafting;

import com.justenoughagents.compat.GregTechMetaItemSupport;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.FurnaceRecipes;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.item.crafting.Ingredient;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.registry.ForgeRegistries;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Cached Minecraft 1.12.2 Forge recipe bridge (ForgeRegistries.RECIPES + FurnaceRecipes) in pure Java 8.
 */
public class Minecraft112RecipeSource implements RecipeData.RecipeSource {
    private static final int MAX_CANDIDATES_PER_SLOT = 24;
    private static final Object CACHE_LOCK = new Object();
    private static int cachedCount = -1;
    private static Minecraft112RecipeSource cachedInstance;

    private final Map<String, List<RecipeData.RecipeEntry>> byOutput = new HashMap<String, List<RecipeData.RecipeEntry>>();
    private final Map<String, List<RecipeData.RecipeEntry>> byIngredient = new HashMap<String, List<RecipeData.RecipeEntry>>();

    public static Minecraft112RecipeSource getCached() {
        int count = ForgeRegistries.RECIPES.getValuesCollection().size();
        synchronized (CACHE_LOCK) {
            if (cachedInstance != null && cachedCount == count) {
                return cachedInstance;
            }
            Minecraft112RecipeSource built = new Minecraft112RecipeSource();
            cachedCount = count;
            cachedInstance = built;
            return built;
        }
    }

    public Minecraft112RecipeSource() {
        for (IRecipe recipe : ForgeRegistries.RECIPES.getValuesCollection()) {
            try {
                ItemStack out = recipe.getRecipeOutput();
                if (out == null || out.isEmpty()) continue;
                String outId = GregTechMetaItemSupport.itemKey(out);
                if (outId.isEmpty()) continue;

                List<RecipeData.IngredientSlot> slots = new ArrayList<RecipeData.IngredientSlot>();
                for (Ingredient ing : recipe.getIngredients()) {
                    if (ing == null || ing == Ingredient.EMPTY) continue;
                    ItemStack[] matching = ing.getMatchingStacks();
                    if (matching == null || matching.length == 0) continue;

                    Set<String> vanillaIds = new LinkedHashSet<String>();
                    Set<String> moddedIds = new LinkedHashSet<String>();
                    for (ItemStack stack : matching) {
                        if (stack == null || stack.isEmpty()) continue;
                        String itemKey = GregTechMetaItemSupport.itemKey(stack);
                        if (itemKey.isEmpty()) continue;
                        if (itemKey.startsWith("minecraft:")) {
                            if (vanillaIds.size() < MAX_CANDIDATES_PER_SLOT) vanillaIds.add(itemKey);
                        } else if (moddedIds.size() < MAX_CANDIDATES_PER_SLOT) {
                            moddedIds.add(itemKey);
                        }
                        if (vanillaIds.size() >= MAX_CANDIDATES_PER_SLOT) break;
                    }
                    List<String> cands = new ArrayList<String>(vanillaIds);
                    for (String m : moddedIds) {
                        if (cands.size() >= MAX_CANDIDATES_PER_SLOT) break;
                        cands.add(m);
                    }
                    if (!cands.isEmpty()) {
                        slots.add(new RecipeData.IngredientSlot(cands, 1L, cands.get(0)));
                    }
                }
                if (slots.isEmpty()) continue;

                String rId = recipe.getRegistryName() != null ? recipe.getRegistryName().toString() : "recipe:" + outId;
                RecipeData.RecipeEntry entry = new RecipeData.RecipeEntry(
                        rId, outId, Math.max(1, out.getCount()),
                        RecipeData.RecipeCategory.CRAFTING, "crafting", slots
                );
                addEntry(entry);
            } catch (Throwable ignored) {
            }
        }

        // Also index 1.12.2 Furnace smelting recipes
        try {
            Map<ItemStack, ItemStack> smelting = FurnaceRecipes.instance().getSmeltingList();
            int idx = 0;
            for (Map.Entry<ItemStack, ItemStack> e : smelting.entrySet()) {
                ItemStack in = e.getKey();
                ItemStack out = e.getValue();
                if (in == null || in.isEmpty() || out == null || out.isEmpty()) continue;
                String inId = GregTechMetaItemSupport.itemKey(in);
                String outId = GregTechMetaItemSupport.itemKey(out);
                if (inId.isEmpty() || outId.isEmpty()) continue;
                List<RecipeData.IngredientSlot> slots = Collections.singletonList(
                        new RecipeData.IngredientSlot(Collections.singletonList(inId), 1L, inId)
                );
                addEntry(new RecipeData.RecipeEntry(
                        "minecraft:smelting_" + (idx++), outId, Math.max(1, out.getCount()),
                        RecipeData.RecipeCategory.SMELTING, "smelting", slots
                ));
            }
        } catch (Throwable ignored) {
        }

        // Also index GregTech GTCE / GTCEu machine recipes (Assembler, Wiremill, Bender, EBF, etc.) if GT is loaded
        try {
            List<RecipeData.RecipeEntry> gtRecipes = GregTechMetaItemSupport.collectGregTechMachineRecipes(15000);
            for (RecipeData.RecipeEntry gtEntry : gtRecipes) {
                addEntry(gtEntry);
            }
        } catch (Throwable ignored) {
        }
    }

    private void addEntry(RecipeData.RecipeEntry entry) {
        List<RecipeData.RecipeEntry> outList = byOutput.get(entry.outputItemId());
        if (outList == null) {
            outList = new ArrayList<RecipeData.RecipeEntry>();
            byOutput.put(entry.outputItemId(), outList);
        }
        outList.add(entry);

        Set<String> seen = new LinkedHashSet<String>();
        for (RecipeData.IngredientSlot slot : entry.ingredients()) {
            int cap = Math.min(8, slot.candidateItemIds().size());
            for (int i = 0; i < cap; i++) {
                String cand = slot.candidateItemIds().get(i);
                if (seen.add(cand)) {
                    List<RecipeData.RecipeEntry> inList = byIngredient.get(cand);
                    if (inList == null) {
                        inList = new ArrayList<RecipeData.RecipeEntry>();
                        byIngredient.put(cand, inList);
                    }
                    inList.add(entry);
                }
            }
        }
    }

    @Override
    public List<RecipeData.RecipeEntry> findRecipesForOutput(String itemId) {
        if (itemId == null || itemId.trim().isEmpty()) return Collections.emptyList();
        List<RecipeData.RecipeEntry> list = byOutput.get(itemId);
        if (list != null) return list;
        String norm = GregTechMetaItemSupport.normalizeQueryToItemKey(itemId);
        list = byOutput.get(norm);
        if (list != null) return list;
        // For GregTech and GT-addon items, NEVER strip @meta or {nbt} to fall back to bare registry ID!
        if (!GregTechMetaItemSupport.isGregTechOrAddonId(norm) && !norm.contains("{") && !norm.endsWith("@*")) {
            int at = norm.indexOf('@');
            if (at > 0) {
                list = byOutput.get(norm.substring(0, at));
                if (list != null) return list;
            }
        }
        return Collections.emptyList();
    }

    public List<RecipeData.RecipeEntry> findRecipesUsingIngredient(String itemId) {
        if (itemId == null || itemId.trim().isEmpty()) return Collections.emptyList();
        List<RecipeData.RecipeEntry> list = byIngredient.get(itemId);
        if (list != null) return list;
        String norm = GregTechMetaItemSupport.normalizeQueryToItemKey(itemId);
        list = byIngredient.get(norm);
        if (list != null) return list;
        // For GregTech and GT-addon items, NEVER strip @meta or {nbt} to fall back to bare registry ID!
        if (!GregTechMetaItemSupport.isGregTechOrAddonId(norm) && !norm.contains("{") && !norm.endsWith("@*")) {
            int at = norm.indexOf('@');
            if (at > 0) {
                list = byIngredient.get(norm.substring(0, at));
                if (list != null) return list;
            }
        }
        return Collections.emptyList();
    }

    @Override
    public String resolveDisplayName(String itemId) {
        return GregTechMetaItemSupport.resolveDisplayName(itemId);
    }

    public String describeRecipes(String itemId, String mode, int limit) {
        StringBuilder sb = new StringBuilder();
        int cap = Math.max(1, Math.min(limit <= 0 ? 10 : limit, 20));
        if (!"uses".equals(mode)) {
            List<RecipeData.RecipeEntry> outs = findRecipesForOutput(itemId);
            sb.append("Recipes producing ").append(itemId).append(" (").append(outs.size()).append("):\n");
            for (int i = 0; i < Math.min(cap, outs.size()); i++) {
                RecipeData.RecipeEntry r = outs.get(i);
                sb.append(" - [").append(r.typeLabel()).append("] ").append(r.recipeId())
                        .append(" -> x").append(r.outputCount()).append(" (").append(r.ingredients().size()).append(" slots)\n");
            }
        }
        if (!"output".equals(mode)) {
            List<RecipeData.RecipeEntry> uses = findRecipesUsingIngredient(itemId);
            sb.append("Recipes using ").append(itemId).append(" (").append(uses.size()).append("):\n");
            for (int i = 0; i < Math.min(cap, uses.size()); i++) {
                RecipeData.RecipeEntry r = uses.get(i);
                sb.append(" - [").append(r.typeLabel()).append("] ").append(r.recipeId())
                        .append(" -> ").append(r.outputItemId()).append(" x").append(r.outputCount()).append("\n");
            }
        }
        return sb.toString().trim();
    }
}
