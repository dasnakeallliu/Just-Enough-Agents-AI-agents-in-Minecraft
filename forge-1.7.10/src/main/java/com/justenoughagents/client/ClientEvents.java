package com.justenoughagents.client;

import com.justenoughagents.agent.TargetInspector;
import com.justenoughagents.client.compat.HoveredItemInspector;
import com.justenoughagents.client.gui.FlatButton;
import com.justenoughagents.client.gui.JeaMainScreen;
import com.justenoughagents.client.gui.QuickAskScreen;
import com.justenoughagents.client.hud.SightAndCornerHudOverlay;
import com.justenoughagents.compat.GregTech5MetaItemSupport;
import com.justenoughagents.config.JeaConfig;
import com.justenoughagents.crafting.CraftingTreeResult;
import com.justenoughagents.mcp.LocalMcpServer;
import com.justenoughagents.network.ClientSessionState;
import com.justenoughagents.network.JeaNetwork;
import cpw.mods.fml.client.registry.ClientRegistry;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.InputEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiOptions;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.resources.I18n;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.EnumChatFormatting;
import net.minecraftforge.client.ClientCommandHandler;
import net.minecraftforge.client.event.GuiScreenEvent;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.player.ItemTooltipEvent;
import org.lwjgl.input.Keyboard;

import java.util.Arrays;
import java.util.List;

/**
 * Client-only event bindings for Minecraft 1.7.10 Forge (registered on BOTH MinecraftForge.EVENT_BUS and FML bus).
 */
@SideOnly(Side.CLIENT)
public final class ClientEvents {
    private static final int BTN_JEA_OPTIONS = 77401;
    private static final int BTN_JEA_INV = 77402;
    private static volatile boolean initialMcpAutoStartAttempted = false;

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
        ClientEvents handler = new ClientEvents();
        MinecraftForge.EVENT_BUS.register(handler);
        FMLCommonHandler.instance().bus().register(handler);
        ClientCommandHandler.instance.registerCommand(new JeaClientCommand());
    }

    public static void ensureMcpAutoStarted() {
        if (!JeaConfig.mcpAutoStart || LocalMcpServer.getInstance().isRunning()) {
            return;
        }
        try {
            ClientSessionState.getInstance().startLocalMcpServer();
        } catch (Throwable t) {
            com.justenoughagents.JustEnoughAgents.LOGGER.warn("Failed to auto-start Local MCP server", t);
        }
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (!initialMcpAutoStartAttempted) {
            initialMcpAutoStartAttempted = true;
            ensureMcpAutoStarted();
        }
    }

    @SubscribeEvent
    public void onClientConnect(FMLNetworkEvent.ClientConnectedToServerEvent event) {
        if (JeaConfig.mcpAutoStart && !LocalMcpServer.getInstance().isRunning()) {
            JeaNetwork.runOnClientThread(new Runnable() {
                @Override
                public void run() {
                    ensureMcpAutoStarted();
                }
            });
        }
    }

    @SubscribeEvent
    public void onClientDisconnect(FMLNetworkEvent.ClientDisconnectionFromServerEvent event) {
        JeaConfig.saveClient();
    }

    @SubscribeEvent
    public void onRenderHud(RenderGameOverlayEvent.Post event) {
        if (event.type == RenderGameOverlayEvent.ElementType.ALL) {
            SightAndCornerHudOverlay.render(Minecraft.getMinecraft(), event.resolution);
        }
    }

    @SubscribeEvent
    @SuppressWarnings("unchecked")
    public void onInitGui(GuiScreenEvent.InitGuiEvent.Post event) {
        GuiScreen screen = event.gui;
        if (screen instanceof GuiOptions) {
            event.buttonList.add(new FlatButton(BTN_JEA_OPTIONS, screen.width - 96, 6, 88, 20,
                    I18n.format("jea.button.settings"), FlatButton.Style.ACCENT));
        } else if (JeaConfig.showInventoryJeaButton && screen instanceof GuiContainer) {
            event.buttonList.add(new FlatButton(BTN_JEA_INV, (screen.width - 54) / 2, 26, 54, 16,
                    I18n.format("jea.button.open_inventory"), FlatButton.Style.ACCENT));
        }
    }

    @SubscribeEvent
    public void onActionPerformed(GuiScreenEvent.ActionPerformedEvent.Post event) {
        if (event.button == null) return;
        if (event.button.id == BTN_JEA_OPTIONS) {
            Minecraft.getMinecraft().displayGuiScreen(new JeaMainScreen(3, "", event.gui));
        } else if (event.button.id == BTN_JEA_INV) {
            Minecraft.getMinecraft().displayGuiScreen(new JeaMainScreen(0, "", event.gui));
        }
    }

    @SubscribeEvent
    public void onItemTooltip(ItemTooltipEvent event) {
        if (!JeaConfig.showItemTooltipHints || GregTech5MetaItemSupport.isEmpty(event.itemStack)) return;
        String k = Keyboard.getKeyName(KEY_QUICK_ASK.getKeyCode());
        String c = Keyboard.getKeyName(KEY_QUICK_CRAFT.getKeyCode());
        event.toolTip.add(EnumChatFormatting.AQUA + I18n.format("jea.tooltip.ask", k)
                + EnumChatFormatting.DARK_GRAY + "  ·  "
                + EnumChatFormatting.BLUE + I18n.format("jea.tooltip.craft", c));
    }

    @SubscribeEvent
    public void onWorldKey(InputEvent.KeyInputEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer == null) return;
        if (mc.currentScreen == null) {
            if (KEY_OPEN_GUI.isPressed()) {
                mc.displayGuiScreen(new JeaMainScreen());
            } else if (KEY_QUICK_ASK.isPressed()) {
                TargetInspector.TargetInfo t = TargetInspector.inspectPlayerLook(mc.thePlayer, JeaConfig.inspectReach, true);
                mc.displayGuiScreen(new QuickAskScreen(t, null, false));
            } else if (KEY_QUICK_CRAFT.isPressed()) {
                TargetInspector.TargetInfo t = TargetInspector.inspectPlayerLook(mc.thePlayer, JeaConfig.inspectReach, false);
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
    }

    @SubscribeEvent
    public void onGuiDrawCheckHotkey(GuiScreenEvent.DrawScreenEvent.Post event) {
        // In 1.7.10, GuiScreenEvent.KeyboardInputEvent did not exist yet; poll hovered NEI/inventory shortcut cleanly
        if (event.gui instanceof JeaMainScreen || event.gui instanceof QuickAskScreen) return;
        if (!(event.gui instanceof GuiContainer)) return;
        if (!Keyboard.isCreated()) return;
        boolean askDown = Keyboard.isKeyDown(KEY_QUICK_ASK.getKeyCode()) && Keyboard.isKeyDown(Keyboard.KEY_LCONTROL);
        boolean craftDown = Keyboard.isKeyDown(KEY_QUICK_CRAFT.getKeyCode()) && Keyboard.isKeyDown(Keyboard.KEY_LCONTROL);
        if (!askDown && !craftDown) return;

        ItemStack hovered = HoveredItemInspector.getHoveredItemStack(event.gui);
        if (GregTech5MetaItemSupport.isEmpty(hovered)) return;
        TargetInspector.TargetInfo target = TargetInspector.fromItemStack(hovered);
        if (target == null) return;

        Minecraft mc = Minecraft.getMinecraft();
        if (askDown) {
            mc.displayGuiScreen(new QuickAskScreen(target, event.gui, true));
        } else {
            CraftingTreeResult res = ClientSessionState.getInstance().computeClientCraftingTree(target.registryId(), 1, true);
            if (res != null) ClientSessionState.getInstance().pushHudMessage("Craft: " + target.displayName(), res.toAsciiSummary());
            mc.displayGuiScreen(new JeaMainScreen(1, target.registryId(), event.gui));
        }
    }

    /**
     * Client-side /jea and /bot command for 1.7.10 (replaces ClientChatEvent @bot/@jea).
     */
    public static final class JeaClientCommand extends CommandBase {
        @Override public String getCommandName() { return "jea"; }
        @Override public List getCommandAliases() { return Arrays.asList("bot"); }
        @Override public String getCommandUsage(ICommandSender sender) { return "/jea <message> (or /bot <message> for MCP bridge)"; }
        @Override public int getRequiredPermissionLevel() { return 0; }
        @Override public boolean canCommandSenderUseCommand(ICommandSender sender) { return true; }

        @Override
        public void processCommand(ICommandSender sender, String[] args) {
            if (args == null || args.length == 0) {
                JeaNetwork.runOnClientThread(new Runnable() {
                    @Override public void run() { Minecraft.getMinecraft().displayGuiScreen(new JeaMainScreen()); }
                });
                return;
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < args.length; i++) {
                if (i > 0) sb.append(' ');
                sb.append(args[i]);
            }
            String msg = sb.toString().trim();
            if (LocalMcpServer.getInstance().isRunning()) {
                LocalMcpServer.getInstance().enqueuePlayerMessage(msg);
                sender.addChatMessage(new ChatComponentText(EnumChatFormatting.AQUA + "[JEA -> MCP] " + msg));
            } else {
                TargetInspector.TargetInfo t = TargetInspector.inspectPlayerLook(Minecraft.getMinecraft().thePlayer, JeaConfig.inspectReach, true);
                ClientSessionState.getInstance().submitPromptAsync(msg, t, true);
            }
        }
    }
}
