package com.justenoughagents.api;

import com.google.gson.JsonObject;
import com.justenoughagents.llm.LlmModels;
import net.minecraft.entity.player.EntityPlayer;

import java.nio.file.Path;
import java.util.List;

public interface JeaAddonTool {
    String name();
    String description();
    List<LlmModels.ToolParameter> parameters();
    String execute(JsonObject args, EntityPlayer player, Path gameDir, boolean fairPlayRestricted);
}
