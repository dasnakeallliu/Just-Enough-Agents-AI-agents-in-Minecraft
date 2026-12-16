package com.justenoughagents.crafting;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CraftingTreeSolverTest {

    private static RecipeData.RecipeSource mockRecipeSource() {
        Map<String, List<RecipeData.RecipeEntry>> map = new HashMap<>();

        // Oak Planks: 1 oak_log -> 4 oak_planks
        map.put("minecraft:oak_planks", List.of(new RecipeData.RecipeEntry(
                "minecraft:oak_planks", "minecraft:oak_planks", 4,
                RecipeData.RecipeCategory.CRAFTING, "crafting",
                List.of(new RecipeData.IngredientSlot(List.of("minecraft:oak_log"), 1, "Oak Log"))
        )));

        // Stick: 2 oak_planks -> 4 stick
        map.put("minecraft:stick", List.of(new RecipeData.RecipeEntry(
                "minecraft:stick", "minecraft:stick", 4,
                RecipeData.RecipeCategory.CRAFTING, "crafting",
                List.of(new RecipeData.IngredientSlot(List.of("minecraft:oak_planks"), 2, "Oak Planks"))
        )));

        // Piston: 3 oak_planks + 4 cobblestone + 1 iron_ingot + 1 redstone -> 1 piston
        map.put("minecraft:piston", List.of(new RecipeData.RecipeEntry(
                "minecraft:piston", "minecraft:piston", 1,
                RecipeData.RecipeCategory.CRAFTING, "crafting",
                List.of(
                        new RecipeData.IngredientSlot(List.of("minecraft:oak_planks"), 3, "Oak Planks"),
                        new RecipeData.IngredientSlot(List.of("minecraft:cobblestone"), 4, "Cobblestone"),
                        new RecipeData.IngredientSlot(List.of("minecraft:iron_ingot"), 1, "Iron Ingot"),
                        new RecipeData.IngredientSlot(List.of("minecraft:redstone"), 1, "Redstone")
                )
        )));

        // Reversible cycle: iron_ingot <-> iron_block
        map.put("minecraft:iron_block", List.of(new RecipeData.RecipeEntry(
                "minecraft:iron_block", "minecraft:iron_block", 1,
                RecipeData.RecipeCategory.CRAFTING, "crafting",
                List.of(new RecipeData.IngredientSlot(List.of("minecraft:iron_ingot"), 9, "Iron Ingot"))
        )));
        map.put("minecraft:iron_ingot", List.of(
                new RecipeData.RecipeEntry(
                        "minecraft:iron_ingot_from_iron_block", "minecraft:iron_ingot", 9,
                        RecipeData.RecipeCategory.CRAFTING, "crafting",
                        List.of(new RecipeData.IngredientSlot(List.of("minecraft:iron_block"), 1, "Iron Block"))
                ),
                new RecipeData.RecipeEntry(
                        "minecraft:iron_ingot_from_smelting", "minecraft:iron_ingot", 1,
                        RecipeData.RecipeCategory.SMELTING, "smelting",
                        List.of(new RecipeData.IngredientSlot(List.of("minecraft:raw_iron"), 1, "Raw Iron"))
                )
        ));

        return new RecipeData.RecipeSource() {
            @Override
            public List<RecipeData.RecipeEntry> findRecipesForOutput(String itemId) {
                return map.getOrDefault(itemId, List.of());
            }

            @Override
            public String resolveDisplayName(String itemId) {
                return itemId.replace("minecraft:", "");
            }
        };
    }

    @Test
    void solvesMultiLevelTreeWithStorageSubtraction() {
        CraftingTreeSolver solver = new CraftingTreeSolver(mockRecipeSource());
        Map<String, Long> storage = Map.of(
                "minecraft:cobblestone", 6L,
                "minecraft:redstone", 10L
        );
        Map<String, Map<String, Long>> sources = Map.of(
                "minecraft:cobblestone", Map.of("Inventory", 2L, "AE2 ME Network", 4L),
                "minecraft:redstone", Map.of("Mekanism QIO", 10L)
        );

        CraftingTreeResult result = solver.solve("minecraft:piston", 2, storage, sources);
        assertEquals(2L, result.getRoot().totalNeeded());

        // 2 pistons need 8 cobble; 6 in storage -> 2 missing
        CraftingTreeResult.RawMaterialLine cobble = result.getRawMaterials().stream()
                .filter(r -> r.itemId().equals("minecraft:cobblestone"))
                .findFirst().orElseThrow();
        assertEquals(8L, cobble.totalRequired());
        assertEquals(6L, cobble.availableInStorage());
        assertEquals(2L, cobble.missing());
        assertEquals(4L, cobble.storageSources().get("AE2 ME Network"));

        // 2 pistons need 6 planks -> 2 logs (8 planks, 2 surplus)
        assertEquals(2L, result.getLeftovers().getOrDefault("minecraft:oak_planks", 0L));
    }

    @Test
    void breaksCircularRecipesCleanly() {
        CraftingTreeSolver solver = new CraftingTreeSolver(mockRecipeSource());
        CraftingTreeResult result = solver.solve("minecraft:iron_block", 2, Map.of(), Map.of());
        assertNotNull(result);
        assertEquals(2L, result.getRoot().totalNeeded());
        // Should terminate cleanly without StackOverflowError and resolve to raw_iron
        assertTrue(result.getRawMaterials().stream().anyMatch(r -> r.itemId().equals("minecraft:raw_iron")));
    }
}
