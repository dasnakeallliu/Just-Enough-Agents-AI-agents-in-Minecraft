package com.justenoughagents.network;

import com.justenoughagents.JustEnoughAgents;
import com.justenoughagents.config.JeaModpackConfig;
import com.justenoughagents.config.JeaServerConfig;
import com.justenoughagents.safety.ActionExecutor;
import com.justenoughagents.safety.PendingActionManager;
import com.justenoughagents.safety.ScriptSafetyClassifier;
import com.justenoughagents.storage.StorageAggregator;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Optional client-server network bridge for NeoForge 1.21.1.
 * Registered with {@code registrar.optional()} so JEA clients can join vanilla servers
 * or servers with any JEA version without ever being rejected.
 */
public final class JeaNetwork {
    private static final String PROTOCOL_VERSION = "1";

    private JeaNetwork() {
    }

    public static void onRegisterPayloadHandlers(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar(JustEnoughAgents.MOD_ID)
                .versioned(PROTOCOL_VERSION)
                .optional();

        registrar.playToServer(
                StorageSyncRequestPacket.TYPE,
                StorageSyncRequestPacket.STREAM_CODEC,
                StorageSyncRequestPacket::handle
        );
        registrar.playToClient(
                StorageSyncResponsePacket.TYPE,
                StorageSyncResponsePacket.STREAM_CODEC,
                StorageSyncResponsePacket::handle
        );
        registrar.playToServer(
                ApproveActionPacket.TYPE,
                ApproveActionPacket.STREAM_CODEC,
                ApproveActionPacket::handle
        );
        registrar.playToClient(
                ServerStatusToastPacket.TYPE,
                ServerStatusToastPacket.STREAM_CODEC,
                ServerStatusToastPacket::handle
        );
    }

    public static void sendToServer(CustomPacketPayload payload) {
        try {
            net.neoforged.neoforge.client.network.ClientPacketDistributor.sendToServer(payload);
        } catch (Throwable ignored) {
            // Gracefully ignore when connected to a vanilla server without JEA installed
        }
    }

    public static void sendToPlayer(ServerPlayer player, CustomPacketPayload payload) {
        try {
            PacketDistributor.sendToPlayer(player, payload);
        } catch (Throwable ignored) {
        }
    }

    // ---- Packet 1: Client asks server for modded storage snapshot ----
    public record StorageSyncRequestPacket() implements CustomPacketPayload {
        public static final Type<StorageSyncRequestPacket> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(JustEnoughAgents.MOD_ID, "storage_sync_req"));
        public static final StreamCodec<FriendlyByteBuf, StorageSyncRequestPacket> STREAM_CODEC =
                StreamCodec.unit(new StorageSyncRequestPacket());

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        public static void handle(StorageSyncRequestPacket pkt, IPayloadContext ctx) {
            ctx.enqueueWork(() -> {
                if (ctx.player() instanceof ServerPlayer player) {
                    int radius = JeaServerConfig.STORAGE_SCAN_RADIUS.get();
                    StorageAggregator.StorageSnapshot snap = StorageAggregator.collect(player, radius);
                    sendToPlayer(player, new StorageSyncResponsePacket(snap.totals(), snap.byItemAndSource(), snap.activeSources()));
                }
            });
        }
    }

    // ---- Packet 2: Server returns aggregated storage snapshot to client ----
    public record StorageSyncResponsePacket(
            Map<String, Long> totals,
            Map<String, Map<String, Long>> byItemAndSource,
            List<String> activeSources
    ) implements CustomPacketPayload {
        public static final Type<StorageSyncResponsePacket> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(JustEnoughAgents.MOD_ID, "storage_sync_resp"));
        public static final StreamCodec<FriendlyByteBuf, StorageSyncResponsePacket> STREAM_CODEC =
                StreamCodec.of(StorageSyncResponsePacket::encode, StorageSyncResponsePacket::decode);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        public static void encode(FriendlyByteBuf buf, StorageSyncResponsePacket pkt) {
            buf.writeVarInt(pkt.activeSources.size());
            for (String s : pkt.activeSources) buf.writeUtf(s);

            buf.writeVarInt(pkt.totals.size());
            for (Map.Entry<String, Long> e : pkt.totals.entrySet()) {
                buf.writeUtf(e.getKey());
                buf.writeVarLong(e.getValue());
            }

            buf.writeVarInt(pkt.byItemAndSource.size());
            for (Map.Entry<String, Map<String, Long>> e : pkt.byItemAndSource.entrySet()) {
                buf.writeUtf(e.getKey());
                buf.writeVarInt(e.getValue().size());
                for (Map.Entry<String, Long> inner : e.getValue().entrySet()) {
                    buf.writeUtf(inner.getKey());
                    buf.writeVarLong(inner.getValue());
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

        public static void handle(StorageSyncResponsePacket pkt, IPayloadContext ctx) {
            ctx.enqueueWork(() -> ClientSessionState.getInstance().setServerStorageSnapshot(
                    new StorageAggregator.StorageSnapshot(pkt.totals, pkt.byItemAndSource, pkt.activeSources)
            ));
        }
    }

    // ---- Packet 3: Client explicitly approves a staged script/command action ----
    public record ApproveActionPacket(
            String actionId,
            String actionTypeName,
            String title,
            String targetPath,
            String content
    ) implements CustomPacketPayload {
        public static final Type<ApproveActionPacket> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(JustEnoughAgents.MOD_ID, "approve_action"));
        public static final StreamCodec<FriendlyByteBuf, ApproveActionPacket> STREAM_CODEC =
                StreamCodec.of(ApproveActionPacket::encode, ApproveActionPacket::decode);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        public static void encode(FriendlyByteBuf buf, ApproveActionPacket pkt) {
            buf.writeUtf(pkt.actionId);
            buf.writeUtf(pkt.actionTypeName);
            buf.writeUtf(pkt.title);
            buf.writeUtf(pkt.targetPath);
            buf.writeUtf(pkt.content, 65535);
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

        public static void handle(ApproveActionPacket pkt, IPayloadContext ctx) {
            ctx.enqueueWork(() -> {
                if (!(ctx.player() instanceof ServerPlayer player) || player.level().getServer() == null) {
                    return;
                }
                PendingActionManager.ActionType type;
                try {
                    type = PendingActionManager.ActionType.valueOf(pkt.actionTypeName);
                } catch (IllegalArgumentException ex) {
                    sendToPlayer(player, new ServerStatusToastPacket("Rejected: invalid action type."));
                    return;
                }
                if (type == PendingActionManager.ActionType.EXPORT_CC_LUA
                        && !JeaModpackConfig.ALLOW_COMPUTERCRAFT_LUA.get()) {
                    sendToPlayer(player, new ServerStatusToastPacket("Blocked: ComputerCraft Lua proposals are disabled by modpack config."));
                    return;
                }
                if (type != PendingActionManager.ActionType.EXPORT_CC_LUA
                        && !JeaModpackConfig.ALLOW_COMMAND_PROPOSALS.get()) {
                    sendToPlayer(player, new ServerStatusToastPacket("Blocked: Command proposals are disabled by modpack config."));
                    return;
                }
                ScriptSafetyClassifier.SafetyReport report = type == PendingActionManager.ActionType.EXPORT_CC_LUA
                        ? ScriptSafetyClassifier.classifyComputerCraftLua(pkt.content)
                        : ScriptSafetyClassifier.classifyMinecraftCommands(pkt.content, JeaServerConfig.MAX_COMMANDS_PER_BATCH.get());
                PendingActionManager.PendingAction action = new PendingActionManager.PendingAction(
                        pkt.actionId, type, pkt.title, pkt.targetPath, pkt.content, report, java.time.Instant.now()
                );
                String result = ActionExecutor.executeOnServer(action, player.level().getServer(), player.createCommandSourceStack());
                sendToPlayer(player, new ServerStatusToastPacket(result));
            });
        }
    }

    // ---- Packet 4: Server sends execution/status result back to client ----
    public record ServerStatusToastPacket(String message) implements CustomPacketPayload {
        public static final Type<ServerStatusToastPacket> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(JustEnoughAgents.MOD_ID, "status_toast"));
        public static final StreamCodec<FriendlyByteBuf, ServerStatusToastPacket> STREAM_CODEC =
                StreamCodec.of((buf, p) -> buf.writeUtf(p.message, 4096),
                        buf -> new ServerStatusToastPacket(buf.readUtf(4096)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        public static void handle(ServerStatusToastPacket pkt, IPayloadContext ctx) {
            ctx.enqueueWork(() -> {
                ClientSessionState.getInstance().pushHudMessage("Server", pkt.message);
                if (ctx.player() != null) {
                    ctx.player().sendSystemMessage(Component.literal("[JEA] " + pkt.message));
                }
            });
        }
    }
}
