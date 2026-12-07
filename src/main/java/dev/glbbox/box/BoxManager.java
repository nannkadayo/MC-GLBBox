package dev.glbbox.box;

import dev.glbbox.GlbBoxPlugin;
import dev.glbbox.render.FaceGeometry;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/** Owns every box: persistence (boxes.yml), creation, removal and the per-tick driver. */
public final class BoxManager {
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_\\-]{1,32}");

    private final GlbBoxPlugin plugin;
    private final File file;
    private final Map<String, BoxRuntime> boxes = new LinkedHashMap<>();
    private boolean saveRequested;
    private volatile BoxRuntime[] snap = new BoxRuntime[0];

    private void rebuildSnap() {
        snap = boxes.values().toArray(new BoxRuntime[0]);
    }

    /** Called from the render scheduler thread. */
    public void fastTick(long nowNanos) {
        for (BoxRuntime b : snap) {
            try {
                b.fastTick(nowNanos);
            } catch (RuntimeException e) {
                b.lastError = e.toString();
            }
        }
    }

    public BoxManager(GlbBoxPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "boxes.yml");
    }

    public Collection<BoxRuntime> all() {
        return boxes.values();
    }

    public BoxRuntime get(String name) {
        BoxRuntime b = boxes.get(name);
        if (b != null) return b;
        for (Map.Entry<String, BoxRuntime> e : boxes.entrySet()) if (e.getKey().equalsIgnoreCase(name)) return e.getValue();
        return null;
    }

    public List<String> names() {
        return new ArrayList<>(boxes.keySet());
    }

    public void load() {
        boxes.clear();
        if (!file.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection root = y.getConfigurationSection("boxes");
        if (root == null) return;
        for (String name : root.getKeys(false)) {
            ConfigurationSection s = root.getConfigurationSection(name);
            if (s == null) continue;
            try {
                BoxData d = BoxData.load(name, s);
                boxes.put(name, new BoxRuntime(plugin, d));
            } catch (RuntimeException e) {
                plugin.getLogger().warning("Could not load box '" + name + "': " + e);
            }
        }
        rebuildSnap();
    }

    public void requestSave() {
        saveRequested = true;
    }

    public void saveIfRequested() {
        if (saveRequested) save();
    }

    public void save() {
        saveRequested = false;
        YamlConfiguration y = new YamlConfiguration();
        ConfigurationSection root = y.createSection("boxes");
        for (BoxRuntime b : boxes.values()) {
            b.rebase();
            b.data.save(root.createSection(b.data.name));
        }
        try {
            plugin.getDataFolder().mkdirs();
            y.save(file);
        } catch (IOException e) {
            plugin.getLogger().severe("Could not save boxes.yml: " + e);
        }
    }

    public static boolean validName(String n) {
        return n != null && NAME.matcher(n).matches();
    }

    /** Sizes only need to be positive; the one hard bound is that the map count must fit an int array. */
    private static void checkSize(int sx, int sy, int sz) {
        if (sx < 1) throw new IllegalArgumentException("大きさ(幅)は 1 以上にしてください");
        if (sy < 1) throw new IllegalArgumentException("大きさ(高さ)は 1 以上にしてください");
        if (sz < 1) throw new IllegalArgumentException("大きさ(奥行)は 1 以上にしてください");
        FaceGeometry.mapCount(sx, sy, sz);
    }

    private void checkPlacement(World w, BoxRuntime self, int ix, int iy, int iz, int sx, int sy, int sz) {
        // long arithmetic: sizes are unbounded, so int sums could overflow and slip past these checks
        if (iy < w.getMinHeight() + 1 || (long) iy + sy + 1 > w.getMaxHeight()) throw new IllegalArgumentException("高さが範囲外です (この高さのワールドには収まりません)");
        for (BoxRuntime o : boxes.values()) {
            if (o == self) continue;
            BoxData od = o.data;
            // frames stick out one block on every side, so keep one block of clearance
            if (od.worldId != null && od.worldId.equals(w.getUID())
                    && ix - 1L <= (long) od.ix + od.sx && od.ix - 1L <= (long) ix + sx
                    && iy - 1L <= (long) od.iy + od.sy && od.iy - 1L <= (long) iy + sy
                    && iz - 1L <= (long) od.iz + od.sz && od.iz - 1L <= (long) iz + sz) {
                throw new IllegalArgumentException("箱 '" + od.name + "' と重なります（箱同士は2ブロック以上離してください）");
            }
        }
    }

    /** Creates the cube, the maps and the frames. Main thread only. */
    public BoxRuntime create(String name, World w, int ix, int iy, int iz, int sx, int sy, int sz, String materialName) {
        if (!validName(name)) throw new IllegalArgumentException("名前は英数字・_・- の1〜32文字にしてください");
        if (get(name) != null) throw new IllegalArgumentException("同名の箱が既に存在します: " + name);
        checkSize(sx, sy, sz);
        Material mat = Material.AIR;
        String matName = "AIR";
        if (materialName != null && !materialName.equalsIgnoreCase("air") && !materialName.equalsIgnoreCase("none")) {
            mat = Material.matchMaterial(materialName.toUpperCase(Locale.ROOT));
            if (mat == null || !mat.isBlock() || mat.isAir()) throw new IllegalArgumentException("ブロック名が不正です: " + materialName);
            matName = mat.name();
        }
        checkPlacement(w, null, ix, iy, iz, sx, sy, sz);
        BoxData d = new BoxData();
        d.name = name;
        d.worldId = w.getUID();
        d.worldName = w.getName();
        d.ix = ix;
        d.iy = iy;
        d.iz = iz;
        d.sx = sx;
        d.sy = sy;
        d.sz = sz;
        d.mapIds = BoxData.newIds(d.mapCount());
        d.fitSize = -1; // auto: fill the box
        d.align = "ground";
        d.material = matName;
        BoxRuntime rt = new BoxRuntime(plugin, d);
        rt.prepare();
        BoxBuilder.placeCube(w, d, mat);
        int n = BoxBuilder.spawnFrames(w, d, rt.store);
        if (n != d.mapCount()) plugin.getLogger().warning("Box '" + name + "': spawned only " + n + "/" + d.mapCount() + " frames");
        boxes.put(name, rt);
        rebuildSnap();
        save();
        return rt;
    }

    /**
     * Changes the box size in place: frames and cube are rebuilt, existing maps are reused. The box keeps its floor
     * level and stays centred on its horizontal centre. @return number of frames spawned.
     */
    public int resize(BoxRuntime rt, int nsx, int nsy, int nsz) {
        BoxData d = rt.data;
        World w = rt.world();
        if (w == null) throw new IllegalArgumentException("ワールドが読み込まれていません");
        checkSize(nsx, nsy, nsz);
        int nix = d.ix + Math.floorDiv(d.sx - nsx, 2), niz = d.iz + Math.floorDiv(d.sz - nsz, 2);
        checkPlacement(w, rt, nix, d.iy, niz, nsx, nsy, nsz);
        rt.clearViewers();
        BoxBuilder.removeFrames(w, d);
        Material m = Material.matchMaterial(d.material);
        boolean solid = m != null && !m.isAir();
        if (solid) BoxBuilder.clearCube(w, d);
        if (d.fitSize > 0) {
            d.fitSize *= Math.min(nsx, Math.min(nsy, nsz)) / (double) Math.min(d.sx, Math.min(d.sy, d.sz));
        }
        int[] old = d.mapIds;
        d.sx = nsx; d.sy = nsy; d.sz = nsz;
        d.ix = nix; d.iz = niz;
        d.mapIds = BoxData.newIds(d.mapCount());
        System.arraycopy(old, 0, d.mapIds, 0, Math.min(old.length, d.mapIds.length));
        rt.sizeChanged();
        if (solid) BoxBuilder.placeCube(w, d, m);
        int n = BoxBuilder.spawnFrames(w, d, rt.store);
        save();
        return n;
    }

    public void remove(BoxRuntime rt) {
        rt.shutdown();
        World w = rt.world();
        if (w != null) {
            BoxBuilder.removeFrames(w, rt.data);
            Material m = Material.matchMaterial(rt.data.material);
            if (m != null && !m.isAir()) BoxBuilder.clearCube(w, rt.data);
        }
        boxes.remove(rt.data.name);
        rebuildSnap();
        save();
    }

    /** Re-spawns the frames (repair after something removed them). */
    public int refreshFrames(BoxRuntime rt) {
        World w = rt.world();
        if (w == null) return 0;
        rt.prepare();
        BoxBuilder.removeFrames(w, rt.data);
        Material m = Material.matchMaterial(rt.data.material);
        if (m != null && !m.isAir()) BoxBuilder.placeCube(w, rt.data, m);
        int n = BoxBuilder.spawnFrames(w, rt.data, rt.store);
        rt.clearViewers();
        return n;
    }

    public void tick(long nowNanos) {
        for (BoxRuntime b : boxes.values()) {
            try {
                if (b.prepare()) b.tick(nowNanos);
            } catch (RuntimeException e) {
                b.lastError = e.toString();
                plugin.getLogger().warning("Box '" + b.data.name + "' tick failed: " + e);
            }
        }
    }

    public void shutdown() {
        save();
        for (BoxRuntime b : boxes.values()) b.shutdown();
    }

    public UUID worldIdOf(String name) {
        BoxRuntime b = get(name);
        return b == null ? null : b.data.worldId;
    }
}
