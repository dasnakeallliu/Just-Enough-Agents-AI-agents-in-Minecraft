package com.justenoughagents.api;

import com.google.gson.JsonObject;
import java.util.List;

public interface JeaAddonTool {
    String name();
    String description();
    List<JeaToolParameter> parameters();
    String execute(JsonObject args, JeaToolContext context);
}
