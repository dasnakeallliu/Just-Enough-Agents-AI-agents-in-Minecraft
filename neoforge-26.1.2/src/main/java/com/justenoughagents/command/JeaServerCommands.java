package com.justenoughagents.command;

import com.justenoughagents.agent.AgentOrchestrator;
import com.justenoughagents.agent.AgentTool;
import com.justenoughagents.agent.JeaToolRegistry;
import com.justenoughagents.agent.TargetInspector;
import com.justenoughagents.config.JeaServerConfig;
import com.justenoughagents.crafting.CraftingTreeResult;
import com.justenoughagents.crafting.CraftingTreeSolver;
import com.justenoughagents.crafting.MinecraftRecipeSource;
import com.justenoughagents.llm.LlmModels;
import com.justenoughagents.llm.LlmProviderType;
import com.justenoughagents.safety.ActionExecutor;
import com.justenoughagents.safety.PendingActionManager;
import com.justenoughagents.storage.StorageAggregator;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Full server-side CLI (/jea ...) working on dedicated servers, integrated singleplayer servers, and server console.
 */
public final class JeaServerCommands {
    private JeaServerCommands() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("jea")
                .then(Commands.literal("ask")
                        .then(Commands.argument("prompt", StringArgumentType.greedyString())
                                .executes(ctx -> handleAsk(ctx.getSource(), StringArgumentType.getString(ctx, "prompt"), false))))
                .then(Commands.literal("look")
                        .executes(ctx -> handleLook(ctx.getSource(), "Explain what this block/entity is, what mod it comes from, and how to use it."))
                        .then(Commands.argument("prompt", StringArgumentType.greedyString())
                                .executes(ctx -> handleLook(ctx.getSource(), StringArgumentType.getString(ctx, "prompt")))))
                .then(Commands.literal("craft")
                        .then(Commands.argument("item", StringArgumentType.word())
                                .executes(ctx -> handleCraft(ctx.getSource(), StringArgumentType.getString(ctx, "item"), 1))
                                .then(Commands.argument("count", IntegerArgumentType.integer(1, 100000))
                                        .executes(ctx -> handleCraft(ctx.getSource(),
                                                StringArgumentType.getString(ctx, "item"),
                                                IntegerArgumentType.getInteger(ctx, "count"))))))
                .then(Commands.literal("storage")
                        .executes(ctx -> handleStorage(ctx.getSource(), ""))
                        .then(Commands.argument("filter", StringArgumentType.word())
                                .executes(ctx -> handleStorage(ctx.getSource(), StringArgumentType.getString(ctx, "filter")))))
                .then(Commands.literal("script")
                        .then(Commands.literal("mcfunction")
                                .then(Commands.argument("prompt", StringArgumentType.greedyString())
                                        .executes(ctx -> handleAsk(ctx.getSource(),
                                                "Write a Minecraft 1.20.1 .mcfunction script and call propose_mcfunction: " + StringArgumentType.getString(ctx, "prompt"), false))))
                        .then(Commands.literal("lua")
                                .then(Commands.argument("prompt", StringArgumentType.greedyString())
                                        .executes(ctx -> handleAsk(ctx.getSource(),
                                                "Write a ComputerCraft (CC: Tweaked) Lua script and call propose_cc_lua: " + StringArgumentType.getString(ctx, "prompt"), false)))))
                .then(Commands.literal("pending")
                        .executes(ctx -> handlePending(ctx.getSource())))
                .then(Commands.literal("approve")
                        .then(Commands.argument("id", StringArgumentType.word())
                                .executes(ctx -> handleApprove(ctx.getSource(), StringArgumentType.getString(ctx, "id")))))
                .then(Commands.literal("reject")
                        .then(Commands.argument("id", StringArgumentType.word())
                                .executes(ctx -> handleReject(ctx.getSource(), StringArgumentType.getString(ctx, "id")))))
                .then(Commands.literal("provider")
                        .executes(ctx -> {
                            LlmProviderType active = JeaServerConfig.SERVER_PROVIDER.get();
                            boolean hasKey = !JeaServerConfig.resolveServerApiKey(active).isBlank();
                            ctx.getSource().sendSuccess(() -> Component.literal(
                                    "[JEA Server] Active provider: " + active.getDisplayName()
                                            + " | Model: " + JeaServerConfig.resolveServerModel(active)
                                            + " | Key configured: " + (hasKey ? "yes" : "no")
                                            + " (file: " + com.justenoughagents.config.JeaApiKeyStore.SERVER_FILE_NAME + ")"
                            ), false);
                            return 1;
                        })
                        .then(Commands.argument("preset", StringArgumentType.word())
                                .requires(s -> s.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                                .executes(ctx -> handleProvider(ctx.getSource(), StringArgumentType.getString(ctx, "preset"), ""))
                                .then(Commands.argument("model", StringArgumentType.greedyString())
                                        .executes(ctx -> handleProvider(ctx.getSource(),
                                                StringArgumentType.getString(ctx, "preset"),
                                                StringArgumentType.getString(ctx, "model"))))))
        );
    }

    private static int handleAsk(CommandSourceStack source, String prompt, boolean includeLookTarget) {
        if (!JeaServerConfig.ENABLE_SERVER_AGENT.get()) {
            source.sendFailure(Component.literal("[JEA] Server-side AI agent is disabled in server config."));
            return 0;
        }
        MinecraftServer server = source.getServer();
        ServerPlayer player = source.getPlayer();
        TargetInspector.TargetInfo target = (includeLookTarget && player != null)
                ? TargetInspector.inspectPlayerLook(player, 20.0)
                : null;

        LlmProviderType type = JeaServerConfig.SERVER_PROVIDER.get();
        LlmModels.LlmConfig config = new LlmModels.LlmConfig(
                type,
                JeaServerConfig.resolveServerBaseUrl(type),
                JeaServerConfig.resolveServerApiKey(type),
                JeaServerConfig.resolveServerModel(type),
                0.3, 2048, 60
        );

        String fullPrompt = target != null
                ? "[Look Target] " + target.toShortSummary() + "\n" + prompt
                : prompt;

        source.sendSuccess(() -> Component.literal("[JEA] Asking " + type.getDisplayName() + " (" + config.model() + ")..."), false);

        List<AgentTool> tools = JeaToolRegistry.buildDefaultTools(
                () -> target != null ? target : (player != null ? TargetInspector.inspectPlayerLook(player, 20.0) : null),
                server::getRecipeManager,
                server::registryAccess,
                () -> player,
                () -> server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT),
                JeaServerConfig.STORAGE_SCAN_RADIUS.get(),
                JeaServerConfig.MAX_COMMANDS_PER_BATCH.get()
        );

        AgentOrchestrator.runAgentAsync(
                config,
                List.of(LlmModels.ChatMessage.user(fullPrompt)),
                tools,
                JeaServerConfig.MAX_AGENT_STEPS.get(),
                null,
                null
        ).thenAccept(answer -> server.execute(() -> {
            for (String line : answer.split("\\r?\\n")) {
                source.sendSuccess(() -> Component.literal(line), false);
            }
        }));
        return 1;
    }

    private static int handleLook(CommandSourceStack source, String prompt) {
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("[JEA] /jea look requires a player entity."));
            return 0;
        }
        TargetInspector.TargetInfo info = TargetInspector.inspectPlayerLook(player, 20.0);
        if (info == null) {
            source.sendFailure(Component.literal("[JEA] You are not looking at any block or entity within 20 blocks."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("[JEA Look] " + info.displayName() + " (" + info.registryId() + ")"), false);
        return handleAsk(source, prompt, true);
    }

    private static int handleCraft(CommandSourceStack source, String itemId, int count) {
        MinecraftServer server = source.getServer();
        ServerPlayer player = source.getPlayer();
        String normalized = itemId.contains(":") ? itemId : "minecraft:" + itemId;

        MinecraftRecipeSource recipeSource = MinecraftRecipeSource.getCached(server.getRecipeManager(), server.registryAccess());
        CraftingTreeSolver solver = new CraftingTreeSolver(recipeSource);
        StorageAggregator.StorageSnapshot snap = player != null
                ? StorageAggregator.collect(player, JeaServerConfig.STORAGE_SCAN_RADIUS.get())
                : StorageAggregator.StorageSnapshot.empty();

        CraftingTreeResult result = solver.solve(normalized, count, snap.totals(), snap.byItemAndSource());
        for (String line : result.toAsciiSummary().split("\\r?\\n")) {
            source.sendSuccess(() -> Component.literal(line), false);
        }
        return 1;
    }

    private static int handleStorage(CommandSourceStack source, String filter) {
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("[JEA] /jea storage requires a player entity."));
            return 0;
        }
        StorageAggregator.StorageSnapshot snap = StorageAggregator.collect(player, JeaServerConfig.STORAGE_SCAN_RADIUS.get());
        source.sendSuccess(() -> Component.literal("[JEA Storage] Active sources: "
                + (snap.activeSources().isEmpty() ? "None" : String.join(", ", snap.activeSources()))), false);

        String f = filter == null ? "" : filter.toLowerCase();
        int shown = 0;
        for (Map.Entry<String, Long> e : snap.totals().entrySet()) {
            if (!f.isEmpty() && !e.getKey().toLowerCase().contains(f)) continue;
            source.sendSuccess(() -> Component.literal(" - " + e.getKey() + ": " + e.getValue()), false);
            if (++shown >= 25) {
                source.sendSuccess(() -> Component.literal("... (use /jea storage <filter> to narrow results)"), false);
                break;
            }
        }
        return 1;
    }

    private static int handlePending(CommandSourceStack source) {
        List<PendingActionManager.PendingAction> list = PendingActionManager.getInstance().listAll();
        if (list.isEmpty()) {
            source.sendSuccess(() -> Component.literal("[JEA] No pending script/command actions."), false);
            return 1;
        }
        source.sendSuccess(() -> Component.literal("[JEA] Pending Actions (" + list.size() + "):"), false);
        for (PendingActionManager.PendingAction a : list) {
            source.sendSuccess(() -> Component.literal(
                    " - " + a.id() + " [" + a.safetyReport().riskLevel().getLabel() + "] "
                            + a.type().getDisplayName() + ": " + a.title() + " -> /jea approve " + a.id()
            ), false);
        }
        return 1;
    }

    private static int handleApprove(CommandSourceStack source, String id) {
        Optional<PendingActionManager.PendingAction> opt = PendingActionManager.getInstance().consume(id);
        if (opt.isEmpty()) {
            source.sendFailure(Component.literal("[JEA] Pending action not found or expired: " + id));
            return 0;
        }
        String result = ActionExecutor.executeOnServer(opt.get(), source.getServer(), source);
        source.sendSuccess(() -> Component.literal("[JEA] " + result), false);
        return 1;
    }

    private static int handleReject(CommandSourceStack source, String id) {
        boolean removed = PendingActionManager.getInstance().reject(id);
        if (removed) {
            source.sendSuccess(() -> Component.literal("[JEA] Rejected and discarded pending action: " + id), false);
            return 1;
        }
        source.sendFailure(Component.literal("[JEA] Pending action not found: " + id));
        return 0;
    }

    private static int handleProvider(CommandSourceStack source, String preset, String model) {
        LlmProviderType type = LlmProviderType.fromName(preset);
        JeaServerConfig.SERVER_PROVIDER.set(type);
        JeaServerConfig.SERVER_MODEL.set(model == null ? "" : model.trim());
        source.sendSuccess(() -> Component.literal("[JEA Server] Switched provider to "
                + type.getDisplayName() + " (model: " + JeaServerConfig.resolveServerModel(type) + ")"), false);
        return 1;
    }
}
