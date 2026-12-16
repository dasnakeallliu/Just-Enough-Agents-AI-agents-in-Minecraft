package com.justenoughagents.api;

import net.minecraft.entity.player.EntityPlayer;

import java.util.Map;

public interface JeaStorageAdapter {
    String getSourceName();
    boolean isAvailable();
    Map<String, Long> queryItems(EntityPlayer player, int scanRadius);
}
