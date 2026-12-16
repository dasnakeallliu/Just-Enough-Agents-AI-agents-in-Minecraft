package com.justenoughagents.crafting;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class GregTechCraftingTreeTest {
    @Test
    public void testPistonAvoidsNeutroniumAndRecyclingLoops() {
        final Map<String, List<RecipeData.RecipeEntry>> db = new HashMap<String, List<RecipeData.RecipeEntry>>();

        List<RecipeData.RecipeEntry> pistonRecipes = new ArrayList<RecipeData.RecipeEntry>();
        List<RecipeData.IngredientSlot> gtNeutronium = new ArrayList<RecipeData.IngredientSlot>();
        gtNeutronium.add(new RecipeData.IngredientSlot(Collections.singletonList("gtceu:neutronium_ingot"), 4L, "Neutronium Ingot"));
        pistonRecipes.add(new RecipeData.RecipeEntry("gtceu:assembler/neutronium_piston", "minecraft:piston", 1,
                RecipeData.RecipeCategory.MODDED_GENERIC, "gtceu:assembler", gtNeutronium));

        List<RecipeData.IngredientSlot> vanillaPiston = new ArrayList<RecipeData.IngredientSlot>();
        vanillaPiston.add(new RecipeData.IngredientSlot(Collections.singletonList("minecraft:cobblestone"), 4L, "Cobblestone"));
        vanillaPiston.add(new RecipeData.IngredientSlot(Collections.singletonList("minecraft:oak_planks"), 3L, "Oak Planks"));
        vanillaPiston.add(new RecipeData.IngredientSlot(Collections.singletonList("minecraft:iron_ingot"), 1L, "Iron Ingot"));
        vanillaPiston.add(new RecipeData.IngredientSlot(Collections.singletonList("minecraft:redstone"), 1L, "Redstone"));
        pistonRecipes.add(new RecipeData.RecipeEntry("minecraft:piston", "minecraft:piston", 1,
                RecipeData.RecipeCategory.CRAFTING, "minecraft:crafting", vanillaPiston));
        db.put("minecraft:piston", pistonRecipes);

        List<RecipeData.RecipeEntry> ironRecipes = new ArrayList<RecipeData.RecipeEntry>();
        List<RecipeData.IngredientSlot> recycle = new ArrayList<RecipeData.IngredientSlot>();
        recycle.add(new RecipeData.IngredientSlot(Collections.singletonList("minecraft:piston"), 1L, "Piston"));
        ironRecipes.add(new RecipeData.RecipeEntry("gtceu:arc_furnace/piston_recycling", "minecraft:iron_ingot", 1,
                RecipeData.RecipeCategory.MODDED_GENERIC, "gtceu:arc_furnace", recycle));
        db.put("minecraft:iron_ingot", ironRecipes);

        CraftingTreeSolver solver = new CraftingTreeSolver(new RecipeData.RecipeSource() {
            @Override
            public List<RecipeData.RecipeEntry> findRecipesForOutput(String itemId) {
                List<RecipeData.RecipeEntry> list = db.get(itemId);
                return list == null ? Collections.<RecipeData.RecipeEntry>emptyList() : list;
            }

            @Override
            public String resolveDisplayName(String itemId) {
                return itemId;
            }
        });

        CraftingTreeResult result = solver.solve("minecraft:piston", 1, Collections.<String, Long>emptyMap(), Collections.<String, Map<String, Long>>emptyMap());
        Map<String, Long> rawMap = new HashMap<String, Long>();
        for (CraftingTreeResult.RawMaterialLine line : result.getRawMaterials()) {
            rawMap.put(line.itemId(), line.totalRequired());
        }
        assertFalse(rawMap.containsKey("gtceu:neutronium_ingot"), "Should not pick Neutronium recipe for vanilla piston");
        assertEquals(Long.valueOf(4L), rawMap.get("minecraft:cobblestone"));
        assertEquals(Long.valueOf(1L), rawMap.get("minecraft:iron_ingot"));
    }
}
