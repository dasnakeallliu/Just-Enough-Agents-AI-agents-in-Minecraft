package com.justenoughagents.api;

import cpw.mods.fml.common.eventhandler.Event;

/**
 * Fired on MinecraftForge.EVENT_BUS during FMLInitializationEvent so 1.7.10 addons can register tools and storage adapters.
 */
public class JeaRegisterEvent extends Event {
    public void registerTool(JeaAddonTool tool) {
        JeaApi.registerTool(tool);
    }

    public void registerStorageAdapter(JeaStorageAdapter adapter) {
        JeaApi.registerStorageAdapter(adapter);
    }
}
