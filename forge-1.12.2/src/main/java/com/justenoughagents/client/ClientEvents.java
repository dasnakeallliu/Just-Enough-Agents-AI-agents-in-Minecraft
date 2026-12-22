package com.justenoughagents.client;

import com.justenoughagents.JustEnoughAgents;
import com.justenoughagents.agent.TargetInspector;
import com.justenoughagents.client.compat.HoveredItemInspector;
import com.justenoughagents.client.gui.FlatButton;
import com.justenoughagents.client.gui.JeaMainScreen;
import com.justenoughagents.client.gui.QuickAskScreen;
import com.justenoughagents.client.hud.SightAndCornerHudOverlay;
import com.justenoughagents.config.JeaConfig;
import com.justenoughagents.crafting.CraftingTreeResult;
import com.justenoughagents.mcp.LocalMcpServer;
import com.justenoughagents.network.ClientSessionState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiOptions;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.resources.I18n;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.item.ItemStack;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.util.text.TextFormatting;
import net.minecraftforge.client.event.ClientChatEvent;
import net.minecraftforge.client.event.GuiScreenEvent;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.player.ItemTooltipEvent;
import net.minecraftforge.fml.client.registry.ClientRegistry;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.InputEvent;
import net.minecraftforge.fml.common.network.FMLNetworkEvent;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import org.lwjgl.input.Keyboard;

/**
 * Client-only event bindings for Minecraft 1.12.2 Forge (Java 8).
 */
@SideOnly(Side.CLIENT)
public final class ClientEvents {
    private static final int BTN_JEA_OPTIONS = 77401;
    private static final int BTN_JEA_INV = 77402;

    public static final KeyBinding KEY_OPEN_GUI = new KeyBinding("key.justenoughagents.open_gui", Keyboard.KEY_J, "key.categories.justenoughagents");
    public static final KeyBinding KEY_QUICK_ASK = new KeyBinding("key.justenoughagents.quick_ask", Keyboard.KEY_K, "key.categories.justenoughagents");
    public static final KeyBinding KEY_QUICK_CRAFT = new KeyBinding("key.justenoughagents.quick_craft", Keyboard.KEY_C, "key.categories.justenoughagents");
    public static final KeyBinding KEY_TOGGLE_HUD = new KeyBinding("key.justenoughagents.toggle_hud", Keyboard.KEY_H, "key.categories.justenoughagents");

    private ClientEvents() {
    }

    public static void registerClientHandlers() {
        ClientRegistry.registerKeyBinding(KEY_OPEN_GUI);
        ClientRegistry.registerKeyBinding(KEY_QUICK_ASK);
        ClientRegistry.registerKeyBinding(KEY_QUICK_CRAFT);
        ClientRegistry.registerKeyBinding(KEY_TOGGLE_HUD);
        MinecraftForge.EVENT_BUS.register(new ClientEvents());
    }

    public static void autoStartMcpIfEnabled() {
        if (!JeaConfig.mcpAutoStart || !JeaConfig.allowLocalMcpServer) {
            return;
        }
        if (LocalMcpServer.getInstance().isRunning()) {
            return;
        }
        try {
            String result = ClientSessionState.getInstance().startLocalMcpServer();
            JustEnoughAgents.LOGGER.info("JEA Local MCP auto-start: {}", result);
        } catch (Throwable t) {
            JustEnoughAgents.LOGGER.warn("JEA Local MCP auto-start failed: {}", t.getMessage());
        }
    }

    @SubscribeEvent
    public void onClientConnect(FMLNetworkEvent.ClientConnectedToServerEvent event) {
        if (JeaConfig.mcpAutoStart && !LocalMcpServer.getInstance().isRunning()) {
            Minecraft.getMinecraft().addScheduledTask(() -> autoStartMcpIfEnabled());
        }
    }

    @SubscribeEvent
    public void onClientDisconnect(FMLNetworkEvent.ClientDisconnectionFromServerEvent event) {
        JeaConfig.saveClient();
    }

    @SubscribeEvent
    public void onRenderHud(RenderGameOverlayEvent.Post event) {
        if (event.getType() == RenderGameOverlayEvent.ElementType.ALL) {
            SightAndCornerHudOverlay.render(Minecraft.getMinecraft(), event.getResolution());
        }
    }

    @SubscribeEvent
    public void onInitGui(GuiScreenEvent.InitGuiEvent.Post event) {
        GuiScreen screen = event.getGui();
        if (screen instanceof GuiOptions) {
            event.getButtonList().add(new FlatButton(BTN_JEA_OPTIONS, screen.width - 96, 6, 88, 20,
                    I18n.format("jea.button.settings"), FlatButton.Style.ACCENT));
        } else if (JeaConfig.showInventoryJeaButton && (screen instanceof GuiContainer || screen.getClass().getName().startsWith("mezz.jei."))) {
            event.getButtonList().add(new FlatButton(BTN_JEA_INV, (screen.width - 54) / 2, 4, 54, 16,
                    I18n.format("jea.button.open_inventory"), FlatButton.Style.ACCENT));
        }
    }

    @SubscribeEvent
    public void onActionPerformed(GuiScreenEvent.ActionPerformedEvent.Post event) {
        if (event.getButton().id == BTN_JEA_OPTIONS) {
            Minecraft.getMinecraft().displayGuiScreen(new JeaMainScreen(3, "", event.getGui()));
        } else if (event.getButton().id == BTN_JEA_INV) {
            Minecraft.getMinecraft().displayGuiScreen(new JeaMainScreen(0, "", event.getGui()));
        }
    }

    @SubscribeEvent
    public void onItemTooltip(ItemTooltipEvent event) {
        if (!JeaConfig.showItemTooltipHints || event.getItemStack().isEmpty()) return;
        String k = Keyboard.getKeyName(KEY_QUICK_ASK.getKeyCode());
        String c = Keyboard.getKeyName(KEY_QUICK_CRAFT.getKeyCode());
        event.getToolTip().add(TextFormatting.AQUA + I18n.format("jea.tooltip.ask", k)
                + TextFormatting.DARK_GRAY + "  ·  "
                + TextFormatting.BLUE + I18n.format("jea.tooltip.craft", c));
    }

    @SubscribeEvent
    public void onGuiKey(GuiScreenEvent.KeyboardInputEvent.Pre event) {
        if (!Keyboard.getEventKeyState()) return;
        GuiScreen screen = event.getGui();
        if (screen instanceof JeaMainScreen || screen instanceof QuickAskScreen) return;
        int code = Keyboard.getEventKey();
        boolean isAsk = code == KEY_QUICK_ASK.getKeyCode();
        boolean isCraft = code == KEY_QUICK_CRAFT.getKeyCode();
        if (!isAsk && !isCraft) return;

        ItemStack hovered = HoveredItemInspector.getHoveredItemStack(screen);
        if (hovered.isEmpty()) return;
        TargetInspector.TargetInfo target = TargetInspector.fromItemStack(hovered);
        if (target == null) return;

        event.setCanceled(true);
        Minecraft mc = Minecraft.getMinecraft();
        if (isAsk) {
            mc.displayGuiScreen(new QuickAskScreen(target, screen, true));
        } else {
            CraftingTreeResult res = ClientSessionState.getInstance().computeClientCraftingTree(target.registryId(), 1, true);
            if (res != null) ClientSessionState.getInstance().pushHudMessage("Craft: " + target.displayName(), res.toAsciiSummary());
            mc.displayGuiScreen(new JeaMainScreen(1, target.registryId(), screen));
        }
    }

    @SubscribeEvent
    public void onWorldKey(InputEvent.KeyInputEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.player == null || mc.currentScreen != null) return;
        if (KEY_OPEN_GUI.isPressed()) {
            mc.displayGuiScreen(new JeaMainScreen());
        } else if (KEY_QUICK_ASK.isPressed()) {
            TargetInspector.TargetInfo t = TargetInspector.inspectPlayerLook(mc.player, JeaConfig.inspectReach, true);
            mc.displayGuiScreen(new QuickAskScreen(t, null, false));
        } else if (KEY_QUICK_CRAFT.isPressed()) {
            TargetInspector.TargetInfo t = TargetInspector.inspectPlayerLook(mc.player, JeaConfig.inspectReach, false);
            if (t != null && !t.isEntity()) {
                CraftingTreeResult res = ClientSessionState.getInstance().computeClientCraftingTree(t.registryId(), 1, true);
                if (res != null) ClientSessionState.getInstance().pushHudMessage("Craft: " + t.displayName(), res.toAsciiSummary());
                mc.displayGuiScreen(new JeaMainScreen(1, t.registryId(), null));
            } else {
                mc.displayGuiScreen(new JeaMainScreen(1, "", null));
            }
        } else if (KEY_TOGGLE_HUD.isPressed()) {
            JeaConfig.hudEnabled = !JeaConfig.hudEnabled;
            JeaConfig.saveClient();
        }
    }

    @SubscribeEvent
    public void onClientChat(ClientChatEvent event) {
        String raw = event.getMessage();
        if (raw == null) return;
        String trimmed = raw.trim();
        String lower = trimmed.toLowerCase();
        if (!lower.startsWith("@bot ") && !lower.startsWith("@jea ")) return;
        if (!LocalMcpServer.getInstance().isRunning()) return;
        String msg = trimmed.substring(5).trim();
        if (msg.isEmpty()) return;

        event.setCanceled(true);
        LocalMcpServer.getInstance().enqueuePlayerMessage(msg);
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.player != null) {
            mc.player.sendMessage(new TextComponentString(TextFormatting.AQUA + "[JEA -> MCP] " + msg));
        }
    }
}
