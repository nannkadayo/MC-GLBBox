package dev.glbbox.box;

import dev.glbbox.render.FaceGeometry;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Entity;
import org.bukkit.entity.GlowItemFrame;
import org.bukkit.entity.ItemFrame;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.map.MapView;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.BoundingBox;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** Places/removes the physical parts of a box: the block cube and the invisible glow item frames. */
public final class BoxBuilder {
    private BoxBuilder() {}

    public static NamespacedKey keyBox;
    public static NamespacedKey keyTile;

    private static final BlockFace[] HORIZONTAL = {BlockFace.EAST, BlockFace.NORTH, BlockFace.WEST, BlockFace.SOUTH};

    public static BlockFace faceOf(FaceGeometry g) {
        if (g.dx > 0) return BlockFace.EAST;
        if (g.dx < 0) return BlockFace.WEST;
        if (g.dy > 0) return BlockFace.UP;
        if (g.dy < 0) return BlockFace.DOWN;
        if (g.dz > 0) return BlockFace.SOUTH;
        return BlockFace.NORTH;
    }

    /** Fills the volume with {@code material} (AIR leaves it empty). */
    public static void placeCube(World w, BoxData d, Material material) {
        for (int x = 0; x < d.sx; x++) {
            for (int y = 0; y < d.sy; y++) {
                for (int z = 0; z < d.sz; z++) {
                    w.getBlockAt(d.ix + x, d.iy + y, d.iz + z).setType(material, false);
                }
            }
        }
    }

    public static void clearCube(World w, BoxData d) {
        placeCube(w, d, Material.AIR);
    }

    public static ItemStack mapItem(MapView view) {
        ItemStack it = new ItemStack(Material.FILLED_MAP);
        MapMeta meta = (MapMeta) it.getItemMeta();
        meta.setMapView(view);
        it.setItemMeta(meta);
        return it;
    }

    private static void loadChunks(World w, BoxData d) {
        for (int cx = (d.ix - 2) >> 4; cx <= (d.ix + d.sx + 1) >> 4; cx++) {
            for (int cz = (d.iz - 2) >> 4; cz <= (d.iz + d.sz + 1) >> 4; cz++) w.getChunkAt(cx, cz);
        }
    }

    /** Spawns every frame. The cube must already exist (or the temporary barrier fallback is used). */
    public static int spawnFrames(World w, BoxData d, MapStore store) {
        loadChunks(w, d);
        Material cube = Material.matchMaterial(d.material, false);
        boolean cubeSolid = cube != null && !cube.isAir() && cube.isSolid();
        // For non-solid / air cubes: temporary barriers so every frame has something to attach to.
        List<Object[]> restore = new ArrayList<>();
        if (!cubeSolid) {
            for (int x = 0; x < d.sx; x++) for (int y = 0; y < d.sy; y++) for (int z = 0; z < d.sz; z++) {
                Block b = w.getBlockAt(d.ix + x, d.iy + y, d.iz + z);
                restore.add(new Object[]{b, b.getBlockData()});
                b.setType(Material.BARRIER, false);
            }
        }
        int spawned = 0;
        try {
            FaceGeometry[] geo = FaceGeometry.create(d.sx, d.sy, d.sz);
            int[] base = FaceGeometry.faceBase(geo);
            for (FaceGeometry g : geo) {
                BlockFace bf = faceOf(g);
                for (int tr = 0; tr < g.rows; tr++) {
                    for (int tc = 0; tc < g.cols; tc++) {
                        int[] cell = g.frameCell(tc, tr);
                        Block cellBlock = w.getBlockAt(d.ix + cell[0], d.iy + cell[1], d.iz + cell[2]);
                        int idx = base[g.index] + tr * g.cols + tc;
                        ItemStack item = store.item(idx);
                        if (spawnOne(cellBlock, bf, item, d.name, idx)) spawned++;
                    }
                }
            }
        } finally {
            for (Object[] r : restore) ((Block) r[0]).setBlockData((BlockData) r[1], false);
        }
        return spawned;
    }

    private static boolean spawnOne(Block cell, BlockFace facing, ItemStack item, String boxName, int tileIdx) {
        World w = cell.getWorld();
        // Spawning hanging entities needs a solid neighbour in a horizontal direction; add a temporary one if missing.
        Block temp = null;
        BlockData prev = null;
        boolean solid = false;
        for (BlockFace h : HORIZONTAL) if (cell.getRelative(h).getType().isSolid()) { solid = true; break; }
        if (!solid) {
            for (BlockFace h : HORIZONTAL) {
                Block nb = cell.getRelative(h);
                if (nb.getType().isAir()) {
                    temp = nb;
                    prev = nb.getBlockData();
                    nb.setType(Material.BARRIER, false);
                    break;
                }
            }
        }
        try {
            w.spawn(cell.getLocation().add(0.5, 0.5, 0.5), GlowItemFrame.class, e -> {
                e.setFacingDirection(facing, true);
                e.setVisible(false);
                e.setFixed(true);
                e.setInvulnerable(true);
                e.setPersistent(true);
                e.setSilent(true);
                e.setItemDropChance(0f);
                e.setItem(item, false);
                e.getPersistentDataContainer().set(keyBox, PersistentDataType.STRING, boxName);
                e.getPersistentDataContainer().set(keyTile, PersistentDataType.INTEGER, tileIdx);
            });
            return true;
        } catch (RuntimeException ex) {
            return false;
        } finally {
            if (temp != null) temp.setBlockData(prev, false);
        }
    }

    /** All item frames belonging to a box (loads the needed chunks). */
    public static List<ItemFrame> findFrames(World w, BoxData d) {
        loadChunks(w, d);
        BoundingBox bb = new BoundingBox(d.ix - 1.5, d.iy - 1.5, d.iz - 1.5, d.ix + d.sx + 1.5, d.iy + d.sy + 1.5, d.iz + d.sz + 1.5);
        Collection<Entity> near = w.getNearbyEntities(bb, e -> e instanceof ItemFrame);
        List<ItemFrame> out = new ArrayList<>();
        for (Entity e : near) {
            String n = e.getPersistentDataContainer().get(keyBox, PersistentDataType.STRING);
            if (d.name.equals(n)) out.add((ItemFrame) e);
        }
        return out;
    }

    /** Puts the (possibly re-created) maps back into the existing frames, matched by their stored tile index. */
    public static int relinkFrames(World w, BoxData d, MapStore store) {
        int n = 0;
        for (ItemFrame f : findFrames(w, d)) {
            Integer idx = f.getPersistentDataContainer().get(keyTile, PersistentDataType.INTEGER);
            if (idx == null || idx < 0 || idx >= d.mapIds.length) continue;
            f.setItem(store.item(idx), false);
            n++;
        }
        return n;
    }

    public static int removeFrames(World w, BoxData d) {
        List<ItemFrame> frames = findFrames(w, d);
        for (ItemFrame f : frames) {
            f.setItem(null, false);
            f.remove();
        }
        return frames.size();
    }
}
