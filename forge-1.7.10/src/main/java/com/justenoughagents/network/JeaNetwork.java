package com.justenoughagents.network;

import com.justenoughagents.JustEnoughAgents;
import com.justenoughagents.config.JeaConfig;
import com.justenoughagents.safety.ActionExecutor;
import com.justenoughagents.safety.PendingActionManager;
import com.justenoughagents.safety.ScriptSafetyClassifier;
import com.justenoughagents.storage.StorageAggregator;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.network.ByteBufUtils;
import cpw.mods.fml.common.network.NetworkRegistry;
import cpw.mods.fml.common.network.simpleimpl.IMessage;
import cpw.mods.fml.common.network.simpleimpl.IMessageHandler;
import cpw.mods.fml.common.network.simpleimpl.MessageContext;
import cpw.mods.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import cpw.mods.fml.relauncher.Side;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ChatComponentText;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Minecraft 1.7.10 Forge SimpleNetworkWrapper + main-thread tick queues (pure Java 8).
 */
public final class JeaNetwork {
    public static final SimpleNetworkWrapper CHANNEL = NetworkRegistry.INSTANCE.newSimpleChannel(JustEnoughAgents.MOD_ID);
    private static final ConcurrentLinkedQueue<Runnable> SERVER_QUEUE = new ConcurrentLinkedQueue<Runnable>();
    private static final ConcurrentLinkedQueue<Runnable> CLIENT_QUEUE = new ConcurrentLinkedQueue<Runnable>();

    private JeaNetwork() {
    }

    public static void register() {
        int id = 0;
        CHANNEL.registerMessage(ApproveActionHandler.class, ApproveActionMsg.class, id++, Side.SERVER);
        CHANNEL.registerMessage(StorageSyncRequestHandler.class, StorageSyncRequestMsg.class, id++, Side.SERVER);
        CHANNEL.registerMessage(StorageSyncResponseHandler.class, StorageSyncResponseMsg.class, id++, Side.CLIENT);
        FMLCommonHandler.instance().bus().register(new TickQueueDrainer());
    }

    public static void runOnServerThread(Runnable task) {
        if (task != null) SERVER_QUEUE.add(task);
    }

    public static void runOnClientThread(Runnable task) {
        if (task != null) CLIENT_QUEUE.add(task);
    }

    public static void sendApproveToServer(PendingActionManager.PendingAction act) {
        if (act == null) return;
        CHANNEL.sendToServer(new ApproveActionMsg(act.id(), act.type().name(), act.title(), act.targetPathOrComputerId(), act.content()));
    }

    public static void requestStorageSync() {
        try {
            CHANNEL.sendToServer(new StorageSyncRequestMsg());
        } catch (Throwable ignored) {
        }
    }

    public static final class TickQueueDrainer {
        @SubscribeEvent
        public void onServerTick(TickEvent.ServerTickEvent event) {
            if (event.phase != TickEvent.Phase.START) return;
            Runnable r;
            while ((r = SERVER_QUEUE.poll()) != null) {
                try { r.run(); } catch (Throwable ignored) {}
            }
        }

        @SubscribeEvent
        public void onClientTick(TickEvent.ClientTickEvent event) {
            if (event.phase != TickEvent.Phase.START) return;
            Runnable r;
            while ((r = CLIENT_QUEUE.poll()) != null) {
                try { r.run(); } catch (Throwable ignored) {}
            }
        }
    }

    public static final class ApproveActionMsg implements IMessage {
        public String id, type, title, target, content;
        public ApproveActionMsg() {}
        public ApproveActionMsg(String id, String type, String title, String target, String content) {
            this.id = id; this.type = type; this.title = title; this.target = target; this.content = content;
        }
        @Override public void fromBytes(ByteBuf buf) {
            id = ByteBufUtils.readUTF8String(buf);
            type = ByteBufUtils.readUTF8String(buf);
            title = ByteBufUtils.readUTF8String(buf);
            target = ByteBufUtils.readUTF8String(buf);
            content = ByteBufUtils.readUTF8String(buf);
        }
        @Override public void toBytes(ByteBuf buf) {
            ByteBufUtils.writeUTF8String(buf, id == null ? "" : id);
            ByteBufUtils.writeUTF8String(buf, type == null ? "" : type);
            ByteBufUtils.writeUTF8String(buf, title == null ? "" : title);
            ByteBufUtils.writeUTF8String(buf, target == null ? "" : target);
            ByteBufUtils.writeUTF8String(buf, content == null ? "" : content);
        }
    }

    public static final class ApproveActionHandler implements IMessageHandler<ApproveActionMsg, IMessage> {
        @Override
        public IMessage onMessage(final ApproveActionMsg msg, final MessageContext ctx) {
            final EntityPlayerMP player = ctx.getServerHandler().playerEntity;
            if (player == null) return null;
            runOnServerThread(new Runnable() {
                @Override
                public void run() {
                    PendingActionManager.ActionType t;
                    try { t = PendingActionManager.ActionType.valueOf(msg.type); }
                    catch (Exception e) { t = PendingActionManager.ActionType.EXECUTE_COMMANDS; }
                    PendingActionManager.PendingAction act = new PendingActionManager.PendingAction(
                            msg.id, t, msg.title, msg.target, msg.content,
                            new ScriptSafetyClassifier.SafetyReport(ScriptSafetyClassifier.RiskLevel.SAFE, Collections.<String>emptyList()),
                            Instant.now());
                    MinecraftServer server = MinecraftServer.getServer();
                    String result = ActionExecutor.executeOnServer(act, server, player);
                    player.addChatMessage(new ChatComponentText("[JEA] " + result));
                }
            });
            return null;
        }
    }

    public static final class StorageSyncRequestMsg implements IMessage {
        @Override public void fromBytes(ByteBuf buf) {}
        @Override public void toBytes(ByteBuf buf) {}
    }

    public static final class StorageSyncRequestHandler implements IMessageHandler<StorageSyncRequestMsg, IMessage> {
        @Override
        public IMessage onMessage(StorageSyncRequestMsg msg, final MessageContext ctx) {
            final EntityPlayerMP player = ctx.getServerHandler().playerEntity;
            if (player == null) return null;
            runOnServerThread(new Runnable() {
                @Override
                public void run() {
                    StorageAggregator.StorageSnapshot snap = StorageAggregator.collect(player, JeaConfig.storageScanRadius);
                    CHANNEL.sendTo(new StorageSyncResponseMsg(snap), player);
                }
            });
            return null;
        }
    }

    public static final class StorageSyncResponseMsg implements IMessage {
        public Map<String, Long> totals = new HashMap<String, Long>();
        public Map<String, Map<String, Long>> byItem = new HashMap<String, Map<String, Long>>();
        public List<String> sources = new ArrayList<String>();

        public StorageSyncResponseMsg() {}
        public StorageSyncResponseMsg(StorageAggregator.StorageSnapshot snap) {
            this.totals = new HashMap<String, Long>(snap.totals());
            this.byItem = new HashMap<String, Map<String, Long>>(snap.byItemAndSource());
            this.sources = new ArrayList<String>(snap.activeSources());
        }

        @Override
        public void fromBytes(ByteBuf buf) {
            int sc = buf.readInt();
            sources = new ArrayList<String>(sc);
            for (int i = 0; i < sc; i++) sources.add(ByteBufUtils.readUTF8String(buf));
            int tc = buf.readInt();
            totals = new HashMap<String, Long>(tc);
            byItem = new HashMap<String, Map<String, Long>>(tc);
            for (int i = 0; i < tc; i++) {
                String item = ByteBufUtils.readUTF8String(buf);
                long total = buf.readLong();
                totals.put(item, total);
                int bc = buf.readInt();
                Map<String, Long> map = new LinkedHashMap<String, Long>(bc);
                for (int j = 0; j < bc; j++) {
                    map.put(ByteBufUtils.readUTF8String(buf), buf.readLong());
                }
                byItem.put(item, map);
            }
        }

        @Override
        public void toBytes(ByteBuf buf) {
            buf.writeInt(sources.size());
            for (String s : sources) ByteBufUtils.writeUTF8String(buf, s);
            int limit = Math.min(totals.size(), 500);
            buf.writeInt(limit);
            int written = 0;
            for (Map.Entry<String, Long> e : totals.entrySet()) {
                if (written++ >= limit) break;
                ByteBufUtils.writeUTF8String(buf, e.getKey());
                buf.writeLong(e.getValue());
                Map<String, Long> srcs = byItem.get(e.getKey());
                if (srcs == null) {
                    buf.writeInt(0);
                } else {
                    buf.writeInt(srcs.size());
                    for (Map.Entry<String, Long> se : srcs.entrySet()) {
                        ByteBufUtils.writeUTF8String(buf, se.getKey());
                        buf.writeLong(se.getValue());
                    }
                }
            }
        }
    }

    public static final class StorageSyncResponseHandler implements IMessageHandler<StorageSyncResponseMsg, IMessage> {
        @Override
        public IMessage onMessage(final StorageSyncResponseMsg msg, MessageContext ctx) {
            runOnClientThread(new Runnable() {
                @Override
                public void run() {
                    ClientSessionState.getInstance().setServerStorageSnapshot(
                            new StorageAggregator.StorageSnapshot(msg.totals, msg.byItem, msg.sources));
                }
            });
            return null;
        }
    }
}
