package com.justenoughagents.crafting;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class RecipeData {
    private RecipeData() {
    }

    public enum RecipeCategory {
        CRAFTING(0),
        SMELTING(1),
        MODDED_GENERIC(2);

        private final int priority;
        RecipeCategory(int priority) { this.priority = priority; }
        public int getPriority() { return priority; }
    }

    public static final class IngredientSlot {
        private final List<String> candidateItemIds;
        private final long count;
        private final String displayHint;

        public IngredientSlot(List<String> candidateItemIds, long count, String displayHint) {
            this.candidateItemIds = candidateItemIds == null ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(candidateItemIds));
            this.count = count;
            this.displayHint = displayHint;
        }

        public List<String> candidateItemIds() { return candidateItemIds; }
        public long count() { return count; }
        public String displayHint() { return displayHint; }
    }

    public static final class RecipeEntry {
        private final String recipeId;
        private final String outputItemId;
        private final int outputCount;
        private final RecipeCategory category;
        private final String typeLabel;
        private final List<IngredientSlot> ingredients;

        public RecipeEntry(String recipeId, String outputItemId, int outputCount,
                           RecipeCategory category, String typeLabel, List<IngredientSlot> ingredients) {
            this.recipeId = recipeId;
            this.outputItemId = outputItemId;
            this.outputCount = outputCount;
            this.category = category;
            this.typeLabel = typeLabel;
            this.ingredients = ingredients == null ? Collections.<IngredientSlot>emptyList()
                    : Collections.unmodifiableList(new ArrayList<IngredientSlot>(ingredients));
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
}
