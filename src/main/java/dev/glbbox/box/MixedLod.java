package dev.glbbox.box;

import dev.glbbox.render.ControlBlock;
import dev.glbbox.render.FaceGeometry;
import java.util.HashMap;
import java.util.Map;

/**
 * MIXED-LOD: dynamic quality for pairs whose block grids do not divide (x25 near with x9 far: 5 and 3).
 *
 * <p>The classic level of detail groups span x span fine cells under one coarse map, which needs span to divide the fine grid.
 * Here the far level is simply an ordinary box of the far density (3 x 3 maps per block, header with N = 3 and span 1), and each
 * of its maps is hosted by a frame of the near level that hangs in the same block cell. The shader places a map from its header
 * and the block cell of its frame, not from which frame of the cell it is, so any frame of that cell will do.
 *
 * <p>This whole feature is this file plus a few hooks in {@link BoxRuntime}, {@link BoxManager} and the command, each marked
 * {@code MIXED-LOD}. Set {@link #ENABLED} to false (or delete the file and the marked lines) and non-dividing pairs are refused
 * again, as before; dividing pairs never use this code.
 */
final class MixedLod {
    /** Master switch. */
    static final boolean ENABLED = true;

    /** Keys of mixed levels in the per-viewer level tables: BASE + the far density. Plain spans are far below it. */
    private static final int KEY_BASE = 1000;

    private MixedLod() { }

    static int keyFor(int far) { return KEY_BASE + far; }

    static boolean isKey(int key) { return key >= KEY_BASE; }

    static int farOf(int key) { return key - KEY_BASE; }

    /** Is (near, far) an allowed pair: the far density is coarser, and it divides the near one unless mixing is enabled. */
    static boolean validPair(int near, int far) {
        return far >= 1 && far < near && (ENABLED || near % far == 0);
    }

    /** Does this box's dynamic pair need the hosted method (it is set, valid, and does not divide)? */
    static boolean applies(BoxData d) {
        int lo = d.dynamicMin;
        return ENABLED && lo >= 1 && lo < d.density && d.density % lo != 0;
    }

    /** The tables of one level; the same things as the classic ones, so the per-viewer code does not care which kind it has. */
    record Tables(int span, FaceGeometry[] geo, int[] base, int[] fineIdx, boolean[] isRep, byte[][] control) { }

    private record Key(int face, int cx, int cy, int cz, int gi, int gj) { }

    /**
     * Builds the far level of a box: its geometry, which near-level map hosts each far map, and the header each host carries.
     *
     * @param fine the near geometry and its face bases; n its density; far the far density (< n)
     */
    static Tables build(int sx, int sy, int sz, FaceGeometry[] fine, int[] fb, int n, int far) {
        FaceGeometry[] cg = FaceGeometry.create(sx, sy, sz, far);
        int[] cb = FaceGeometry.faceBase(cg);
        int[][] fc = ControlBlock.forGeometry(fine, fb);
        int[][] cc = ControlBlock.forGeometry(cg, cb);
        // every near map by (face, block cell, position inside the cell)
        Map<Key, Integer> byCell = new HashMap<>();
        for (FaceGeometry g : fine) {
            for (int tr = 0; tr < g.rows; tr++) {
                for (int tc = 0; tc < g.cols; tc++) {
                    int idx = fb[g.index] + tr * g.cols + tc;
                    int[] cell = g.frameCell(tc, tr);
                    byCell.put(new Key(g.index, cell[0], cell[1], cell[2], fc[idx][2], fc[idx][3]), idx);
                }
            }
        }
        int[] fineIdx = new int[cb[FaceGeometry.FACES]];
        boolean[] isRep = new boolean[fb[FaceGeometry.FACES]];
        byte[][] control = new byte[fb[FaceGeometry.FACES]][];
        for (FaceGeometry g : cg) {
            for (int tr = 0; tr < g.rows; tr++) {
                for (int tc = 0; tc < g.cols; tc++) {
                    int ci = cb[g.index] + tr * g.cols + tc;
                    int[] cell = g.frameCell(tc, tr);
                    int[] h = cc[ci];
                    // the near map in the same cell at the same (i, j): far < n, so it exists, and no two far maps share one
                    Integer host = byCell.get(new Key(g.index, cell[0], cell[1], cell[2], h[2], h[3]));
                    if (host == null || isRep[host]) throw new IllegalStateException("no free host frame for far map " + ci);
                    fineIdx[ci] = host;
                    isRep[host] = true;
                    control[host] = ControlBlock.pixels(h[0], far, h[2], h[3], 1);
                }
            }
        }
        return new Tables((n + far - 1) / far, cg, cb, fineIdx, isRep, control);
    }

    /**
     * The level a viewer should have: 1 (near) or the far key, switching at {@code dist} blocks with the same 8% hysteresis as the
     * classic levels. {@code tgt} is the level it has or is getting ready for; {@code lookahead} is the distance projected ahead
     * by the closing speed (used only for going finer).
     */
    static int want(int tgt, int farKey, double dist, double surfaceDist, double lookahead) {
        if (tgt == 1) return surfaceDist * 0.92 >= dist ? farKey : 1;
        return lookahead / 0.92 < dist ? 1 : tgt;
    }
}
