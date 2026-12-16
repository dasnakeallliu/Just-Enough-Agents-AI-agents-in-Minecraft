package com.justenoughagents.api;

import net.minecraftforge.eventbus.api.Event;

/**
 * Fired on {@code MinecraftForge.EVENT_BUS} during {@code FMLCommonSetupEvent}
 * so addon mods can register custom JEA AI tools, storage adapters, and prompt context providers.
 *
 * <pre>{@code
 * @SubscribeEvent
 * public static void onJeaRegister(JeaRegisterEvent event) {
 *     event.registerTool(new MyCustomTool());
 *     event.registerStorageAdapter(new MyStorageAdapter());
 *     event.registerContextProvider("myaddon", gameDir -> "MyAddon tip: ...");
 * }
 * }</pre>
 */
public class JeaRegisterEvent extends Event {
    public void registerTool(JeaAddonTool tool) {
        JeaApi.registerTool(tool);
    }

    public void registerStorageAdapter(JeaStorageAdapter adapter) {
        JeaApi.registerStorageAdapter(adapter);
    }

    public void registerContextProvider(String id, JeaContextProvider provider) {
        JeaApi.registerContextProvider(id, provider);
    }
}
