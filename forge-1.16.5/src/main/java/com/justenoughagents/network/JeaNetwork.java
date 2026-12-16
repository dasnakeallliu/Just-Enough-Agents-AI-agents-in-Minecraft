package com.justenoughagents.network;

import com.justenoughagents.JustEnoughAgents;
import com.justenoughagents.config.JeaModpackConfig;
import com.justenoughagents.config.JeaServerConfig;
import com.justenoughagents.safety.ActionExecutor;
import com.justenoughagents.safety.PendingActionManager;
import com.justenoughagents.safety.ScriptSafetyClassifier;
import com.justenoughagents.storage.StorageAggregator;
import net.minecraft.entity.player.ServerPlayerEntity;
import net.minecraft.network.PacketBuffer;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.Util;
import net.minecraft.util.text.StringTextComponent;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.network.NetworkDirection;
import net.minecraftforge.fml.network.NetworkEvent;
import net.minecraftforge.fml.network.NetworkRegistry;
import net.minecraftforge.fml.network.PacketDistributor;
import net.minecraftforge.fml.network.simple.SimpleChannel;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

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
        CHANNEL.registerMessage(packetId++, StorageSyncRequestPacket.class, StorageSyncRequestPacket::encode,
                StorageSyncRequestPacket::decode, StorageSyncRequestPacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(packetId++, StorageSyncResponsePacket.class, StorageSyncResponsePacket::encode,
                StorageSyncResponsePacket::decode, StorageSyncResponsePacket::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(packetId++, ApproveActionPacket.class, ApproveActionPacket::encode,
                ApproveActionPacket::decode, ApproveActionPacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(packetId++, ServerStatusToastPacket.class, ServerStatusToastPacket::encode,
                ServerStatusToastPacket::decode, ServerStatusToastPacket::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
    }

    public static void sendToServer(Object msg) { CHANNEL.sendToServer(msg); }
    public static void sendToPlayer(ServerPlayerEntity player, Object msg) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), msg);
    }

    public static final class StorageSyncRequestPacket {
        public void encode(PacketBuffer buf) {}
        public static StorageSyncRequestPacket decode(PacketBuffer buf) { return new StorageSyncRequestPacket(); }
        public void handle(Supplier<NetworkEvent.Context> ctx) {
            NetworkEvent.Context context = ctx.get();
            context.enqueueWork(() -> {
                ServerPlayerEntity player = context.getSender();
                if (player != null) {
                    StorageAggregator.StorageSnapshot snap = StorageAggregator.collect(player, JeaServerConfig.STORAGE_SCAN_RADIUS.get());
                    sendToPlayer(player, new StorageSyncResponsePacket(snap.totals(), snap.byItemAndSource(), snap.activeSources()));
                }
            });
            context.setPacketHandled(true);
        }
    }

    public static final class StorageSyncResponsePacket {
        private final Map<String, Long> totals;
        private final Map<String, Map<String, Long>> byItemAndSource;
        private final List<String> activeSources;

        public StorageSyncResponsePacket(Map<String, Long> totals, Map<String, Map<String, Long>> byItemAndSource, List<String> activeSources) {
            this.totals = totals; this.byItemAndSource = byItemAndSource; this.activeSources = activeSources;
        }

        public void encode(PacketBuffer buf) {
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
                for (Map.Entry<String, Long> inner : e.getValue().entrySet()) {
                    buf.writeUtf(inner.getKey());
                    buf.writeVarLong(inner.getValue());
                }
            }
        }

        public static StorageSyncResponsePacket decode(PacketBuffer buf) {
            int srcCount = buf.readVarInt();
            List<String> sources = new ArrayList<String>(srcCount);
            for (int i = 0; i < srcCount; i++) sources.add(buf.readUtf(32767));
            int totCount = buf.readVarInt();
            Map<String, Long> totals = new HashMap<String, Long>(totCount);
            for (int i = 0; i < totCount; i++) totals.put(buf.readUtf(32767), buf.readVarLong());
            int mapCount = buf.readVarInt();
            Map<String, Map<String, Long>> byItem = new HashMap<String, Map<String, Long>>(mapCount);
            for (int i = 0; i < mapCount; i++) {
                String item = buf.readUtf(32767);
                int innerCount = buf.readVarInt();
                Map<String, Long> inner = new LinkedHashMap<String, Long>(innerCount);
                for (int j = 0; j < innerCount; j++) inner.put(buf.readUtf(32767), buf.readVarLong());
                byItem.put(item, inner);
            }
            return new StorageSyncResponsePacket(totals, byItem, sources);
        }

        public void handle(Supplier<NetworkEvent.Context> ctx) {
            NetworkEvent.Context context = ctx.get();
            context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () ->
                    ClientSessionState.getInstance().setServerStorageSnapshot(
                            new StorageAggregator.StorageSnapshot(totals, byItemAndSource, activeSources))));
            context.setPacketHandled(true);
        }
    }

    public static final class ApproveActionPacket {
        private final String actionId, actionTypeName, title, targetPath, content;

        public ApproveActionPacket(String actionId, String actionTypeName, String title, String targetPath, String content) {
            this.actionId = actionId; this.actionTypeName = actionTypeName; this.title = title;
            this.targetPath = targetPath; this.content = content;
        }

        public void encode(PacketBuffer buf) {
            buf.writeUtf(actionId);
            buf.writeUtf(actionTypeName);
            buf.writeUtf(title);
            buf.writeUtf(targetPath);
            buf.writeUtf(content, 32767);
        }

        public static ApproveActionPacket decode(PacketBuffer buf) {
            return new ApproveActionPacket(buf.readUtf(256), buf.readUtf(64), buf.readUtf(512), buf.readUtf(512), buf.readUtf(32767));
        }

        public void handle(Supplier<NetworkEvent.Context> ctx) {
            NetworkEvent.Context context = ctx.get();
            context.enqueueWork(() -> {
                ServerPlayerEntity player = context.getSender();
                if (player == null || player.getServer() == null) return;
                PendingActionManager.ActionType type;
                try {
                    type = PendingActionManager.ActionType.valueOf(actionTypeName);
                } catch (IllegalArgumentException ex) {
                    sendToPlayer(player, new ServerStatusToastPacket("Rejected: invalid action type."));
                    return;
                }
                if (type == PendingActionManager.ActionType.EXPORT_CC_LUA && !JeaModpackConfig.ALLOW_COMPUTERCRAFT_LUA.get()) {
                    sendToPlayer(player, new ServerStatusToastPacket("Blocked: CC Lua disabled by modpack config."));
                    return;
                }
                if (type != PendingActionManager.ActionType.EXPORT_CC_LUA && !JeaModpackConfig.ALLOW_COMMAND_PROPOSALS.get()) {
                    sendToPlayer(player, new ServerStatusToastPacket("Blocked: Commands disabled by modpack config."));
                    return;
                }
                ScriptSafetyClassifier.SafetyReport report = type == PendingActionManager.ActionType.EXPORT_CC_LUA
                        ? ScriptSafetyClassifier.classifyComputerCraftLua(content)
                        : ScriptSafetyClassifier.classifyMinecraftCommands(content, JeaServerConfig.MAX_COMMANDS_PER_BATCH.get());
                PendingActionManager.PendingAction action = new PendingActionManager.PendingAction(
                        actionId, type, title, targetPath, content, report, Instant.now());
                String result = ActionExecutor.executeOnServer(action, player.getServer(), player.createCommandSourceStack());
                sendToPlayer(player, new ServerStatusToastPacket(result));
            });
            context.setPacketHandled(true);
        }
    }

    public static final class ServerStatusToastPacket {
        private final String message;
        public ServerStatusToastPacket(String message) { this.message = message; }
        public void encode(PacketBuffer buf) { buf.writeUtf(message, 4096); }
        public static ServerStatusToastPacket decode(PacketBuffer buf) { return new ServerStatusToastPacket(buf.readUtf(4096)); }
        public void handle(Supplier<NetworkEvent.Context> ctx) {
            NetworkEvent.Context context = ctx.get();
            context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> {
                ClientSessionState.getInstance().pushHudMessage("Server", message);
                net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
                if (mc.player != null) {
                    mc.player.sendMessage(new StringTextComponent("[JEA] " + message), Util.NIL_UUID);
                }
            }));
            context.setPacketHandled(true);
        }
    }
}
