package com.justenoughagents.client;

import com.justenoughagents.JustEnoughAgents;
import com.justenoughagents.agent.TargetInspector;
import com.justenoughagents.client.compat.HoveredItemInspector;
import com.justenoughagents.client.gui.JeaMainScreen;
import com.justenoughagents.client.gui.ModernButton;
import com.justenoughagents.client.gui.QuickAskScreen;
import com.justenoughagents.client.hud.CornerHudOverlay;
import com.justenoughagents.client.hud.SightHudOverlay;
import com.justenoughagents.config.JeaClientConfig;
import com.justenoughagents.config.JeaModpackConfig;
import com.justenoughagents.mcp.LocalMcpServer;
import com.justenoughagents.network.ClientSessionState;
import com.justenoughagents.util.Java8Compat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screen.OptionsScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.inventory.ContainerScreen;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.client.util.InputMappings;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Util;
import net.minecraft.util.text.StringTextComponent;
import net.minecraft.util.text.TextFormatting;
import net.minecraft.util.text.TranslationTextComponent;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientChatEvent;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.GuiScreenEvent;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.ItemTooltipEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.client.registry.ClientRegistry;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import org.lwjgl.glfw.GLFW;

public final class ClientEvents {
    public static final String KEY_CATEGORY = "key.categories.justenoughagents";

    public static KeyBinding KEY_OPEN_GUI;
    public static KeyBinding KEY_QUICK_ASK;
    public static KeyBinding KEY_QUICK_CRAFT;
    public static KeyBinding KEY_TOGGLE_HUD;

    private static long lastKeyActionMs = 0L;

    private ClientEvents() {
    }

    @Mod.EventBusSubscriber(modid = JustEnoughAgents.MOD_ID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
    public static final class ModBusEvents {
        @SubscribeEvent
        public static void onClientSetup(FMLClientSetupEvent event) {
            event.enqueueWork(() -> {
                KEY_OPEN_GUI = new KeyBinding("key.justenoughagents.open_gui", KeyConflictContext.UNIVERSAL,
                        InputMappings.Type.KEYSYM, GLFW.GLFW_KEY_J, KEY_CATEGORY);
                KEY_QUICK_ASK = new KeyBinding("key.justenoughagents.quick_ask", KeyConflictContext.UNIVERSAL,
                        InputMappings.Type.KEYSYM, GLFW.GLFW_KEY_K, KEY_CATEGORY);
                KEY_QUICK_CRAFT = new KeyBinding("key.justenoughagents.quick_craft", KeyConflictContext.UNIVERSAL,
                        InputMappings.Type.KEYSYM, GLFW.GLFW_KEY_C, KEY_CATEGORY);
                KEY_TOGGLE_HUD = new KeyBinding("key.justenoughagents.toggle_hud", KeyConflictContext.IN_GAME,
                        InputMappings.Type.KEYSYM, GLFW.GLFW_KEY_H, KEY_CATEGORY);

                ClientRegistry.registerKeyBinding(KEY_OPEN_GUI);
                ClientRegistry.registerKeyBinding(KEY_QUICK_ASK);
                ClientRegistry.registerKeyBinding(KEY_QUICK_CRAFT);
                ClientRegistry.registerKeyBinding(KEY_TOGGLE_HUD);
            });
        }
    }

    @Mod.EventBusSubscriber(modid = JustEnoughAgents.MOD_ID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
    public static final class ForgeBusEvents {
        @SubscribeEvent
        public static void onRenderOverlay(RenderGameOverlayEvent.Post event) {
            if (event.getType() != RenderGameOverlayEvent.ElementType.ALL) return;
            int w = event.getWindow().getGuiScaledWidth();
            int h = event.getWindow().getGuiScaledHeight();
            SightHudOverlay.render(event.getMatrixStack(), w, h);
            CornerHudOverlay.render(event.getMatrixStack(), w, h);
        }

        @SubscribeEvent
        public static void onPlayerLoggedIn(ClientPlayerNetworkEvent.LoggedInEvent event) {
            if (JeaClientConfig.MCP_AUTO_START.get() && JeaModpackConfig.isLocalMcpAllowed()
                    && !LocalMcpServer.getInstance().isRunning()) {
                ClientSessionState.getInstance().startLocalMcpServer();
            }
        }

        @SubscribeEvent
        public static void onItemTooltip(ItemTooltipEvent event) {
            if (event.getItemStack() != null && !event.getItemStack().isEmpty()) {
                HoveredItemInspector.recordTooltipHover(event.getItemStack());
                if (KEY_QUICK_ASK != null && KEY_QUICK_CRAFT != null) {
                    String askKey = KEY_QUICK_ASK.getTranslatedKeyMessage().getString().toUpperCase();
                    String craftKey = KEY_QUICK_CRAFT.getTranslatedKeyMessage().getString().toUpperCase();
                    event.getToolTip().add(new TranslationTextComponent("jea.tooltip.ask", askKey)
                            .append(new StringTextComponent("  "))
                            .append(new TranslationTextComponent("jea.tooltip.craft", craftKey))
                            .withStyle(TextFormatting.DARK_AQUA));
                }
            }
        }

        @SubscribeEvent
        public static void onClientTick(TickEvent.ClientTickEvent event) {
            if (event.phase != TickEvent.Phase.END) return;
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || mc.screen != null) return;

            if (KEY_QUICK_ASK != null && KEY_QUICK_ASK.consumeClick()) {
                triggerQuickAsk(mc);
            } else if (KEY_OPEN_GUI != null && KEY_OPEN_GUI.consumeClick()) {
                triggerOpenMain(mc);
            } else if (KEY_TOGGLE_HUD != null && KEY_TOGGLE_HUD.consumeClick()) {
                triggerToggleHud(mc);
            } else if (KEY_QUICK_CRAFT != null && KEY_QUICK_CRAFT.consumeClick()) {
                triggerCraftTree(mc);
            }
        }

        @SubscribeEvent
        public static void onKeyInput(InputEvent.KeyInputEvent event) {
            if (event.getAction() != GLFW.GLFW_PRESS) return;
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || mc.screen != null) return;

            int key = event.getKey();
            int scan = event.getScanCode();
            if (KEY_QUICK_ASK != null && KEY_QUICK_ASK.matches(key, scan)) {
                triggerQuickAsk(mc);
            } else if (KEY_OPEN_GUI != null && KEY_OPEN_GUI.matches(key, scan)) {
                triggerOpenMain(mc);
            } else if (KEY_TOGGLE_HUD != null && KEY_TOGGLE_HUD.matches(key, scan)) {
                triggerToggleHud(mc);
            } else if (KEY_QUICK_CRAFT != null && KEY_QUICK_CRAFT.matches(key, scan)) {
                triggerCraftTree(mc);
            }
        }

        private static boolean debounce() {
            long now = System.currentTimeMillis();
            if (now - lastKeyActionMs < 180L) return false;
            lastKeyActionMs = now;
            return true;
        }

        private static void triggerQuickAsk(Minecraft mc) {
            if (!debounce()) return;
            TargetInspector.TargetInfo target = TargetInspector.inspectPlayerLook(mc.player, JeaClientConfig.INSPECT_REACH.get());
            mc.setScreen(new QuickAskScreen(target));
        }

        private static void triggerOpenMain(Minecraft mc) {
            if (!debounce()) return;
            mc.setScreen(new JeaMainScreen(0, "", null));
        }

        private static void triggerToggleHud(Minecraft mc) {
            if (!debounce()) return;
            boolean next = !JeaClientConfig.HUD_ENABLED.get();
            JeaClientConfig.HUD_ENABLED.set(next);
            JeaClientConfig.SPEC.save();
            mc.player.sendMessage(new StringTextComponent("[JEA] Sight HUD: " + (next ? "ON" : "OFF")), Util.NIL_UUID);
        }

        private static void triggerCraftTree(Minecraft mc) {
            if (!debounce()) return;
            TargetInspector.TargetInfo target = TargetInspector.inspectPlayerLook(mc.player, JeaClientConfig.INSPECT_REACH.get());
            String id = target != null ? target.registryId() : "";
            mc.setScreen(new JeaMainScreen(1, id, null));
        }

        @SubscribeEvent
        public static void onScreenInit(GuiScreenEvent.InitGuiEvent.Post event) {
            Screen screen = event.getGui();
            if (screen instanceof OptionsScreen) {
                event.addWidget(new ModernButton(screen.width - 108, 6, 100, 20,
                        new TranslationTextComponent("jea.button.settings"),
                        b -> Minecraft.getInstance().setScreen(new JeaMainScreen(3, "", screen)),
                        ModernButton.Style.PRIMARY));
            } else if (screen instanceof ContainerScreen) {
                int bx = Math.max(6, (screen.width - 56) / 2);
                event.addWidget(new ModernButton(bx, 4, 56, 16,
                        new TranslationTextComponent("jea.button.open_inventory"),
                        b -> Minecraft.getInstance().setScreen(new JeaMainScreen(0, "", screen)),
                        ModernButton.Style.PRIMARY));
            }
        }

        @SubscribeEvent
        public static void onScreenKeyPressed(GuiScreenEvent.KeyboardKeyPressedEvent.Pre event) {
            Screen screen = event.getGui();
            if (screen instanceof JeaMainScreen || screen instanceof QuickAskScreen) return;
            if (HoveredItemInspector.isTypingInTextField(screen)) return;

            int keyCode = event.getKeyCode();
            int scanCode = event.getScanCode();

            if (KEY_QUICK_ASK != null && KEY_QUICK_ASK.matches(keyCode, scanCode)) {
                ItemStack hovered = HoveredItemInspector.getHoveredItem(screen);
                if (!hovered.isEmpty()) {
                    TargetInspector.TargetInfo info = HoveredItemInspector.toTargetInfo(hovered);
                    Minecraft.getInstance().setScreen(new QuickAskScreen(info));
                    event.setCanceled(true);
                }
            } else if (KEY_QUICK_CRAFT != null && KEY_QUICK_CRAFT.matches(keyCode, scanCode)) {
                ItemStack hovered = HoveredItemInspector.getHoveredItem(screen);
                if (!hovered.isEmpty()) {
                    TargetInspector.TargetInfo info = HoveredItemInspector.toTargetInfo(hovered);
                    Minecraft.getInstance().setScreen(new JeaMainScreen(1, info != null ? info.registryId() : "", screen));
                    event.setCanceled(true);
                }
            }
        }

        @SubscribeEvent
        public static void onClientChat(ClientChatEvent event) {
            String msg = event.getMessage();
            if (Java8Compat.isBlank(msg)) return;
            String trimmed = msg.trim();
            String lower = trimmed.toLowerCase();
            String prompt = null;
            if (lower.startsWith("@jea ")) prompt = trimmed.substring(5).trim();
            else if (lower.startsWith("@bot ")) prompt = trimmed.substring(5).trim();
            if (prompt == null || Java8Compat.isBlank(prompt)) return;

            event.setCanceled(true);
            Minecraft mc = Minecraft.getInstance();
            TargetInspector.TargetInfo target = mc.player != null
                    ? TargetInspector.inspectPlayerLook(mc.player, JeaClientConfig.INSPECT_REACH.get())
                    : null;
            if (mc.player != null) {
                mc.player.sendMessage(new StringTextComponent("[You -> JEA] " + prompt), Util.NIL_UUID);
            }
            ClientSessionState.getInstance().submitPromptAsync(prompt, target, true);
        }
    }
}
