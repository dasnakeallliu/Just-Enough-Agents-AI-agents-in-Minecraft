package com.justenoughagents.storage;

import net.minecraft.entity.player.PlayerEntity;

import java.util.Map;

public interface StorageProvider {
    String getSourceName();
    boolean isAvailable();
    Map<String, Long> queryItems(PlayerEntity player, int scanRadius);
}
