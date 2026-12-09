package dev.glbbox.box;

import org.bukkit.configuration.ConfigurationSection;

import java.util.List;
import java.util.UUID;

/** Persistent definition of a box (stored in boxes.yml). */
public final class BoxData {

    public String name;
    public UUID worldId;
    public String worldName;
    /** Min corner of the display volume. */
    public int ix, iy, iz;
    /** Volume size in blocks (>= 1 each, no upper limit). */
    public int sx = 3, sy = 3, sz = 3;
    /**
     * Quality level = maps per block along each axis. 1 = standard (one item frame per block cell, 128 px/block);
     * 2 = x4 upscale (2 x 2 maps per block face, 256 px/block): four frames hang in each cell, one per horizontal
     * facing, and the resource pack's shader lays their maps out (see ControlBlock).
     */
    public int density = 1;
    public String material = "GLASS";
    /** Map ids of the 54 tiles; -1 = not created yet (0 is a valid id). */
    public int[] mapIds = newIds(54);

    public String model;
    /** null = first animation (if any), "none" = static pose. */
    public String anim;
    public boolean playing = true;
    public boolean loop = true;
    public double speed = 1.0;
    public double baseTime = 0;

    /** anim | static | none */
    public String fit = "anim";
    public double fitSize = 2.4;
    public double scale = 1.0;
    public double offX, offY, offZ;
    public double yaw, pitch, roll;
    /** center | ground */
    public String align = "center";

    /** 0 = config default. */
    public int ss = 0;
    public double dither = 1.0;
    /** 0 = config default. */
    public int fps = 0;
    /** -1 = transparent, otherwise 0xRRGGBB. */
    public int background = -1;
    /** Debug: render for a virtual eye never closer than this to a face plane (blocks); 0 = off. See FaceView.setup. */
    public double minEyeDist = 0;
    public boolean debug = false;
    /**
     * Dynamic quality: 0 = off. Otherwise the density (maps per block side) a viewer far from the box gets; {@link #density}
     * is what a close viewer gets. Must divide density (x36 = 6 with x9 = 3: far viewers get maps that each cover 2 x 2 cells).
     */
    public int dynamicMin = 0;
    /** Dynamic quality: blocks from the box surface beyond which a viewer gets the far (coarsest) quality; 0 = from render.lod-step. */
    public double dynamicDist = 0;

    public static int[] newIds(int n) {
        int[] a = new int[n];
        java.util.Arrays.fill(a, -1);
        return a;
    }

    public int mapCount() {
        return dev.glbbox.render.FaceGeometry.mapCount(sx, sy, sz, density);
    }

    public void save(ConfigurationSection s) {
        s.set("world-id", worldId.toString());
        s.set("world", worldName);
        s.set("x", ix);
        s.set("y", iy);
        s.set("z", iz);
        s.set("size", List.of(sx, sy, sz));
        s.set("density", density);
        s.set("material", material);
        s.set("maps", java.util.Arrays.stream(mapIds).boxed().toList());
        s.set("model", model);
        s.set("anim", anim);
        s.set("playing", playing);
        s.set("loop", loop);
        s.set("speed", speed);
        s.set("base-time", baseTime);
        s.set("fit", fit);
        s.set("fit-size", fitSize);
        s.set("scale", scale);
        s.set("offset", List.of(offX, offY, offZ));
        s.set("rotation", List.of(yaw, pitch, roll));
        s.set("align", align);
        s.set("ss", ss);
        s.set("dither", dither);
        s.set("fps", fps);
        s.set("background", background);
        s.set("min-eye-distance", minEyeDist);
        s.set("debug", debug);
        s.set("dynamic-min", dynamicMin);
        s.set("dynamic-distance", dynamicDist);
    }

    public static BoxData load(String name, ConfigurationSection s) {
        BoxData d = new BoxData();
        d.name = name;
        String wid = s.getString("world-id");
        try {
            d.worldId = wid == null ? null : UUID.fromString(wid);
        } catch (IllegalArgumentException e) {
            d.worldId = null;
        }
        d.worldName = s.getString("world");
        d.ix = s.getInt("x");
        d.iy = s.getInt("y");
        d.iz = s.getInt("z");
        List<Integer> size = s.getIntegerList("size");
        if (size.size() == 3) {
            d.sx = Math.max(1, size.get(0));
            d.sy = Math.max(1, size.get(1));
            d.sz = Math.max(1, size.get(2));
        }
        // 1 = standard, 2 = x4, 3 = x9, 4 = x16, 5 = x25, 6 = x36 "hyper", 7 = x49, 8 = x64, 9 = x81, 10 = x100, 11 = x121, 12 = x144, 13 = x169, 14 = x196, 15 = x225, 16 = x256, 17 = x289, 18 = x324, 19 = x361, 20 = x400, 21 = x441 upscale (k x k maps per block face); other values came from an abandoned experiment: use the next lower one
        int saved = Math.max(1, s.getInt("density", 1));
        d.density = Math.min(saved, 21);
        d.mapIds = newIds(d.mapCount());
        d.material = s.getString("material", "GLASS");
        List<Integer> maps = s.getIntegerList("maps");
        for (int i = 0; i < d.mapIds.length && i < maps.size(); i++) d.mapIds[i] = maps.get(i);
        d.model = s.getString("model");
        d.anim = s.getString("anim");
        d.playing = s.getBoolean("playing", true);
        d.loop = s.getBoolean("loop", true);
        d.speed = s.getDouble("speed", 1.0);
        d.baseTime = s.getDouble("base-time", 0);
        d.fit = s.getString("fit", "anim");
        d.fitSize = s.getDouble("fit-size", 2.4);
        d.scale = s.getDouble("scale", 1.0);
        List<Double> off = s.getDoubleList("offset");
        if (off.size() == 3) { d.offX = off.get(0); d.offY = off.get(1); d.offZ = off.get(2); }
        List<Double> rot = s.getDoubleList("rotation");
        if (rot.size() == 3) { d.yaw = rot.get(0); d.pitch = rot.get(1); d.roll = rot.get(2); }
        d.align = s.getString("align", "center");
        d.ss = s.getInt("ss", 0);
        d.dither = s.getDouble("dither", 1.0);
        d.fps = s.getInt("fps", 0);
        d.background = s.getInt("background", -1);
        d.dynamicMin = Math.max(0, s.getInt("dynamic-min", 0));
        d.dynamicDist = Math.max(0.0, s.getDouble("dynamic-distance", 0.0));
        d.minEyeDist = Math.max(0, s.getDouble("min-eye-distance", 0));
        d.debug = s.getBoolean("debug", false);
        return d;
    }
}
