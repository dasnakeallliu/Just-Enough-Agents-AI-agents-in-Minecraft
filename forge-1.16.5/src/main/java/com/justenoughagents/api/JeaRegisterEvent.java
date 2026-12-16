package com.justenoughagents.api;

import net.minecraftforge.eventbus.api.Event;

public class JeaRegisterEvent extends Event {
    public void registerTool(JeaAddonTool tool) { JeaApi.registerTool(tool); }
    public void registerStorageAdapter(JeaStorageAdapter adapter) { JeaApi.registerStorageAdapter(adapter); }
    public void registerContextProvider(String id, JeaContextProvider provider) { JeaApi.registerContextProvider(id, provider); }
}
