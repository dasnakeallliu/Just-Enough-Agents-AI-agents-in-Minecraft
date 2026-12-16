package com.justenoughagents.network;

import com.justenoughagents.JustEnoughAgents;
import com.justenoughagents.config.JeaServerConfig;
import com.justenoughagents.safety.ActionExecutor;
import com.justenoughagents.safety.PendingActionManager;
import com.justenoughagents.safety.ScriptSafetyClassifier;
import com.justenoughagents.storage.StorageAggregator;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Optional client-server network bridge.
 * Configured with ACCEPTVANILLA on both sides so JEA clients can join vanilla servers
 * and vanilla clients can join JEA servers seamlessly.
 */
public final class JeaNetwork {
    private static final String PROTOCOL_VERSION = "1";
    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(JustEnoughAgents.MOD_ID, "main"),
            () -> PROTOCOL_VERSION,
            v -> true,
            v -> true
    );

    private static int packetId = 0;

    private JeaNetwork() {
    }

    public static void register() {
        CHANNEL.messageBuilder(StorageSyncRequestPacket.class, packetId++, NetworkDirection.PLAY_TO_SERVER)
                .encoder(StorageSyncRequestPacket::encode)
                .decoder(StorageSyncRequestPacket::decode)
                .consumerMainThread(StorageSyncRequestPacket::handle)
                .add();

        CHANNEL.messageBuilder(StorageSyncResponsePacket.class, packetId++, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(StorageSyncResponsePacket::encode)
                .decoder(StorageSyncResponsePacket::decode)
                .consumerMainThread(StorageSyncResponsePacket::handle)
                .add();

        CHANNEL.messageBuilder(ApproveActionPacket.class, packetId++, NetworkDirection.PLAY_TO_SERVER)
                .encoder(ApproveActionPacket::encode)
                .decoder(ApproveActionPacket::decode)
                .consumerMainThread(ApproveActionPacket::handle)
                .add();

        CHANNEL.messageBuilder(ServerStatusToastPacket.class, packetId++, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(ServerStatusToastPacket::encode)
                .decoder(ServerStatusToastPacket::decode)
                .consumerMainThread(ServerStatusToastPacket::handle)
                .add();
    }

    public static void sendToServer(Object msg) {
        CHANNEL.sendToServer(msg);
    }

    public static void sendToPlayer(ServerPlayer player, Object msg) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), msg);
    }

    // ---- Packet 1: Client asks server for modded storage snapshot (AE2/RS/Occultism/QIO/nearby containers) ----
    public record StorageSyncRequestPacket() {
        public void encode(FriendlyByteBuf buf) {
        }

        public static StorageSyncRequestPacket decode(FriendlyByteBuf buf) {
            return new StorageSyncRequestPacket();
        }

        public void handle(Supplier<NetworkEvent.Context> ctx) {
            NetworkEvent.Context context = ctx.get();
            context.enqueueWork(() -> {
                ServerPlayer player = context.getSender();
                if (player != null) {
                    int radius = JeaServerConfig.STORAGE_SCAN_RADIUS.get();
                    StorageAggregator.StorageSnapshot snap = StorageAggregator.collect(player, radius);
                    sendToPlayer(player, new StorageSyncResponsePacket(snap.totals(), snap.byItemAndSource(), snap.activeSources()));
                }
            });
            context.setPacketHandled(true);
        }
    }

    // ---- Packet 2: Server returns aggregated storage snapshot to client ----
    public record StorageSyncResponsePacket(
            Map<String, Long> totals,
            Map<String, Map<String, Long>> byItemAndSource,
            List<String> activeSources
    ) {
        public void encode(FriendlyByteBuf buf) {
            buf.writeVarInt(activeSources.size());
            for (String s : activeSources) buf.writeUtf(s);

            buf.writeVarInt(totals.size());
            for (Map.Entry<String, Long> e : totals.entrySet()) {
                buf.writeUtf(e.getKey());
                buf.writeVarLong(e.getValue());
            }

            buf.writeVarInt(byItemAndSource.size());
            for (Map.Entry<String, Map<String, Long>> e : byItemAndSource.entrySet()) {
                buf.writeUtf(e.getKey());
                buf.writeVarInt(e.getValue().size());
                for (Map.Entry<String, Long> src : e.getValue().entrySet()) {
                    buf.writeUtf(src.getKey());
                    buf.writeVarLong(src.getValue());
                }
            }
        }

        public static StorageSyncResponsePacket decode(FriendlyByteBuf buf) {
            int srcCount = buf.readVarInt();
            List<String> sources = new ArrayList<>(srcCount);
            for (int i = 0; i < srcCount; i++) sources.add(buf.readUtf());

            int totCount = buf.readVarInt();
            Map<String, Long> totals = new HashMap<>(totCount);
            for (int i = 0; i < totCount; i++) {
                totals.put(buf.readUtf(), buf.readVarLong());
            }

            int mapCount = buf.readVarInt();
            Map<String, Map<String, Long>> byItem = new HashMap<>(mapCount);
            for (int i = 0; i < mapCount; i++) {
                String item = buf.readUtf();
                int innerCount = buf.readVarInt();
                Map<String, Long> inner = new LinkedHashMap<>(innerCount);
                for (int j = 0; j < innerCount; j++) {
                    inner.put(buf.readUtf(), buf.readVarLong());
                }
                byItem.put(item, inner);
            }
            return new StorageSyncResponsePacket(totals, byItem, sources);
        }

        public void handle(Supplier<NetworkEvent.Context> ctx) {
            NetworkEvent.Context context = ctx.get();
            context.enqueueWork(() -> net.minecraftforge.fml.DistExecutor.unsafeRunWhenOn(
                    net.minecraftforge.api.distmarker.Dist.CLIENT,
                    () -> () -> ClientSessionState.getInstance().setServerStorageSnapshot(
                            new StorageAggregator.StorageSnapshot(totals, byItemAndSource, activeSources)
                    )
            ));
            context.setPacketHandled(true);
        }
    }

    // ---- Packet 3: Client explicitly approves a staged script/command action to run on server ----
    public record ApproveActionPacket(
            String actionId,
            String actionTypeName,
            String title,
            String targetPath,
            String content
    ) {
        public void encode(FriendlyByteBuf buf) {
            buf.writeUtf(actionId);
            buf.writeUtf(actionTypeName);
            buf.writeUtf(title);
            buf.writeUtf(targetPath);
            buf.writeUtf(content, 65535);
        }

        public static ApproveActionPacket decode(FriendlyByteBuf buf) {
            return new ApproveActionPacket(
                    buf.readUtf(),
                    buf.readUtf(),
                    buf.readUtf(),
                    buf.readUtf(),
                    buf.readUtf(65535)
            );
        }

        public void handle(Supplier<NetworkEvent.Context> ctx) {
            NetworkEvent.Context context = ctx.get();
            context.enqueueWork(() -> {
                ServerPlayer player = context.getSender();
                if (player == null || player.getServer() == null) {
                    return;
                }
                PendingActionManager.ActionType type;
                try {
                    type = PendingActionManager.ActionType.valueOf(actionTypeName);
                } catch (IllegalArgumentException ex) {
                    sendToPlayer(player, new ServerStatusToastPacket("Rejected: invalid action type."));
                    return;
                }
                if (type == PendingActionManager.ActionType.EXPORT_CC_LUA
                        && !com.justenoughagents.config.JeaModpackConfig.ALLOW_COMPUTERCRAFT_LUA.get()) {
                    sendToPlayer(player, new ServerStatusToastPacket("Blocked: ComputerCraft Lua proposals are disabled by modpack config."));
                    return;
                }
                if (type != PendingActionManager.ActionType.EXPORT_CC_LUA
                        && !com.justenoughagents.config.JeaModpackConfig.ALLOW_COMMAND_PROPOSALS.get()) {
                    sendToPlayer(player, new ServerStatusToastPacket("Blocked: Command proposals are disabled by modpack config."));
                    return;
                }
                ScriptSafetyClassifier.SafetyReport report = type == PendingActionManager.ActionType.EXPORT_CC_LUA
                        ? ScriptSafetyClassifier.classifyComputerCraftLua(content)
                        : ScriptSafetyClassifier.classifyMinecraftCommands(content, JeaServerConfig.MAX_COMMANDS_PER_BATCH.get());
                PendingActionManager.PendingAction action = new PendingActionManager.PendingAction(
                        actionId, type, title, targetPath, content, report, java.time.Instant.now()
                );
                String result = ActionExecutor.executeOnServer(action, player.getServer(), player.createCommandSourceStack());
                sendToPlayer(player, new ServerStatusToastPacket(result));
            });
            context.setPacketHandled(true);
        }
    }

    // ---- Packet 4: Server sends execution/status result back to client HUD & chat ----
    public record ServerStatusToastPacket(String message) {
        public void encode(FriendlyByteBuf buf) {
            buf.writeUtf(message, 4096);
        }

        public static ServerStatusToastPacket decode(FriendlyByteBuf buf) {
            return new ServerStatusToastPacket(buf.readUtf(4096));
        }

        public void handle(Supplier<NetworkEvent.Context> ctx) {
            NetworkEvent.Context context = ctx.get();
            context.enqueueWork(() -> net.minecraftforge.fml.DistExecutor.unsafeRunWhenOn(
                    net.minecraftforge.api.distmarker.Dist.CLIENT,
                    () -> () -> {
                        ClientSessionState.getInstance().pushHudMessage("Server", message);
                        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
                        if (mc.player != null) {
                            mc.player.sendSystemMessage(Component.literal("[JEA] " + message));
                        }
                    }
            ));
            context.setPacketHandled(true);
        }
    }
}
