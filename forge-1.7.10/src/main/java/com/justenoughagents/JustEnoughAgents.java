package com.justenoughagents;

import com.justenoughagents.api.JeaApi;
import com.justenoughagents.api.JeaRegisterEvent;
import com.justenoughagents.config.JeaApiKeyStore;
import com.justenoughagents.config.JeaConfig;
import com.justenoughagents.mcp.LocalMcpServer;
import com.justenoughagents.network.JeaNetwork;
import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLPostInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import cpw.mods.fml.common.event.FMLServerStoppingEvent;
import cpw.mods.fml.relauncher.Side;
import net.minecraftforge.common.MinecraftForge;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.concurrent.atomic.AtomicBoolean;

@Mod(
        modid = JustEnoughAgents.MOD_ID,
        name = "Just Enough Agents",
        version = "1.1.2",
        acceptableRemoteVersions = "*"
)
public class JustEnoughAgents {
    public static final String MOD_ID = "justenoughagents";
    public static final Logger LOGGER = LogManager.getLogger(MOD_ID);
    private static final AtomicBoolean SHUTDOWN_HOOK_REGISTERED = new AtomicBoolean(false);

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        if (event.getModConfigurationDirectory() != null && event.getModConfigurationDirectory().getParentFile() != null) {
            JeaApiKeyStore.setGameDir(event.getModConfigurationDirectory().getParentFile());
        }
        JeaConfig.load(event.getModConfigurationDirectory());
        registerShutdownHook();
        JeaNetwork.register();
        if (event.getSide() == Side.CLIENT) {
            com.justenoughagents.client.ClientEvents.registerClientHandlers();
        }
    }

    @Mod.EventHandler
    public void init(FMLInitializationEvent event) {
        MinecraftForge.EVENT_BUS.post(new JeaRegisterEvent());
        LOGGER.info("Just Enough Agents 1.7.10 initialized ({} addon tools, {} storage adapters).",
                JeaApi.getRegisteredTools().size(), JeaApi.getRegisteredStorageAdapters().size());
    }

    @Mod.EventHandler
    public void postInit(FMLPostInitializationEvent event) {
        if (event.getSide() == Side.CLIENT) {
            com.justenoughagents.client.ClientEvents.ensureMcpAutoStarted();
        }
    }

    @Mod.EventHandler
    public void onServerStopping(FMLServerStoppingEvent event) {
        JeaConfig.saveClient();
        LocalMcpServer.getInstance().stop();
    }

    private static void registerShutdownHook() {
        if (SHUTDOWN_HOOK_REGISTERED.compareAndSet(false, true)) {
            Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        JeaConfig.saveClient();
                    } catch (Throwable ignored) {
                    }
                    try {
                        LocalMcpServer.getInstance().stop();
                    } catch (Throwable ignored) {
                    }
                }
            }, "JEA-Config-Shutdown-Hook"));
        }
    }
}
