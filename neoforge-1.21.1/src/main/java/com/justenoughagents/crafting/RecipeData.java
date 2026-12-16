package com.justenoughagents.crafting;

import java.util.List;

/**
 * Pure-Java recipe representation decoupled from Minecraft's RecipeManager for clean unit testing and modded fallback.
 */
public final class RecipeData {
    private RecipeData() {
    }

    public enum RecipeCategory {
        CRAFTING(1),
        SMELTING(2),
        BLASTING(3),
        SMOKING(4),
        STONECUTTING(5),
        SMITHING(6),
        MODDED_GENERIC(7);

        private final int priority;

        RecipeCategory(int priority) {
            this.priority = priority;
        }

        public int getPriority() {
            return priority;
        }
    }

    /**
     * One ingredient slot, which may match multiple item IDs (e.g. an item tag like #minecraft:planks).
     */
    public record IngredientSlot(
            List<String> candidateItemIds,
            long count,
            String displayLabel
    ) {
    }

    public record RecipeEntry(
            String recipeId,
            String outputItemId,
            int outputCount,
            RecipeCategory category,
            String typeLabel,
            List<IngredientSlot> ingredients
    ) {
    }

    public interface RecipeSource {
        List<RecipeEntry> findRecipesForOutput(String itemId);

        String resolveDisplayName(String itemId);
    }
}
