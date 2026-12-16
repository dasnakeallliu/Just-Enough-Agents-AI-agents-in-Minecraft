package com.justenoughagents.api;

import net.minecraft.core.RegistryAccess;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.crafting.RecipeManager;

import java.nio.file.Path;

/**
 * Runtime context supplied to {@link JeaAddonTool#execute(com.google.gson.JsonObject, JeaToolContext)}.
 * Any field may be null depending on whether the tool is invoked on client, server, or in tests.
 */
public record JeaToolContext(
        Player player,
        RecipeManager recipeManager,
        RegistryAccess registryAccess,
        Path gameDir,
        boolean fairPlayRestricted
) {
}
