package dev.glbbox.box;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelPromise;
import io.netty.channel.ChannelPipeline;
import org.bukkit.entity.Player;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Taps each player's network pipeline just after packet decoding and timestamps every movement packet the moment
 * it arrives (on the Netty I/O thread), instead of when the server happens to process it at the next tick. The
 * exact arrival times let {@link EyePredictor} reconstruct the camera path precisely. Built with reflection on the
 * Mojang-mapped Paper runtime; if anything is missing {@link #create} returns null and the plugin keeps using the
 * tick-based estimate.
 */
public final class MotionTaps {
    public static final String HANDLER_NAME = "glbbox_move";

    /** Per-player state shared between the Netty thread, the main thread and the render scheduler. */
    public static final class Tap {
        public final EyePredictor predictor = new EyePredictor(0.0);
        /** Eye height above the feet position carried by movement packets (updated every tick on the main thread). */
        public volatile double eyeHeight = 1.62;
        volatile double lastX = Double.NaN, lastY, lastZ;
        public volatile long packets, moves;
        public volatile long lastNanos;
        public volatile String lastClass = "-";
        /** Network round trip measured on the Netty thread from keep-alive packets (no tick quantisation); NaN = unknown. */
        public volatile double rttSec = Double.NaN;
        volatile long kaId = Long.MIN_VALUE, kaSent;
        /** When the client's last end-of-tick packet arrived (it sends one per client tick; a stalled client sends none). 0 = never seen. */
        public volatile long lastTickEnd;
        // client lag probe: pings are answered by the client's main thread, so the answer time is how long a map update would wait there
        private static final int PING_TAG = 0x474C0000; // "GL": never the id of a ping somebody else sent
        private final long[] pingSent = new long[64];
        private volatile int pingSeq;
        private volatile long lastPing;
        private volatile double lastLagMs;

        /** Sends a probe when the last one is old enough (call from the render scheduler). */
        public void pingIfDue(long now, FastMapSender fs, Object conn, long everyNanos) {
            if (fs == null || conn == null || now - lastPing < everyNanos) return;
            int seq = pingSeq++;
            pingSent[seq & 63] = now;
            lastPing = now;
            if (!fs.sendPing(conn, PING_TAG | (seq & 0xFFFF))) pingSent[seq & 63] = 0;
        }

        void pong(int id, long now) {
            if ((id & 0xFFFF0000) != PING_TAG) return;
            int slot = id & 63;
            long sent = pingSent[slot];
            if (sent == 0) return;
            pingSent[slot] = 0;
            lastLagMs = (now - sent) * 1e-6;
        }

        /** How far behind the client is: the last answered probe's latency, or the age of the oldest unanswered one if that is longer. */
        public double lagMs(long now) {
            double lag = lastLagMs;
            for (int i = 0; i < pingSent.length; i++) {
                long s = pingSent[i];
                if (s != 0) lag = Math.max(lag, (now - s) * 1e-6);
            }
            return lag;
        }

        public double lastLagMs() {
            return lastLagMs;
        }
    }

    private static final Class<?> PONG = loadClass("net.minecraft.network.protocol.common.ServerboundPongPacket");
    private static final java.lang.reflect.Method PONG_ID = pongId();

    private static java.lang.reflect.Method pongId() {
        try {
            return PONG == null ? null : PONG.getMethod("getId");
        } catch (Throwable t) {
            return null;
        }
    }

    private static final Class<?> TICK_END = loadClass("net.minecraft.network.protocol.game.ServerboundClientTickEndPacket");

    private static Class<?> loadClass(String n) {
        try {
            return Class.forName(n);
        } catch (Throwable t) {
            return null;
        }
    }

    private final Map<UUID, Tap> taps = new ConcurrentHashMap<>();
    private final Logger log;
    private final MethodHandle getHandle, getX, getY, getZ, hasPos;
    private final Field listenerConnection, connectionChannel, playerConnection;
    private final Class<?> moveClass;
    private final Class<?> kaOut, kaIn;
    private final MethodHandle kaOutId, kaInId;

    private MotionTaps(Logger log, MethodHandle getHandle, Field playerConnection, Field listenerConnection,
                       Field connectionChannel, Class<?> moveClass, MethodHandle getX, MethodHandle getY,
                       MethodHandle getZ, MethodHandle hasPos, Class<?> kaOut, Class<?> kaIn,
                       MethodHandle kaOutId, MethodHandle kaInId) {
        this.kaOut = kaOut;
        this.kaIn = kaIn;
        this.kaOutId = kaOutId;
        this.kaInId = kaInId;
        this.log = log;
        this.getHandle = getHandle;
        this.playerConnection = playerConnection;
        this.listenerConnection = listenerConnection;
        this.connectionChannel = connectionChannel;
        this.moveClass = moveClass;
        this.getX = getX;
        this.getY = getY;
        this.getZ = getZ;
        this.hasPos = hasPos;
    }

    public static MotionTaps create(Logger log) {
        try {
            MethodHandles.Lookup l = MethodHandles.publicLookup();
            Class<?> cp = Class.forName("org.bukkit.craftbukkit.entity.CraftPlayer");
            Class<?> sp = Class.forName("net.minecraft.server.level.ServerPlayer");
            Class<?> common = Class.forName("net.minecraft.server.network.ServerCommonPacketListenerImpl");
            Class<?> connection = Class.forName("net.minecraft.network.Connection");
            Class<?> move = Class.forName("net.minecraft.network.protocol.game.ServerboundMovePlayerPacket");
            MethodHandle gh = l.findVirtual(cp, "getHandle", MethodType.methodType(sp))
                    .asType(MethodType.methodType(Object.class, Player.class));
            MethodHandle gx = l.findVirtual(move, "getX", MethodType.methodType(double.class, double.class))
                    .asType(MethodType.methodType(double.class, Object.class, double.class));
            MethodHandle gy = l.findVirtual(move, "getY", MethodType.methodType(double.class, double.class))
                    .asType(MethodType.methodType(double.class, Object.class, double.class));
            MethodHandle gz = l.findVirtual(move, "getZ", MethodType.methodType(double.class, double.class))
                    .asType(MethodType.methodType(double.class, Object.class, double.class));
            MethodHandle hp = l.findVirtual(move, "hasPosition", MethodType.methodType(boolean.class))
                    .asType(MethodType.methodType(boolean.class, Object.class));
            Class<?> kOut = Class.forName("net.minecraft.network.protocol.common.ClientboundKeepAlivePacket");
            Class<?> kIn = Class.forName("net.minecraft.network.protocol.common.ServerboundKeepAlivePacket");
            MethodHandle koId = l.findVirtual(kOut, "getId", MethodType.methodType(long.class))
                    .asType(MethodType.methodType(long.class, Object.class));
            MethodHandle kiId = l.findVirtual(kIn, "getId", MethodType.methodType(long.class))
                    .asType(MethodType.methodType(long.class, Object.class));
            Field f1 = sp.getField("connection");
            Field f2 = common.getField("connection");
            Field f3 = connection.getField("channel");
            return new MotionTaps(log, gh, f1, f2, f3, move, gx, gy, gz, hp, kOut, kIn, koId, kiId);
        } catch (Throwable t) {
            log.info("Packet-arrival tap unavailable (" + t + "); using tick-based eye estimate.");
            return null;
        }
    }

    public Tap tap(UUID id) {
        return taps.get(id);
    }

    public int count() {
        return taps.size();
    }

    /** Installs the tap into the player's pipeline (main thread). @return true on success. */
    public boolean attach(Player p) {
        try {
            Object handle = (Object) getHandle.invokeExact(p);
            Object listener = playerConnection.get(handle);
            Object conn = listenerConnection.get(listener);
            Channel ch = (Channel) connectionChannel.get(conn);
            ChannelPipeline pl = ch.pipeline();
            if (pl.get("packet_handler") == null) {
                log.warning("Packet tap: pipeline of " + p.getName() + " has no packet_handler: " + pl.names());
                return false;
            }
            if (pl.get(HANDLER_NAME) != null) pl.remove(HANDLER_NAME);
            Tap tap = new Tap();
            taps.put(p.getUniqueId(), tap);
            tap.eyeHeight = p.getEyeHeight();
            pl.addBefore("packet_handler", HANDLER_NAME, new MoveTap(tap));
            return true;
        } catch (Throwable t) {
            log.warning("Packet tap could not be installed for " + p.getName() + ": " + t);
            taps.remove(p.getUniqueId());
            return false;
        }
    }

    public void detach(UUID id) {
        taps.remove(id);
    }

    private final class MoveTap extends ChannelDuplexHandler {
        private final Tap tap;

        MoveTap(Tap tap) {
            this.tap = tap;
        }

        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
            try {
                if (kaOut.isInstance(msg)) {
                    tap.kaId = (long) kaOutId.invokeExact(msg);
                    tap.kaSent = System.nanoTime();
                }
            } catch (Throwable ignored) {
            }
            ctx.write(msg, promise);
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
            tap.packets++;
            if (TICK_END != null && TICK_END.isInstance(msg)) tap.lastTickEnd = System.nanoTime();
            if (PONG != null && PONG.isInstance(msg)) {
                try {
                    tap.pong((int) PONG_ID.invoke(msg), System.nanoTime());
                } catch (Throwable ignored) {
                }
            }
            try {
                if (kaIn.isInstance(msg)) {
                    long id = (long) kaInId.invokeExact(msg);
                    if (id == tap.kaId && tap.kaSent != 0) {
                        double rtt = (System.nanoTime() - tap.kaSent) * 1e-9;
                        double old = tap.rttSec;
                        tap.rttSec = Double.isNaN(old) ? rtt : old * 0.5 + rtt * 0.5;
                        tap.kaSent = 0;
                    }
                }
            } catch (Throwable ignored) {
            }
            try {
                if (moveClass.isInstance(msg) && (boolean) hasPos.invokeExact(msg)) {
                    double x = (double) getX.invokeExact(msg, 0.0);
                    double y = (double) getY.invokeExact(msg, 0.0);
                    double z = (double) getZ.invokeExact(msg, 0.0);
                    double now = System.nanoTime() * 1e-9;
                    tap.moves++;
                    tap.lastNanos = System.nanoTime();
                    // a teleport or a big jump breaks the polyline: start a new run
                    double dx = x - tap.lastX, dy = y - tap.lastY, dz = z - tap.lastZ;
                    if (!(dx * dx + dy * dy + dz * dz < 64.0)) tap.predictor.reset();
                    tap.lastX = x;
                    tap.lastY = y;
                    tap.lastZ = z;
                    tap.predictor.add(now, x, y + tap.eyeHeight, z);
                }
            } catch (Throwable ignored) {
                // never let diagnostics break networking
            }
            if (tap.packets % 50 == 1) tap.lastClass = msg.getClass().getSimpleName();
            ctx.fireChannelRead(msg);
        }
    }
}
