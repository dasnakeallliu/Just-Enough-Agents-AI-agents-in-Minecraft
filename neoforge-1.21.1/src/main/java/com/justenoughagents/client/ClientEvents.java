package com.justenoughagents.client;

import com.justenoughagents.JustEnoughAgents;
import com.justenoughagents.agent.TargetInspector;
import com.justenoughagents.client.compat.HoveredItemInspector;
import com.justenoughagents.client.compat.JadeCompat;
import com.justenoughagents.client.gui.JeaMainScreen;
import com.justenoughagents.client.gui.ModernButton;
import com.justenoughagents.client.gui.QuickAskScreen;
import com.justenoughagents.client.hud.CornerHudOverlay;
import com.justenoughagents.client.hud.SightHudOverlay;
import com.justenoughagents.command.JeaClientCommands;
import com.justenoughagents.config.JeaClientConfig;
import com.justenoughagents.config.JeaModpackConfig;
import com.justenoughagents.crafting.CraftingTreeResult;
import com.justenoughagents.mcp.LocalMcpServer;
import com.justenoughagents.network.ClientSessionState;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.ClientChatEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import net.neoforged.neoforge.event.entity.player.ItemTooltipEvent;
import org.lwjgl.glfw.GLFW;

/**
 * Client-only event bindings for NeoForge 1.21.1.
 */
public final class ClientEvents {
    public static final KeyMapping KEY_OPEN_GUI = new KeyMapping(
            "key.justenoughagents.open_gui",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_J,
            "key.categories.justenoughagents"
    );

    public static final KeyMapping KEY_QUICK_ASK = new KeyMapping(
            "key.justenoughagents.quick_ask",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_K,
            "key.categories.justenoughagents"
    );

    public static final KeyMapping KEY_QUICK_CRAFT = new KeyMapping(
            "key.justenoughagents.quick_craft",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_C,
            "key.categories.justenoughagents"
    );

    public static final KeyMapping KEY_TOGGLE_HUD = new KeyMapping(
            "key.justenoughagents.toggle_hud",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_H,
            "key.categories.justenoughagents"
    );

    private ClientEvents() {
    }

    private static void maybeAutoStartLocalMcp() {
        try {
            if (JeaClientConfig.SPEC.isLoaded()
                    && JeaClientConfig.MCP_AUTO_START.get()
                    && !LocalMcpServer.getInstance().isRunning()) {
                ClientSessionState.getInstance().startLocalMcpServer();
            }
        } catch (Throwable ignored) {
        }
    }

    @EventBusSubscriber(modid = JustEnoughAgents.MOD_ID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
    public static final class ModBusEvents {
        @SubscribeEvent
        public static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
            event.register(KEY_OPEN_GUI);
            event.register(KEY_QUICK_ASK);
            event.register(KEY_QUICK_CRAFT);
            event.register(KEY_TOGGLE_HUD);
        }

        @SubscribeEvent
        public static void onRegisterGuiLayers(RegisterGuiLayersEvent event) {
            event.registerAbove(
                    VanillaGuiLayers.CROSSHAIR,
                    ResourceLocation.fromNamespaceAndPath(JustEnoughAgents.MOD_ID, "sight_hud"),
                    SightHudOverlay.INSTANCE
            );
            event.registerAbove(
                    VanillaGuiLayers.HOTBAR,
                    ResourceLocation.fromNamespaceAndPath(JustEnoughAgents.MOD_ID, "corner_hud"),
                    CornerHudOverlay.INSTANCE
            );
        }

        @SubscribeEvent
        public static void onClientSetup(FMLClientSetupEvent event) {
            ModList.get().getModContainerById(JustEnoughAgents.MOD_ID).ifPresent(container ->
                    container.registerExtensionPoint(
                            IConfigScreenFactory.class,
                            (modContainer, parent) -> new JeaMainScreen(3, "", parent)
                    )
            );
            JeaClientConfig.registerShutdownHook();
            event.enqueueWork(() -> {
                JadeCompat.init();
                maybeAutoStartLocalMcp();
            });
        }

        @SubscribeEvent
        public static void onConfigLoading(ModConfigEvent.Loading event) {
            if (event.getConfig() != null && event.getConfig().getSpec() == JeaClientConfig.SPEC) {
                maybeAutoStartLocalMcp();
            }
        }
    }

    @EventBusSubscriber(modid = JustEnoughAgents.MOD_ID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.GAME)
    public static final class GameBusEvents {
        @SubscribeEvent
        public static void onRegisterClientCommands(RegisterClientCommandsEvent event) {
            JeaClientCommands.register(event.getDispatcher());
        }

        @SubscribeEvent
        public static void onClientLogin(ClientPlayerNetworkEvent.LoggingIn event) {
            maybeAutoStartLocalMcp();
        }

        @SubscribeEvent
        public static void onClientLogout(ClientPlayerNetworkEvent.LoggingOut event) {
            JeaClientConfig.saveToDisk();
        }

        @SubscribeEvent
        public static void onScreenInit(ScreenEvent.Init.Post event) {
            Screen screen = event.getScreen();
            if (screen instanceof OptionsScreen optionsScreen) {
                int btnW = 88;
                int btnH = 20;
                int x = optionsScreen.width - btnW - 8;
                int y = 6;
                event.addListener(ModernButton.of(
                        x, y, btnW, btnH, Component.translatable("jea.button.settings").getString(),
                        ModernButton.Style.PRIMARY,
                        () -> Minecraft.getInstance().setScreen(new JeaMainScreen(3, "", optionsScreen))
                ));
                return;
            }

            if (JeaModpackConfig.isInventoryButtonEnabled() && isInventoryOrRecipeScreen(screen)) {
                int btnW = 54;
                int btnH = 16;
                int x = (screen.width - btnW) / 2;
                int y = 4;
                event.addListener(ModernButton.of(
                        x, y, btnW, btnH, Component.translatable("jea.button.open_inventory").getString(),
                        ModernButton.Style.PRIMARY,
                        () -> Minecraft.getInstance().setScreen(new JeaMainScreen(0, "", screen))
                ));
            }
        }

        private static boolean isInventoryOrRecipeScreen(Screen screen) {
            if (screen == null || screen instanceof JeaMainScreen || screen instanceof QuickAskScreen) {
                return false;
            }
            if (screen instanceof AbstractContainerScreen<?>) {
                return true;
            }
            String name = screen.getClass().getName();
            return name.startsWith("mezz.jei.") || name.startsWith("dev.emi.emi.screen.");
        }

        @SubscribeEvent
        public static void onClientChat(ClientChatEvent event) {
            String raw = event.getMessage();
            if (raw == null) return;
            String trimmed = raw.trim();
            String lower = trimmed.toLowerCase();
            if (!lower.startsWith("@bot ") && !lower.startsWith("@jea ")) {
                return;
            }
            if (!LocalMcpServer.getInstance().isRunning()) {
                return;
            }
            String userMsg = trimmed.substring(5).trim();
            if (userMsg.isEmpty()) return;

            event.setCanceled(true);
            Minecraft mc = Minecraft.getInstance();
            TargetInspector.TargetInfo target = TargetInspector.inspectPlayerLook(mc.player, JeaClientConfig.INSPECT_REACH.get());
            String payload = target != null
                    ? "[Looked-At Context]\n" + target.toPromptContext() + "\n\n[In-Game Chat]\n" + userMsg
                    : userMsg;
            LocalMcpServer.getInstance().enqueuePlayerMessage(payload);

            String clientName = LocalMcpServer.getInstance().getConnectedClientName();
            String label = clientName.isBlank() ? "MCP Agent" : clientName;
            if (mc.player != null) {
                mc.player.sendSystemMessage(Component.literal("[JEA -> " + label + "] " + userMsg).withStyle(ChatFormatting.AQUA));
            }
            ClientSessionState.getInstance().pushHudMessage("Sent to " + label, userMsg);
        }

        @SubscribeEvent
        public static void onItemTooltip(ItemTooltipEvent event) {
            if (!JeaModpackConfig.isTooltipHintsEnabled()) return;
            if (event.getItemStack().isEmpty()) return;
            String askKey = KEY_QUICK_ASK.getTranslatedKeyMessage().getString().toUpperCase();
            String craftKey = KEY_QUICK_CRAFT.getTranslatedKeyMessage().getString().toUpperCase();
            event.getToolTip().add(
                    Component.translatable("jea.tooltip.ask", askKey).withStyle(ChatFormatting.AQUA)
                            .append(Component.literal("  ·  ").withStyle(ChatFormatting.DARK_GRAY))
                            .append(Component.translatable("jea.tooltip.craft", craftKey).withStyle(ChatFormatting.BLUE))
            );
        }

        @SubscribeEvent
        public static void onScreenKeyPressed(ScreenEvent.KeyPressed.Pre event) {
            Screen screen = event.getScreen();
            if (screen instanceof JeaMainScreen || screen instanceof QuickAskScreen) {
                return;
            }
            if (HoveredItemInspector.isTypingInTextField(screen)) {
                return;
            }

            InputConstants.Key pressed = InputConstants.getKey(event.getKeyCode(), event.getScanCode());
            boolean isQuickAsk = KEY_QUICK_ASK.isActiveAndMatches(pressed);
            boolean isQuickCraft = KEY_QUICK_CRAFT.isActiveAndMatches(pressed);
            if (!isQuickAsk && !isQuickCraft) {
                return;
            }

            ItemStack hovered = HoveredItemInspector.getHoveredItemStack(screen);
            if (hovered.isEmpty()) {
                return;
            }

            TargetInspector.TargetInfo target = TargetInspector.fromItemStack(hovered);
            if (target == null) {
                return;
            }

            event.setCanceled(true);
            Minecraft mc = Minecraft.getInstance();
            if (isQuickAsk) {
                mc.setScreen(new QuickAskScreen(target, screen, true));
            } else {
                CraftingTreeResult res = ClientSessionState.getInstance().computeClientCraftingTree(target.registryId(), 1, true);
                if (res != null) {
                    ClientSessionState.getInstance().pushHudMessage("Craft: " + target.displayName(), res.toAsciiSummary());
                }
                mc.setScreen(new JeaMainScreen(1, target.registryId()));
            }
        }

        @SubscribeEvent
        public static void onKeyInput(InputEvent.Key event) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || mc.screen != null) {
                return;
            }
            if (KEY_OPEN_GUI.consumeClick()) {
                mc.setScreen(new JeaMainScreen());
            } else if (KEY_QUICK_ASK.consumeClick()) {
                TargetInspector.TargetInfo target = TargetInspector.inspectPlayerLook(mc.player, JeaClientConfig.INSPECT_REACH.get());
                mc.setScreen(new QuickAskScreen(target));
            } else if (KEY_QUICK_CRAFT.consumeClick()) {
                TargetInspector.TargetInfo target = TargetInspector.inspectPlayerLook(mc.player, JeaClientConfig.INSPECT_REACH.get());
                if (target != null && !target.isEntity()) {
                    CraftingTreeResult res = ClientSessionState.getInstance().computeClientCraftingTree(target.registryId(), 1, true);
                    if (res != null) {
                        ClientSessionState.getInstance().pushHudMessage("Craft: " + target.displayName(), res.toAsciiSummary());
                    }
                    mc.setScreen(new JeaMainScreen(1, target.registryId()));
                } else {
                    mc.setScreen(new JeaMainScreen(1, ""));
                }
            } else if (KEY_TOGGLE_HUD.consumeClick()) {
                boolean next = !JeaClientConfig.HUD_ENABLED.get();
                JeaClientConfig.HUD_ENABLED.set(next);
                JeaClientConfig.saveToDisk();
            }
        }
    }
}
