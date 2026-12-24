package com.justenoughagents;

import com.justenoughagents.api.JeaApi;
import com.justenoughagents.api.JeaRegisterEvent;
import com.justenoughagents.config.JeaApiKeyStore;
import com.justenoughagents.config.JeaConfig;
import com.justenoughagents.mcp.LocalMcpServer;
import com.justenoughagents.network.JeaNetwork;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLInitializationEvent;
import net.minecraftforge.fml.common.event.FMLPostInitializationEvent;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.fml.common.event.FMLServerStoppingEvent;
import net.minecraftforge.fml.relauncher.Side;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

@Mod(
        modid = JustEnoughAgents.MOD_ID,
        name = "Just Enough Agents",
        version = "1.1.3",
        acceptableRemoteVersions = "*"
)
public class JustEnoughAgents {
    public static final String MOD_ID = "justenoughagents";
    public static final Logger LOGGER = LogManager.getLogger(MOD_ID);

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        if (event.getModConfigurationDirectory() != null && event.getModConfigurationDirectory().getParentFile() != null) {
            JeaApiKeyStore.setGameDir(event.getModConfigurationDirectory().getParentFile());
        }
        JeaConfig.load(event.getModConfigurationDirectory());
        JeaConfig.registerShutdownHook();
        JeaNetwork.register();
        if (event.getSide() == Side.CLIENT) {
            com.justenoughagents.client.ClientEvents.registerClientHandlers();
        }
        LOGGER.info("Just Enough Agents preInit complete (Minecraft 1.12.2 Forge, Java 8, Addon API v{}).", JeaApi.API_VERSION);
    }

    @Mod.EventHandler
    public void init(FMLInitializationEvent event) {
        MinecraftForge.EVENT_BUS.post(new JeaRegisterEvent());
    }

    @Mod.EventHandler
    public void postInit(FMLPostInitializationEvent event) {
        if (event.getSide() == Side.CLIENT) {
            com.justenoughagents.client.ClientEvents.autoStartMcpIfEnabled();
        }
    }

    @Mod.EventHandler
    public void onServerStopping(FMLServerStoppingEvent event) {
        LocalMcpServer.getInstance().stop();
    }
}
