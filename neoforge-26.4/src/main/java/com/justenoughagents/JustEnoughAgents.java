package com.justenoughagents;

import com.justenoughagents.api.JeaApi;
import com.justenoughagents.api.JeaRegisterEvent;
import com.justenoughagents.command.JeaServerCommands;
import com.justenoughagents.config.JeaClientConfig;
import com.justenoughagents.config.JeaModpackConfig;
import com.justenoughagents.config.JeaServerConfig;
import com.justenoughagents.mcp.LocalMcpServer;
import com.justenoughagents.network.JeaNetwork;
import com.mojang.logging.LogUtils;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;

@Mod(JustEnoughAgents.MOD_ID)
public class JustEnoughAgents {
    public static final String MOD_ID = "justenoughagents";
    public static final Logger LOGGER = LogUtils.getLogger();

    public JustEnoughAgents(IEventBus modEventBus, ModContainer modContainer) {
        modEventBus.addListener(this::commonSetup);
        modEventBus.addListener(JeaNetwork::onRegisterPayloadHandlers);

        modContainer.registerConfig(ModConfig.Type.CLIENT, JeaClientConfig.SPEC);
        modContainer.registerConfig(ModConfig.Type.LOCAL, JeaModpackConfig.SPEC, "justenoughagents-modpack.toml");
        modContainer.registerConfig(ModConfig.Type.SYNCED, JeaServerConfig.SPEC);

        NeoForge.EVENT_BUS.register(this);
    }

    private void commonSetup(final FMLCommonSetupEvent event) {
        event.enqueueWork(() -> NeoForge.EVENT_BUS.post(new JeaRegisterEvent()));
        LOGGER.info("Just Enough Agents initialized (NeoForge 26.4, Addon API v{}).", JeaApi.API_VERSION);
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
            LOGGER.warn("Legacy 'serverApiKey' found in {}. Move it to {} and remove it from the TOML config so backups, synced configs, and modpacks stay safe.",
                    legacyServerCfg.getFileName(), com.justenoughagents.config.JeaApiKeyStore.SERVER_FILE_NAME);
        }
    }

    @SubscribeEvent
    public void onServerStopping(ServerStoppingEvent event) {
        LocalMcpServer.getInstance().stop();
    }
}
