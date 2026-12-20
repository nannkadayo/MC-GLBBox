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
import org.bukkit.entity.Entity;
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
    /** Smoothed number of map updates (patches) one render job sends. */
    private volatile double patchEma;
    private long statsPackets, statsNanos;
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

    /** What a LOD level needs that does not depend on the viewer (cached per span; dropped when the geometry changes). */
    private static final class LodShared {
        final int key;           // the cache key: the span (MIXED-LOD: a mixed level's key, see MixedLod)
        final int span;
        final FaceGeometry[] geo;
        final int[] base;
        final int[] fineIdx;     // coarse map index -> index of the (fine) map that stands in for it
        final boolean[] isRep;   // fine map index -> does it stand in for a coarse map?
        final byte[][] control;  // fine map index -> header pixels (null if it does not stand in)

        LodShared(int key, int span, FaceGeometry[] geo, int[] base, int[] fineIdx, boolean[] isRep, byte[][] control) {
            this.key = key; this.span = span; this.geo = geo; this.base = base; this.fineIdx = fineIdx; this.isRep = isRep; this.control = control;
        }
    }

    /** One viewer's view of a LOD level: shared tables plus the viewer's own per-face projection buffers. */
    static final class Lod {
        final int key;
        final int span;
        final FaceGeometry[] geo;
        final int[] base;
        final int[] fineIdx;
        final boolean[] isRep;
        final byte[][] control;
        final FaceView[] views = new FaceView[FaceGeometry.FACES];

        Lod(LodShared s) {
            this.key = s.key; this.span = s.span; this.geo = s.geo; this.base = s.base; this.fineIdx = s.fineIdx; this.isRep = s.isRep; this.control = s.control;
            for (int i = 0; i < views.length; i++) views[i] = new FaceView(s.geo[i]);
        }

        /** FOCUS: a level made of the windows of one viewer's plans (see {@link Focus}); the faces without a plan keep their geometry. */
        Lod(FaceGeometry[] geo, int[] base, int[] fineIdx, boolean[] isRep, byte[][] control) {
            this.key = -1; this.span = 1; this.geo = geo; this.base = base; this.fineIdx = fineIdx; this.isRep = isRep; this.control = control;
            for (int i = 0; i < views.length; i++) views[i] = new FaceView(geo[i]);
        }
    }

    private final java.util.concurrent.ConcurrentHashMap<Integer, LodShared> lodCache = new java.util.concurrent.ConcurrentHashMap<>();

    private LodShared lodShared(int span) {
        return lodCache.computeIfAbsent(span, s -> {
            if (MixedLod.isKey(s)) { // MIXED-LOD
                MixedLod.Tables t = MixedLod.build(data.sx, data.sy, data.sz, geo, faceBase, data.density, MixedLod.farOf(s));
                return new LodShared(s, t.span(), t.geo(), t.base(), t.fineIdx(), t.isRep(), t.control());
            }
            int n = data.density;
            FaceGeometry[] cg = FaceGeometry.create(data.sx, data.sy, data.sz, n / s);
            int[] cb = FaceGeometry.faceBase(cg);
            int[][] hdr = dev.glbbox.render.ControlBlock.lodHeaders(cg, cb, s, n);
            FaceGeometry[] fine = geo;
            int[] fb = faceBase;
            int[] fineIdx = new int[cb[FaceGeometry.FACES]];
            boolean[] isRep = new boolean[fb[FaceGeometry.FACES]];
            byte[][] control = new byte[fb[FaceGeometry.FACES]][];
            for (FaceGeometry g : cg) {
                for (int t = 0; t < g.tiles(); t++) {
                    int tr = t / g.cols, tc = t % g.cols;
                    int fi = fb[g.index] + (tr * s) * fine[g.index].cols + tc * s;
                    int ci = cb[g.index] + t;
                    fineIdx[ci] = fi;
                    isRep[fi] = true;
                    int[] h = hdr[ci];
                    control[fi] = dev.glbbox.render.ControlBlock.pixels(h[0], h[1], h[2], h[3], h[4]);
                }
            }
            return new LodShared(s, s, cg, cb, fineIdx, isRep, control);
        });
    }

    /** Largest divisor of the grid size n that is at most x and at most cap (at least 1). */
    private int bestSpan(double x, int cap) {
        int best = 1;
        for (int s = 2; s <= Math.min(cap, data.density); s++) if (data.density % s == 0 && s <= x) best = s;
        return best;
    }

    /** Dynamic quality of this box: the largest span a far viewer may get (density / dynamicMin), or 1 when the box is not dynamic. */
    public int dynamicMaxSpan() {
        int lo = data.dynamicMin;
        return lo >= 1 && lo < data.density && data.density % lo == 0 ? data.density / lo : 1;
    }

    /**
     * Blocks of distance per step of span. A dynamic box with a set distance D reaches its far quality (span {@code dyn}) at D blocks, so
     * the step is D / dyn; otherwise render.lod-step applies.
     */
    private double lodStepOf(int dyn) {
        return dyn > 1 && data.dynamicDist > 0 ? Math.max(0.1, data.dynamicDist / dyn) : plugin.cfg().lodStep;
    }

    /** Distance (blocks from the surface) at which a dynamic box gets its far quality; 0 when the box is not dynamic. */
    public double dynamicDistance() {
        int dyn = dynamicMaxSpan();
        if (MixedLod.applies(data)) return mixedDistance(); // MIXED-LOD
        return dyn > 1 ? lodStepOf(dyn) * dyn : 0;
    }

    /** Is dynamic quality set on this box (a dividing pair, or a mixed one)? */
    public boolean dynamicActive() {
        return dynamicMaxSpan() > 1 || MixedLod.applies(data); // MIXED-LOD
    }

    /** MIXED-LOD: blocks from the surface at which a mixed pair switches to its far level. */
    private double mixedDistance() {
        if (data.dynamicDist > 0) return data.dynamicDist;
        return plugin.cfg().lodStep * ((data.density + data.dynamicMin - 1) / data.dynamicMin);
    }

    /** opt lodtrace: opens a 4 s logging window for this viewer around a level switch. */
    private void traceOpen(ViewerState vs, String what) {
        if (!plugin.cfg().lodTrace) return;
        vs.traceUntil = System.nanoTime() + 4_000_000_000L;
        plugin.getLogger().info("[lodtrace] " + data.name + ": " + what);
    }

    private boolean tracing(ViewerState vs) {
        return plugin.cfg().lodTrace && System.nanoTime() < vs.traceUntil;
    }

    private void trace(ViewerState vs, String what) {
        if (tracing(vs)) plugin.getLogger().info("[lodtrace]   " + what);
    }

    /** Seconds ahead the viewer's closing speed is projected when deciding to go finer: the finer level is prepared before it is needed. */
    private static final double LOD_LEAD_S = 0.5;
    /** Ticks the preparation of a finer level may take before it is committed anyway. */
    private static final int LOD_PREP_MAX_TICKS = 60;

    /**
     * Main thread: picks the level of detail for a viewer from its distance to the box surface (with hysteresis).
     * Getting finer is done in two steps so the picture never breaks: first the frames the finer level needs are shown (their maps are
     * still blank, so nothing changes on screen); only when they are there is the level switched and all pictures sent in one bundle.
     * Getting coarser switches at once, and the maps that stop standing in are blanked in the same bundle as the new pictures.
     */
    private void updateLod(ViewerState vs, double surfaceDist) {
        RenderConfig cfg = plugin.cfg();
        long nowN = System.nanoTime();
        if (!Double.isNaN(vs.lastSurf) && nowN > vs.lastSurfNanos) {
            double v = (vs.lastSurf - surfaceDist) / ((nowN - vs.lastSurfNanos) / 1e9); // blocks/s towards the box
            vs.closing = vs.closing * 0.7 + Math.max(0.0, Math.min(12.0, v)) * 0.3;
        }
        vs.lastSurf = surfaceDist;
        vs.lastSurfNanos = nowN;
        if (vs.transActive) return; // LOD-SPREAD: the last switch is still being rolled out; the next one waits for it
        int cur = vs.lod == null ? 1 : vs.lod.key;
        int tgt = vs.prepSpan > 0 ? vs.prepSpan : cur; // the level the viewer is heading for
        int want = tgt;
        int dyn = dynamicMaxSpan(); // dynamic boxes switch their quality by distance whatever render.lod says
        boolean mixed = MixedLod.applies(data); // MIXED-LOD
        boolean on = !(data.density <= 1 || !(dyn > 1 || mixed || cfg.lodEnabled) || !cfg.hideEmptyFrames || data.debug || focusActive());
        if (!on) {
            want = 1;
        } else if (mixed) { // MIXED-LOD
            double de = Math.max(0.0, surfaceDist - LOD_LEAD_S * vs.closing);
            want = MixedLod.want(tgt, MixedLod.keyFor(data.dynamicMin), mixedDistance(), surfaceDist, de);
        } else {
            double step = lodStepOf(dyn);
            int cap = dyn > 1 ? dyn : data.density;
            int a = bestSpan(surfaceDist / step, cap);
            if (a > tgt) {
                int b = bestSpan(surfaceDist * 0.92 / step, cap);
                if (b > tgt) want = b;
            } else {
                double de = Math.max(0.0, surfaceDist - LOD_LEAD_S * vs.closing); // a fast approach counts as being closer
                int a2 = bestSpan(de / step, cap);
                if (a2 < tgt) { int b = bestSpan(de / 0.92 / step, cap); if (b < tgt) want = b; }
            }
        }
        if (want > 1 && dyn > 1 && want > dyn) want = dyn;
        if (want >= cur) { // coarser (or unchanged, or the preparation is no longer wanted)
            vs.prepSpan = 0;
            if (want != cur && !beginSpread(vs, want)) applyLod(vs, want);
            return;
        }
        if (!on) { // finer, but nothing is hidden any more: nothing to prepare
            vs.prepSpan = 0;
            applyLod(vs, want);
            return;
        }
        if (want != vs.prepSpan) { vs.prepSpan = want; vs.prepTicks = 0; vs.prepWait = Integer.MAX_VALUE; traceOpen(vs, String.format(java.util.Locale.ROOT, "getting ready for span %d (now %d), %.2f blocks from the surface, closing %.1f blocks/s", want, cur, surfaceDist, vs.closing)); }
        vs.prepTicks++;
        if (vs.prepTicks >= 2 && (vs.prepWait == 0 || vs.prepTicks > LOD_PREP_MAX_TICKS)) {
            vs.prepSpan = 0;
            trace(vs, "commit to span " + want + " after " + vs.prepTicks + " ticks (frames still to show: " + (vs.prepWait == Integer.MAX_VALUE ? -1 : vs.prepWait) + ")");
            if (!beginSpread(vs, want)) applyLod(vs, want);
        }
    }

    /**
     * LOD-SPREAD: a level switch (either way) re-sends the picture of every map in view in one go, up to a thousand full maps in one
     * frame, and the client rebuilds that many textures at once: a hitch. Instead the switch is done block by block (a block of the face:
     * n x n near maps or the far maps over the same area) over several render jobs, the middle of the view first. A block that has not
     * had its turn stays at the old level, which keeps being updated, so the picture never stops. Nothing is sent here: the render
     * jobs do it ({@link #spreadSelect}).
     *
     * @return false when the switch is not spread (switched off, or one is already running): the caller then switches at once
     */
    private boolean beginSpread(ViewerState vs, int span) {
        if (plugin.cfg().lodSpreadMaps <= 0 || vs.transActive || data.density <= 1) return false;
        Lod to = span <= 1 ? null : vs.lods.computeIfAbsent(span, sp -> new Lod(lodShared(sp)));
        int units = unitBase[FaceGeometry.FACES];
        if (units <= 0) return false;
        traceOpen(vs, "switch to span " + span + ", rolled out over several jobs (" + units + " blocks)");
        vs.transDone = new boolean[units];
        vs.transFrom = vs.lod; // may be null (full resolution)
        vs.transActive = true;
        vs.lod = to;
        if (to != null) for (int idx = 0; idx < faceBase[FaceGeometry.FACES]; idx++) if (!to.isRep[idx]) vs.idle[idx] = 0; // their frames stay until their block has switched
        vs.wantsRender = true;
        return true;
    }

    /** LOD-SPREAD: index of the face block that tile (tc, tr) of a face with k x k maps per block lies in. */
    static int unitIndex(int[] unitBase, int[] unitCols, int face, int tc, int tr, int k) {
        return unitBase[face] + (tr / k) * unitCols[face] + tc / k;
    }

    /** LOD-SPREAD: the block that fine map {@code idx} lies in. */
    private int unitOfNear(int idx) {
        int[] fb = faceBase;
        FaceGeometry[] g = geo;
        int f = 0;
        while (f + 1 < g.length && idx >= fb[f + 1]) f++;
        int cols = g[f].cols, local = idx - fb[f];
        return unitIndex(unitBase, unitCols, f, local % cols, local / cols, data.density);
    }

    /** LOD-SPREAD: allows the tiles of {@code level} (null = full resolution) whose block has (or has not) switched. */
    private java.util.function.BiPredicate<Integer, Integer> unitFilter(Lod level, boolean[] done, boolean switched) {
        final FaceGeometry[] gl = level == null ? geo : level.geo;
        final int[] ub = unitBase, uc = unitCols;
        return (f, tile) -> {
            FaceGeometry g = gl[f];
            return done[unitIndex(ub, uc, f, tile % g.cols, tile / g.cols, g.k)] == switched;
        };
    }

    private void applyLod(ViewerState vs, int span) {
        traceOpen(vs, "switch to span " + span + " at once");
        vs.transActive = false; // LOD-SPREAD: a roll-out in progress is dropped; needFull below re-sends whatever state the client is in
        vs.transFrom = null;
        vs.transDone = null;
        Lod nl = span <= 1 ? null : vs.lods.computeIfAbsent(span, s -> new Lod(lodShared(s)));
        vs.lod = nl;
        Arrays.fill(vs.needFull, true); // every standing-in map gets a new picture and header
        vs.wantsRender = true;
        if (nl != null) {
            // the maps that no longer stand in for anything are blanked by the next job, in the same bundle as the new pictures
            // (blanking them first would leave holes until the new pictures arrive); their frames stay until then
            vs.blankPending = true;
            for (int idx = 0; idx < faceBase[FaceGeometry.FACES]; idx++) if (!nl.isRep[idx]) vs.idle[idx] = 0;
        }
    }

    /** The header pixels that belong in map {@code idx} for this viewer. */
    public byte[] controlFor(ViewerState vs, int idx) {
        if (vs != null) { // FOCUS: a frame that carries a plan's picture has the plan's header (with the relocation), not its own
            Lod fl = vs.flod;
            if (fl != null && idx >= 0 && idx < fl.control.length && fl.control[idx] != null) return fl.control[idx];
        }
        Lod l = vs == null ? null : vs.lod;
        if (vs != null && vs.transActive) { // LOD-SPREAD: a block that has not switched yet is still at the old level
            boolean[] done = vs.transDone;
            if (done != null && idx >= 0 && idx < faceBase[FaceGeometry.FACES] && !done[unitOfNear(idx)]) l = vs.transFrom;
        }
        if (l != null && idx >= 0 && idx < l.control.length && l.control[idx] != null) return l.control[idx];
        return controlPixels(idx);
    }

    public static final class ViewerState {
        public final UUID id;
        public final byte[][] lastSent;
        final boolean[] needFull;
        /** Does the tile currently show anything (set by render workers)? Drives which frames the viewer gets to see. */
        final boolean[] hasContent;
        /** Main thread only: is the frame of this tile currently hidden from the viewer, and for how many ticks has it been unneeded. */
        final boolean[] hidden;
        final short[] idle;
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
        /** Angle (rad) the view turned between the last two render jobs, decaying; NaN until known (see ViewCone). */
        volatile double turn = Double.NaN;
        /** Render jobs each tile has been outside the view cone in a row (it is blanked after cone-blank-jobs of them). */
        final short[] outJobs;
        int age, sinceRefresh;
        volatile boolean wantsRender = true;
        /** Adaptive rate: 1 = full speed; lowered while the client lags (see RenderConfig.adaptiveRate). */
        volatile double rate = 1.0;
        long rateNanos;
        volatile double lastStallMs;
        /** Which hiding method the current `hidden` flags were made with (true = empty-item packets). */
        boolean hiddenByItem;
        /** Level of detail: null = full resolution. Replaced on the main thread; render jobs read it once. */
        volatile Lod lod;
        /** Main thread: the finer span whose frames are being got ready (0 = none), ticks spent, and frames still waiting to be shown. */
        int prepSpan, prepTicks, prepWait;
        /** Set when the level got coarser: the maps that no longer stand in still have to be blanked (done by the next job). */
        volatile boolean blankPending;
        /**
         * LOD-SPREAD: while a level switch is rolled out block by block: whether one is running, the level the blocks that have not
         * switched yet are still at (null = full resolution), and which blocks have switched (see unitIndex).
         */
        volatile Lod transFrom;
        volatile boolean transActive;
        /** opt lodtrace: until when (nanoTime) the events of this viewer are logged. */
        volatile long traceUntil;
        volatile boolean[] transDone;
        double lastSurf = Double.NaN, closing;
        long lastSurfNanos;
        final java.util.HashMap<Integer, Lod> lods = new java.util.HashMap<>();
        /** FOCUS (render job thread only): the plan of each face (null = the face is drawn as usual), the level that draws them, which faces they are. */
        final Focus.Plan[] fplan = new Focus.Plan[FaceGeometry.FACES];
        final long[] fkey = new long[FaceGeometry.FACES];
        final long[] fsince = new long[FaceGeometry.FACES]; // per face: since when a clearly finer focus grid has been possible
        volatile Lod flod; // read by the main thread too (controlFor)
        int[] fowner; // per frame: the face whose plan holds it, or -1
        volatile boolean[] fmask = new boolean[FaceGeometry.FACES];
        volatile Sample sample;
        /** Client lag limit: the last measured lag, and how many times a job was held back for this viewer. */
        volatile double clientLagMs;
        volatile long lagHolds;
        /** Bytes of map data handed to the connection and not yet flushed to its socket; and how many jobs that held back. */
        final java.util.concurrent.atomic.AtomicLong inflight = new java.util.concurrent.atomic.AtomicLong();
        volatile long inflightHolds;

        ViewerState(UUID id, FaceGeometry[] geo, int maps) {
            this.id = id;
            this.lastSent = new byte[maps][];
            this.needFull = new boolean[maps];
            this.hasContent = new boolean[maps];
            this.hidden = new boolean[maps];
            this.idle = new short[maps];
            this.outJobs = new short[maps];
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
    /** LOD-SPREAD: first block index of each face (and the total), and blocks per row of each face. */
    private volatile int[] unitBase = new int[FaceGeometry.FACES + 1];
    private volatile int[] unitCols = new int[FaceGeometry.FACES];

    public FaceGeometry[] geometry() {
        return geo;
    }

    /** Rebuilds the face geometry (after a size or orientation change) and drops per-viewer state. */
    public void refreshGeometry() {
        FaceGeometry[] g = FaceGeometry.create(data.sx, data.sy, data.sz, data.density);
        faceBase = FaceGeometry.faceBase(g);
        int[] ub = new int[FaceGeometry.FACES + 1], uc = new int[FaceGeometry.FACES];
        for (int i = 0; i < g.length; i++) {
            uc[i] = g[i].cols / Math.max(1, data.density);
            ub[i + 1] = ub[i] + uc[i] * (g[i].rows / Math.max(1, data.density));
        }
        unitBase = ub;
        unitCols = uc;
        geo = g;
        focusIx = null; // the frames it indexes may have changed
        controlPixels = null;
        lodCache.clear();
        for (ViewerState v : viewers.values()) { v.lod = null; v.transActive = false; v.transFrom = null; v.transDone = null; v.lods.clear(); v.prepSpan = 0; v.blankPending = false; }
        if (data.density > 1) { // x4 upscale mode: every map carries a control block for the shader
            int[][] c = dev.glbbox.render.ControlBlock.forGeometry(g, faceBase);
            byte[][] px = new byte[c.length][];
            for (int i = 0; i < c.length; i++) px[i] = dev.glbbox.render.ControlBlock.pixels(c[i][0], c[i][1], c[i][2], c[i][3], c[i][4]);
            controlPixels = px;
        }
        clearViewers();
        dirty = true;
    }

    /** Per map: the 8 control pixels of the x4 upscale mode, or null for a normal box. */
    private volatile byte[][] controlPixels;

    /** The control pixels that belong at the top-left of map {@code idx} (null when the box is not upscaled). */
    public byte[] controlPixels(int idx) {
        byte[][] c = controlPixels;
        return c == null || idx < 0 || idx >= c.length ? null : c[idx];
    }

    /** A copy of the tile with the control pixels written in; a transparent tile (null) becomes a control-only tile. */
    private static byte[] withControl(byte[] tile, byte[] c) {
        if (c == null) return tile;
        byte[] out = tile == null ? new byte[128 * 128] : tile.clone();
        System.arraycopy(c, 0, out, 0, c.length);
        return out;
    }

    /**
     * The header of a tile of this job: the base header plus (parallax correction on) the eye the job renders for, so that the
     * client's shader can follow the real camera between updates. {@code eye} is box-relative, like the job's eyes.
     */
    private byte[] parallaxHeader(byte[] base, double[] eye, ViewerState vs) {
        double k = plugin.cfg().parallax;
        if (base == null || k <= 0 || base.length < dev.glbbox.render.ControlBlock.TEXELS) return base;
        int disp = dev.glbbox.render.ControlBlock.nibbleOfPalette(base[3]);
        if (disp < 0 || disp > 5) return base;
        double size = disp < 2 ? data.sz : disp < 4 ? data.sx : data.sy; // box size along the face normal
        int depth = (int) Math.round(size * 0.5 * k / dev.glbbox.render.ControlBlock.DEPTH_UNIT);
        // Sliding a face along an axis opens a gap at the edge it shares with the neighbouring face on that axis, and the
        // gap grows as the camera comes closer. When the eye is outside the box along that axis the neighbour is visible:
        // the sliding along it is weakened, then, until it is off.
        int uAxis = disp == 2 || disp == 3 ? 2 : 0;   // the face's right axis: x, or z on the west / east faces
        int vAxis = disp < 4 ? 1 : 2;                 // its down axis: y, or z on the top / bottom faces
        double[] ext = {data.sx, data.sy, data.sz};
        double[] vel = {vs.vx, vs.vy, vs.vz};
        double motion = plugin.cfg().parallaxEdgeMotion;
        int wu = axisWeight(eye[uAxis], ext[uAxis], EdgeMotion.activation(motion, eye, vel, ext, disp, uAxis));
        int wv = axisWeight(eye[vAxis], ext[vAxis], EdgeMotion.activation(motion, eye, vel, ext, disp, vAxis));
        return dev.glbbox.render.ControlBlock.extend(base, eye[0] + data.ix, eye[1] + data.iy, eye[2] + data.iz, Math.min(15, depth), wu, wv);
    }

    /**
     * 0..15: how much of the sliding along an axis is kept when the eye is at {@code e} and the box spans 0..size on that axis.
     * Inside the box's range it is all of it; outside it falls smoothly to render.parallax-edge-min over render.parallax-edge-fade
     * blocks (all of it, always, when render.parallax-edge is off).
     */
    private int axisWeight(double e, double size, double active) {
        RenderConfig cfg = plugin.cfg();
        if (!cfg.parallaxEdge) return 15;
        double out = Math.max(0.0, Math.max(-e, e - size));
        double t = Math.min(1.0, out / cfg.parallaxEdgeFade);
        double keep = cfg.parallaxEdgeMin + (1.0 - cfg.parallaxEdgeMin) * (1.0 - t * t * (3.0 - 2.0 * t));
        keep = 1.0 - active * (1.0 - keep); // only as much of the weakening as the movement calls for (EdgeMotion)
        return (int) Math.round(keep * 15.0);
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
        showAllFrames(vs, p);
        for (int idx = 0; idx < vs.lastSent.length; idx++) {
            if (vs.lastSent[idx] == null) continue;
            vs.lastSent[idx] = null;
            if (p == null || !p.isOnline()) continue;
            if (fs != null && vs.conn != null && fs.send(vs.conn, data.mapIds[idx], 0, 0, 128, 128, ZERO)) continue;
            store.sendFull(p, idx, null);
        }
    }

    // ------------------------------------------------------------------ frame visibility (main thread)

    private Entity[] frameEnts;
    private volatile int[] frameIds;
    private volatile Object[] nmsItems;
    private long frameEntsBuilt;

    /** The item frame entity of every map, found through their stored tile index (null where one is missing). */
    private Entity[] frameEntities(boolean rebuild) {
        World w = world();
        if (w == null) return null;
        long now = System.nanoTime();
        if (frameEnts != null && !rebuild) return frameEnts;
        if (now - frameEntsBuilt < 2_000_000_000L && frameEnts != null) return frameEnts;
        frameEntsBuilt = now;
        Entity[] arr = new Entity[data.mapIds.length];
        for (Entity e : BoxBuilder.findFrames(w, data)) {
            Integer idx = e.getPersistentDataContainer().get(BoxBuilder.keyTile, org.bukkit.persistence.PersistentDataType.INTEGER);
            if (idx != null && idx >= 0 && idx < arr.length) arr[idx] = e;
        }
        int[] ids = new int[arr.length];
        for (int i = 0; i < arr.length; i++) ids[i] = arr[i] == null ? -1 : arr[i].getEntityId();
        frameIds = ids;
        nmsItems = null; // the maps may have been replaced
        Entity[] old = frameEnts;
        frameEnts = arr;
        // a frame that is the same entity as before keeps its hidden flag (it IS still hidden for that viewer); new ones start visible
        for (ViewerState v : viewers.values()) {
            for (int i = 0; i < v.hidden.length; i++) {
                if (!v.hidden[i]) continue;
                boolean same = old != null && i < old.length && i < arr.length && old[i] != null && arr[i] != null
                        && old[i].getUniqueId().equals(arr[i].getUniqueId());
                if (!same) v.hidden[i] = false;
            }
        }
        return arr;
    }

    /** Forget the cached frame entities (frames were re-created). */
    public void frameEntitiesChanged() {
        frameEnts = null;
        frameEntsBuilt = 0;
        for (ViewerState v : viewers.values()) Arrays.fill(v.hidden, false);
    }

    private void showAllFrames(ViewerState vs, Player p) {
        Entity[] fe = frameEnts;
        if (fe == null || p == null || !p.isOnline()) return;
        for (int i = 0; i < vs.hidden.length && i < fe.length; i++) {
            if (!vs.hidden[i]) continue;
            vs.hidden[i] = false;
            if (fe[i] != null && fe[i].isValid()) showFrame(vs, p, i, fe[i]);
        }
    }

    private Object nmsItem(int idx) {
        FastMapSender fs = plugin.fastSender();
        if (fs == null) return null;
        Object[] arr = nmsItems;
        if (arr == null) {
            arr = new Object[data.mapIds.length];
            nmsItems = arr;
        }
        Object o = arr[idx];
        if (o == null) arr[idx] = o = fs.nmsItem(store.item(idx));
        return o;
    }

    /** Is the cheap method (empty-item packets) usable and wanted? */
    private boolean byItem() {
        FastMapSender fs = plugin.fastSender();
        return plugin.cfg().hideByItem && fs != null && fs.frameItemsAvailable();
    }

    private void showFrame(ViewerState vs, Player p, int idx, Entity e) {
        FastMapSender fs = plugin.fastSender();
        int[] ids = frameIds;
        if (vs.hiddenByItem && fs != null && vs.conn != null && ids != null && idx < ids.length && ids[idx] >= 0) {
            fs.setFrameItem(vs.conn, ids[idx], nmsItem(idx));
        } else if (p != null) {
            p.showEntity(plugin, e);
        }
    }

    private void hideFrame(ViewerState vs, Player p, int idx, Entity e) {
        FastMapSender fs = plugin.fastSender();
        int[] ids = frameIds;
        if (vs.hiddenByItem && fs != null && vs.conn != null && ids != null && idx < ids.length && ids[idx] >= 0) {
            fs.setFrameItem(vs.conn, ids[idx], null);
        } else {
            p.hideEntity(plugin, e);
        }
    }

    /** Render worker: a tile just got a picture and its frame is hidden (item mode): show it now, without waiting for the next tick. */
    private void showNow(ViewerState vs, int idx) {
        if (!vs.hiddenByItem || !vs.hidden[idx]) return;
        FastMapSender fs = plugin.fastSender();
        int[] ids = frameIds;
        if (fs == null || vs.conn == null || ids == null || idx >= ids.length || ids[idx] < 0) return;
        vs.hidden[idx] = false;
        vs.idle[idx] = 0;
        fs.setFrameItem(vs.conn, ids[idx], nmsItem(idx));
    }

    /**
     * Upscaled boxes have up to thousands of frames, but only the tiles that show something (and their neighbours) matter:
     * the others are hidden from this viewer, so the client has far fewer entities to draw. A tile that has been empty for a
     * second goes away; one that gets content (or whose neighbour has) comes back at the next tick. The map data of a hidden
     * frame is still sent and kept by the client, so a frame that comes back shows the current picture at once.
     */
    // diagnostics of the visibility sync (main thread writes, stats reads)
    private volatile float visMsMax, visMsEma;
    private volatile int visShowMax, visHideMax;
    private volatile long visToggles;

    private void syncVisibility(ViewerState vs, Player p) {
        if (data.density <= 1) return;
        if (!plugin.cfg().hideEmptyFrames || data.debug) {
            // hiding switched off at runtime: bring back every frame that is still hidden for this viewer
            boolean any = false;
            for (boolean h : vs.hidden) if (h) { any = true; break; }
            if (any) showAllFrames(vs, p);
            vs.hiddenByItem = byItem();
            return;
        }
        long t0 = System.nanoTime();
        int[] counts = new int[2]; // shown, hidden this call
        try {
            syncVisibility0(vs, p, counts);
        } finally {
            float ms = (System.nanoTime() - t0) / 1e6f;
            if (counts[0] + counts[1] > 0 || ms > 5) trace(vs, String.format(java.util.Locale.ROOT, "frames: %d shown, %d hidden in %.1f ms (main thread)", counts[0], counts[1], ms));
            visMsEma = visMsEma * 0.95f + ms * 0.05f;
            if (ms > visMsMax) visMsMax = ms;
            if (counts[0] > visShowMax) visShowMax = counts[0];
            if (counts[1] > visHideMax) visHideMax = counts[1];
            visToggles += counts[0] + counts[1];
        }
    }

    private void syncVisibility0(ViewerState vs, Player p, int[] counts) {
        Entity[] fe = frameEntities(false);
        if (fe == null) return;
        if (vs.hiddenByItem != byItem()) { // the hiding method was changed: undo the old one for this viewer first
            showAllFrames(vs, p);
            vs.hiddenByItem = byItem();
        }
        FaceGeometry[] g = geo;
        int[] fb = faceBase;
        int showBudget = plugin.cfg().toggleBudget;   // frames shown per tick (each show/hide costs the server a spawn/despawn packet burst)
        int budget = Math.max(10, showBudget / 2);     // frames hidden per tick
        final Lod lod = vs.prepSpan > 0 ? (vs.prepSpan <= 1 ? null : vs.lods.computeIfAbsent(vs.prepSpan, sp -> new Lod(lodShared(sp)))) : vs.lod;
        int waiting = 0; // frames of the target level that are wanted but not shown yet
        final int m = plugin.cfg().hideMargin * (lod == null ? 1 : lod.span); // margin counted in fine tiles
        final double pre = plugin.cfg().hidePreshow;
        final boolean tight = plugin.cfg().hideTight;
        final int idleLimit = plugin.cfg().hideIdleTicks;
        org.bukkit.Location el = p.getEyeLocation();
        boolean stale = false;
        for (FaceGeometry f : g) {
            int cols = f.cols, rows = f.rows, base = fb[f.index];
            // how far the eye is outside this face's plane (negative: behind it)
            double outside = f.dx > 0 ? el.getX() - (data.ix + data.sx) : f.dx < 0 ? data.ix - el.getX()
                    : f.dy > 0 ? el.getY() - (data.iy + data.sy) : f.dy < 0 ? data.iy - el.getY()
                    : f.dz > 0 ? el.getZ() - (data.iz + data.sz) : data.iz - el.getZ();
            double vOut = f.dx > 0 ? vs.vx : f.dx < 0 ? -vs.vx : f.dy > 0 ? vs.vy : f.dy < 0 ? -vs.vy : f.dz > 0 ? vs.vz : -vs.vz;
            // close to the plane, or about to cross it: clearly heading for it (> 0.3 blocks/s), within 1.5 blocks, and there within ~0.35 s
            final boolean heading = vOut > 0.3 && outside > -1.5 && outside + vOut * 0.35 > 0;
            // TIGHT-HIDE: in front of the plane the face is drawn and its empty maps are known, so nothing is forced to stay;
            // preshow only covers the side the viewer is about to come round from (behind the plane / about to cross it)
            final boolean near = pre >= 0 && (tight ? (outside <= 0 && (outside > -pre || heading)) : (outside > -pre || heading));
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < cols; c++) {
                    int idx = base + r * cols + c;
                    if (idx >= fe.length) continue;
                    boolean rep = lod == null || lod.isRep[idx];
                    boolean want = near && rep;
                    for (int dr = -m; rep && dr <= m && !want; dr++) {
                        int rr = r + dr;
                        if (rr < 0 || rr >= rows) continue;
                        for (int dc = -m; dc <= m; dc++) {
                            int cc = c + dc;
                            if (cc >= 0 && cc < cols && vs.hasContent[base + rr * cols + cc]) { want = true; break; }
                        }
                    }
                    Entity e = fe[idx];
                    if (e == null || !e.isValid()) stale = true;
                    if (want) {
                        vs.idle[idx] = 0;
                        if (vs.hidden[idx] && showBudget > 0) {
                            showBudget--;
                            vs.hidden[idx] = false;
                            counts[0]++;
                            if (e != null && e.isValid()) showFrame(vs, p, idx, e);
                        }
                        if (vs.hidden[idx]) waiting++;
                    } else if (!vs.hidden[idx]) {
                        if (vs.idle[idx] < idleLimit) vs.idle[idx]++;
                        else if (budget > 0 && !vs.blankPending && !vs.transActive && e != null && e.isValid()) {
                            budget--;
                            counts[1]++;
                            vs.hidden[idx] = true;
                            hideFrame(vs, p, idx, e);
                        }
                    }
                }
            }
        }
        vs.prepWait = waiting;
        if (stale) frameEntities(true); // frames were re-created or unloaded: look them up again (at most every 2 s)
    }

    public void shutdown() {
        for (ViewerState v : viewers.values()) showAllFrames(v, Bukkit.getPlayer(v.id));
        generation++;
        clearViewers();
    }

    // ------------------------------------------------------------------ per-tick scheduling (main thread)

    public void tick(long nowNanos) {
        long t0 = System.nanoTime();
        try {
            tick0(nowNanos);
        } finally {
            if (plugin.cfg().lodTrace) {
                double ms = (System.nanoTime() - t0) / 1e6;
                if (ms > 8) for (ViewerState v : viewers.values()) if (tracing(v)) { trace(v, String.format(java.util.Locale.ROOT, "box tick took %.1f ms (main thread)", ms)); break; }
            }
        }
    }

    private void tick0(long nowNanos) {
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

                {
                    double ddx = Math.max(Math.max(data.ix - ex, 0), ex - (data.ix + data.sx));
                    double ddy = Math.max(Math.max(data.iy - ey, 0), ey - (data.iy + data.sy));
                    double ddz = Math.max(Math.max(data.iz - ez, 0), ez - (data.iz + data.sz));
                    updateLod(vs, Math.sqrt(ddx * ddx + ddy * ddy + ddz * ddz));
                }
                syncVisibility(vs, p);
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
            final Profiler prof = plugin.profiler();
            if (prof.active) {
                prof.queue(vs.inflight.get());
                if (tap != null && tap.lastTickEnd != 0) prof.stall((now - tap.lastTickEnd) * 1e-6);
            }
            if (cfg.maxInflightKb > 0 && vs.inflight.get() > cfg.maxInflightKb * 1024L) { vs.inflightHolds++; prof.inflightHold(); continue; }
            if ((cfg.clientLagLimit > 0 || prof.active) && tap != null) {
                // keep probing even while holding back, so the measurement can fall again once the client has caught up
                tap.pingIfDue(now, plugin.fastSender(), vs.conn, 25_000_000L);
                double lag = tap.lagMs(now);
                vs.clientLagMs = lag;
                prof.lag(lag);
                if (cfg.clientLagLimit > 0 && lag > cfg.clientLagLimit) { vs.lagHolds++; prof.lagHold(); continue; }
            }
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
        if (cfg.adaptiveRate) {
            // a client that is busy with a backlog of map updates sends no end-of-tick packets: back off before the backlog grows
            double scale = 1.0;
            MotionTaps tapsA = plugin.taps();
            for (EyeSnap e : eyes) {
                MotionTaps.Tap tp = tapsA == null ? null : tapsA.tap(e.vs().id);
                if (tp == null || tp.lastTickEnd == 0) continue;
                ViewerState v = e.vs();
                double stallMs = (now - tp.lastTickEnd) * 1e-6;
                v.lastStallMs = stallMs;
                if (now - v.rateNanos > 100_000_000L) {
                    v.rateNanos = now;
                    if (stallMs > 90) v.rate = Math.max(0.1, v.rate * 0.85);
                    else if (stallMs < 65) v.rate = Math.min(1.0, v.rate * 1.03);
                }
                if (stallMs > 300) return; // the client is not ticking at all right now: send nothing more until it is
                scale = Math.min(scale, v.rate);
            }
            interval /= scale;
        }
        // the client rebuilds and uploads a whole texture for every map update: keep the updates per second within the budget
        if (cfg.tileBudget > 0) interval = Math.max(interval, patchEma / cfg.tileBudget * 1e9);
        // GPU backend: leave the GPU to the game for the rest of the time (our kernels and the game's frames cannot run at once)
        if (cfg.gpuDuty > 0 && plugin.gpu() != null) interval = Math.max(interval, jobMsEma * 1e6 / cfg.gpuDuty);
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
            if (Double.isNaN(vs.lastEx)) vs.turn = Double.NaN;
            else {
                double dt = e.lx * vs.lastLx + e.ly * vs.lastLy + e.lz * vs.lastLz;
                double ang = Math.acos(Math.max(-1, Math.min(1, dt)));
                vs.turn = Double.isNaN(vs.turn) ? ang : Math.max(ang, vs.turn * 0.8);
            }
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

    // ------------------------------------------------------------------ focus

    /** FOCUS: is it on for this box (an upscaled box, not dynamic: the two are separate ways to spend the same frames)? */
    private boolean focusActive() {
        return plugin.cfg().focus && data.density > 1 && !dynamicActive();
    }

    /**
     * Debug (opt lodtrace): is the control block at the top-left of a map picture one the shader will accept? Mirrors text.vsh:
     * base header (9 texels, checksum), optional relocation (0x6 / 0x7), optional parallax (0x3). Returns null when it is valid,
     * else what is wrong, with the texel position.
     */
    static String headerProblem(byte[] d) {
        if (d == null || d.length < 128) return "no picture";
        int[] n = new int[9];
        int sum = 0;
        for (int k = 0; k < 9; k++) {
            n[k] = dev.glbbox.render.ControlBlock.nibbleOfPalette(d[k]);
            if (n[k] < 0) return "texel " + k + " is not a palette nibble (value " + (d[k] & 0xFF) + ")";
            if (k < 8) sum ^= n[k];
        }
        if (n[0] != 10 || n[1] != 5 || n[2] != 12) return "bad magic " + n[0] + "," + n[1] + "," + n[2];
        if (n[8] != sum) return "bad checksum (" + n[8] + " != " + sum + ")";
        int at = 9;
        if (n[4] == 0) {
            int e0 = dev.glbbox.render.ControlBlock.nibbleOfPalette(d[9]);
            int e1 = dev.glbbox.render.ControlBlock.nibbleOfPalette(d[10]);
            int e2 = dev.glbbox.render.ControlBlock.nibbleOfPalette(d[11]);
            if (e0 < 0 || e1 <= 0 || e2 != (e0 ^ e1 ^ 14)) return "bad extended header (texels 9..11)";
            at = 12;
        }
        int ra = dev.glbbox.render.ControlBlock.nibbleOfPalette(d[at]);
        if (ra == 6 || ra == 7) {
            int cnt = ra == 6 ? 4 : 5;
            int x = 0;
            for (int k = 0; k < cnt - 1; k++) {
                int v = dev.glbbox.render.ControlBlock.nibbleOfPalette(d[at + k]);
                if (v < 0) return "relocation texel " + (at + k) + " is not a palette nibble";
                x ^= v;
            }
            if (dev.glbbox.render.ControlBlock.nibbleOfPalette(d[at + cnt - 1]) != x)
                return "relocation 0x" + ra + " at texel " + at + " has a bad checksum (the shader skips it and shows its texels)";
            at += cnt;
        }
        if (dev.glbbox.render.ControlBlock.nibbleOfPalette(d[at]) == dev.glbbox.render.ControlBlock.PAR_MAGIC) {
            int x = 0;
            for (int k = 0; k < 10; k++) {
                int v = dev.glbbox.render.ControlBlock.nibbleOfPalette(d[at + k]);
                if (v < 0) return "parallax texel " + (at + k) + " is not a palette nibble";
                x ^= v;
            }
            if (dev.glbbox.render.ControlBlock.nibbleOfPalette(d[at + 10]) != x) return "parallax at texel " + at + " has a bad checksum";
        }
        return null;
    }

    /** Debug (opt lodtrace): the header texels as nibbles, e.g. "A5C1 ..." (- = not a palette colour), for the first {@code n} texels. */
    static String headerText(byte[] d, int n) {
        if (d == null) return "null";
        StringBuilder sb = new StringBuilder();
        for (int k = 0; k < n && k < d.length; k++) {
            int v = dev.glbbox.render.ControlBlock.nibbleOfPalette(d[k]);
            sb.append(v < 0 ? '-' : Character.toUpperCase(Character.forDigit(v, 16)));
        }
        return sb.toString();
    }

    /** Debug (opt lodtrace), main thread: what PlayerRenderer.render composes for map idx, checked against what was last sent. */
    void traceRendered(ViewerState vs, int idx, byte[] composed, byte[] lastSent, byte[] ctl) {
        if (!plugin.cfg().lodTrace || !focusActive()) return;
        String prob = headerProblem(composed);
        int stable = ctl == null ? 0 : dev.glbbox.render.ControlBlock.parStart(ctl);
        if (ctl != null && stable < 0) stable = ctl.length; // the parallax texels are not compared: they change every job
        boolean differs = lastSent != null && composed != null && stable > 0 && lastSent.length >= stable
                && !Arrays.equals(composed, 0, stable, lastSent, 0, stable);
        if (prob == null && !differs) return;
        plugin.getLogger().info("[focustrace] " + data.name + " map " + idx + " (face " + faceOfIdx(idx) + ") vanilla render: "
                + (prob != null ? "INVALID header: " + prob : "header differs from last sent")
                + "\n    composed " + headerText(composed, 32) + "\n    lastSent " + headerText(lastSent, 32));
    }

    private int faceOfIdx(int idx) {
        for (int f = FaceGeometry.FACES - 1; f >= 0; f--) if (idx >= faceBase[f]) return f;
        return -1;
    }

    private static boolean startsWith(byte[] a, byte[] prefix) {
        if (a == null || a.length < prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) if (a[i] != prefix[i]) return false;
        return true;
    }

    private volatile Focus.Index focusIx;

    private Focus.Index focusIndex() {
        Focus.Index ix = focusIx;
        if (ix == null) focusIx = ix = new Focus.Index(geo, faceBase);
        return ix;
    }

    /**
     * FOCUS (render job thread): brings the viewer's per-face plans up to date for this eye. A plan is kept while the model still
     * fits its window and a finer grid would not be much better, so frames are not shuffled on every job; a plan that borrows the
     * frames of a face that has come into view is dropped. Whenever a plan changes, the frames whose picture changes get a full
     * update and the ones that no longer carry anything are blanked in the same job.
     *
     * @return the level that draws the faces that have a plan ({@code vs.fmask} says which), or null when none has one
     */
    private Lod focusUpdate(ViewerState vs, double[] eye, double[] look, double[] bmin, double[] bmax, float[] pts, int npts, java.util.Collection<Patch> out) {
        final RenderConfig cfg = plugin.cfg();
        final int n = data.density;
        final Focus.Index ix = focusIndex();
        if (vs.fowner == null) { vs.fowner = new int[ix.total]; Arrays.fill(vs.fowner, -1); }
        final int[] owner = vs.fowner;
        final boolean[] before = new boolean[ix.total];
        for (Focus.Plan p : vs.fplan) if (p != null) for (int h : p.host) before[h] = true;
        final boolean changed = Focus.update(ix, n, eye, look, bmin, bmax, pts, npts, cfg.focusMaxDensity, cfg.focusDetail, cfg.focusRefDistance, cfg.focusReach, vs.fplan, vs.fkey, vs.fsince, System.currentTimeMillis(), owner);
        if (changed && cfg.lodTrace) {
            StringBuilder sb = new StringBuilder("[focustrace] " + data.name + " plans changed, eye " + String.format(java.util.Locale.ROOT, "%.2f,%.2f,%.2f", eye[0], eye[1], eye[2]) + ":");
            for (FaceGeometry g : geo) {
                Focus.Plan p = vs.fplan[g.index];
                sb.append("\n    face ").append(g.index).append(": ");
                if (p == null) { sb.append("none"); continue; }
                int nOwn = 0, nLent = 0;
                for (int h : p.host) if (ix.faceOf[h] == g.index) nOwn++; else nLent++;
                sb.append(p.f).append(" maps/block, window ").append(p.t0c).append(',').append(p.t0r).append(' ').append(p.wt).append('x').append(p.ht)
                        .append(", ").append(p.host.length).append(" maps (").append(nOwn).append(" own frames, ").append(nLent).append(" lent), lenders 0b")
                        .append(Integer.toBinaryString(p.lenders));
            }
            plugin.getLogger().info(sb.toString());
        }
        if (changed) {
            final boolean[] after = new boolean[ix.total];
            for (Focus.Plan p : vs.fplan) {
                if (p == null) continue;
                for (int t = 0; t < p.host.length; t++) { // a frame that now draws another part of the picture needs all of it again
                    int idx = p.host[t];
                    after[idx] = true;
                    if (!startsWith(vs.lastSent[idx], p.header[t])) vs.needFull[idx] = true;
                }
            }
            for (int idx = 0; idx < ix.total; idx++) {
                if (after[idx]) continue;
                if (before[idx]) vs.needFull[idx] = true; // it goes back to its face's own picture
                if (vs.fplan[ix.faceOf[idx]] != null && vs.hasContent[idx]) { // a frame of a face in focus with nothing to carry any more
                    vs.needFull[idx] = true;
                    Patch bp = prepareTile(vs, idx, null, controlPixels(idx));
                    if (bp != null) out.add(bp);
                }
            }
            boolean any = false;
            boolean[] mask = new boolean[FaceGeometry.FACES];
            FaceGeometry[] lg = new FaceGeometry[FaceGeometry.FACES];
            for (FaceGeometry g : geo) {
                Focus.Plan p = vs.fplan[g.index];
                mask[g.index] = p != null;
                lg[g.index] = p != null ? p.geo : g;
                any |= p != null;
            }
            vs.fmask = mask;
            if (!any) {
                vs.flod = null;
            } else {
                int[] lb = FaceGeometry.faceBase(lg);
                int[] fineIdx = new int[lb[FaceGeometry.FACES]];
                boolean[] isRep = new boolean[faceBase[FaceGeometry.FACES]];
                byte[][] control = new byte[faceBase[FaceGeometry.FACES]][];
                for (FaceGeometry g : geo) {
                    Focus.Plan p = vs.fplan[g.index];
                    for (int t = 0; t < lg[g.index].tiles(); t++) {
                        int slot = lb[g.index] + t;
                        if (p == null) { fineIdx[slot] = faceBase[g.index] + t; continue; }
                        fineIdx[slot] = p.host[t];
                        isRep[p.host[t]] = true;
                        control[p.host[t]] = p.header[t];
                    }
                }
                vs.flod = new Lod(lg, lb, fineIdx, isRep, control);
            }
            vs.wantsRender = true;
        }
        return vs.flod;
    }

    /** FOCUS (render job thread): focus was switched off (or the box stopped qualifying): the faces go back to their own frames. */
    private void focusClear(ViewerState vs) {
        for (FaceGeometry g : geo) {
            vs.fplan[g.index] = null;
            vs.fkey[g.index] = 0;
            vs.fsince[g.index] = 0;
        }
        if (vs.fowner != null) Arrays.fill(vs.fowner, -1);
        Arrays.fill(vs.needFull, true); // every frame gets its own picture and header again
        vs.flod = null;
        vs.fmask = new boolean[FaceGeometry.FACES];
        vs.wantsRender = true;
    }

    /**
     * Debug: one character per map of every focus window (as the picture is laid out: left to right, top to bottom), telling what
     * the frame that carries it is doing for this viewer. Own frame / lent frame: # / + shown with a picture, h / H hidden although
     * it has a picture, x / X entity missing, n / N nothing sent to it yet, . / , nothing to show (empty tile).
     */
    /** Where the viewer's camera is and looks (eye x y z, forward x y z), or null if the player is not around. */
    private double[] camera(ViewerState v) {
        org.bukkit.entity.Player pl = org.bukkit.Bukkit.getPlayer(v.id);
        if (pl == null || !pl.isOnline()) return null;
        org.bukkit.Location l = pl.getEyeLocation();
        Vector d = l.getDirection();
        return new double[]{l.getX(), l.getY(), l.getZ(), d.getX(), d.getY(), d.getZ()};
    }

    /**
     * Would the client skip drawing an item frame at this place? It tests the frame's own bounding box (about 0.75 blocks, grown by 0.5)
     * against the view frustum (EntityRenderer.shouldRender), whatever the shader does with the picture afterwards. An estimate: 70 degrees
     * vertical field of view, 16:9, and a cube instead of the flat box (so it errs towards "visible").
     */
    private static boolean culledByClient(double[] cam, org.bukkit.Location at) {
        double fx = cam[3], fy = cam[4], fz = cam[5];
        double rx = -fz, rz = fx, rl = Math.sqrt(rx * rx + rz * rz);
        if (rl < 1e-6) { rx = 1; rz = 0; rl = 1; }
        rx /= rl; rz /= rl;
        // up = right x forward (right has no y part)
        double ry0 = 0, ux, uy, uz;
        ux = ry0 * fz - rz * fy;
        uy = rz * fx - rx * fz;
        uz = rx * fy - ry0 * fx;
        final double tanV = Math.tan(Math.toRadians(35)), tanH = tanV * 16.0 / 9.0, h = 0.375 + 0.5;
        int out = 0, nearOut = 0, leftOut = 0, rightOut = 0, topOut = 0, botOut = 0;
        for (int i = 0; i < 8; i++) {
            double dx = at.getX() + ((i & 1) == 0 ? -h : h) - cam[0], dy = at.getY() + ((i & 2) == 0 ? -h : h) - cam[1], dz = at.getZ() + ((i & 4) == 0 ? -h : h) - cam[2];
            double z = dx * fx + dy * fy + dz * fz, x = dx * rx + dz * rz, y = dx * ux + dy * uy + dz * uz;
            if (z < 0.05) nearOut++;
            if (x > z * tanH) rightOut++;
            if (x < -z * tanH) leftOut++;
            if (y > z * tanV) topOut++;
            if (y < -z * tanV) botOut++;
        }
        return nearOut == 8 || rightOut == 8 || leftOut == 8 || topOut == 8 || botOut == 8;
    }

    private List<String> focusMapLines(ViewerState v) {
        List<String> out = new ArrayList<>();
        Entity[] fe = frameEntities(false);
        final double[] cam = camera(v);
        for (Focus.Plan p : v.fplan) {
            if (p == null) continue;
            out.add("  focus map, face " + p.face + " (" + p.wt + " x " + p.ht + " maps; # + shown, h H hidden, x X no entity, n N not sent, . , empty; capital/symbol = lent frame"
                    + (cam == null ? "" : "; c C = shown, but the frame itself is outside the screen, so the client does not draw it (estimate: 70 degrees, 16:9)") + "):");
            int[] cnt = new int[6];
            for (int r = 0; r < p.ht; r++) {
                StringBuilder sb = new StringBuilder("   ");
                for (int c = 0; c < p.wt; c++) {
                    int h = p.host[r * p.wt + c];
                    boolean own = focusIndex().faceOf[h] == p.face;
                    Entity e = fe == null || h >= fe.length ? null : fe[h];
                    int k = e == null || !e.isValid() ? 2 : v.lastSent[h] == null ? 3 : !v.hasContent[h] ? 4 : v.hidden[h] ? 1 : 0;
                    boolean culled = k == 0 && cam != null && e != null && culledByClient(cam, e.getLocation());
                    if (culled) { cnt[5]++; sb.append(own ? 'c' : 'C'); continue; }
                    cnt[k]++;
                    sb.append(own ? "#hxn.".charAt(k) : "+HXN,".charAt(k));
                }
                out.add(sb.toString());
            }
            out.add(String.format("   shown %d, hidden-with-picture %d, no entity %d, not sent %d, empty %d%s", cnt[0], cnt[1], cnt[2], cnt[3], cnt[4],
                    cam == null ? "" : ", outside the screen " + cnt[5]));
        }
        return out;
    }

    private String focusText(ViewerState v) {
        StringBuilder sb = new StringBuilder();
        for (Focus.Plan p : v.fplan) if (p != null) sb.append(sb.length() == 0 ? "" : "; ").append(p.text());
        return sb.length() == 0 ? "(no face has a finer grid now)" : sb.toString();
    }

    // ------------------------------------------------------------------ render job (worker threads)

    /** What one render job shares between its per-level passes. */
    private record JobCtx(ModelState st, RenderParams rp, int gen, FaceGeometry[] gg, int[] fb,
                          dev.glbbox.gpu.GpuRenderer gpuR, dev.glbbox.gpu.GpuRenderer.Frame gpuFrame,
                          java.util.concurrent.ConcurrentLinkedQueue<Patch> patches, List<ForkJoinTask<?>> faceTasks,
                          int[] tileCount, int blankJobs) {}

    /**
     * Queues the render tasks of one viewer's eye for one level of detail ({@code lod}; null = full resolution).
     * {@code allow} (face index, tile) restricts the tiles of that level that are drawn; null = all of them.
     */
    private void renderLevel(JobCtx jc, EyeSnap e, double[] renderEye, double cone, Lod lod, java.util.function.BiPredicate<Integer, Integer> allow) {
        final ViewerState vs = e.vs;
        final ModelState st = jc.st;
        final RenderParams rp = jc.rp;
        final int gen = jc.gen;
        final int[] fb = jc.fb;
        final dev.glbbox.gpu.GpuRenderer gpuR = jc.gpuR;
        final dev.glbbox.gpu.GpuRenderer.Frame gpuFrame = jc.gpuFrame;
        final java.util.concurrent.ConcurrentLinkedQueue<Patch> patches = jc.patches;
        final int blankJobs = jc.blankJobs;
        final FaceGeometry[] gv = lod == null ? jc.gg : lod.geo;
        final int[] fbv = lod == null ? fb : lod.base;
        final FaceView[] views = lod == null ? vs.views : lod.views;
        for (FaceGeometry g : gv) {
            final FaceView fv = views[g.index];
            if (fv.g.tiles() != g.tiles() || vs.lastSent.length != fb[FaceGeometry.FACES]) continue;
            boolean front = fv.setup(renderEye[0], renderEye[1], renderEye[2]);
            fv.setRealEye(e.ex, e.ey, e.ez); // which tiles are in view is decided from the real eye
            if (!front) {
                for (int tile = 0; tile < g.tiles(); tile++) {
                    if (allow != null && !allow.test(g.index, tile)) continue;
                    int idx = lod == null ? fb[g.index] + tile : lod.fineIdx[fbv[g.index] + tile];
                    if (vs.lastSent[idx] != null) { Patch bp = prepareTile(vs, idx, null, parallaxHeader(lod == null ? controlPixels(idx) : lod.control[idx], renderEye, vs)); if (bp != null) patches.add(bp); }
                }
                continue;
            }
            final boolean[] wanted = fv.visibleTiles(e.lx, e.ly, e.lz, cone);
            if (wanted != null && allow != null) {
                for (int tile = 0; tile < wanted.length; tile++) if (wanted[tile] && !allow.test(g.index, tile)) wanted[tile] = false;
            }
            if (blankJobs > 0) { // tiles that stay out of the cone lose their picture, so their frames can be hidden
                for (int tile = 0; tile < g.tiles(); tile++) {
                    if (allow != null && !allow.test(g.index, tile)) continue;
                    int idx = lod == null ? fb[g.index] + tile : lod.fineIdx[fbv[g.index] + tile];
                    if (wanted != null && wanted[tile]) { vs.outJobs[idx] = 0; continue; }
                    if (!vs.hasContent[idx]) continue;
                    if (++vs.outJobs[idx] < blankJobs) continue;
                    vs.outJobs[idx] = 0;
                    Patch bp = prepareTile(vs, idx, null, parallaxHeader(lod == null ? controlPixels(idx) : lod.control[idx], renderEye, vs));
                    if (bp != null) patches.add(bp);
                }
            }
            if (wanted == null) continue;
            int nWanted = 0;
            for (boolean w : wanted) if (w) nWanted++;
            if (nWanted == 0) continue; // everything this pass may draw on the face is out of view (or filtered out)
            jc.tileCount[0] += nWanted;
            jc.faceTasks.add(ForkJoinTask.adapt(() -> {
                fv.project(st.soup);
                fv.bin(st.soup, wanted);
                if (gpuFrame != null) {
                    try {
                        byte[][] out = gpuR.renderTiles(gpuFrame, fv, wanted, rp);
                        for (int tile = 0; tile < g.tiles(); tile++) {
                            if (!wanted[tile] || gen != generation) continue;
                            int fi = lod == null ? fb[g.index] + tile : lod.fineIdx[fbv[g.index] + tile];
                            Patch tp = prepareTile(vs, fi, out[tile], parallaxHeader(lod == null ? controlPixels(fi) : lod.control[fi], renderEye, vs));
                            if (tp != null) patches.add(tp);
                        }
                        return;
                    } catch (Throwable ex) {
                        plugin.gpuFailed(ex); // this face is redone on the CPU below
                    }
                }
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
                        if (gen == generation) {
                            int fi = lod == null ? fb[g.index] + tl : lod.fineIdx[fbv[g.index] + tl];
                            Patch tp = prepareTile(vs, fi, d, parallaxHeader(lod == null ? controlPixels(fi) : lod.control[fi], renderEye, vs));
                            if (tp != null) patches.add(tp);
                        }
                    }));
                }
                ForkJoinTask.invokeAll(tiles);
            }));
        }
    }

    /** Status text: how far a block-by-block level switch has got ("" when none is running). */
    private String spreadText(ViewerState v) {
        boolean[] d = v.transDone;
        if (!v.transActive || d == null) return "";
        int n = 0;
        for (boolean b : d) if (b) n++;
        return " (switching block by block: " + n + " of " + d.length + " blocks done)";
    }

    /**
     * LOD-SPREAD, render thread: picks the next blocks to switch from level {@code from} to {@code to} (null = full resolution): the
     * blocks in view, nearest to the look direction first, up to render.lod-switch-spread-maps maps' worth. In one go the block's
     * maps that the new level uses are marked for a full picture, and the ones it does not use are blanked (same bundle as the new
     * pictures, so there is no hole in between).
     *
     * @return true when no block in view is left to switch: the switch ends (blocks out of view get their pictures when they come into view)
     */
    private boolean spreadSelect(ViewerState vs, Lod from, Lod to, EyeSnap e, double[] renderEye, double cone, boolean[] done,
                                 java.util.Collection<Patch> patches) {
        final int n = data.density;
        final int perJob = Math.max(1, plugin.cfg().lodSpreadMaps / (n * n));
        final int[] ub = unitBase, uc = unitCols;
        final FaceGeometry[] gl = from == null ? geo : from.geo;
        final FaceView[] fvs = from == null ? vs.views : from.views;
        // unit -> {cos of the best tile in view, face, block column, block row}
        java.util.HashMap<Integer, double[]> cand = new java.util.HashMap<>();
        for (FaceGeometry g : gl) {
            FaceView fv = fvs[g.index];
            if (!fv.setup(renderEye[0], renderEye[1], renderEye[2])) continue;
            fv.setRealEye(e.ex, e.ey, e.ez);
            boolean[] w = fv.visibleTiles(e.lx, e.ly, e.lz, cone);
            if (w == null) continue;
            for (int t = 0; t < g.tiles(); t++) {
                if (!w[t]) continue;
                int tc = t % g.cols, tr = t / g.cols;
                int u = unitIndex(ub, uc, g.index, tc, tr, g.k);
                if (done[u]) continue;
                double[] c = g.tileCenter(tc, tr);
                double vx = c[0] - e.ex, vy = c[1] - e.ey, vz = c[2] - e.ez;
                double len = Math.sqrt(vx * vx + vy * vy + vz * vz);
                double cos = len < 1e-6 ? 1.0 : (vx * e.lx + vy * e.ly + vz * e.lz) / len;
                double[] old = cand.get(u);
                if (old == null || cos > old[0]) cand.put(u, new double[]{cos, g.index, tc / g.k, tr / g.k});
            }
        }
        if (cand.isEmpty()) {
            // done: a block still at the old level is out of view; it is sent in full when it comes back into view
            for (int idx = 0; idx < faceBase[FaceGeometry.FACES]; idx++) if (!done[unitOfNear(idx)]) vs.needFull[idx] = true;
            vs.transActive = false;
            vs.transFrom = null;
            vs.transDone = null;
            trace(vs, "switch finished");
            return true;
        }
        List<Map.Entry<Integer, double[]>> order = new ArrayList<>(cand.entrySet());
        order.sort((a, b) -> Double.compare(b.getValue()[0], a.getValue()[0]));
        final int[] fb = faceBase;
        final FaceGeometry[] g = geo;
        int blanks = 0;
        for (int i = 0; i < Math.min(perJob, order.size()); i++) {
            Map.Entry<Integer, double[]> en = order.get(i);
            done[en.getKey()] = true;
            int f = (int) en.getValue()[1], bu = (int) en.getValue()[2], bv = (int) en.getValue()[3];
            int cols = g[f].cols;
            for (int r = 0; r < n; r++) {
                for (int c = 0; c < n; c++) {
                    int idx = fb[f] + (bv * n + r) * cols + bu * n + c;
                    if (to == null || to.isRep[idx]) vs.needFull[idx] = true;
                    else if (vs.hasContent[idx]) {
                        Patch bp = prepareTile(vs, idx, null, controlPixels(idx));
                        if (bp != null) { patches.add(bp); blanks++; }
                    }
                }
            }
        }
        trace(vs, "switching " + Math.min(perJob, order.size()) + " of " + order.size() + " blocks in view (" + blanks + " maps blanked)");
        vs.wantsRender = true; // the next job continues (or ends) the switch even if the viewer stands still
        return false;
    }

    private void runJob(ModelState st, double time, List<EyeSnap> eyes, RenderParams rp, int gen) {
        long t0 = System.nanoTime();
        final dev.glbbox.gpu.GpuRenderer.Frame[] frameHolder = new dev.glbbox.gpu.GpuRenderer.Frame[1];
        try {
            long p0 = System.nanoTime();
            st.pose.evaluate(st.anim, time, st.placement, st.soup.pos, st.soup.nrm);
            long p1 = System.nanoTime();
            st.soup.build();
            long p2 = System.nanoTime();
            phasePose = (p1 - p0) / 1e6f;
            phaseSoup = (p2 - p1) / 1e6f;
            final RenderConfig ccfg = plugin.cfg();
            final double coneFar = Math.toRadians(ccfg.coneDegrees);
            // CONE-NARROW (detached; off unless render.view-cone-narrow): narrow near cone + blanking tiles that stay outside it
            final double coneNear = ccfg.coneNarrow ? Math.toRadians(ccfg.coneNearDegrees) : 0;
            final int blankJobs = ccfg.coneNarrow && ccfg.coneNearDegrees > 0 ? ccfg.coneBlankJobs : 0; // blanking goes with the narrow cone
            final FaceGeometry[] gg = geo;
            final int[] fb = faceBase;
            List<ForkJoinTask<?>> faceTasks = new ArrayList<>();
            int[] tileCount = {0};
            final java.util.concurrent.ConcurrentLinkedQueue<Patch> patches = new java.util.concurrent.ConcurrentLinkedQueue<>();
            final List<ViewerState> blanked = new ArrayList<>();
            // GPU backend: the soup is uploaded once per job; faces then render their tiles on the GPU
            final dev.glbbox.gpu.GpuRenderer gpuR = plugin.gpu();
            if (gpuR != null) {
                try {
                    frameHolder[0] = gpuR.beginFrame(st.soup, plugin.palette());
                } catch (Throwable ex) {
                    plugin.gpuFailed(ex);
                }
            }
            final dev.glbbox.gpu.GpuRenderer.Frame gpuFrame = frameHolder[0];
            final JobCtx jc = new JobCtx(st, rp, gen, gg, fb, gpuR, gpuFrame, patches, faceTasks, tileCount, blankJobs);
            // FOCUS: the box the model fits in (box-local), to tell which block cells of a face can show anything
            double[] fmin = null, fmax = null;
            if (focusActive() && st.soup.vcount > 0) {
                fmin = new double[]{Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE};
                fmax = new double[]{-Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
                final float[] sp = st.soup.pos;
                for (int i = 0, n3 = st.soup.vcount * 3; i < n3; i += 3) {
                    for (int a = 0; a < 3; a++) {
                        double v = sp[i + a];
                        if (v < fmin[a]) fmin[a] = v;
                        if (v > fmax[a]) fmax[a] = v;
                    }
                }
            }
            for (EyeSnap e : eyes) {
                final ViewerState vs = e.vs;
                // debug (quality mindist): one virtual eye for ALL faces, kept off the box, so faces seen together still join up
                final double[] renderEye = dev.glbbox.render.EyeClamp.pushOut(new double[]{e.ex, e.ey, e.ez},
                        data.sx, data.sy, data.sz, data.minEyeDist);
                final double cone = dev.glbbox.render.ViewCone.halfAngle(coneFar, coneNear, ccfg.coneNearDistance,
                        dev.glbbox.render.ViewCone.distToBox(e.ex, e.ey, e.ez, data.sx, data.sy, data.sz), vs.turn);
                if (fmin != null) { // FOCUS: faces that only show something in a few cells get a finer grid there
                    final Lod fl = focusUpdate(vs, renderEye, new double[]{e.lx, e.ly, e.lz}, fmin, fmax, st.soup.pos, st.soup.vcount, patches);
                    if (fl != null) {
                        final boolean[] fm = vs.fmask;
                        renderLevel(jc, e, renderEye, cone, fl, (f, t) -> fm[f]);
                        final int[] fo = vs.fowner;
                        renderLevel(jc, e, renderEye, cone, null, (f, t) -> !fm[f] && fo[fb[f] + t] < 0); // not the frames a plan has taken
                        continue;
                    }
                }
                if (fmin == null && vs.flod != null) focusClear(vs);
                final Lod tf = vs.transFrom;               // LOD-SPREAD: the level the blocks not yet switched are still at
                final boolean[] done = vs.transDone;
                final Lod lod = vs.lod; // level of detail for this viewer in this job (null = full resolution)
                if (lod != null && vs.blankPending) {
                    for (int idx = 0; idx < faceBase[FaceGeometry.FACES]; idx++) {
                        if (lod.isRep[idx] || !vs.hasContent[idx]) continue;
                        Patch bp = prepareTile(vs, idx, null, controlPixels(idx));
                        if (bp != null) patches.add(bp);
                    }
                    blanked.add(vs);
                }
                if (vs.transActive && done != null && done.length == unitBase[FaceGeometry.FACES]) {
                    // LOD-SPREAD: switch the next blocks; the ones that have are drawn at the new level, the others still at the old one,
                    // so the whole picture stays up to date while the new pictures trickle out
                    if (spreadSelect(vs, tf, lod, e, renderEye, cone, done, patches)) {
                        renderLevel(jc, e, renderEye, cone, lod, null); // every block in view has switched: back to the plain level
                    } else {
                        renderLevel(jc, e, renderEye, cone, lod, unitFilter(lod, done, true));
                        renderLevel(jc, e, renderEye, cone, tf, unitFilter(tf, done, false));
                    }
                } else {
                    renderLevel(jc, e, renderEye, cone, lod, null);
                }
            }
            for (ForkJoinTask<?> t : faceTasks) plugin.workers().execute(t);
            for (ForkJoinTask<?> t : faceTasks) t.join();
            phaseRaster = (System.nanoTime() - p2) / 1e6f;
            // all tiles of this frame go out back-to-back so the client applies them in the same render frame
            if (plugin.cfg().lodTrace) {
                java.util.Map<ViewerState, long[]> per = new java.util.HashMap<>();
                for (Patch pt : patches) { long[] a = per.computeIfAbsent(pt.vs, k -> new long[2]); for (Patch q = pt; q != null; q = q.next) { a[0]++; a[1] += q.payload.length; } }
                for (Map.Entry<ViewerState, long[]> en : per.entrySet())
                    trace(en.getKey(), String.format(java.util.Locale.ROOT, "job: %d packets, %d KB, job %.1f ms so far%s", en.getValue()[0], en.getValue()[1] / 1024,
                            (System.nanoTime() - t0) / 1e6, en.getKey().transActive ? " (switching block by block)" : ""));
            }
            sendPatches(patches);
            for (ViewerState v : blanked) v.blankPending = false; // the old frames may go now: the new pictures are on their way
            patchEma = patchEma * 0.7 + patches.size() * 0.3;
            lastTiles = tileCount[0];
            lastError = null;
        } catch (Throwable t) {
            lastError = t.toString();
            plugin.getLogger().warning("Render job failed for box '" + data.name + "': " + t);
        } finally {
            if (frameHolder[0] != null) {
                try { frameHolder[0].close(); } catch (Throwable ignored) { }
            }
            lastJobMillis = (System.nanoTime() - t0) / 1_000_000L;
            put(histJobMs, nJob++, (System.nanoTime() - t0) / 1e6f);
            plugin.profiler().job((System.nanoTime() - t0) / 1e6);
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
        /** Sent right after this one: the parallax header of the same tile (merged into this rectangle it would make it much larger). */
        Patch next;

        Patch(ViewerState vs, int idx, int x, int y, int w, int h, byte[] payload) {
            this.vs = vs; this.idx = idx; this.x = x; this.y = y; this.w = w; this.h = h; this.payload = payload;
        }
    }

    /** Number of non-transparent pixels of a tile picture, counted only up to {@code cap}. */
    private static int opaquePixels(byte[] d, int cap) {
        int n = 0;
        for (byte b : d) if (b != 0 && ++n >= cap) break;
        return n;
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
        return prepareTile(vs, idx, d, controlFor(vs, idx));
    }

    private Patch prepareTile(ViewerState vs, int idx, byte[] d, byte[] ctl) {
        if (vs.removed) return null;
        final int minPx = plugin.cfg().hideMinPixels; // a map with fewer opaque pixels than this counts as empty (its frame may go)
        vs.hasContent[idx] = d != null && (minPx <= 1 || opaquePixels(d, minPx) >= minPx);
        if (vs.hasContent[idx]) showNow(vs, idx);
        d = withControl(d, ctl); // x4 upscale mode: the control block must survive every update, even of a clear tile
        byte[] last = vs.lastSent[idx];
        boolean full = vs.needFull[idx];
        if (plugin.cfg().lodTrace && ctl != null && focusActive()) {
            String prob = headerProblem(d);
            if (prob != null) {
                plugin.getLogger().info("[focustrace] " + data.name + " map " + idx + " (face " + faceOfIdx(idx) + ") about to be SENT with an invalid header: "
                        + prob + "\n    sending  " + headerText(d, 32) + "\n    ctl      " + headerText(ctl, 32) + (full ? "  (full)" : "  (diff)"));
            }
            // the parallax texels change every job and travel apart: only the base header and the relocation count here
            int stable = dev.glbbox.render.ControlBlock.parStart(ctl);
            stable = stable >= 0 ? stable : ctl.length;
            if (!full && last != null && d != null && !Arrays.equals(d, 0, stable, last, 0, stable)) {
                plugin.getLogger().info("[focustrace] " + data.name + " map " + idx + " (face " + faceOfIdx(idx) + ") header changed but needFull is not set (a diff may hold it back)"
                        + "\n    new  " + headerText(d, 32) + "\n    last " + headerText(last, 32));
            }
        }
        if (d == null && last == null) {
            vs.needFull[idx] = false;
            return null;
        }
        // the parallax header changes with every job: it is compared and sent apart from the picture (only when the client
        // already holds a header of that kind; the first one goes along with the picture)
        final int px = dev.glbbox.render.ControlBlock.parStart(ctl);
        final int pn = dev.glbbox.render.ControlBlock.PAR_TEXELS;
        final boolean apart = px >= 0 && last != null && last.length == 128 * 128
                && dev.glbbox.render.ControlBlock.nibbleOfPalette(last[px]) == dev.glbbox.render.ControlBlock.PAR_MAGIC;
        if (!full && (apart ? sameApartFromHeader(d, last, px, pn) : Arrays.equals(d, last))) return null;
        byte[] a = last == null ? ZERO : last;
        byte[] b = d == null ? ZERO : d;
        int x0 = 0, y0 = 0, w = 128, h = 128;
        byte[] payload = b;
        if (!full) {
            int minX = 128, minY = 128, maxX = -1, maxY = -1, changed = 0;
            for (int y = 0; y < 128; y++) {
                int row = y * 128;
                for (int x = 0; x < 128; x++) {
                    if (apart && y == 0 && x >= px && x < px + pn) continue;
                    if (a[row + x] != b[row + x]) {
                        changed++;
                        if (x < minX) minX = x;
                        if (x > maxX) maxX = x;
                        if (y < minY) minY = y;
                        maxY = y;
                    }
                }
            }
            if (maxX < 0) return null;
            // a tiny change is not worth a whole texture rebuild on the client: keep it for a later update (the periodic full refresh catches up)
            if (changed < plugin.cfg().minChange) {
                if (plugin.cfg().lodTrace && focusActive() && ctl != null && !Arrays.equals(b, 0, Math.min(ctl.length, 32), a, 0, Math.min(ctl.length, 32)))
                    plugin.getLogger().info("[focustrace] " + data.name + " map " + idx + " (face " + faceOfIdx(idx) + ") header change HELD BACK by min-change (" + changed + " px)"
                            + "\n    new  " + headerText(b, 32) + "\n    last " + headerText(a, 32));
                return null;
            }
            x0 = minX; y0 = minY; w = maxX - minX + 1; h = maxY - minY + 1;
            if (w != 128 || h != 128) {
                payload = new byte[w * h];
                for (int y = 0; y < h; y++) System.arraycopy(b, (y0 + y) * 128 + x0, payload, y * w, w);
            }
        }
        vs.lastSent[idx] = d;
        vs.needFull[idx] = false;
        Patch pic = new Patch(vs, idx, x0, y0, w, h, payload);
        if (apart && !full && !Arrays.equals(a, px, px + pn, b, px, px + pn)) {
            pic.next = new Patch(vs, idx, px, 0, pn, 1, Arrays.copyOfRange(b, px, px + pn));
        }
        return pic;
    }

    /** Are two tiles the same picture, leaving out the parallax header texels [from, from + n) of row 0? */
    private static boolean sameApartFromHeader(byte[] a, byte[] b, int from, int n) {
        if (a == null || b == null) return Arrays.equals(a, b);
        if (a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) {
            if (i >= from && i < from + n) continue;
            if (a[i] != b[i]) return false;
        }
        return true;
    }

    /** All the patches of one job: as one bundle per viewer when render.bundle-updates is on, else one packet each. */
    private void sendPatches(java.util.Collection<Patch> patches) {
        FastMapSender fs = plugin.fastSender();
        if (!plugin.cfg().bundleUpdates || fs == null || !fs.bundleAvailable()) {
            for (Patch p : patches) sendPatch(p);
            return;
        }
        java.util.Map<ViewerState, List<Patch>> byViewer = new java.util.LinkedHashMap<>();
        for (Patch p : patches) byViewer.computeIfAbsent(p.vs, k -> new ArrayList<>()).add(p);
        for (Map.Entry<ViewerState, List<Patch>> en : byViewer.entrySet()) {
            ViewerState vs = en.getKey();
            if (vs.removed) continue;
            Object conn = vs.conn;
            List<Patch> flat = new ArrayList<>(en.getValue().size() + 8);
            for (Patch p0 : en.getValue()) for (Patch p = p0; p != null; p = p.next) flat.add(p);
            List<Object> pkts = new ArrayList<>(flat.size());
            boolean ok = conn != null;
            if (ok) {
                for (Patch p : flat) {
                    Object pk = fs.buildPacket(data.mapIds[p.idx], p.x, p.y, p.w, p.h, p.payload);
                    if (pk == null) { ok = false; break; }
                    pkts.add(pk);
                }
            }
            if (ok) {
                // the bundle holds at most 4096 packets; a job has far fewer, but split anyway
                for (int i = 0; ok && i < pkts.size(); i += 2048) {
                    int to = Math.min(pkts.size(), i + 2048);
                    long bytes = 0;
                    for (int j = i; j < to; j++) { Patch pj = flat.get(j); bytes += pj.payload.length + 24L; }
                    final long sz = bytes;
                    final Profiler prof = plugin.profiler();
                    final long q0 = System.nanoTime();
                    long now = vs.inflight.addAndGet(sz);
                    ok = fs.sendBundle(conn, pkts.subList(i, to), () -> { vs.inflight.addAndGet(-sz); prof.flushed(q0); });
                    if (!ok) vs.inflight.addAndGet(-sz);
                    else prof.queued(to - i, sz, now);
                }
            }
            if (ok) { packetsSent += en.getValue().size(); continue; }
            for (Patch p : en.getValue()) sendPatch(p);
        }
    }

    private void sendPatch(Patch p) {
        sendPatch1(p, true);
        if (p.next != null) sendPatch1(p.next, false);
    }

    /** @param count false for a parallax header patch: it costs the client next to nothing, so it is left out of the update statistics */
    private void sendPatch1(Patch p, boolean count) {
        ViewerState vs = p.vs;
        if (vs.removed) return;
        FastMapSender fs = plugin.fastSender();
        Object conn = vs.conn;
        if (fs != null && conn != null) {
            final long sz = p.payload.length + 24L;
            final Profiler prof = plugin.profiler();
            final long q0 = System.nanoTime();
            long now = vs.inflight.addAndGet(sz);
            if (fs.send(conn, data.mapIds[p.idx], p.x, p.y, p.w, p.h, p.payload, () -> { vs.inflight.addAndGet(-sz); prof.flushed(q0); })) {
                if (count) packetsSent++;
                prof.queued(1, sz, now);
                return;
            }
            vs.inflight.addAndGet(-sz);
        }
        if (!count) return;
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
            if (plugin.cfg().maxInflightKb > 0) l.add(String.format("data queued for the connection: %d KB now (limit %d KB), jobs held back so far: %d", vs.inflight.get() / 1024, plugin.cfg().maxInflightKb, vs.inflightHolds));
            if (plugin.cfg().clientLagLimit > 0) l.add(String.format("client lag: %.0f ms now (limit %.0f ms), jobs held back so far: %d", vs.clientLagMs, plugin.cfg().clientLagLimit, vs.lagHolds));
            if (tp != null) l.add(String.format("tap: packets=%d moves=%d lastMove=%.0fms ago ready=%s lastClass=%s", tp.packets, tp.moves, (System.nanoTime() - tp.lastNanos) / 1e6, tp.predictor.ready(System.nanoTime() * 1e-9), tp.lastClass));
        }
        l.add(summary("eye estimate error 3D        ", histEyeErr, nEyeErr, "%.3f", "blocks"));
        l.add(summary("eye estimate error horizontal", histEyeErrH, nEyeErr, "%.3f", "blocks"));
        l.add("eye source: " + (tapActive ? "packet-arrival timeline (exact)" : "tick samples + velocity (fallback)"));
        var gpuR = plugin.gpu();
        l.add("backend=" + (gpuR != null ? "GPU (" + gpuR.deviceName() + String.format(", last frame %.1f ms)", gpuR.lastMs) : "CPU")
                + (plugin.gpuNote().isEmpty() ? "" : "  [gpu note: " + plugin.gpuNote() + "]"));
        l.add("supersampling now=" + lastSsUsed + " (motion mode lowers it above " + plugin.cfg().motionSpeed + " blocks/s)  jobEma=" + String.format("%.1f", jobMsEma) + "ms");
        l.add("viewers=" + viewers.size() + " tiles/job=" + lastTiles + " packets=" + packetsSent + " fallbackSends=" + fallbackSends);
        {
            long nowN = System.nanoTime();
            double perSec = statsNanos == 0 ? 0 : (packetsSent - statsPackets) / ((nowN - statsNanos) * 1e-9);
            statsPackets = packetsSent;
            statsNanos = nowN;
            int budget = plugin.cfg().tileBudget;
            if (plugin.cfg().adaptiveRate) {
                for (ViewerState v : viewers.values())
                    l.add(String.format("adaptive rate: speed %.0f%%, client tick gap now %.0f ms (normal 50)", v.rate * 100, v.lastStallMs));
            }
            l.add(String.format("client load: %.0f map updates per job, ~%.0f updates/s since the last stats (each = one 128x128 texture rebuilt by the client); budget %s",
                    patchEma, perSec, budget > 0 ? budget + "/s" : "off"));
        }
        for (ViewerState v : viewers.values()) {
            int hid = 0;
            for (boolean h : v.hidden) if (h) hid++;
            l.add("level of detail: span " + (v.lod == null ? 1 : v.lod.span) + (v.prepSpan > 0 ? " (getting ready for span " + v.prepSpan + ": " + v.prepWait + " frames to show)" : "") + spreadText(v) + " (1 = full resolution)" + (dynamicMaxSpan() > 1 ? " [dynamic x" + data.dynamicMin * data.dynamicMin + "-x" + data.density * data.density + "]" : plugin.cfg().lodEnabled ? "" : " [lod off]"));
            if (focusActive()) {
                l.add("focus: " + focusText(v));
                l.addAll(focusMapLines(v));
            }
            l.add("frames shown to viewer: " + (v.hidden.length - hid) + " / " + v.hidden.length + (data.density > 1 && plugin.cfg().hideEmptyFrames ? "" : " (hiding off)"));
        }
        if (data.density > 1 && plugin.cfg().hideEmptyFrames) {
            l.add(String.format("frame show/hide on the server thread: avg %.2f ms/tick, worst %.1f ms since last stats; worst tick showed %d, hid %d; %d toggles in total",
                    visMsEma, visMsMax, visShowMax, visHideMax, visToggles));
            visMsMax = 0; visShowMax = 0; visHideMax = 0;
        }
        return l;
    }

    // ------------------------------------------------------------------ info

    public List<String> describe() {
        List<String> l = new ArrayList<>();
        ModelState st = ms;
        l.add("world=" + data.worldName + " origin=" + data.ix + "," + data.iy + "," + data.iz + " size=" + data.sx + "x" + data.sy + "x" + data.sz
                + " maps=" + data.mapCount() + " density=" + data.density + " (" + 128 * data.density + "px/block"
                + (plugin.cfg().levelOf(data.density) > 0 ? ", lv" + plugin.cfg().levelOf(data.density) : "") + ") cube=" + data.material
                + (dynamicActive() ? " dynamic=x" + data.dynamicMin * data.dynamicMin + "(far)..x" + data.density * data.density + "(near), far from " + String.format("%.1f", dynamicDistance()) + " blocks" + (data.dynamicDist > 0 ? "" : " (render.lod-step)") + (plugin.cfg().hideEmptyFrames ? "" : " [needs render.hide-empty-frames: inactive]") : ""));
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
                + " background=" + (data.background < 0 ? "transparent" : String.format("#%06X", data.background))
                + " mindist=" + (data.minEyeDist > 0 ? data.minEyeDist + " blocks" : "off"));
        l.add("viewers=" + viewers.size() + " lastJob=" + lastJobMillis + "ms tiles=" + lastTiles
                + " packets=" + packetsSent + " fallbackSends=" + fallbackSends
                + (lastError != null ? " ERROR=" + lastError : ""));
        return l;
    }
}
