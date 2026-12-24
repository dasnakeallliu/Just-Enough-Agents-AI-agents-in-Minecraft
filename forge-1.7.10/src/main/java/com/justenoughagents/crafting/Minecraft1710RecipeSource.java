package com.justenoughagents.crafting;

import com.justenoughagents.compat.GregTech5MetaItemSupport;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.CraftingManager;
import net.minecraft.item.crafting.FurnaceRecipes;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.item.crafting.ShapedRecipes;
import net.minecraft.item.crafting.ShapelessRecipes;
import net.minecraftforge.oredict.ShapedOreRecipe;
import net.minecraftforge.oredict.ShapelessOreRecipe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Cached Minecraft 1.7.10 Forge recipe bridge:
 * CraftingManager (Shaped/Shapeless + ShapedOre/ShapelessOre) + FurnaceRecipes.smelting() + GT5 RecipeMap.
 */
public class Minecraft1710RecipeSource implements RecipeData.RecipeSource {
    private static final int MAX_CANDIDATES_PER_SLOT = 24;
    private static final Object CACHE_LOCK = new Object();
    private static int cachedCount = -1;
    private static Minecraft1710RecipeSource cachedInstance;

    private final Map<String, List<RecipeData.RecipeEntry>> byOutput = new HashMap<String, List<RecipeData.RecipeEntry>>();
    private final Map<String, List<RecipeData.RecipeEntry>> byIngredient = new HashMap<String, List<RecipeData.RecipeEntry>>();

    @SuppressWarnings("unchecked")
    public static Minecraft1710RecipeSource getCached() {
        List<IRecipe> list = CraftingManager.getInstance().getRecipeList();
        int count = list != null ? list.size() : 0;
        synchronized (CACHE_LOCK) {
            if (cachedInstance != null && cachedCount == count) {
                return cachedInstance;
            }
            Minecraft1710RecipeSource built = new Minecraft1710RecipeSource();
            cachedCount = count;
            cachedInstance = built;
            return built;
        }
    }

    @SuppressWarnings("unchecked")
    public Minecraft1710RecipeSource() {
        List<IRecipe> recipes = CraftingManager.getInstance().getRecipeList();
        int idx = 0;
        if (recipes != null) {
            for (Object obj : recipes) {
                if (!(obj instanceof IRecipe)) continue;
                IRecipe recipe = (IRecipe) obj;
                try {
                    ItemStack out = recipe.getRecipeOutput();
                    if (GregTech5MetaItemSupport.isEmpty(out)) continue;
                    String outId = GregTech5MetaItemSupport.itemKey(out);
                    if (outId.isEmpty()) continue;

                    List<RecipeData.IngredientSlot> slots = extractSlots(recipe);
                    if (slots.isEmpty()) continue;

                    addEntry(new RecipeData.RecipeEntry(
                            "crafting_" + (idx++), outId, Math.max(1, out.stackSize),
                            RecipeData.RecipeCategory.CRAFTING, "crafting", slots
                    ));
                } catch (Throwable ignored) {
                }
            }
        }

        // 1.7.10 Furnace smelting recipes
        try {
            Map<?, ?> smelting = FurnaceRecipes.smelting().getSmeltingList();
            int sIdx = 0;
            for (Map.Entry<?, ?> e : smelting.entrySet()) {
                if (!(e.getKey() instanceof ItemStack) || !(e.getValue() instanceof ItemStack)) continue;
                ItemStack in = (ItemStack) e.getKey();
                ItemStack out = (ItemStack) e.getValue();
                if (GregTech5MetaItemSupport.isEmpty(in) || GregTech5MetaItemSupport.isEmpty(out)) continue;
                String inId = GregTech5MetaItemSupport.itemKey(in);
                String outId = GregTech5MetaItemSupport.itemKey(out);
                if (inId.isEmpty() || outId.isEmpty()) continue;
                List<RecipeData.IngredientSlot> slots = Collections.singletonList(
                        new RecipeData.IngredientSlot(Collections.singletonList(inId), 1L, inId)
                );
                addEntry(new RecipeData.RecipeEntry(
                        "minecraft:smelting_" + (sIdx++), outId, Math.max(1, out.stackSize),
                        RecipeData.RecipeCategory.SMELTING, "smelting", slots
                ));
            }
        } catch (Throwable ignored) {
        }

        // GregTech 5 / GTNH machine recipes (if GT5 is loaded)
        try {
            List<RecipeData.RecipeEntry> gtRecipes = GregTech5MetaItemSupport.collectGregTech5MachineRecipes(15000);
            for (RecipeData.RecipeEntry gtEntry : gtRecipes) {
                addEntry(gtEntry);
            }
        } catch (Throwable ignored) {
        }
    }

    private static List<RecipeData.IngredientSlot> extractSlots(IRecipe recipe) {
        List<RecipeData.IngredientSlot> slots = new ArrayList<RecipeData.IngredientSlot>();
        if (recipe instanceof ShapedRecipes) {
            ItemStack[] items = ((ShapedRecipes) recipe).recipeItems;
            if (items != null) {
                for (ItemStack s : items) addSingleSlot(slots, s);
            }
        } else if (recipe instanceof ShapelessRecipes) {
            List<?> items = ((ShapelessRecipes) recipe).recipeItems;
            if (items != null) {
                for (Object o : items) {
                    if (o instanceof ItemStack) addSingleSlot(slots, (ItemStack) o);
                }
            }
        } else if (recipe instanceof ShapedOreRecipe) {
            Object[] inputs = ((ShapedOreRecipe) recipe).getInput();
            if (inputs != null) {
                for (Object o : inputs) addOreInputSlot(slots, o);
            }
        } else if (recipe instanceof ShapelessOreRecipe) {
            ArrayList<Object> inputs = ((ShapelessOreRecipe) recipe).getInput();
            if (inputs != null) {
                for (Object o : inputs) addOreInputSlot(slots, o);
            }
        }
        return slots;
    }

    private static void addSingleSlot(List<RecipeData.IngredientSlot> slots, ItemStack stack) {
        if (GregTech5MetaItemSupport.isEmpty(stack)) return;
        String key = GregTech5MetaItemSupport.itemKey(stack);
        if (!key.isEmpty()) {
            slots.add(new RecipeData.IngredientSlot(Collections.singletonList(key), 1L, key));
        }
    }

    private static void addOreInputSlot(List<RecipeData.IngredientSlot> slots, Object obj) {
        if (obj == null) return;
        if (obj instanceof ItemStack) {
            addSingleSlot(slots, (ItemStack) obj);
            return;
        }
        if (obj instanceof List) {
            Set<String> vanillaIds = new LinkedHashSet<String>();
            Set<String> moddedIds = new LinkedHashSet<String>();
            for (Object itemObj : (List<?>) obj) {
                if (!(itemObj instanceof ItemStack)) continue;
                ItemStack s = (ItemStack) itemObj;
                if (GregTech5MetaItemSupport.isEmpty(s)) continue;
                String key = GregTech5MetaItemSupport.itemKey(s);
                if (key.isEmpty()) continue;
                if (key.startsWith("minecraft:")) {
                    if (vanillaIds.size() < MAX_CANDIDATES_PER_SLOT) vanillaIds.add(key);
                } else if (moddedIds.size() < MAX_CANDIDATES_PER_SLOT) {
                    moddedIds.add(key);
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
        String norm = GregTech5MetaItemSupport.normalizeQueryToItemKey(itemId);
        list = byOutput.get(norm);
        if (list != null) return list;
        // For GregTech / GT-addon items, NEVER strip @meta or {nbt} to avoid matching a different item!
        if (GregTech5MetaItemSupport.isGregTechOrAddonKey(norm) || GregTech5MetaItemSupport.isGregTechOrAddonKey(itemId)) {
            return Collections.emptyList();
        }
        int at = norm.indexOf('@');
        if (at > 0) {
            list = byOutput.get(norm.substring(0, at));
            if (list != null) return list;
        }
        return Collections.emptyList();
    }

    public List<RecipeData.RecipeEntry> findRecipesUsingIngredient(String itemId) {
        if (itemId == null || itemId.trim().isEmpty()) return Collections.emptyList();
        List<RecipeData.RecipeEntry> list = byIngredient.get(itemId);
        if (list != null) return list;
        String norm = GregTech5MetaItemSupport.normalizeQueryToItemKey(itemId);
        list = byIngredient.get(norm);
        if (list != null) return list;
        // For GregTech / GT-addon items, NEVER strip @meta or {nbt} to avoid matching a different item!
        if (GregTech5MetaItemSupport.isGregTechOrAddonKey(norm) || GregTech5MetaItemSupport.isGregTechOrAddonKey(itemId)) {
            return Collections.emptyList();
        }
        int at = norm.indexOf('@');
        if (at > 0) {
            list = byIngredient.get(norm.substring(0, at));
            if (list != null) return list;
        }
        return Collections.emptyList();
    }

    @Override
    public String resolveDisplayName(String itemId) {
        return GregTech5MetaItemSupport.resolveDisplayName(itemId);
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
