package dev.glbbox.box;

import dev.glbbox.render.RenderParams;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.List;
import java.util.Map;

/** Plugin-wide settings read from config.yml. */
public final class RenderConfig {
    public int threads;
    /** Tile renderer: "cpu" (default) or "gpu" (OpenCL). Switchable at runtime with /glbbox render. */
    public String backend = "cpu";
    public int fps = 30;
    /**
     * x36 and above (6 or more maps per block along an axis) are not usable normally: the client cannot keep up. They can only be
     * chosen after /glbbox unlock. Boxes that already have such a mode keep working.
     */
    public static final int LOCKED_FROM = 6;
    public volatile boolean extremeUnlocked = false;

    public boolean isLocked(int k) {
        return k >= LOCKED_FROM && !extremeUnlocked;
    }
    /** Period of the render scheduler (ms): jobs can only start on its ticks, so the real update rate is 1000 / (n * schedulerMs). Read at start-up. */
    public int schedulerMs = 4;
    /** Upscaled boxes: hide the item frames of empty tiles from each viewer (far fewer entities for the client to draw). */
    public volatile boolean hideEmptyFrames = false;
    /** Level of detail: a viewer far from an upscaled box gets maps that each cover span x span cells (4-36x fewer frames and updates). Needs hideEmptyFrames. */
    public volatile boolean lodEnabled = false;
    /** Blocks of distance (to the box surface) per step of span: span = largest divisor of N that is <= distance / lodStep. */
    public volatile double lodStep = 1.5;
    /**
     * Parallax correction on the client (needs the glbbox_mapctl pack, upscale modes only): each map says which eye it was
     * drawn for and the shader slides it to follow the real camera. The value scales the assumed depth of the model behind the
     * face (1 = half the box size along the face normal); 0 = off.
     */
    public volatile double parallax = 0.0;
    /**
     * Corners and edges: when the eye is outside the box along an axis (the neighbouring face is visible there), the parallax sliding
     * along that axis would open a gap at the shared edge. With this on it is scaled down: to {@link #parallaxEdgeMin} of its size once
     * the eye is {@link #parallaxEdgeFade} blocks outside, smoothly in between.
     */
    public volatile boolean parallaxEdge = true;
    /** Share of the sliding kept when the eye is well outside the box along an axis (0 = none, 1 = no reduction at all). */
    public volatile double parallaxEdgeMin = 0.0;
    /** Blocks outside the box over which the sliding fades from full to {@link #parallaxEdgeMin}. */
    public volatile double parallaxEdgeFade = 0.5;
    /**
     * The weakening applies in proportion to how much of the camera's velocity is toward or away from the corner (see EdgeMotion):
     * the share from which it is fully on. 0 = always on, whatever the movement.
     */
    public volatile double parallaxEdgeMotion = 0.0;
    /**
     * Send all the maps of one render job to a viewer as one bundle packet: the client applies them in one go, so a frame never
     * shows some tiles of a job updated and the rest not (tearing: "a part is missing / late for a moment").
     */
    public volatile boolean bundleUpdates = false;
    /**
     * Do not start a new render job for a viewer whose client is more than this many milliseconds behind with applying what it was
     * sent (measured with pings that the client answers from its main thread). 0 = off. The client then never builds up a backlog
     * that it works off in a burst ("late, then suddenly very fast"); updates simply come as fast as the client can take them.
     */
    public volatile double clientLagLimit = 0.0;
    /**
     * Do not start a new render job for a viewer while more than this many KB of map data is queued for it and not yet flushed to its
     * socket. The data of a render job is encoded (and compressed) on the connection's single network thread; if the maps come faster
     * than that thread or the client can take them, the queue grows without limit, the keep-alive ends up behind it and the player is
     * kicked ("keepalive timeout"). 0 = no limit.
     */
    public volatile int maxInflightKb = 4096;
    /** How frames are hidden: false = Player#hideEntity (the client removes the entity), true = send an empty item (the entity stays, a tiny packet each way, no spawn). */
    public volatile boolean hideByItem = false;
    /** Max map updates (tiles) per second sent to one viewer, 0 = unlimited. Each update makes the client rebuild and upload a 128x128 texture. */
    public volatile int tileBudget = 0;
    /** A tile whose picture changed in fewer pixels than this is not sent yet (the change is kept for later). Each update costs the client a whole texture rebuild. 0 = send every change. */
    public volatile int minChange = 0;
    /** Slow the updates down while the client falls behind (it stops sending end-of-tick packets while it works through a backlog of map updates). */
    public volatile boolean adaptiveRate = false;
    /** GPU backend only: share of the time the GPU may spend on our rendering (0 = no limit). The game renders on the same GPU and has to wait while our kernels run. */
    public volatile double gpuDuty = 0;
    /** How many tiles around a tile with picture keep their frame (the picture can grow into them before the next tick). */
    public volatile int hideMargin = 3;
    /** Frames shown per tick and viewer at most (hiding is limited to half of it). */
    public volatile int toggleBudget = 300;
    /** Frames of a face stay shown while the viewer is within this many blocks of its plane, or is about to cross it (heading for it, within 1.5 blocks and there in ~0.35 s), so turning to it needs no entity spawns. */
    public volatile double hidePreshow = 0.75;
    public double viewDistance = 30;
    public double coneDegrees = 105;
    /**
     * TIGHT-HIDE: frames of a face the viewer is in front of are hidden when their map is empty, however close the viewer is
     * (without it, preshow keeps every frame of a face within {@link #hidePreshow} blocks of its plane, in front or behind).
     */
    public volatile boolean hideTight = true;
    /** Ticks a frame must stay unneeded before it is hidden (0 = at once). */
    public volatile int hideIdleTicks = 20;
    /** A map with fewer opaque pixels than this counts as empty (1 = only a map with nothing at all in it is empty). */
    public volatile int hideMinPixels = 1;
    /** CONE-NARROW (detached, off by default): master switch of the narrow near cone and of blanking tiles outside the cone. */
    public boolean coneNarrow = false;
    /** Narrow cone (half angle) used close to a box, see {@link dev.glbbox.render.ViewCone}; 0 = off. */
    public double coneNearDegrees = 70;
    /** Blocks from the box up to which the narrow cone is used (back to the wide one at twice that). */
    public double coneNearDistance = 1.5;
    /** Render jobs a tile may stay outside the cone before it is blanked (so its frame can go); 0 = never blank. */
    public int coneBlankJobs = 8;
    /**
     * LOD-SPREAD: when a viewer's level of detail gets finer (the usual dynamic switch on approach), the new pictures are not all
     * sent at once (hundreds of full maps in one client frame is a visible hitch): each render job switches this many maps' worth of
     * cells, the middle of the view first; the rest keep their old, coarser picture until their turn. 0 = switch everything at once.
     */
    public int lodSpreadMaps = 96;
    /**
     * FOCUS (separate from dynamic quality): when the model shrinks to a few block cells of a face, lay out its picture on a finer
     * grid there and let the idle frames of the face carry it (header relocation), so close up it stays sharp for about the same number
     * of maps. Needs the resource pack; upscaled boxes only. Off by default.
     */
    public volatile boolean focus = false;
    /** FOCUS: the finest grid (maps per block along an axis) it may use, 2..31. */
    public volatile int focusMaxDensity = 12;
    /** FOCUS: how many block cells away from the cell it draws a frame may hang (the client drops frames that are far from view). */
    public volatile int focusReach = 2;
    /** Focus: how fine a grid is worth it, as a multiple of what the screen can show at this distance (0 = always as fine as frames allow). */
    public volatile double focusDetail = 1.3;
    public volatile double focusRefDistance = 1.5;
    /** Diagnostics (runtime only, not saved): log what happens around each level-of-detail switch, see BoxRuntime#trace. */
    public volatile boolean lodTrace = false;
    public int supersampling = 2;
    public float edgeThreshold = 0.5f;
    public float mipBias = 0f;
    public int maxTextureSize = 2048;
    public int maxSendsPerTick = 40;
    public int refreshTicks = 40;
    public int paletteMaxBase = 61;
    public double planeOffset = 0.0078125;

    public float ditherNearDist = 1.5f, ditherFarDist = 6f, ditherNear = 0.10f, ditherFar = 0.65f;

    public boolean predictionEnabled = true;
    public double predictionTicks = -0.34;
    public boolean pingCompensation = true;
    public double predictionMaxTicks = 5.0;
    /** Extra offset (ticks) for the packet-arrival based estimate; 0 is theoretically exact. */
    public double tapOffsetTicks = 0.0;
    /** While a viewer moves faster than motionSpeed (blocks/s) render with at most this many samples per axis. 0 = off. */
    public int motionSupersampling = 1;
    public double motionSpeed = 1.5;

    public double[] lodDistance = {24, 40};
    public int[] lodDivisor = {2, 4};

    public float ambientSky = 0.50f, ambientGround = 0.28f, key = 0.62f, headlight = 0.18f, specular = 0.35f, exposure = 1f;
    public float[] lightDir = {-0.45f, 0.80f, -0.40f};
    public boolean specularEnabled = true;

    /** Per face (north, south, west, east, down, up): {rotate quarter turns, mirror 0/1}. */
    public int[][] orientation = new int[6][2];

    /**
     * Quality levels of a box (maps per block along an axis): 1 = standard (one map per block face, 128 px/block);
     * 2 = "x4 upscale" (2 x 2 maps, 256 px/block); 3 = "x16 upscale" (4 x 4 maps, 512 px/block); 4 = "x36 hyper" (6 x 6 maps, 768 px/block, experimental); 5 = "x9" (3 x 3); 6 = "x25" (5 x 5); 7 = "x49" (7 x 7); 8 = "x64" (8 x 8); 9 = "x81" (9 x 9); 10 = "x100" (10 x 10); 11 = "x121" (11 x 11); 12 = "x144" (12 x 12); 13 = "x169" (13 x 13); 14 = "x196" (14 x 14); 15 = "x225" (15 x 15); 16 = "x256" (16 x 16); 17 = "x289" (17 x 17); 18 = "x324" (18 x 18); 19 = "x361" (19 x 19); 20 = "x400" (20 x 20); 21 = "x441" (21 x 21). The upscale levels need
     * the resource pack glbbox_mapctl on the client.
     */
    public static final int[] LEVEL_DENSITY = {1, 2, 4, 6, 3, 5, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21};
    public static final int MAX_LEVEL = LEVEL_DENSITY.length;

    /** @return maps per block along each axis for a level (1-based), or -1 if the level does not exist */
    public int densityOf(int level) {
        return level >= 1 && level <= MAX_LEVEL ? LEVEL_DENSITY[level - 1] : -1;
    }

    /** @return the level (1-based) of a density, or 0 if none */
    public int levelOf(int k) {
        for (int i = 0; i < MAX_LEVEL; i++) if (LEVEL_DENSITY[i] == k) return i + 1;
        return 0;
    }

    public static RenderConfig from(FileConfiguration c) {
        RenderConfig r = new RenderConfig();
        int cores = Runtime.getRuntime().availableProcessors();
        ConfigurationSection rs = c.getConfigurationSection("render");
        if (rs != null) {
            r.threads = rs.getInt("threads", 0);
            r.backend = "gpu".equalsIgnoreCase(rs.getString("backend", "cpu")) ? "gpu" : "cpu";
            r.fps = clampI(rs.getInt("fps", 30), 1, 240);
            r.schedulerMs = clampI(rs.getInt("scheduler-ms", 4), 1, 10);
            r.extremeUnlocked = rs.getBoolean("unlock-extreme", false);
            r.hideEmptyFrames = rs.getBoolean("hide-empty-frames", false);
            r.lodEnabled = rs.getBoolean("lod", false);
            r.lodStep = Math.max(0.3, rs.getDouble("lod-step", 1.5));
            r.parallax = Math.max(0.0, Math.min(3.0, rs.getDouble("parallax", 0.0)));
            r.parallaxEdge = rs.getBoolean("parallax-edge", true);
            r.parallaxEdgeMin = Math.max(0.0, Math.min(1.0, rs.getDouble("parallax-edge-min", 0.0)));
            r.parallaxEdgeFade = Math.max(0.05, Math.min(5.0, rs.getDouble("parallax-edge-fade", 0.5)));
            r.parallaxEdgeMotion = Math.max(0.0, Math.min(1.0, rs.getDouble("parallax-edge-motion", 0.0)));
            r.bundleUpdates = rs.getBoolean("bundle-updates", false);
            r.clientLagLimit = Math.max(0.0, rs.getDouble("client-lag-limit", 0.0));
            r.maxInflightKb = Math.max(0, rs.getInt("max-inflight-kb", 4096));
            r.hideByItem = "item".equalsIgnoreCase(rs.getString("hide-mode", "entity"));
            r.tileBudget = Math.max(0, rs.getInt("client-tile-budget", 0));
            r.minChange = Math.max(0, rs.getInt("min-changed-pixels", 0));
            r.adaptiveRate = rs.getBoolean("adaptive-rate", false);
            r.gpuDuty = Math.max(0, Math.min(1, rs.getDouble("gpu-duty", 0)));
            r.hideMargin = clampI(rs.getInt("hide-empty-margin", 3), 0, 8);
            r.toggleBudget = clampI(rs.getInt("frame-toggles-per-tick", 300), 20, 4000);
            r.hidePreshow = Math.min(32, rs.getDouble("hide-preshow-distance", 0.75)); // negative = off
            r.viewDistance = Math.max(4, rs.getDouble("view-distance", 30));
            r.coneDegrees = Math.max(30, Math.min(180, rs.getDouble("view-cone-degrees", 105)));
            r.hideTight = rs.getBoolean("hide-tight", true);
            r.hideIdleTicks = clampI(rs.getInt("hide-empty-idle-ticks", 20), 0, 600);
            r.hideMinPixels = clampI(rs.getInt("hide-empty-min-pixels", 1), 1, 16384);
            r.coneNarrow = rs.getBoolean("view-cone-narrow", false);
            r.coneNearDegrees = Math.max(0, Math.min(180, rs.getDouble("view-cone-near-degrees", 70)));
            r.coneNearDistance = Math.max(0, Math.min(32, rs.getDouble("view-cone-near-distance", 1.5)));
            r.coneBlankJobs = clampI(rs.getInt("view-cone-blank-jobs", 8), 0, 200);
            r.lodSpreadMaps = clampI(rs.getInt("lod-switch-spread-maps", 96), 0, 5000);
            r.focus = rs.getBoolean("focus", false);
            r.focusMaxDensity = clampI(rs.getInt("focus-max-density", 12), 2, 31);
            r.focusReach = clampI(rs.getInt("focus-reach", 2), 0, 7);
            r.focusDetail = Math.max(0, Math.min(4, rs.getDouble("focus-detail", 1.3)));
            r.focusRefDistance = Math.max(0, Math.min(32, rs.getDouble("focus-ref-distance", 1.5)));
            r.supersampling = clampI(rs.getInt("supersampling", 2), 1, 4);
            r.edgeThreshold = (float) Math.max(0.05, Math.min(1.0, rs.getDouble("edge-threshold", 0.5)));
            r.mipBias = (float) rs.getDouble("mip-bias", 0.0);
            r.maxTextureSize = clampI(rs.getInt("max-texture-size", 2048), 64, 8192);
            r.maxSendsPerTick = clampI(rs.getInt("max-sends-per-tick", 40), 1, 400);
            r.refreshTicks = clampI(rs.getInt("full-refresh-ticks", 40), 10, 1200);
            r.paletteMaxBase = clampI(rs.getInt("palette-max-base", 61), 1, 61);
            r.motionSupersampling = clampI(rs.getInt("motion-supersampling", 1), 0, 4);
            r.motionSpeed = Math.max(0.1, rs.getDouble("motion-speed", 1.5));
            ConfigurationSection d = rs.getConfigurationSection("dither");
            if (d != null) {
                r.ditherNearDist = (float) d.getDouble("near-distance", 1.5);
                r.ditherFarDist = (float) d.getDouble("far-distance", 6.0);
                r.ditherNear = (float) d.getDouble("near-strength", 0.10);
                r.ditherFar = (float) d.getDouble("far-strength", 0.65);
            }
            ConfigurationSection p = rs.getConfigurationSection("prediction");
            if (p != null) {
                r.predictionEnabled = p.getBoolean("enabled", true);
                r.predictionTicks = p.getDouble("ticks", -0.34);
                r.pingCompensation = p.getBoolean("ping-compensation", true);
                r.predictionMaxTicks = p.getDouble("max-ticks", 5.0);
                r.tapOffsetTicks = p.getDouble("tap-offset-ticks", 0.0);
            }
            List<Map<?, ?>> lod = rs.getMapList("fps-lod");
            if (!lod.isEmpty()) {
                r.lodDistance = new double[lod.size()];
                r.lodDivisor = new int[lod.size()];
                for (int i = 0; i < lod.size(); i++) {
                    Object dist = lod.get(i).get("distance"), div = lod.get(i).get("divisor");
                    r.lodDistance[i] = dist instanceof Number ? ((Number) dist).doubleValue() : 24;
                    r.lodDivisor[i] = div instanceof Number ? Math.max(1, ((Number) div).intValue()) : 2;
                }
            }
        }
        if (r.threads <= 0) r.threads = Math.max(1, Math.min(8, cores / 2));
        ConfigurationSection ls = c.getConfigurationSection("lighting");
        if (ls != null) {
            r.ambientSky = (float) ls.getDouble("ambient-sky", 0.50);
            r.ambientGround = (float) ls.getDouble("ambient-ground", 0.28);
            r.key = (float) ls.getDouble("key", 0.62);
            r.headlight = (float) ls.getDouble("headlight", 0.18);
            r.specular = (float) ls.getDouble("specular", 0.35);
            r.exposure = (float) ls.getDouble("exposure", 1.0);
            r.specularEnabled = ls.getBoolean("specular-enabled", true);
            List<Double> ld = ls.getDoubleList("light-direction");
            if (ld.size() == 3) r.lightDir = new float[]{ld.get(0).floatValue(), ld.get(1).floatValue(), ld.get(2).floatValue()};
        }
        r.planeOffset = c.getDouble("frames.plane-offset", 0.0078125);
        String[] faces = {"north", "south", "west", "east", "down", "up"};
        for (int i = 0; i < 6; i++) {
            r.orientation[i][0] = c.getInt("frames.orientation." + faces[i] + ".rotate", 0) & 3;
            r.orientation[i][1] = c.getBoolean("frames.orientation." + faces[i] + ".mirror", false) ? 1 : 0;
        }
        return r;
    }

    private static int clampI(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    public RenderParams toParams() {
        RenderParams p = new RenderParams();
        p.ss = supersampling;
        p.edgeThreshold = edgeThreshold;
        p.mipBias = mipBias;
        p.ditherNearDist = ditherNearDist;
        p.ditherFarDist = ditherFarDist;
        p.ditherNear = ditherNear;
        p.ditherFar = ditherFar;
        p.ambientSky = ambientSky;
        p.ambientGround = ambientGround;
        p.key = key;
        p.headlight = headlight;
        p.specular = specular;
        p.exposure = exposure;
        p.specularEnabled = specularEnabled;
        p.setLightDir(lightDir[0], lightDir[1], lightDir[2]);
        return p;
    }

    /** FPS divisor for the nearest viewer distance. */
    public int lodDivisorFor(double distance) {
        int div = 1;
        for (int i = 0; i < lodDistance.length; i++) if (distance >= lodDistance[i]) div = Math.max(div, lodDivisor[i]);
        return div;
    }
}
