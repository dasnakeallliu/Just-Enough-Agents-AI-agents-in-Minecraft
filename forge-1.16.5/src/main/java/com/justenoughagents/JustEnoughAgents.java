package com.justenoughagents;

import com.justenoughagents.api.JeaApi;
import com.justenoughagents.api.JeaRegisterEvent;
import com.justenoughagents.config.JeaClientConfig;
import com.justenoughagents.config.JeaModpackConfig;
import com.justenoughagents.config.JeaServerConfig;
import com.justenoughagents.mcp.LocalMcpServer;
import com.justenoughagents.network.JeaNetwork;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ExtensionPoint;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.event.server.FMLServerStoppingEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.network.FMLNetworkConstants;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

@Mod(JustEnoughAgents.MOD_ID)
public class JustEnoughAgents {
    public static final String MOD_ID = "justenoughagents";
    public static final Logger LOGGER = LogManager.getLogger();

    public JustEnoughAgents() {
        IEventBus modEventBus = FMLJavaModLoadingContext.get().getModEventBus();
        modEventBus.addListener(this::commonSetup);

        ModLoadingContext.get().registerConfig(ModConfig.Type.CLIENT, JeaClientConfig.SPEC);
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, JeaModpackConfig.SPEC, "justenoughagents-modpack.toml");
        ModLoadingContext.get().registerConfig(ModConfig.Type.SERVER, JeaServerConfig.SPEC);

        // Never reject server-side version mismatches or vanilla/non-JEA servers
        ModLoadingContext.get().registerExtensionPoint(
                ExtensionPoint.DISPLAYTEST,
                () -> Pair.of(() -> FMLNetworkConstants.IGNORESERVERONLY, (remote, isServer) -> true)
        );

        net.minecraftforge.fml.DistExecutor.unsafeRunWhenOn(net.minecraftforge.api.distmarker.Dist.CLIENT, () -> () ->
                ModLoadingContext.get().registerExtensionPoint(
                        ExtensionPoint.CONFIGGUIFACTORY,
                        () -> (mc, parent) -> new com.justenoughagents.client.gui.JeaMainScreen(3, "", parent)
                )
        );

        MinecraftForge.EVENT_BUS.register(this);
    }

    private void commonSetup(final FMLCommonSetupEvent event) {
        event.enqueueWork(() -> {
            JeaNetwork.register();
            MinecraftForge.EVENT_BUS.post(new JeaRegisterEvent());
        });
        LOGGER.info("Just Enough Agents initialized (Forge 1.16.5 / Java 8, Addon API v{}).", JeaApi.API_VERSION);
    }

    @SubscribeEvent
    public void onServerStopping(FMLServerStoppingEvent event) {
        LocalMcpServer.getInstance().stop();
    }
}
