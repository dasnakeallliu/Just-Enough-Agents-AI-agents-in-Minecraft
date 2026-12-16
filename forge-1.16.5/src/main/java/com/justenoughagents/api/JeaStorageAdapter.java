package com.justenoughagents.api;

import net.minecraft.entity.player.PlayerEntity;
import java.util.Map;

public interface JeaStorageAdapter {
    String getSourceName();
    default boolean isAvailable() { return true; }
    Map<String, Long> queryItems(PlayerEntity player, int scanRadius);
}
