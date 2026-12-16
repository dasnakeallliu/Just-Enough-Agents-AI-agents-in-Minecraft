package com.justenoughagents.api;

import net.minecraftforge.fml.common.eventhandler.Event;

import java.nio.file.Path;

public class JeaRegisterEvent extends Event {
    public void registerTool(JeaAddonTool tool) {
        JeaApi.registerTool(tool);
    }

    public void registerStorageAdapter(JeaStorageAdapter adapter) {
        JeaApi.registerStorageAdapter(adapter);
    }

    public void registerContextProvider(String id, JeaApi.ContextProvider provider) {
        JeaApi.registerContextProvider(id, provider);
    }
}
