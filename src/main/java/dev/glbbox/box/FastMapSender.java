package dev.glbbox.box;

import io.netty.channel.Channel;
import org.bukkit.entity.Player;

import java.lang.reflect.Field;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Collection;
import java.util.List;

/**
 * Optional fast path: sends ClientboundMapItemDataPacket with an arbitrary changed rectangle straight to a
 * player's connection (thread-safe, no main-thread work). Built with reflection on the Mojang-mapped Paper
 * runtime; if anything is missing {@link #create()} returns null and the plugin falls back to
 * {@code Player#sendMap}.
 */
public final class FastMapSender {
    private final MethodHandle getHandle;
    private final MethodHandle getConnection;
    private final MethodHandle newId;
    private final MethodHandle newPatch;
    private final MethodHandle newPacket;
    private final MethodHandle send;
    private final Field listenerConnection, connectionChannel;
    // optional: per-viewer item of an item frame (ClientboundSetEntityDataPacket), see setFrameItem
    private MethodHandle newDataPacket, dataValueCreate, asNmsCopy;
    private Object itemAccessor, emptyStack;
    // optional: ClientboundBundlePacket, so that all maps of one render job are applied by the client in one go
    private volatile MethodHandle newBundle;
    // optional: ClientboundPingPacket, to measure how far behind the client's main thread is (see MotionTaps.Tap#lagMs)
    private volatile MethodHandle newPing;

    /** Write straight to the Netty channel instead of Paper's per-tick packet queue. */
    public volatile boolean direct = true;

    /** What {@link #connectionOf} returns: the packet listener and its Netty channel. */
    public record Conn(Object listener, Channel channel) {}

    private FastMapSender(MethodHandle getHandle, MethodHandle getConnection, MethodHandle newId,
                          MethodHandle newPatch, MethodHandle newPacket, MethodHandle send,
                          Field listenerConnection, Field connectionChannel) {
        this.listenerConnection = listenerConnection;
        this.connectionChannel = connectionChannel;
        this.getHandle = getHandle;
        this.getConnection = getConnection;
        this.newId = newId;
        this.newPatch = newPatch;
        this.newPacket = newPacket;
        this.send = send;
    }

    public static FastMapSender create() {
        try {
            MethodHandles.Lookup l = MethodHandles.publicLookup();
            Class<?> pktC = Class.forName("net.minecraft.network.protocol.game.ClientboundMapItemDataPacket");
            Class<?> patchC = Class.forName("net.minecraft.world.level.saveddata.maps.MapItemSavedData$MapPatch");
            Class<?> idC = Class.forName("net.minecraft.world.level.saveddata.maps.MapId");
            Class<?> packetC = Class.forName("net.minecraft.network.protocol.Packet");
            Class<?> spC = Class.forName("net.minecraft.server.level.ServerPlayer");
            Class<?> cpC = Class.forName("org.bukkit.craftbukkit.entity.CraftPlayer");
            Class<?> connC = spC.getField("connection").getType();

            MethodHandle getHandle = l.findVirtual(cpC, "getHandle", MethodType.methodType(spC));
            MethodHandle getConn = l.findGetter(spC, "connection", connC);
            MethodHandle newId = l.findConstructor(idC, MethodType.methodType(void.class, int.class));
            MethodHandle newPatch = l.findConstructor(patchC,
                    MethodType.methodType(void.class, int.class, int.class, int.class, int.class, byte[].class));
            MethodHandle newPkt = l.findConstructor(pktC,
                    MethodType.methodType(void.class, idC, byte.class, boolean.class, Collection.class, patchC));
            MethodHandle send = l.findVirtual(connC, "send", MethodType.methodType(void.class, packetC));

            FastMapSender s = new FastMapSender(
                    getHandle.asType(MethodType.methodType(Object.class, Player.class)),
                    getConn.asType(MethodType.methodType(Object.class, Object.class)),
                    newId.asType(MethodType.methodType(Object.class, int.class)),
                    newPatch.asType(MethodType.methodType(Object.class, int.class, int.class, int.class, int.class, byte[].class)),
                    newPkt.asType(MethodType.methodType(Object.class, Object.class, byte.class, boolean.class, Collection.class, Object.class)),
                    send.asType(MethodType.methodType(void.class, Object.class, Object.class)),
                    Class.forName("net.minecraft.server.network.ServerCommonPacketListenerImpl").getField("connection"),
                    Class.forName("net.minecraft.network.Connection").getField("channel"));
            try {
                Class<?> bundleC = Class.forName("net.minecraft.network.protocol.game.ClientboundBundlePacket");
                s.newBundle = l.findConstructor(bundleC, MethodType.methodType(void.class, Iterable.class))
                        .asType(MethodType.methodType(Object.class, Iterable.class));
                if (s.newBundle.invokeExact((Iterable<Object>) List.<Object>of()) == null) s.newBundle = null; // proves the call site
            } catch (Throwable ignored) {
                // bundling stays unavailable
            }
            try {
                Class<?> pingC = Class.forName("net.minecraft.network.protocol.common.ClientboundPingPacket");
                s.newPing = l.findConstructor(pingC, MethodType.methodType(void.class, int.class))
                        .asType(MethodType.methodType(Object.class, int.class));
                if (s.newPing.invokeExact(0) == null) s.newPing = null;
            } catch (Throwable ignored) {
                // lag measurement stays unavailable
            }
            return s;
        } catch (Throwable t) {
            return null;
        }
    }

    public boolean pingAvailable() {
        return newPing != null;
    }

    /** Sends a ping; the client answers it from its main thread, i.e. only after everything sent before it has been applied. */
    public boolean sendPing(Object connection, int id) {
        MethodHandle np = newPing;
        if (connection == null || np == null) return false;
        try {
            Object pkt = (Object) np.invokeExact(id);
            Conn c = (Conn) connection;
            if (direct && c.channel() != null) c.channel().writeAndFlush(pkt);
            else send.invokeExact(c.listener(), pkt);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public boolean bundleAvailable() {
        return newBundle != null;
    }

    /** A map update packet (not sent). Null if it could not be built. */
    public Object buildPacket(int mapId, int x, int y, int w, int h, byte[] data) {
        try {
            Object id = (Object) newId.invokeExact(mapId);
            Object patch = (Object) newPatch.invokeExact(x, y, w, h, data);
            return (Object) newPacket.invokeExact(id, (byte) 0, true, (Collection<?>) List.of(), patch);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Sends packets as ONE bundle: the client holds them back until the last one has arrived and then applies them all in
     * the same game task, so no frame is ever drawn with only part of a render job's maps updated (no tearing between tiles).
     */
    public boolean sendBundle(Object connection, List<Object> packets) {
        return sendBundle(connection, packets, null);
    }

    public boolean sendBundle(Object connection, List<Object> packets, Runnable done) {
        MethodHandle nb = newBundle;
        if (connection == null || nb == null) return false;
        if (packets.isEmpty()) return true;
        try {
            Object bundle = (Object) nb.invokeExact((Iterable<Object>) packets);
            Conn c = (Conn) connection;
            if (direct && c.channel() != null) {
                var f = c.channel().writeAndFlush(bundle);
                if (done != null) f.addListener(x0 -> done.run());
            } else {
                send.invokeExact(c.listener(), bundle);
                if (done != null) done.run();
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Looks up what {@link #setFrameItem} needs; false (and the feature stays off) if this server differs. */
    public boolean enableFrameItems() {
        try {
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            Class<?> frameC = Class.forName("net.minecraft.world.entity.decoration.ItemFrame");
            Field acc = frameC.getDeclaredField("DATA_ITEM");
            acc.setAccessible(true);
            Object accessor = acc.get(null);
            Class<?> stackC = Class.forName("net.minecraft.world.item.ItemStack");
            Object empty = stackC.getField("EMPTY").get(null);
            Class<?> dvC = Class.forName("net.minecraft.network.syncher.SynchedEntityData$DataValue");
            Class<?> accC = Class.forName("net.minecraft.network.syncher.EntityDataAccessor");
            MethodHandle create = pub.findStatic(dvC, "create", MethodType.methodType(dvC, accC, Object.class))
                    .asType(MethodType.methodType(Object.class, Object.class, Object.class));
            Class<?> pktC = Class.forName("net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket");
            MethodHandle ctor = pub.findConstructor(pktC, MethodType.methodType(void.class, int.class, List.class))
                    .asType(MethodType.methodType(Object.class, int.class, List.class));
            Class<?> ciC = Class.forName("org.bukkit.craftbukkit.inventory.CraftItemStack");
            MethodHandle copy = pub.findStatic(ciC, "asNMSCopy", MethodType.methodType(stackC, org.bukkit.inventory.ItemStack.class))
                    .asType(MethodType.methodType(Object.class, org.bukkit.inventory.ItemStack.class));
            // prove it by building a packet
            Object dv = (Object) create.invokeExact(accessor, empty);
            if ((Object) ctor.invokeExact(1, List.of(dv)) == null) return false;
            this.itemAccessor = accessor;
            this.emptyStack = empty;
            this.dataValueCreate = create;
            this.newDataPacket = ctor;
            this.asNmsCopy = copy;
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public boolean frameItemsAvailable() {
        return newDataPacket != null;
    }

    /** The server-side form of a Bukkit item, to hand to {@link #setFrameItem} (null if unavailable). */
    public Object nmsItem(org.bukkit.inventory.ItemStack it) {
        try {
            return (Object) asNmsCopy.invokeExact(it);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Changes what ONE viewer sees in an item frame: {@code nmsItem} null = an empty frame (nothing to draw), otherwise that item.
     * A tiny packet, safe from any thread. The entity itself stays tracked, so showing it again costs no spawn.
     */
    public boolean setFrameItem(Object connection, int entityId, Object nmsItem) {
        if (connection == null || newDataPacket == null) return false;
        try {
            Object dv = (Object) dataValueCreate.invokeExact(itemAccessor, nmsItem == null ? emptyStack : nmsItem);
            Object pkt = (Object) newDataPacket.invokeExact(entityId, List.of(dv));
            Conn c = (Conn) connection;
            if (direct && c.channel() != null) c.channel().writeAndFlush(pkt);
            else send.invokeExact(c.listener(), pkt);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Builds (but does not send) a packet to prove every reflective call site matches its handle type. */
    public boolean selfTest() {
        try {
            Object id = (Object) newId.invokeExact(1);
            Object patch = (Object) newPatch.invokeExact(0, 0, 2, 2, new byte[4]);
            Object pkt = (Object) newPacket.invokeExact(id, (byte) 0, true, (Collection<?>) List.of(), patch);
            return pkt != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Captures the player's network connection object (call on the main thread). */
    public Object connectionOf(Player p) {
        try {
            Object listener = (Object) getConnection.invokeExact((Object) getHandle.invokeExact(p));
            Channel ch = null;
            try {
                ch = (Channel) connectionChannel.get(listenerConnection.get(listener));
            } catch (Throwable ignored) {
            }
            return new Conn(listener, ch);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * @param data w*h palette indices (row-major) for the rectangle starting at (x, y)
     * @return false if the packet could not be sent
     */
    public boolean send(Object connection, int mapId, int x, int y, int w, int h, byte[] data) {
        return send(connection, mapId, x, y, w, h, data, null);
    }

    /** @param done run once the packet has been flushed to the socket (immediately when it is queued the slow way) */
    public boolean send(Object connection, int mapId, int x, int y, int w, int h, byte[] data, Runnable done) {
        if (connection == null) return false;
        try {
            Object id = (Object) newId.invokeExact(mapId);
            Object patch = (Object) newPatch.invokeExact(x, y, w, h, data);
            Object pkt = (Object) newPacket.invokeExact(id, (byte) 0, true, (Collection<?>) List.of(), patch);
            Conn c = (Conn) connection;
            if (direct && c.channel() != null) {
                // Paper queues packets sent from other threads until the end of the server tick (20 Hz); writing to the
                // channel ourselves delivers every update immediately.
                var f = c.channel().writeAndFlush(pkt);
                if (done != null) f.addListener(x0 -> done.run());
            } else {
                send.invokeExact(c.listener(), pkt);
                if (done != null) done.run();
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
