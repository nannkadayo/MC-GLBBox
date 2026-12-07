package dev.glbbox.box;

import dev.glbbox.GlbBoxPlugin;
import dev.glbbox.glb.GlbModel;
import dev.glbbox.glb.GlbPose;
import dev.glbbox.render.FaceGeometry;
import dev.glbbox.render.Placement;
import dev.glbbox.render.FaceView;
import dev.glbbox.render.PatternRenderer;
import dev.glbbox.render.RenderParams;
import dev.glbbox.render.Soup;
import dev.glbbox.render.TileRenderer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Live state of one box: the loaded model, the per-viewer render state and the scheduling of per-player
 * render jobs. Every viewer gets its own projection (computed from that viewer's eye) and its own map data.
 */
public final class BoxRuntime {
    private static final byte[] ZERO = new byte[128 * 128];
    private static final ThreadLocal<TileRenderer> TILE = new ThreadLocal<>();

    public final GlbBoxPlugin plugin;
    public final BoxData data;
    public final MapStore store;

    private final ConcurrentHashMap<UUID, ViewerState> viewers = new ConcurrentHashMap<>();
    private final AtomicBoolean jobRunning = new AtomicBoolean();
    private volatile ModelState ms;
    private GlbModel currentModel;
    private volatile int generation;
    private long lastJobStart;
    private volatile long animAnchor = System.nanoTime();
    private volatile boolean dirty = true;

    // rolling diagnostics (last 240 samples each)
    private final float[] histJobMs = new float[240], histInterval = new float[240], histTick = new float[240], histAge = new float[240];
    private int nJob, nInterval, nTick, nAge;
    private volatile double jobMsEma = 8.0;
    private volatile float phasePose, phaseSoup, phaseRaster;
    private volatile boolean tapActive;
    // self-check of the packet-timeline estimate: each estimate is compared, ~120 ms later, with the camera path that the
    // packets received since then describe (ground truth for where the camera really was)
    private record Pending(MotionTaps.Tap tap, double display, double ex, double ey, double ez) {}
    private final java.util.ArrayDeque<Pending> pending = new java.util.ArrayDeque<>();
    private final float[] histEyeErr = new float[240];
    private final float[] histEyeErrH = new float[240];
    private int nEyeErr;
    private void evaluatePending(double nowS) {
        while (!pending.isEmpty() && pending.peekFirst().display() + 0.12 < nowS) {
            Pending p = pending.pollFirst();
            double[] truth = p.tap().predictor.predict(nowS, p.display() - nowS);
            if (truth == null) continue;
            double dx = truth[0] - p.ex(), dy = truth[1] - p.ey(), dz = truth[2] - p.ez();
            put(histEyeErr, nEyeErr, (float) Math.sqrt(dx * dx + dy * dy + dz * dz));
            put(histEyeErrH, nEyeErr++, (float) Math.sqrt(dx * dx + dz * dz));
        }
    }

    private int lastSsUsed = -1;
    private long lastTickNanos;

    private static synchronized void put(float[] h, int idx, float v) {
        h[idx % h.length] = v;
    }

    public volatile String lastError;
    public volatile long lastJobMillis;
    public volatile int lastTiles;
    public volatile long packetsSent;
    public volatile long fallbackSends;

    /** Immutable-after-build description of the loaded model for this box. */
    public static final class ModelState {
        final GlbModel model;
        final GlbPose pose;
        final Soup soup;
        final GlbModel.Anim anim;
        final double duration;
        final double[] placement;

        ModelState(GlbModel model, GlbPose pose, Soup soup, GlbModel.Anim anim, double[] placement) {
            this.model = model;
            this.pose = pose;
            this.soup = soup;
            this.anim = anim;
            this.duration = anim == null ? 0 : anim.duration;
            this.placement = placement;
        }
    }

    public static final class ViewerState {
        public final UUID id;
        public final byte[][] lastSent;
        final boolean[] needFull;
        final FaceView[] views = new FaceView[FaceGeometry.FACES];
        volatile Object conn;
        volatile boolean removed;
        // main-thread tracking
        double px, py, pz, vx, vy, vz;
        final double[] hist = new double[8 * 4];
        int hi, hn;
        boolean havePrev;
        long prevNanos;
        double lastEx = Double.NaN, lastEy, lastEz;
        float lastLx, lastLy, lastLz;
        int age, sinceRefresh;
        volatile boolean wantsRender = true;
        volatile Sample sample;

        ViewerState(UUID id, FaceGeometry[] geo, int maps) {
            this.id = id;
            this.lastSent = new byte[maps][];
            this.needFull = new boolean[maps];
            for (int i = 0; i < views.length; i++) views[i] = new FaceView(geo[i]);
            Arrays.fill(needFull, true);
        }
    }

    private record EyeSnap(ViewerState vs, double ex, double ey, double ez, float lx, float ly, float lz) {}

    public BoxRuntime(GlbBoxPlugin plugin, BoxData data) {
        this.plugin = plugin;
        this.data = data;
        this.store = new MapStore(this);
        refreshGeometry();
    }

    /** Box face geometry for the current size (and orientation settings). */
    private volatile FaceGeometry[] geo;
    private volatile int[] faceBase;

    public FaceGeometry[] geometry() {
        return geo;
    }

    /** Rebuilds the face geometry (after a size or orientation change) and drops per-viewer state. */
    public void refreshGeometry() {
        FaceGeometry[] g = FaceGeometry.create(data.sx, data.sy, data.sz);
        faceBase = FaceGeometry.faceBase(g);
        geo = g;
        clearViewers();
        dirty = true;
    }

    /** Called by the manager after it changed the box dimensions and re-spawned the frames. */
    public void sizeChanged() {
        generation++;
        refreshGeometry();
        store.attach(world());
        plugin.boxes().requestSave();
        rebuild();
    }

    // ------------------------------------------------------------------ basic accessors

    private boolean attached;

    /** Resolves/creates the maps and starts loading the model once the world is available. */
    public boolean prepare() {
        if (attached) return true;
        World w = world();
        if (w == null) return false;
        if (store.attach(w)) plugin.boxes().requestSave();
        attached = true;
        if (store.replacedExisting) {
            store.replacedExisting = false;
            int n = BoxBuilder.relinkFrames(w, data, store);
            plugin.getLogger().warning("Box '" + data.name + "': some map files were missing; created new maps and re-linked "
                    + n + " frame(s).");
        }
        if (data.model != null && currentModel == null) {
            loadModel(data.model, err -> {
                if (err != null) plugin.getLogger().warning("Box '" + data.name + "': model '" + data.model + "' failed to load: " + err);
            });
        }
        return true;
    }

    public World world() {
        World w = data.worldId != null ? Bukkit.getWorld(data.worldId) : null;
        if (w == null && data.worldName != null) w = Bukkit.getWorld(data.worldName);
        return w;
    }

    public ViewerState viewerState(UUID id) {
        return viewers.get(id);
    }

    public boolean hasModel() {
        return ms != null;
    }

    public GlbModel model() {
        return currentModel;
    }

    public int viewerCount() {
        return viewers.size();
    }

    public void markDirty() {
        dirty = true;
    }

    // ------------------------------------------------------------------ model handling

    /** Loads a GLB asynchronously and installs it. {@code done} gets null on success or an error message. */
    public void loadModel(String file, Consumer<String> done) {
        plugin.models().load(file).whenComplete((model, err) -> plugin.runSync(() -> {
            if (err != null) {
                Throwable c = err.getCause() != null ? err.getCause() : err;
                lastError = c.getMessage();
                if (done != null) done.accept(c.getMessage() == null ? c.toString() : c.getMessage());
                return;
            }
            data.model = file;
            install(model);
            if (done != null) done.accept(null);
        }));
    }

    public void clearModel() {
        data.model = null;
        currentModel = null;
        generation++;
        ms = null;
        clearViewers();
    }

    public void install(GlbModel model) {
        currentModel = model;
        data.baseTime = 0;
        animAnchor = System.nanoTime();
        rebuild();
    }

    /** Re-derives placement / animation selection from the current settings (async). */
    public void rebuild() {
        final GlbModel m = currentModel;
        if (m == null) return;
        final int gen = ++generation;
        plugin.runAsync(() -> {
            try {
                GlbPose pose = new GlbPose(m);
                GlbModel.Anim anim = chooseAnim(m);
                float[] b = "none".equals(data.fit) ? null : pose.bounds(anim, "anim".equals(data.fit) ? 32 : 1);
                double[] placement = computePlacement(b);
                Soup soup = new Soup(m, data.sx, data.sy, data.sz);
                ModelState st = new ModelState(m, pose, soup, anim, placement);
                plugin.runSync(() -> {
                    if (gen != generation) return;
                    ms = st;
                    dirty = true;
                    lastError = null;
                });
            } catch (Throwable t) {
                lastError = t.toString();
                plugin.getLogger().warning("Box '" + data.name + "' build failed: " + t);
            }
        });
    }

    private GlbModel.Anim chooseAnim(GlbModel m) {
        if ("none".equalsIgnoreCase(data.anim) || m.anims.length == 0) return null;
        int i = data.anim == null ? 0 : m.findAnim(data.anim);
        return m.anims[i < 0 ? 0 : i];
    }

    private double[] computePlacement(float[] b) {
        return Placement.compute(b, data.scale, data.fitSize, "ground".equalsIgnoreCase(data.align),
                data.offX, data.offY, data.offZ, data.yaw, data.pitch, data.roll, data.sx, data.sy, data.sz);
    }

    // ------------------------------------------------------------------ animation control

    private double rawTime(long now) {
        return data.baseTime + (data.playing ? (now - animAnchor) * 1e-9 * data.speed : 0.0);
    }

    private double animDuration() {
        ModelState st = ms;
        return st == null ? 0 : st.duration;
    }

    public double currentTime(long now) {
        double d = animDuration();
        if (d <= 0) return 0;
        double t = rawTime(now);
        if (data.loop) {
            t %= d;
            if (t < 0) t += d;
            return t;
        }
        return Math.max(0, Math.min(d, t));
    }

    /** Freeze/restore the animation clock without losing the current position. */
    public void rebase() {
        long now = System.nanoTime();
        data.baseTime = rawTime(now);
        double d = animDuration();
        if (d > 0 && data.loop) {
            data.baseTime %= d;
            if (data.baseTime < 0) data.baseTime += d;
        }
        animAnchor = now;
    }

    public void setPlaying(boolean play) {
        rebase();
        data.playing = play;
        dirty = true;
    }

    public void seek(double seconds) {
        data.baseTime = seconds;
        animAnchor = System.nanoTime();
        dirty = true;
    }

    public void setSpeed(double speed) {
        rebase();
        data.speed = speed;
        dirty = true;
    }

    public void setLoop(boolean loop) {
        rebase();
        data.loop = loop;
        dirty = true;
    }

    // ------------------------------------------------------------------ viewer management

    public void clearViewers() {
        for (Iterator<ViewerState> it = viewers.values().iterator(); it.hasNext(); ) {
            releaseViewer(it.next());
            it.remove();
        }
    }

    public void removeViewer(UUID id) {
        ViewerState vs = viewers.remove(id);
        if (vs != null) vs.removed = true;
    }

    private void releaseViewer(ViewerState vs) {
        vs.removed = true;
        FastMapSender fs = plugin.fastSender();
        Player p = Bukkit.getPlayer(vs.id);
        for (int idx = 0; idx < vs.lastSent.length; idx++) {
            if (vs.lastSent[idx] == null) continue;
            vs.lastSent[idx] = null;
            if (p == null || !p.isOnline()) continue;
            if (fs != null && vs.conn != null && fs.send(vs.conn, data.mapIds[idx], 0, 0, 128, 128, ZERO)) continue;
            store.sendFull(p, idx, null);
        }
    }

    public void shutdown() {
        generation++;
        clearViewers();
    }

    // ------------------------------------------------------------------ per-tick scheduling (main thread)

    public void tick(long nowNanos) {
        World w = world();
        if (w == null || !w.isChunkLoaded(data.ix >> 4, data.iz >> 4)) {
            if (!viewers.isEmpty()) clearViewers();
            return;
        }
        if (lastTickNanos != 0) put(histTick, nTick++, (nowNanos - lastTickNanos) / 1e6f);
        lastTickNanos = nowNanos;
        ModelState state = ms;
        RenderConfig cfg = plugin.cfg();
        double cx = data.ix + data.sx / 2.0, cy = data.iy + data.sy / 2.0, cz = data.iz + data.sz / 2.0;
        List<EyeSnap> eyes = new ArrayList<>();
        List<UUID> present = new ArrayList<>();
        double nearest = Double.MAX_VALUE;
        boolean need = dirty;
        FastMapSender fs = plugin.fastSender();

        if (state != null || data.debug) {
            for (Player p : w.getPlayers()) {
                Location el = p.getEyeLocation();
                double dx = el.getX() - cx, dy = el.getY() - cy, dz = el.getZ() - cz;
                double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
                if (dist > cfg.viewDistance) continue;
                ViewerState vs = viewers.computeIfAbsent(p.getUniqueId(), k -> new ViewerState(k, geo, faceBase[FaceGeometry.FACES]));
                if (fs != null) vs.conn = fs.connectionOf(p);
                MotionTaps taps = plugin.taps();
                MotionTaps.Tap tp = taps == null ? null : taps.tap(p.getUniqueId());
                if (tp != null) tp.eyeHeight = p.getEyeHeight();
                present.add(vs.id);
                nearest = Math.min(nearest, dist);

                double ex = el.getX(), ey = el.getY(), ez = el.getZ();
                double jump = Math.abs(ex - vs.px) + Math.abs(ey - vs.py) + Math.abs(ez - vs.pz);
                if (vs.havePrev && jump > 10) { vs.hn = 0; vs.vx = vs.vy = vs.vz = 0; }
                // position history (ring of 8 samples); velocity = displacement over the last ~0.2-0.4 s,
                // which is far less noisy than a per-tick difference (movement packets are not tick-aligned)
                int slot = vs.hi & 7;
                vs.hist[slot * 4] = nowNanos * 1e-9;
                vs.hist[slot * 4 + 1] = ex;
                vs.hist[slot * 4 + 2] = ey;
                vs.hist[slot * 4 + 3] = ez;
                vs.hi++;
                if (vs.hn < 8) vs.hn++;
                double mvx = 0, mvy = 0, mvz = 0;
                int ref = -1;
                for (int k = 1; k < vs.hn; k++) {
                    int idx = (vs.hi - 1 - k) & 7;
                    ref = idx;
                    if (nowNanos * 1e-9 - vs.hist[idx * 4] >= 0.2) break;
                }
                if (ref >= 0) {
                    double dt = nowNanos * 1e-9 - vs.hist[ref * 4];
                    if (dt > 0.08) {
                        mvx = (ex - vs.hist[ref * 4 + 1]) / dt;
                        mvy = (ey - vs.hist[ref * 4 + 2]) / dt;
                        mvz = (ez - vs.hist[ref * 4 + 3]) / dt;
                    }
                }
                vs.vx += (mvx - vs.vx) * 0.4;
                vs.vy += (mvy - vs.vy) * 0.4;
                vs.vz += (mvz - vs.vz) * 0.4;
                vs.px = ex; vs.py = ey; vs.pz = ez;
                vs.prevNanos = nowNanos;
                vs.havePrev = true;
                double pex = ex, pey = ey, pez = ez;
                if (cfg.predictionEnabled) {
                    // The client camera is interpolated between the last two ticks, i.e. it shows the position of
                    // ~one tick ago; the newest packet is on average ~half a tick old, and the map takes one
                    // round trip (ping) to arrive. Net lead is therefore about (ping - ~12 ms), not +1 tick.
                    double ticks = cfg.predictionTicks + (cfg.pingCompensation ? Math.max(0, p.getPing()) / 50.0 : 0.0);
                    ticks = Math.max(-1.0, Math.min(ticks, cfg.predictionMaxTicks));
                    double lead = ticks * 0.05;
                    double ox = vs.vx * lead, oy = vs.vy * lead, oz = vs.vz * lead;
                    double ol = Math.sqrt(ox * ox + oy * oy + oz * oz);
                    if (ol > 1.5) { double k = 1.5 / ol; ox *= k; oy *= k; oz *= k; }
                    pex += ox; pey += oy; pez += oz;
                }
                Vector dir = el.getDirection();
                vs.sample = new Sample(nowNanos, ex, ey, ez, (float) dir.getX(), (float) dir.getY(), (float) dir.getZ(),
                        vs.vx, vs.vy, vs.vz, Math.max(0, p.getPing()), dist);
                eyes.add(new EyeSnap(vs, pex - data.ix, pey - data.iy, pez - data.iz,
                        (float) dir.getX(), (float) dir.getY(), (float) dir.getZ()));

                vs.age++;
                vs.sinceRefresh++;
                if (vs.sinceRefresh >= cfg.refreshTicks || vs.age == 10 || vs.age == 25) {
                    vs.sinceRefresh = 0;
                    Arrays.fill(vs.needFull, true);
                    vs.wantsRender = true;
                }
            }
        }
        // viewers that left the range: clear their maps once and forget them
        for (Iterator<Map.Entry<UUID, ViewerState>> it = viewers.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, ViewerState> e = it.next();
            if (!present.contains(e.getKey())) {
                releaseViewer(e.getValue());
                it.remove();
            }
        }
        if (eyes.isEmpty()) return;

        if (data.debug) {
            for (EyeSnap e : eyes) {
                for (FaceGeometry g : geo) {
                    for (int tile = 0; tile < g.tiles(); tile++) {
                        handleTile(e.vs, faceBase[g.index] + tile, PatternRenderer.tile(g.index, tile));
                    }
                }
            }
            return;
        }
        return;
    }

    /** Immutable eye sample taken on the main thread; the render scheduler extrapolates from it. */
    private record Sample(long nanos, double ex, double ey, double ez, float lx, float ly, float lz,
                          double vx, double vy, double vz, double ping, double dist) {}

    /**
     * Runs ~170x/s on the render scheduler thread (not tied to server ticks). Starts a render job when one is
     * due, using each viewer's eye extrapolated from the last main-thread sample, so maps can be refreshed
     * faster than the 20 Hz at which the server learns the player's position.
     */
    public void fastTick(long now) {
        if (data.debug || jobRunning.get() || viewers.isEmpty()) return;
        final ModelState state = ms;
        if (state == null) return;
        RenderConfig cfg = plugin.cfg();
        List<EyeSnap> eyes = new ArrayList<>();
        double nearest = Double.MAX_VALUE, maxSpeed = 0;
        boolean usingTap = false;
        for (ViewerState vs : viewers.values()) {
            Sample sm = vs.sample;
            if (sm == null || vs.removed || now - sm.nanos > 500_000_000L) continue;
            MotionTaps tapsNow = plugin.taps();
            MotionTaps.Tap tap = tapsNow == null ? null : tapsNow.tap(vs.id);
            double[] exact = null;
            if (cfg.predictionEnabled && tap != null) {
                double nowS = now * 1e-9;
                // image shows up after: render time + half a display frame + the network round trip
                // Player#getPing() is measured when the server *processes* the keep-alive (once per tick) and is
                // therefore inflated by up to 50 ms even on localhost; the tap measures the real round trip.
                double rtt = !cfg.pingCompensation ? 0.0 : !Double.isNaN(tap.rttSec) ? tap.rttSec
                        : Math.max(0, sm.ping * 1e-3 - 0.025);
                double lead = jobMsEma * 1e-3 + 0.008 + rtt + cfg.tapOffsetTicks * 0.05;
                exact = tap.predictor.predict(nowS, lead);
                evaluatePending(nowS);
                if (exact != null) {
                    pending.addLast(new Pending(tap, nowS + lead, exact[0], exact[1], exact[2]));
                    if (pending.size() > 64) pending.pollFirst();
                }
            }
            if (exact != null) {
                usingTap = true;
                eyes.add(new EyeSnap(vs, exact[0] - data.ix, exact[1] - data.iy, exact[2] - data.iz, sm.lx, sm.ly, sm.lz));
                nearest = Math.min(nearest, sm.dist);
                maxSpeed = Math.max(maxSpeed, Math.sqrt(sm.vx * sm.vx + sm.vy * sm.vy + sm.vz * sm.vz));
                continue;
            }
            double t = 0;
            if (cfg.predictionEnabled) {
                double ticks = cfg.predictionTicks + (cfg.pingCompensation ? Math.max(0, sm.ping) / 50.0 : 0.0);
                ticks = Math.max(-1.0, Math.min(ticks, cfg.predictionMaxTicks));
                // the image shows up ~one job duration after it was started: extrapolate to that moment
                t = Math.max(-0.1, Math.min(0.4, (now - sm.nanos) * 1e-9 + ticks * 0.05 + jobMsEma * 1e-3));
            }
            double ox = sm.vx * t, oy = sm.vy * t, oz = sm.vz * t;
            double ol = Math.sqrt(ox * ox + oy * oy + oz * oz);
            if (ol > 1.5) { double k = 1.5 / ol; ox *= k; oy *= k; oz *= k; }
            eyes.add(new EyeSnap(vs, sm.ex + ox - data.ix, sm.ey + oy - data.iy, sm.ez + oz - data.iz, sm.lx, sm.ly, sm.lz));
            nearest = Math.min(nearest, sm.dist);
            maxSpeed = Math.max(maxSpeed, Math.sqrt(sm.vx * sm.vx + sm.vy * sm.vy + sm.vz * sm.vz));
        }
        if (eyes.isEmpty()) return;
        tapActive = usingTap;

        int fps = data.fps > 0 ? data.fps : cfg.fps;
        double interval = 1e9 / Math.max(1, fps) * cfg.lodDivisorFor(nearest);
        if (now - lastJobStart < interval * 0.85) return;

        int baseSs = data.ss > 0 ? Math.max(1, Math.min(4, data.ss)) : cfg.supersampling;
        final int ssNow = (cfg.motionSupersampling > 0 && maxSpeed > cfg.motionSpeed) ? Math.min(baseSs, cfg.motionSupersampling) : baseSs;
        boolean need = dirty || ssNow != lastSsUsed || (state.anim != null && state.duration > 0 && data.playing
                && (data.loop || rawTime(now) < state.duration + 0.25));
        for (EyeSnap e : eyes) {
            ViewerState vs = e.vs;
            if (vs.wantsRender) need = true;
            double d = Math.abs(e.ex - vs.lastEx) + Math.abs(e.ey - vs.lastEy) + Math.abs(e.ez - vs.lastEz);
            double dot = e.lx * vs.lastLx + e.ly * vs.lastLy + e.lz * vs.lastLz;
            if (Double.isNaN(vs.lastEx) || d > 0.004 || dot < 0.9998) need = true;
        }
        if (!need) return;

        final double time = currentTime(now);
        final RenderParams rp = buildParams();
        rp.ss = ssNow;
        lastSsUsed = ssNow;
        put(histInterval, nInterval++, lastJobStart == 0 ? 0f : (now - lastJobStart) / 1e6f);
        final int gen = generation;
        for (EyeSnap e : eyes) {
            ViewerState vs = e.vs;
            vs.lastEx = e.ex; vs.lastEy = e.ey; vs.lastEz = e.ez;
            vs.lastLx = e.lx; vs.lastLy = e.ly; vs.lastLz = e.lz;
            vs.wantsRender = false;
        }
        dirty = false;
        lastJobStart = now;
        jobRunning.set(true);
        plugin.coordinators().execute(() -> runJob(state, time, eyes, rp, gen));
    }

    private RenderParams buildParams() {
        RenderConfig cfg = plugin.cfg();
        RenderParams p = cfg.toParams();
        if (data.ss > 0) p.ss = Math.max(1, Math.min(4, data.ss));
        p.ditherScale = (float) data.dither;
        p.background = data.background >= 0 ? plugin.palette().nearestRgb(data.background) : -1;
        return p;
    }

    // ------------------------------------------------------------------ render job (worker threads)

    private void runJob(ModelState st, double time, List<EyeSnap> eyes, RenderParams rp, int gen) {
        long t0 = System.nanoTime();
        try {
            long p0 = System.nanoTime();
            st.pose.evaluate(st.anim, time, st.placement, st.soup.pos, st.soup.nrm);
            long p1 = System.nanoTime();
            st.soup.build();
            long p2 = System.nanoTime();
            phasePose = (p1 - p0) / 1e6f;
            phaseSoup = (p2 - p1) / 1e6f;
            final double cone = Math.toRadians(plugin.cfg().coneDegrees);
            final FaceGeometry[] gg = geo;
            final int[] fb = faceBase;
            List<ForkJoinTask<?>> faceTasks = new ArrayList<>();
            int[] tileCount = {0};
            final java.util.concurrent.ConcurrentLinkedQueue<Patch> patches = new java.util.concurrent.ConcurrentLinkedQueue<>();
            for (EyeSnap e : eyes) {
                final ViewerState vs = e.vs;
                for (FaceGeometry g : gg) {
                    final FaceView fv = vs.views[g.index];
                    if (fv.g.tiles() != g.tiles() || vs.lastSent.length != fb[FaceGeometry.FACES]) continue;
                    boolean front = fv.setup(e.ex, e.ey, e.ez);
                    if (!front) {
                        for (int tile = 0; tile < g.tiles(); tile++) {
                            int idx = fb[g.index] + tile;
                            if (vs.lastSent[idx] != null) { Patch bp = prepareTile(vs, idx, null); if (bp != null) patches.add(bp); }
                        }
                        continue;
                    }
                    final boolean[] wanted = fv.visibleTiles(e.lx, e.ly, e.lz, cone);
                    if (wanted == null) continue;
                    for (boolean w : wanted) if (w) tileCount[0]++;
                    faceTasks.add(ForkJoinTask.adapt(() -> {
                        fv.project(st.soup);
                        fv.bin(st.soup, wanted);
                        List<ForkJoinTask<?>> tiles = new ArrayList<>(16);
                        for (int tile = 0; tile < g.tiles(); tile++) {
                            if (!wanted[tile]) continue;
                            final int tl = tile;
                            tiles.add(ForkJoinTask.adapt(() -> {
                                TileRenderer tr = TILE.get();
                                if (tr == null) {
                                    tr = new TileRenderer(plugin.palette());
                                    TILE.set(tr);
                                }
                                byte[] d = tr.render(fv, tl, st.soup, rp);
                                if (gen == generation) { Patch tp = prepareTile(vs, fb[g.index] + tl, d); if (tp != null) patches.add(tp); }
                            }));
                        }
                        ForkJoinTask.invokeAll(tiles);
                    }));
                }
            }
            for (ForkJoinTask<?> t : faceTasks) plugin.workers().execute(t);
            for (ForkJoinTask<?> t : faceTasks) t.join();
            phaseRaster = (System.nanoTime() - p2) / 1e6f;
            // all tiles of this frame go out back-to-back so the client applies them in the same render frame
            for (Patch p : patches) sendPatch(p);
            lastTiles = tileCount[0];
            lastError = null;
        } catch (Throwable t) {
            lastError = t.toString();
            plugin.getLogger().warning("Render job failed for box '" + data.name + "': " + t);
        } finally {
            lastJobMillis = (System.nanoTime() - t0) / 1_000_000L;
            put(histJobMs, nJob++, (System.nanoTime() - t0) / 1e6f);
            jobMsEma = jobMsEma * 0.8 + ((System.nanoTime() - t0) / 1e6) * 0.2;
            jobRunning.set(false);
        }
    }

    // ------------------------------------------------------------------ tile delivery

    /** A ready-to-send map update (computed on worker threads, sent together in one burst). */
    private static final class Patch {
        final ViewerState vs;
        final int idx, x, y, w, h;
        final byte[] payload;

        Patch(ViewerState vs, int idx, int x, int y, int w, int h, byte[] payload) {
            this.vs = vs; this.idx = idx; this.x = x; this.y = y; this.w = w; this.h = h; this.payload = payload;
        }
    }

    /** Diff + immediate send (main-thread callers such as the debug pattern). */
    void handleTile(ViewerState vs, int idx, byte[] d) {
        Patch p = prepareTile(vs, idx, d);
        if (p != null) sendPatch(p);
    }

    /**
     * Diffs a freshly rendered tile against what the viewer's client currently shows and builds the
     * changed-rectangle payload. {@code d == null} means "fully transparent". Thread-safe per (viewer, idx).
     */
    private Patch prepareTile(ViewerState vs, int idx, byte[] d) {
        if (vs.removed) return null;
        byte[] last = vs.lastSent[idx];
        boolean full = vs.needFull[idx];
        if (d == null && last == null) {
            vs.needFull[idx] = false;
            return null;
        }
        if (!full && Arrays.equals(d, last)) return null;
        byte[] a = last == null ? ZERO : last;
        byte[] b = d == null ? ZERO : d;
        int x0 = 0, y0 = 0, w = 128, h = 128;
        byte[] payload = b;
        if (!full) {
            int minX = 128, minY = 128, maxX = -1, maxY = -1;
            for (int y = 0; y < 128; y++) {
                int row = y * 128;
                for (int x = 0; x < 128; x++) {
                    if (a[row + x] != b[row + x]) {
                        if (x < minX) minX = x;
                        if (x > maxX) maxX = x;
                        if (y < minY) minY = y;
                        maxY = y;
                    }
                }
            }
            if (maxX < 0) return null;
            x0 = minX; y0 = minY; w = maxX - minX + 1; h = maxY - minY + 1;
            if (w != 128 || h != 128) {
                payload = new byte[w * h];
                for (int y = 0; y < h; y++) System.arraycopy(b, (y0 + y) * 128 + x0, payload, y * w, w);
            }
        }
        vs.lastSent[idx] = d;
        vs.needFull[idx] = false;
        return new Patch(vs, idx, x0, y0, w, h, payload);
    }

    private void sendPatch(Patch p) {
        ViewerState vs = p.vs;
        if (vs.removed) return;
        FastMapSender fs = plugin.fastSender();
        Object conn = vs.conn;
        if (fs != null && conn != null && fs.send(conn, data.mapIds[p.idx], p.x, p.y, p.w, p.h, p.payload)) {
            packetsSent++;
            return;
        }
        fallbackSends++;
        final int fi = p.idx;
        plugin.runSync(() -> {
            Player pl = Bukkit.getPlayer(vs.id);
            if (pl != null && pl.isOnline() && !vs.removed) store.sendFull(pl, fi, null);
        });
    }

    // ------------------------------------------------------------------ snapshot (debug / offline check)

    /**
     * Renders the faces visible from a world-space eye position into PNG files (runs the same pipeline as a
     * live viewer, but on private pose/soup buffers). Call from an async thread.
     */
    public List<java.io.File> snapshot(double wx, double wy, double wz, java.io.File dir) throws java.io.IOException {
        ModelState st = ms;
        if (st == null) throw new java.io.IOException("モデルが割り当てられていません");
        GlbPose pose = new GlbPose(st.model);
        Soup soup = new Soup(st.model, data.sx, data.sy, data.sz);
        pose.evaluate(st.anim, currentTime(System.nanoTime()), st.placement, soup.pos, soup.nrm);
        soup.build();
        RenderParams rp = buildParams();
        return dev.glbbox.render.Snapshot.render(soup, geo, wx - data.ix, wy - data.iy, wz - data.iz, rp, plugin.palette(),
                dir, data.name);
    }

    private static String summary(String name, float[] h, int n) {
        return summary(name, h, n, "%.1f", "ms");
    }

    private static String summary(String name, float[] h, int n, String fmt, String unit) {
        int c = Math.min(n, h.length);
        if (c == 0) return name + ": (no data)";
        float[] a = java.util.Arrays.copyOf(h, c);
        java.util.Arrays.sort(a);
        double sum = 0;
        for (float v : a) sum += v;
        return String.format("%s: avg " + fmt + "  p50 " + fmt + "  p95 " + fmt + "  max " + fmt + " %s (n=%d)", name, sum / c, a[c / 2], a[Math.min(c - 1, (int) (c * 0.95))], a[c - 1], unit, c);
    }

    /** Rolling timing diagnostics: how regular the updates are (irregular intervals show up as jitter). */
    public List<String> statsLines() {
        List<String> l = new ArrayList<>();
        l.add(summary("render job time    ", histJobMs, nJob));
        l.add(summary("job start interval  ", histInterval, nInterval));
        l.add(summary("server tick interval", histTick, nTick));
        l.add(String.format("last job phases: pose %.1f ms (serial)  clip %.1f ms (serial)  project+raster %.1f ms (parallel)", phasePose, phaseSoup, phaseRaster));
        for (ViewerState vs : viewers.values()) {
            MotionTaps tt = plugin.taps();
            MotionTaps.Tap tp = tt == null ? null : tt.tap(vs.id);
            Player pp = Bukkit.getPlayer(vs.id);
            if (tp != null && pp != null) l.add(String.format("ping: Player#getPing()=%d ms (tick-quantised)  measured network RTT=%s", pp.getPing(), Double.isNaN(tp.rttSec) ? "n/a yet (needs a keep-alive, ~15 s)" : String.format("%.1f ms", tp.rttSec * 1000)));
            if (tp != null) l.add(String.format("tap: packets=%d moves=%d lastMove=%.0fms ago ready=%s lastClass=%s", tp.packets, tp.moves, (System.nanoTime() - tp.lastNanos) / 1e6, tp.predictor.ready(System.nanoTime() * 1e-9), tp.lastClass));
        }
        l.add(summary("eye estimate error 3D        ", histEyeErr, nEyeErr, "%.3f", "blocks"));
        l.add(summary("eye estimate error horizontal", histEyeErrH, nEyeErr, "%.3f", "blocks"));
        l.add("eye source: " + (tapActive ? "packet-arrival timeline (exact)" : "tick samples + velocity (fallback)"));
        l.add("supersampling now=" + lastSsUsed + " (motion mode lowers it above " + plugin.cfg().motionSpeed + " blocks/s)  jobEma=" + String.format("%.1f", jobMsEma) + "ms");
        l.add("viewers=" + viewers.size() + " tiles/job=" + lastTiles + " packets=" + packetsSent + " fallbackSends=" + fallbackSends);
        return l;
    }

    // ------------------------------------------------------------------ info

    public List<String> describe() {
        List<String> l = new ArrayList<>();
        ModelState st = ms;
        l.add("world=" + data.worldName + " origin=" + data.ix + "," + data.iy + "," + data.iz + " size=" + data.sx + "x" + data.sy + "x" + data.sz
                + " maps=" + data.mapCount() + " cube=" + data.material);
        l.add("model=" + (data.model == null ? "(none)" : data.model)
                + (currentModel != null ? " tris=" + currentModel.triCount + " verts=" + currentModel.vertexCount
                + " anims=" + currentModel.anims.length : ""));
        if (st != null) {
            l.add("animation=" + (st.anim == null ? "(static)" : st.anim.name + " " + String.format("%.2fs", st.duration))
                    + " playing=" + data.playing + " loop=" + data.loop + " speed=" + data.speed
                    + " t=" + String.format("%.2f", currentTime(System.nanoTime())));
        }
        l.add("fit=" + data.fit + " size=" + (data.fitSize > 0 ? String.valueOf(data.fitSize) : "auto") + " scale=" + data.scale + " align=" + data.align
                + " offset=" + data.offX + "," + data.offY + "," + data.offZ
                + " rotation=" + data.yaw + "," + data.pitch + "," + data.roll);
        l.add("ss=" + (data.ss > 0 ? data.ss : plugin.cfg().supersampling) + " dither=" + data.dither
                + " fps=" + (data.fps > 0 ? data.fps : plugin.cfg().fps)
                + " background=" + (data.background < 0 ? "transparent" : String.format("#%06X", data.background)));
        l.add("viewers=" + viewers.size() + " lastJob=" + lastJobMillis + "ms tiles=" + lastTiles
                + " packets=" + packetsSent + " fallbackSends=" + fallbackSends
                + (lastError != null ? " ERROR=" + lastError : ""));
        return l;
    }
}
