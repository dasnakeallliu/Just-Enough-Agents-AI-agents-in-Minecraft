package com.justenoughagents.client;

import com.justenoughagents.JustEnoughAgents;
import com.justenoughagents.agent.TargetInspector;
import com.justenoughagents.client.compat.HoveredItemInspector;
import com.justenoughagents.client.gui.JeaMainScreen;
import com.justenoughagents.client.gui.QuickAskScreen;
import com.justenoughagents.client.hud.SightHudOverlay;
import com.justenoughagents.command.JeaClientCommands;
import com.justenoughagents.config.JeaClientConfig;
import com.justenoughagents.crafting.CraftingTreeResult;
import com.justenoughagents.mcp.LocalMcpServer;
import com.justenoughagents.network.ClientSessionState;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.OptionsScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.client.event.ClientChatEvent;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.client.event.RegisterGuiOverlaysEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
import net.minecraftforge.event.entity.player.ItemTooltipEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import org.lwjgl.glfw.GLFW;

/**
 * Client-only event bindings:
 * - World keybinds (J, K, C, H)
 * - GUI hovered-item keybinds (K / C while hovering items in JEI, EMI, or Inventory)
 * - Subtle item tooltip hint
 * - Sight HUD overlay & /jeac client CLI commands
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

    public static void tryAutoStartLocalMcp() {
        try {
            if (JeaClientConfig.SPEC.isLoaded()
                    && Boolean.TRUE.equals(JeaClientConfig.MCP_AUTO_START.get())
                    && !LocalMcpServer.getInstance().isRunning()) {
                ClientSessionState.getInstance().startLocalMcpServer();
            }
        } catch (Throwable ignored) {
        }
    }

    @Mod.EventBusSubscriber(modid = JustEnoughAgents.MOD_ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
    public static final class ModBusEvents {
        @SubscribeEvent
        public static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
            event.register(KEY_OPEN_GUI);
            event.register(KEY_QUICK_ASK);
            event.register(KEY_QUICK_CRAFT);
            event.register(KEY_TOGGLE_HUD);
        }

        @SubscribeEvent
        public static void onRegisterOverlays(RegisterGuiOverlaysEvent event) {
            event.registerAbove(VanillaGuiOverlay.CROSSHAIR.id(), "sight_hud", SightHudOverlay.INSTANCE);
            event.registerAbove(VanillaGuiOverlay.HOTBAR.id(), "corner_hud", com.justenoughagents.client.hud.CornerHudOverlay.INSTANCE);
        }

        @SubscribeEvent
        public static void onClientSetup(FMLClientSetupEvent event) {
            JeaClientConfig.registerShutdownHookOnce();
            ModLoadingContext.get().registerExtensionPoint(
                    ConfigScreenHandler.ConfigScreenFactory.class,
                    () -> new ConfigScreenHandler.ConfigScreenFactory((mc, parent) -> new JeaMainScreen(3, "", parent))
            );
            event.enqueueWork(() -> {
                com.justenoughagents.client.compat.JadeCompat.init();
                tryAutoStartLocalMcp();
            });
        }

        @SubscribeEvent
        public static void onConfigLoading(net.minecraftforge.fml.event.config.ModConfigEvent.Loading event) {
            if (event.getConfig().getSpec() == JeaClientConfig.SPEC) {
                JeaClientConfig.registerShutdownHookOnce();
                tryAutoStartLocalMcp();
            }
        }
    }

    @Mod.EventBusSubscriber(modid = JustEnoughAgents.MOD_ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.FORGE)
    public static final class ForgeBusEvents {
        @SubscribeEvent
        public static void onRegisterClientCommands(RegisterClientCommandsEvent event) {
            JeaClientCommands.register(event.getDispatcher());
        }

        @SubscribeEvent
        public static void onClientLogin(net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggingIn event) {
            tryAutoStartLocalMcp();
        }

        @SubscribeEvent
        public static void onClientLogout(net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggingOut event) {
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
                event.addListener(com.justenoughagents.client.gui.ModernButton.of(
                        x, y, btnW, btnH, Component.translatable("jea.button.settings").getString(),
                        com.justenoughagents.client.gui.ModernButton.Style.PRIMARY,
                        () -> Minecraft.getInstance().setScreen(new JeaMainScreen(3, "", optionsScreen))
                ));
                return;
            }

            if (com.justenoughagents.config.JeaModpackConfig.isInventoryButtonEnabled() && isInventoryOrRecipeScreen(screen)) {
                int btnW = 54;
                int btnH = 16;
                int x = (screen.width - btnW) / 2;
                int y = 4;
                event.addListener(com.justenoughagents.client.gui.ModernButton.of(
                        x, y, btnW, btnH, "JEA AI",
                        com.justenoughagents.client.gui.ModernButton.Style.PRIMARY,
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
                    ? "[Target: " + target.toShortSummary() + "]\n" + userMsg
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
            if (!com.justenoughagents.config.JeaModpackConfig.isTooltipHintsEnabled()) return;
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
