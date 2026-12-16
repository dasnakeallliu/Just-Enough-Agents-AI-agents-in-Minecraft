package com.justenoughagents.network;

import com.justenoughagents.JustEnoughAgents;
import com.justenoughagents.config.JeaConfig;
import com.justenoughagents.safety.ActionExecutor;
import com.justenoughagents.safety.PendingActionManager;
import com.justenoughagents.safety.ScriptSafetyClassifier;
import com.justenoughagents.storage.StorageAggregator;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.util.text.TextComponentString;
import net.minecraftforge.fml.common.network.ByteBufUtils;
import net.minecraftforge.fml.common.network.NetworkRegistry;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
import net.minecraftforge.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import net.minecraftforge.fml.relauncher.Side;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Thread-safe Minecraft 1.12.2 SimpleNetworkWrapper channel (pure Java 8).
 */
public final class JeaNetwork {
    public static final SimpleNetworkWrapper CHANNEL = NetworkRegistry.INSTANCE.newSimpleChannel("jea");
    private static boolean registered = false;

    private JeaNetwork() {
    }

    public static void register() {
        if (registered) return;
        registered = true;
        int id = 0;
        CHANNEL.registerMessage(StorageSyncRequestHandler.class, StorageSyncRequestMessage.class, id++, Side.SERVER);
        CHANNEL.registerMessage(StorageSyncResponseHandler.class, StorageSyncResponseMessage.class, id++, Side.CLIENT);
        CHANNEL.registerMessage(ApproveActionHandler.class, ApproveActionMessage.class, id++, Side.SERVER);
        CHANNEL.registerMessage(StatusToastHandler.class, StatusToastMessage.class, id++, Side.CLIENT);
    }

    public static void requestStorageSync() {
        try {
            CHANNEL.sendToServer(new StorageSyncRequestMessage());
        } catch (Throwable ignored) {
        }
    }

    public static void sendApproveToServer(PendingActionManager.PendingAction action) {
        if (action == null) return;
        try {
            CHANNEL.sendToServer(new ApproveActionMessage(
                    action.id(), action.type().name(), action.title(), action.targetPathOrComputerId(), action.content()));
        } catch (Throwable ignored) {
        }
    }

    public static class StorageSyncRequestMessage implements IMessage {
        @Override public void fromBytes(ByteBuf buf) {}
        @Override public void toBytes(ByteBuf buf) {}
    }

    public static class StorageSyncRequestHandler implements IMessageHandler<StorageSyncRequestMessage, IMessage> {
        @Override
        public IMessage onMessage(StorageSyncRequestMessage msg, MessageContext ctx) {
            final EntityPlayerMP player = ctx.getServerHandler().player;
            if (player != null && player.getServer() != null) {
                player.getServer().addScheduledTask(() -> {
                    StorageAggregator.StorageSnapshot snap = StorageAggregator.collect(player, 16);
                    CHANNEL.sendTo(new StorageSyncResponseMessage(snap.totals(), snap.byItemAndSource(), snap.activeSources()), player);
                });
            }
            return null;
        }
    }

    public static class StorageSyncResponseMessage implements IMessage {
        public Map<String, Long> totals = new HashMap<String, Long>();
        public Map<String, Map<String, Long>> byItem = new HashMap<String, Map<String, Long>>();
        public List<String> sources = new ArrayList<String>();

        public StorageSyncResponseMessage() {}

        public StorageSyncResponseMessage(Map<String, Long> totals, Map<String, Map<String, Long>> byItem, List<String> sources) {
            this.totals = totals;
            this.byItem = byItem;
            this.sources = sources;
        }

        @Override
        public void toBytes(ByteBuf buf) {
            buf.writeInt(sources.size());
            for (String s : sources) ByteBufUtils.writeUTF8String(buf, s);
            buf.writeInt(totals.size());
            for (Map.Entry<String, Long> e : totals.entrySet()) {
                ByteBufUtils.writeUTF8String(buf, e.getKey());
                buf.writeLong(e.getValue());
            }
            buf.writeInt(byItem.size());
            for (Map.Entry<String, Map<String, Long>> e : byItem.entrySet()) {
                ByteBufUtils.writeUTF8String(buf, e.getKey());
                buf.writeInt(e.getValue().size());
                for (Map.Entry<String, Long> inner : e.getValue().entrySet()) {
                    ByteBufUtils.writeUTF8String(buf, inner.getKey());
                    buf.writeLong(inner.getValue());
                }
            }
        }

        @Override
        public void fromBytes(ByteBuf buf) {
            int sc = buf.readInt();
            sources = new ArrayList<String>(sc);
            for (int i = 0; i < sc; i++) sources.add(ByteBufUtils.readUTF8String(buf));
            int tc = buf.readInt();
            totals = new HashMap<String, Long>(tc);
            for (int i = 0; i < tc; i++) totals.put(ByteBufUtils.readUTF8String(buf), buf.readLong());
            int bc = buf.readInt();
            byItem = new HashMap<String, Map<String, Long>>(bc);
            for (int i = 0; i < bc; i++) {
                String k = ByteBufUtils.readUTF8String(buf);
                int ic = buf.readInt();
                Map<String, Long> inner = new LinkedHashMap<String, Long>(ic);
                for (int j = 0; j < ic; j++) inner.put(ByteBufUtils.readUTF8String(buf), buf.readLong());
                byItem.put(k, inner);
            }
        }
    }

    public static class StorageSyncResponseHandler implements IMessageHandler<StorageSyncResponseMessage, IMessage> {
        @Override
        public IMessage onMessage(final StorageSyncResponseMessage msg, MessageContext ctx) {
            net.minecraft.client.Minecraft.getMinecraft().addScheduledTask(() ->
                    ClientSessionState.getInstance().setServerStorageSnapshot(
                            new StorageAggregator.StorageSnapshot(msg.totals, msg.byItem, msg.sources)));
            return null;
        }
    }

    public static class ApproveActionMessage implements IMessage {
        public String id = "", typeName = "", title = "", target = "", content = "";

        public ApproveActionMessage() {}

        public ApproveActionMessage(String id, String typeName, String title, String target, String content) {
            this.id = id; this.typeName = typeName; this.title = title; this.target = target; this.content = content;
        }

        @Override
        public void toBytes(ByteBuf buf) {
            ByteBufUtils.writeUTF8String(buf, id);
            ByteBufUtils.writeUTF8String(buf, typeName);
            ByteBufUtils.writeUTF8String(buf, title);
            ByteBufUtils.writeUTF8String(buf, target);
            ByteBufUtils.writeUTF8String(buf, content);
        }

        @Override
        public void fromBytes(ByteBuf buf) {
            id = ByteBufUtils.readUTF8String(buf);
            typeName = ByteBufUtils.readUTF8String(buf);
            title = ByteBufUtils.readUTF8String(buf);
            target = ByteBufUtils.readUTF8String(buf);
            content = ByteBufUtils.readUTF8String(buf);
        }
    }

    public static class ApproveActionHandler implements IMessageHandler<ApproveActionMessage, IMessage> {
        @Override
        public IMessage onMessage(final ApproveActionMessage msg, MessageContext ctx) {
            final EntityPlayerMP player = ctx.getServerHandler().player;
            if (player != null && player.getServer() != null) {
                player.getServer().addScheduledTask(() -> {
                    PendingActionManager.ActionType type;
                    try {
                        type = PendingActionManager.ActionType.valueOf(msg.typeName);
                    } catch (IllegalArgumentException ex) {
                        CHANNEL.sendTo(new StatusToastMessage("Rejected: invalid action type."), player);
                        return;
                    }
                    if (type == PendingActionManager.ActionType.EXPORT_CC_LUA && !JeaConfig.allowComputerCraftLua) {
                        CHANNEL.sendTo(new StatusToastMessage("Blocked: CC Lua disabled by modpack config."), player);
                        return;
                    }
                    if (type != PendingActionManager.ActionType.EXPORT_CC_LUA && !JeaConfig.allowCommandProposals) {
                        CHANNEL.sendTo(new StatusToastMessage("Blocked: Command proposals disabled by modpack config."), player);
                        return;
                    }
                    ScriptSafetyClassifier.SafetyReport report = type == PendingActionManager.ActionType.EXPORT_CC_LUA
                            ? ScriptSafetyClassifier.classifyComputerCraftLua(msg.content)
                            : ScriptSafetyClassifier.classifyMinecraftCommands(msg.content, 25);
                    PendingActionManager.PendingAction act = new PendingActionManager.PendingAction(
                            msg.id, type, msg.title, msg.target, msg.content, report, Instant.now());
                    String result = ActionExecutor.executeOnServer(act, player.getServer(), player);
                    CHANNEL.sendTo(new StatusToastMessage(result), player);
                });
            }
            return null;
        }
    }

    public static class StatusToastMessage implements IMessage {
        public String message = "";
        public StatusToastMessage() {}
        public StatusToastMessage(String message) { this.message = message == null ? "" : message; }
        @Override public void toBytes(ByteBuf buf) { ByteBufUtils.writeUTF8String(buf, message); }
        @Override public void fromBytes(ByteBuf buf) { message = ByteBufUtils.readUTF8String(buf); }
    }

    public static class StatusToastHandler implements IMessageHandler<StatusToastMessage, IMessage> {
        @Override
        public IMessage onMessage(final StatusToastMessage msg, MessageContext ctx) {
            net.minecraft.client.Minecraft.getMinecraft().addScheduledTask(() -> {
                ClientSessionState.getInstance().pushHudMessage("Server", msg.message);
                net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getMinecraft();
                if (mc.player != null) {
                    mc.player.sendMessage(new TextComponentString("[JEA] " + msg.message));
                }
            });
            return null;
        }
    }
}
