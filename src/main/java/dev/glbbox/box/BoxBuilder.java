package dev.glbbox.box;

import dev.glbbox.render.FaceGeometry;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.ItemDisplay;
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

    /** How many blocks beyond the cube the frames of a box reach: 1 normally, one more per extra layer of upscaled boxes. */
    public static int reach(BoxData d) {
        return d.density > 1 ? dev.glbbox.render.ControlBlock.layers(d.density) : 1;
    }

    /** Upscaled boxes used to hang frames up to two layers further out; look that far so such leftovers are still found. */
    private static int searchReach(BoxData d) {
        return d.density > 1 ? 3 : reach(d);
    }

    private static void loadChunks(World w, BoxData d) {
        int r = searchReach(d) + 1;
        for (int cx = (d.ix - r) >> 4; cx <= (d.ix + d.sx + r - 1) >> 4; cx++) {
            for (int cz = (d.iz - r) >> 4; cz <= (d.iz + d.sz + r - 1) >> 4; cz++) w.getChunkAt(cx, cz);
        }
    }

    /**
     * Spawns every map holder: one item frame per block cell for density 1. For the upscale modes the maps of one block
     * face (2x2 for x4, 4x4 for x16) are spread over frames that hang on every facing of the cells next to the face
     * (6 per cell) and, for x16, of two more layers of cells further out; the resource pack's shader gathers them.
     * The cube must already exist (or the temporary barrier fallback is used).
     */
    public static int spawnFrames(World w, BoxData d, MapStore store, RenderConfig cfg) {
        loadChunks(w, d);
        if (d.density > 1) return spawnUpscaled(w, d, store);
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
            FaceGeometry[] geo = FaceGeometry.create(d.sx, d.sy, d.sz, 1);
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

    /** Frame facing for each shader facing code (0 N, 1 S, 2 W, 3 E, 4 UP, 5 DOWN): the slot of a sub-map inside its cell. */
    private static final BlockFace[] SLOT_FACINGS = {BlockFace.NORTH, BlockFace.SOUTH, BlockFace.WEST, BlockFace.EAST, BlockFace.UP, BlockFace.DOWN};

    /**
     * Upscale modes: every sub-map of a block face gets its own frame, all inside the face cell. Sub-map (gi, gj) is
     * frame number gj*k+gi; its facing is (n % 6), so with more than six sub-maps (x16) several fixed frames with the
     * same facing overlap - they survive that, and every frame stays next to the picture it draws, so the client never
     * culls it away. The control block at the top-left of the map tells the shader where the picture goes (see
     * ControlBlock). The block a frame hangs on is borrowed as a temporary barrier while it is created.
     */
    private static int spawnUpscaled(World w, BoxData d, MapStore store) {
        FaceGeometry[] geo = FaceGeometry.create(d.sx, d.sy, d.sz, d.density);
        int[] base = FaceGeometry.faceBase(geo);
        int[][] ctl = dev.glbbox.render.ControlBlock.forGeometry(geo, base);
        int spawned = 0;
        for (FaceGeometry g : geo) {
            for (int tr = 0; tr < g.rows; tr++) {
                for (int tc = 0; tc < g.cols; tc++) {
                    int idx = base[g.index] + tr * g.cols + tc;
                    int layer = ctl[idx][4], slot = ctl[idx][5];
                    int[] cell = g.frameCell(tc, tr);
                    Block cellBlock = w.getBlockAt(d.ix + cell[0] + g.dx * layer, d.iy + cell[1] + g.dy * layer, d.iz + cell[2] + g.dz * layer);
                    if (spawnHanging(cellBlock, SLOT_FACINGS[slot], store.item(idx), d.name, idx)) spawned++;
                }
            }
        }
        return spawned;
    }

    /** spawnOne with the block behind the frame temporarily made solid if it is not. */
    private static boolean spawnHanging(Block cell, BlockFace facing, ItemStack item, String boxName, int tileIdx) {
        Block support = cell.getRelative(facing.getOppositeFace());
        BlockData prev = null;
        boolean borrowed = !support.getType().isSolid();
        if (borrowed) {
            prev = support.getBlockData();
            support.setType(Material.BARRIER, false);
        }
        try {
            return spawnOne(cell, facing, item, boxName, tileIdx);
        } finally {
            if (borrowed) support.setBlockData(prev, false);
        }
    }

    public static boolean spawnOne(Block cell, BlockFace facing, ItemStack item, String boxName, int tileIdx) {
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
            // Paper refuses a frame that overlaps another one (x16 puts up to three frames of one facing in a cell);
            // the /summon command does not check, so let the console summon it.
            return summonOverlapping(cell, facing, item, boxName, tileIdx);
        } finally {
            if (temp != null) temp.setBlockData(prev, false);
        }
    }

    private static boolean summonOverlapping(Block cell, BlockFace facing, ItemStack item, String boxName, int tileIdx) {
        try {
            if (!(item.getItemMeta() instanceof MapMeta mm) || mm.getMapView() == null) return false;
            int facingByte = switch (facing) {
                case DOWN -> 0; case UP -> 1; case NORTH -> 2; case SOUTH -> 3; case WEST -> 4; default -> 5;
            };
            String esc = boxName.replace("\\", "\\\\").replace("\"", "\\\"");
            String cmd = "execute in " + cell.getWorld().getKey() + " run summon glow_item_frame "
                + cell.getX() + " " + cell.getY() + " " + cell.getZ()
                + " {Facing:" + facingByte + "b,Fixed:1b,Invisible:1b,Invulnerable:1b,Silent:1b,ItemDropChance:0f,"
                + "Item:{id:\"minecraft:filled_map\",count:1,components:{\"minecraft:map_id\":" + mm.getMapView().getId() + "}},"
                + "BukkitValues:{\"" + keyBox + "\":\"" + esc + "\",\"" + keyTile + "\":" + tileIdx + "}}";
            return org.bukkit.Bukkit.dispatchCommand(org.bukkit.Bukkit.getConsoleSender(), cmd);
        } catch (RuntimeException ex2) {
            return false;
        }
    }

    /** All map holders (item frames and item displays) belonging to a box (loads the needed chunks). */
    public static List<Entity> findFrames(World w, BoxData d) {
        loadChunks(w, d);
        double m = searchReach(d) + 0.5; // the cells with frames reach `reach` blocks beyond the cube (older upscaled boxes: 3)
        BoundingBox bb = new BoundingBox(d.ix - m, d.iy - m, d.iz - m, d.ix + d.sx + m, d.iy + d.sy + m, d.iz + d.sz + m);
        Collection<Entity> near = w.getNearbyEntities(bb, e -> e instanceof ItemFrame || e instanceof ItemDisplay);
        List<Entity> out = new ArrayList<>();
        for (Entity e : near) {
            String n = e.getPersistentDataContainer().get(keyBox, PersistentDataType.STRING);
            if (d.name.equals(n)) out.add(e);
        }
        return out;
    }

    /** Puts the (possibly re-created) maps back into the existing holders, matched by their stored tile index. */
    public static int relinkFrames(World w, BoxData d, MapStore store) {
        int n = 0;
        for (Entity e : findFrames(w, d)) {
            Integer idx = e.getPersistentDataContainer().get(keyTile, PersistentDataType.INTEGER);
            if (idx == null || idx < 0 || idx >= d.mapIds.length) continue;
            if (e instanceof ItemFrame f) f.setItem(store.item(idx), false);
            else if (e instanceof ItemDisplay id) id.setItemStack(store.item(idx));
            n++;
        }
        return n;
    }

    public static int removeFrames(World w, BoxData d) {
        List<Entity> frames = findFrames(w, d);
        for (Entity e : frames) {
            if (e instanceof ItemFrame f) f.setItem(null, false);
            e.remove();
        }
        return frames.size();
    }
}
