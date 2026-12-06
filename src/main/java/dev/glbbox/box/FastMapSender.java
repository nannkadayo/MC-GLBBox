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
            return s;
        } catch (Throwable t) {
            return null;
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
        if (connection == null) return false;
        try {
            Object id = (Object) newId.invokeExact(mapId);
            Object patch = (Object) newPatch.invokeExact(x, y, w, h, data);
            Object pkt = (Object) newPacket.invokeExact(id, (byte) 0, true, (Collection<?>) List.of(), patch);
            Conn c = (Conn) connection;
            if (direct && c.channel() != null) {
                // Paper queues packets sent from other threads until the end of the server tick (20 Hz); writing to the
                // channel ourselves delivers every update immediately.
                c.channel().writeAndFlush(pkt);
            } else {
                send.invokeExact(c.listener(), pkt);
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
