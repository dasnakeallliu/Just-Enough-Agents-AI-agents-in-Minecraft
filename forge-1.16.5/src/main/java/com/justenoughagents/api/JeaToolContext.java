package com.justenoughagents.api;

import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.crafting.RecipeManager;

import java.nio.file.Path;

public final class JeaToolContext {
    private final PlayerEntity player;
    private final RecipeManager recipeManager;
    private final Path gameDir;
    private final boolean fairPlayRestricted;

    public JeaToolContext(PlayerEntity player, RecipeManager recipeManager, Path gameDir, boolean fairPlayRestricted) {
        this.player = player;
        this.recipeManager = recipeManager;
        this.gameDir = gameDir;
        this.fairPlayRestricted = fairPlayRestricted;
    }

    public PlayerEntity player() { return player; }
    public RecipeManager recipeManager() { return recipeManager; }
    public Path gameDir() { return gameDir; }
    public boolean fairPlayRestricted() { return fairPlayRestricted; }
}
