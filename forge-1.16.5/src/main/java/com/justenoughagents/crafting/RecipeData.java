package com.justenoughagents.crafting;

import java.util.Collections;
import java.util.List;

public final class RecipeData {
    public enum RecipeCategory {
        CRAFTING(0),
        SMELTING(1),
        BLASTING(2),
        SMOKING(3),
        STONECUTTING(4),
        SMITHING(5),
        MODDED_GENERIC(6);

        private final int priority;

        RecipeCategory(int priority) { this.priority = priority; }
        public int getPriority() { return priority; }
    }

    public static final class IngredientSlot {
        private final List<String> candidateItemIds;
        private final long count;
        private final String displayName;

        public IngredientSlot(List<String> candidateItemIds, long count, String displayName) {
            this.candidateItemIds = candidateItemIds == null ? Collections.<String>emptyList() : candidateItemIds;
            this.count = count;
            this.displayName = displayName;
        }
        public List<String> candidateItemIds() { return candidateItemIds; }
        public long count() { return count; }
        public String displayName() { return displayName; }
    }

    public static final class RecipeEntry {
        private final String recipeId, outputItemId, typeLabel;
        private final int outputCount;
        private final RecipeCategory category;
        private final List<IngredientSlot> ingredients;

        public RecipeEntry(String recipeId, String outputItemId, int outputCount,
                           RecipeCategory category, String typeLabel, List<IngredientSlot> ingredients) {
            this.recipeId = recipeId;
            this.outputItemId = outputItemId;
            this.outputCount = outputCount;
            this.category = category;
            this.typeLabel = typeLabel;
            this.ingredients = ingredients == null ? Collections.<IngredientSlot>emptyList() : ingredients;
        }
        public String recipeId() { return recipeId; }
        public String outputItemId() { return outputItemId; }
        public int outputCount() { return outputCount; }
        public RecipeCategory category() { return category; }
        public String typeLabel() { return typeLabel; }
        public List<IngredientSlot> ingredients() { return ingredients; }
    }

    public interface RecipeSource {
        List<RecipeEntry> findRecipesForOutput(String itemId);
        String resolveDisplayName(String itemId);
    }

    private RecipeData() {
    }
}
