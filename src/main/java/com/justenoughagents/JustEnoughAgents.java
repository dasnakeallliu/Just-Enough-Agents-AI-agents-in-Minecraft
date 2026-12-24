package com.justenoughagents;

import com.justenoughagents.command.JeaServerCommands;
import com.justenoughagents.config.JeaClientConfig;
import com.justenoughagents.config.JeaServerConfig;
import com.justenoughagents.mcp.LocalMcpServer;
import com.justenoughagents.network.JeaNetwork;
import com.mojang.logging.LogUtils;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.server.ServerStartingEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.slf4j.Logger;

@Mod(JustEnoughAgents.MOD_ID)
public class JustEnoughAgents {
    public static final String MOD_ID = "justenoughagents";
    public static final Logger LOGGER = LogUtils.getLogger();

    public JustEnoughAgents() {
        IEventBus modEventBus = FMLJavaModLoadingContext.get().getModEventBus();
        modEventBus.addListener(this::commonSetup);

        ModLoadingContext.get().registerConfig(ModConfig.Type.CLIENT, JeaClientConfig.SPEC);
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, com.justenoughagents.config.JeaModpackConfig.SPEC, "justenoughagents-modpack.toml");
        ModLoadingContext.get().registerConfig(ModConfig.Type.SERVER, JeaServerConfig.SPEC);

        // Never reject server-side version mismatches or vanilla/non-JEA servers
        ModLoadingContext.get().registerExtensionPoint(
                net.minecraftforge.fml.IExtensionPoint.DisplayTest.class,
                () -> new net.minecraftforge.fml.IExtensionPoint.DisplayTest(
                        () -> net.minecraftforge.fml.IExtensionPoint.DisplayTest.IGNORESERVERONLY,
                        (remote, isServer) -> true
                )
        );

        MinecraftForge.EVENT_BUS.register(this);
    }

    private void commonSetup(final FMLCommonSetupEvent event) {
        event.enqueueWork(() -> {
            JeaNetwork.register();
            MinecraftForge.EVENT_BUS.post(new com.justenoughagents.api.JeaRegisterEvent());
        });
        LOGGER.info("Just Enough Agents initialized (Forge 1.20.1, Addon API v{}).", com.justenoughagents.api.JeaApi.API_VERSION);
    }

    @SubscribeEvent
    public void onRegisterCommands(RegisterCommandsEvent event) {
        JeaServerCommands.register(event.getDispatcher());
    }

    @SubscribeEvent
    public void onServerStarting(ServerStartingEvent event) {
        com.justenoughagents.config.JeaApiKeyStore.ensureServerFileExists();
        java.nio.file.Path legacyServerCfg = event.getServer().getWorldPath(LevelResource.ROOT)
                .resolve("serverconfig").resolve("justenoughagents-server.toml");
        if (com.justenoughagents.config.JeaApiKeyStore.legacyConfigContainsServerApiKey(legacyServerCfg)) {
            LOGGER.warn("Legacy 'serverApiKey' found in {}. Move it to {} and remove it from the TOML config so backups and modpacks stay safe.",
                    legacyServerCfg.getFileName(), com.justenoughagents.config.JeaApiKeyStore.SERVER_FILE_NAME);
        }
    }

    @SubscribeEvent
    public void onServerStopping(ServerStoppingEvent event) {
        LocalMcpServer.getInstance().stop();
    }
}
