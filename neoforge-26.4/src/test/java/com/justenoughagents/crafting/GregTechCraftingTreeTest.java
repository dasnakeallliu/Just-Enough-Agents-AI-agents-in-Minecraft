package com.justenoughagents.crafting;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class GregTechCraftingTreeTest {

    @Test
    void avoidsNeutroniumToolAndRecyclingRecipesForVanillaPiston() {
        Map<String, List<RecipeData.RecipeEntry>> recipes = Map.of(
                "minecraft:piston", List.of(
                        // Alphabetically earlier GTCEu recipe with Neutronium Hammer first in tool tag!
                        new RecipeData.RecipeEntry(
                                "gtceu:shaped/piston_iron",
                                "minecraft:piston",
                                1,
                                RecipeData.RecipeCategory.CRAFTING,
                                "minecraft:crafting",
                                List.of(
                                        new RecipeData.IngredientSlot(List.of("gtceu:neutronium_hammer", "gtceu:iron_hammer"), 1, "Hammer"),
                                        new RecipeData.IngredientSlot(List.of("gtceu:iron_plate"), 1, "Iron Plate"),
                                        new RecipeData.IngredientSlot(List.of("minecraft:cobblestone"), 4, "Cobblestone")
                                )
                        ),
                        // Standard vanilla piston recipe
                        new RecipeData.RecipeEntry(
                                "minecraft:piston",
                                "minecraft:piston",
                                1,
                                RecipeData.RecipeCategory.CRAFTING,
                                "minecraft:crafting",
                                List.of(
                                        new RecipeData.IngredientSlot(List.of("minecraft:oak_planks"), 3, "Planks"),
                                        new RecipeData.IngredientSlot(List.of("minecraft:cobblestone"), 4, "Cobblestone"),
                                        new RecipeData.IngredientSlot(List.of("minecraft:iron_ingot"), 1, "Iron Ingot"),
                                        new RecipeData.IngredientSlot(List.of("minecraft:redstone"), 1, "Redstone")
                                )
                        )
                ),
                "minecraft:iron_ingot", List.of(
                        // GTCEu arc furnace recycling recipe (alphabetically earlier!)
                        new RecipeData.RecipeEntry(
                                "gtceu:arc_furnace/recycle_neutronium_piston",
                                "minecraft:iron_ingot",
                                1,
                                RecipeData.RecipeCategory.MODDED_GENERIC,
                                "gtceu:arc_furnace",
                                List.of(new RecipeData.IngredientSlot(List.of("gtceu:neutronium_ingot"), 1, "Neutronium"))
                        )
                ),
                "gtceu:iron_plate", List.of(
                        new RecipeData.RecipeEntry(
                                "gtceu:shaped/iron_plate",
                                "gtceu:iron_plate",
                                1,
                                RecipeData.RecipeCategory.CRAFTING,
                                "minecraft:crafting",
                                List.of(
                                        new RecipeData.IngredientSlot(List.of("gtceu:neutronium_hammer", "gtceu:iron_hammer"), 1, "Hammer"),
                                        new RecipeData.IngredientSlot(List.of("minecraft:iron_ingot"), 2, "Iron Ingot")
                                )
                        )
                ),
                "gtceu:iron_hammer", List.of(
                        new RecipeData.RecipeEntry(
                                "gtceu:shaped/iron_hammer",
                                "gtceu:iron_hammer",
                                1,
                                RecipeData.RecipeCategory.CRAFTING,
                                "minecraft:crafting",
                                List.of(new RecipeData.IngredientSlot(List.of("minecraft:iron_ingot"), 6, "Iron Ingot"))
                        )
                )
        );

        RecipeData.RecipeSource src = new RecipeData.RecipeSource() {
            @Override
            public List<RecipeData.RecipeEntry> findRecipesForOutput(String itemId) {
                return recipes.getOrDefault(itemId, List.of());
            }

            @Override
            public String resolveDisplayName(String itemId) {
                return itemId;
            }
        };

        CraftingTreeSolver solver = new CraftingTreeSolver(src);

        // 1. Vanilla piston must pick minecraft:piston and NEVER touch neutronium!
        CraftingTreeResult pistonRes = solver.solve("minecraft:piston", 1, Map.of(), Map.of());
        String summary = pistonRes.toAsciiSummary();
        assertFalse(summary.toLowerCase().contains("neutronium"), "Piston tree must never require Neutronium! Got:\n" + summary);
        assertTrue(summary.contains("minecraft:cobblestone"));

        // 2. GTCEu iron_plate must pick gtceu:iron_hammer (NOT neutronium_hammer) and treat hammer as a reusable tool leaf!
        CraftingTreeResult plateRes = solver.solve("gtceu:iron_plate", 4, Map.of(), Map.of());
        String plateSummary = plateRes.toAsciiSummary();
        assertFalse(plateSummary.toLowerCase().contains("neutronium"), "Plate tree must prefer iron_hammer over neutronium_hammer! Got:\n" + plateSummary);
        assertTrue(plateSummary.contains("gtceu:iron_hammer"));
    }
}
