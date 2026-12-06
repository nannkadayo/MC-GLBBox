package dev.glbbox.box;

import dev.glbbox.render.RenderParams;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.List;
import java.util.Map;

/** Plugin-wide settings read from config.yml. */
public final class RenderConfig {
    public int threads;
    public int fps = 30;
    public double viewDistance = 30;
    public double coneDegrees = 105;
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

    public static RenderConfig from(FileConfiguration c) {
        RenderConfig r = new RenderConfig();
        int cores = Runtime.getRuntime().availableProcessors();
        ConfigurationSection rs = c.getConfigurationSection("render");
        if (rs != null) {
            r.threads = rs.getInt("threads", 0);
            r.fps = clampI(rs.getInt("fps", 30), 1, 60);
            r.viewDistance = Math.max(4, rs.getDouble("view-distance", 30));
            r.coneDegrees = Math.max(30, Math.min(180, rs.getDouble("view-cone-degrees", 105)));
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
