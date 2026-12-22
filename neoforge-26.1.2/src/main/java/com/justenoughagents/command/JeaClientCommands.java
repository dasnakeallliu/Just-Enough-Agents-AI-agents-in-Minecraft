package com.justenoughagents.command;

import com.justenoughagents.agent.TargetInspector;
import com.justenoughagents.client.gui.JeaMainScreen;
import com.justenoughagents.config.JeaApiKeyStore;
import com.justenoughagents.config.JeaClientConfig;
import com.justenoughagents.crafting.CraftingTreeResult;
import com.justenoughagents.llm.LlmProviderType;
import com.justenoughagents.mcp.LocalMcpServer;
import com.justenoughagents.network.ClientSessionState;
import com.justenoughagents.network.JeaNetwork;
import com.justenoughagents.safety.ActionExecutor;
import com.justenoughagents.safety.PendingActionManager;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.loading.FMLPaths;

import java.util.List;
import java.util.Optional;

/**
 * Client-side CLI (/jeac ...) so every JEA feature works via CLI even on vanilla/unmodded multiplayer servers.
 */
public final class JeaClientCommands {
    private JeaClientCommands() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("jeac")
                .then(Commands.literal("gui").executes(ctx -> {
                    Minecraft mc = Minecraft.getInstance();
                    mc.execute(() -> mc.setScreen(new JeaMainScreen()));
                    return 1;
                }))
                .then(Commands.literal("ask")
                        .then(Commands.argument("prompt", StringArgumentType.greedyString())
                                .executes(ctx -> {
                                    String prompt = StringArgumentType.getString(ctx, "prompt");
                                    ClientSessionState.getInstance().submitPromptAsync(prompt, null, true)
                                            .thenAccept(ans -> sendClientChat("[JEA] " + ans));
                                    sendClientChat("[JEA] Asking AI...");
                                    return 1;
                                })))
                .then(Commands.literal("look")
                        .executes(ctx -> handleClientLook("Explain what this block/entity is and how to use or craft it."))
                        .then(Commands.argument("prompt", StringArgumentType.greedyString())
                                .executes(ctx -> handleClientLook(StringArgumentType.getString(ctx, "prompt")))))
                .then(Commands.literal("craft")
                        .then(Commands.argument("item", StringArgumentType.word())
                                .executes(ctx -> handleClientCraft(StringArgumentType.getString(ctx, "item"), 1))
                                .then(Commands.argument("count", IntegerArgumentType.integer(1, 100000))
                                        .executes(ctx -> handleClientCraft(
                                                StringArgumentType.getString(ctx, "item"),
                                                IntegerArgumentType.getInteger(ctx, "count"))))))
                .then(Commands.literal("script")
                        .then(Commands.literal("mcfunction")
                                .then(Commands.argument("prompt", StringArgumentType.greedyString())
                                        .executes(ctx -> {
                                            String p = "Write a Minecraft 1.20.1 .mcfunction script and call propose_mcfunction: "
                                                    + StringArgumentType.getString(ctx, "prompt");
                                            ClientSessionState.getInstance().submitPromptAsync(p, null, true)
                                                    .thenAccept(ans -> sendClientChat("[JEA] " + ans));
                                            return 1;
                                        })))
                        .then(Commands.literal("lua")
                                .then(Commands.argument("prompt", StringArgumentType.greedyString())
                                        .executes(ctx -> {
                                            String p = "Write a ComputerCraft (CC: Tweaked) Lua script and call propose_cc_lua: "
                                                    + StringArgumentType.getString(ctx, "prompt");
                                            ClientSessionState.getInstance().submitPromptAsync(p, null, true)
                                                    .thenAccept(ans -> sendClientChat("[JEA] " + ans));
                                            return 1;
                                        }))))
                .then(Commands.literal("pending")
                        .executes(ctx -> {
                            List<PendingActionManager.PendingAction> list = PendingActionManager.getInstance().listAll();
                            if (list.isEmpty()) {
                                sendClientChat("[JEA] No pending actions.");
                            } else {
                                for (PendingActionManager.PendingAction a : list) {
                                    sendClientChat("[JEA] " + a.id() + " [" + a.safetyReport().riskLevel().getLabel()
                                            + "] " + a.type().getDisplayName() + ": " + a.title() + " -> /jeac approve " + a.id());
                                }
                            }
                            return 1;
                        }))
                .then(Commands.literal("approve")
                        .then(Commands.argument("id", StringArgumentType.word())
                                .executes(ctx -> handleClientApprove(StringArgumentType.getString(ctx, "id")))))
                .then(Commands.literal("reject")
                        .then(Commands.argument("id", StringArgumentType.word())
                                .executes(ctx -> {
                                    String id = StringArgumentType.getString(ctx, "id");
                                    boolean ok = PendingActionManager.getInstance().reject(id);
                                    sendClientChat(ok ? "[JEA] Rejected " + id : "[JEA] Action not found: " + id);
                                    return ok ? 1 : 0;
                                })))
                .then(Commands.literal("provider")
                        .executes(ctx -> {
                            LlmProviderType type = JeaClientConfig.ACTIVE_PROVIDER.get();
                            sendClientChat("[JEA] Provider: " + type.getDisplayName() + " | Model: " + JeaClientConfig.resolveModel(type));
                            return 1;
                        })
                        .then(Commands.argument("preset", StringArgumentType.word())
                                .executes(ctx -> handleClientProvider(StringArgumentType.getString(ctx, "preset"), ""))
                                .then(Commands.argument("model", StringArgumentType.greedyString())
                                        .executes(ctx -> handleClientProvider(
                                                StringArgumentType.getString(ctx, "preset"),
                                                StringArgumentType.getString(ctx, "model"))))))
                .then(Commands.literal("mcp")
                        .then(Commands.literal("start").executes(ctx -> {
                            String res = ClientSessionState.getInstance().startLocalMcpServer();
                            JeaClientConfig.MCP_AUTO_START.set(LocalMcpServer.getInstance().isRunning());
                            JeaClientConfig.saveToDisk();
                            sendClientChat("[JEA MCP] " + res);
                            return 1;
                        }))
                        .then(Commands.literal("stop").executes(ctx -> {
                            String res = LocalMcpServer.getInstance().stop();
                            JeaClientConfig.MCP_AUTO_START.set(false);
                            JeaClientConfig.saveToDisk();
                            sendClientChat("[JEA MCP] " + res);
                            return 1;
                        }))
                        .then(Commands.literal("status").executes(ctx -> {
                            sendClientChat("[JEA MCP] " + LocalMcpServer.getInstance().getStatusSummary(JeaClientConfig.MCP_PORT.get()));
                            return 1;
                        }))
                        .then(Commands.literal("config").executes(ctx -> {
                            String snippet = LocalMcpServer.getInstance().buildClientConfigSnippet(
                                    JeaClientConfig.MCP_PORT.get(), JeaApiKeyStore.getMcpServerAuthToken());
                            Minecraft.getInstance().execute(() -> Minecraft.getInstance().keyboardHandler.setClipboard(snippet));
                            sendClientChat("[JEA MCP] Copied config JSON to clipboard:\n" + snippet);
                            return 1;
                        }))
                        .then(Commands.literal("prompt").executes(ctx -> {
                            String starter = LocalMcpServer.getInstance().buildStarterPromptText();
                            Minecraft.getInstance().execute(() -> Minecraft.getInstance().keyboardHandler.setClipboard(starter));
                            sendClientChat("[JEA MCP] Copied MCP Companion starting prompt to clipboard! Paste it into GrokBot.");
                            return 1;
                        })))
        );
    }

    private static int handleClientLook(String prompt) {
        Minecraft mc = Minecraft.getInstance();
        TargetInspector.TargetInfo info = TargetInspector.inspectPlayerLook(mc.player, JeaClientConfig.INSPECT_REACH.get());
        if (info == null) {
            sendClientChat("[JEA] Not looking at any block or entity within reach.");
            return 0;
        }
        sendClientChat("[JEA Look] " + info.displayName() + " (" + info.registryId() + ") — asking AI...");
        ClientSessionState.getInstance().submitPromptAsync(prompt, info, true)
                .thenAccept(ans -> sendClientChat("[JEA] " + ans));
        return 1;
    }

    private static int handleClientCraft(String itemId, int count) {
        CraftingTreeResult result = ClientSessionState.getInstance().computeClientCraftingTree(itemId, count, true);
        if (result == null) {
            sendClientChat("[JEA] Cannot compute crafting tree outside a world.");
            return 0;
        }
        sendClientChat(result.toAsciiSummary());
        return 1;
    }

    private static int handleClientApprove(String id) {
        Optional<PendingActionManager.PendingAction> opt = PendingActionManager.getInstance().consume(id);
        if (opt.isEmpty()) {
            sendClientChat("[JEA] Action not found or expired: " + id);
            return 0;
        }
        PendingActionManager.PendingAction action = opt.get();
        Minecraft mc = Minecraft.getInstance();
        if (mc.hasSingleplayerServer() || mc.getConnection() != null) {
            // Forward to server bridge when available, AND fallback to local sandbox if needed
            try {
                JeaNetwork.sendToServer(new JeaNetwork.ApproveActionPacket(
                        action.id(), action.type().name(), action.title(), action.targetPathOrComputerId(), action.content()
                ));
                sendClientChat("[JEA] Sent approval for " + action.id() + " to server.");
                return 1;
            } catch (Exception ignored) {
            }
        }
        String localRes = ActionExecutor.exportToClientSandbox(action);
        sendClientChat("[JEA] " + localRes);
        return 1;
    }

    private static int handleClientProvider(String preset, String model) {
        LlmProviderType type = LlmProviderType.fromName(preset);
        JeaClientConfig.ACTIVE_PROVIDER.set(type);
        JeaClientConfig.MODEL_OVERRIDE.set(model == null ? "" : model.trim());
        JeaClientConfig.saveToDisk();
        sendClientChat("[JEA] Switched provider to " + type.getDisplayName() + " (model: " + JeaClientConfig.resolveModel(type) + ")");
        return 1;
    }

    private static void sendClientChat(String text) {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            if (mc.player != null) {
                for (String line : text.split("\\r?\\n")) {
                    mc.player.sendSystemMessage(Component.literal(line));
                }
            }
        });
    }
}
