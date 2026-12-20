package dev.glbbox.box;

import dev.glbbox.render.ControlBlock;
import dev.glbbox.render.FaceGeometry;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * FOCUS: keeps the picture sharp when the viewer comes close, without more maps than the box already has.
 *
 * <p>Seen through a window, a model shrinks towards the point under the eye as the eye nears the face plane (t = dE / depth in
 * FaceView.project): close up, the picture fills only a few block cells of the face and the rest of its maps are empty (and their
 * frames hidden). At the same time each map pixel looks bigger on screen, so the little picture that is left looks blurry. This puts
 * the idle maps to work: a face that only shows something in a window of cells gets its picture laid out on a finer grid there
 * (F maps per block instead of n), and the maps of that grid are carried by the frames of the whole face. A frame does not have to
 * hang in the cell it draws for: the header of its map (see ControlBlock.relocate) tells the shader to draw it in another cell of the
 * same face.
 *
 * <p>Nothing here depends on the server or the render backend: it only decides windows, grids and which frame carries which map.
 * It is off by default (render.focus) and is a separate mode from dynamic quality.
 */
final class Focus {
    private Focus() { }

    private static final AtomicInteger SERIAL = new AtomicInteger();

    /** The plan of one face for one viewer: the window, its grid, and the frame that carries every map of the window. */
    static final class Plan {
        final int id = SERIAL.incrementAndGet();
        /** The window: wt x ht tiles of the f-maps-per-block grid of the face, starting at tile (t0c, t0r) of that grid. */
        final int face, t0c, t0r, wt, ht, f;
        /** The window as a geometry of its own (f maps per block). */
        final FaceGeometry geo;
        /** Window tile -> index of the map (frame) that carries it, in the numbering of the whole box. */
        final int[] host;
        /** Window tile -> header pixels (base header, plus the relocation when the frame hangs in another cell). */
        final byte[][] header;
        /** Bit per face of the box whose frames this plan borrows (not its own face): those faces must stay out of view. */
        final int lenders;
        /** The reach the plan was laid out with (a plan stays valid only for the setting it was made for). */
        int reach;
        /** For the stats line: the eye's distance from the face and the finest grid the screen would show, when the plan was made. */
        double builtDist; long builtMs;
        int builtCap;

        Plan(int face, int t0c, int t0r, int wt, int ht, int f, FaceGeometry geo, int[] host, byte[][] header, int lenders) {
            this.face = face; this.t0c = t0c; this.t0r = t0r; this.wt = wt; this.ht = ht; this.f = f;
            this.geo = geo; this.host = host; this.header = header; this.lenders = lenders;
        }

        /** Does this plan's window contain the rectangle {minx, miny, maxx, maxy} (blocks, from the face's top-left corner)? */
        boolean covers(double[] r) {
            return r[0] >= (double) t0c / f - 1e-9 && r[1] >= (double) t0r / f - 1e-9
                    && r[2] <= (double) (t0c + wt) / f + 1e-9 && r[3] <= (double) (t0r + ht) / f + 1e-9;
        }

        String text() {
            return "face " + face + ": " + f + " maps per block over " + String.format(java.util.Locale.ROOT, "%.2fx%.2f", (double) wt / f, (double) ht / f) + " blocks (" + wt + "x" + ht + " maps; made at " + String.format(java.util.Locale.ROOT, "%.2f", builtDist) + " blocks from the face, where the screen shows up to " + builtCap + " maps/block)";
        }
    }

    /**
     * The block cells of a face that can show something, for an eye and a model that fits the box {@code bmin..bmax} (box-local).
     * The eight corners are projected through the eye onto the face plane the way FaceView does; the projection of a box is the hull
     * of its corners, so the model cannot reach outside the rectangle.
     *
     * @return {c0, r0, wc, hr} in cells along the face's right / down axes, or null when the whole face has to stay as it is (the eye is
     *         not in front of the plane, a corner is level with or behind the eye, or the window covers the whole face)
     */
    static int[] window(FaceGeometry g, double[] e, double[] bmin, double[] bmax, double margin) {
        return cells(g, rect(g, e, bmin, bmax, margin));
    }

    /** The cells {c0, r0, wc, hr} a rectangle touches, or null (no rectangle, or all of the face). */
    static int[] cells(FaceGeometry g, double[] r) {
        if (r == null) return null;
        int cc = g.cellCols(), cr = g.cellRows();
        int c0 = Math.max(0, (int) Math.floor(r[0])), c1 = Math.min(cc - 1, (int) Math.ceil(r[2]) - 1);
        int r0 = Math.max(0, (int) Math.floor(r[1])), r1 = Math.min(cr - 1, (int) Math.ceil(r[3]) - 1);
        if (c1 < c0 || r1 < r0) return null; // nothing of the model lands on this face
        if (c0 == 0 && r0 == 0 && c1 == cc - 1 && r1 == cr - 1) return null;
        return new int[]{c0, r0, c1 - c0 + 1, r1 - r0 + 1};
    }

    /**
     * The same as {@link #window} but as the rectangle {minx, miny, maxx, maxy} in blocks from the face's top-left corner, clipped to the
     * face (the window does not have to start on a block boundary: a small picture then needs fewer maps for the same grid).
     */
    static double[] rect(FaceGeometry g, double[] e, double[] bmin, double[] bmax, double margin) {
        double d = g.nSign * (g.origin[g.nAxis] - e[g.nAxis]);
        if (d <= 1e-3) return null;
        double a = g.rSign * (e[g.rAxis] - g.origin[g.rAxis]);
        double b = g.cSign * (e[g.cAxis] - g.origin[g.cAxis]);
        double minx = Double.MAX_VALUE, maxx = -Double.MAX_VALUE, miny = Double.MAX_VALUE, maxy = -Double.MAX_VALUE;
        for (int m = 0; m < 8; m++) {
            double[] v = {(m & 1) == 0 ? bmin[0] : bmax[0], (m & 2) == 0 ? bmin[1] : bmax[1], (m & 4) == 0 ? bmin[2] : bmax[2]};
            double z = g.nSign * (v[g.nAxis] - e[g.nAxis]);
            if (z < 1e-3) return null;
            double t = d / z;
            double x = a + g.rSign * (v[g.rAxis] - e[g.rAxis]) * t;
            double y = b + g.cSign * (v[g.cAxis] - e[g.cAxis]) * t;
            minx = Math.min(minx, x); maxx = Math.max(maxx, x);
            miny = Math.min(miny, y); maxy = Math.max(maxy, y);
        }
        return clip(g, minx, maxx, miny, maxy, margin);
    }

    /**
     * The same for the vertices of the model itself ({@code pts}: x, y, z per vertex, box-local) instead of the box around them: the
     * projection of a mesh is the hull of its vertices, and the model fills only part of its bounding box, so this is much tighter
     * (a figure with its arms down: the box is as wide as the arms can reach, the figure is not).
     */
    static double[] rect(FaceGeometry g, double[] e, float[] pts, int count, double margin) {
        double d = g.nSign * (g.origin[g.nAxis] - e[g.nAxis]);
        if (d <= 1e-3) return null;
        double a = g.rSign * (e[g.rAxis] - g.origin[g.rAxis]);
        double b = g.cSign * (e[g.cAxis] - g.origin[g.cAxis]);
        double minx = Double.MAX_VALUE, maxx = -Double.MAX_VALUE, miny = Double.MAX_VALUE, maxy = -Double.MAX_VALUE;
        final int na = g.nAxis, ra = g.rAxis, ca = g.cAxis;
        final double ns = g.nSign, rs = g.rSign, cs = g.cSign;
        for (int i = 0, n3 = count * 3; i < n3; i += 3) {
            double z = ns * (pts[i + na] - e[na]);
            if (z < 1e-3) return null;
            double t = d / z;
            double x = a + rs * (pts[i + ra] - e[ra]) * t;
            double y = b + cs * (pts[i + ca] - e[ca]) * t;
            if (x < minx) minx = x;
            if (x > maxx) maxx = x;
            if (y < miny) miny = y;
            if (y > maxy) maxy = y;
        }
        if (count <= 0) return null;
        return clip(g, minx, maxx, miny, maxy, margin);
    }

    private static double[] clip(FaceGeometry g, double minx, double maxx, double miny, double maxy, double margin) {
        // The margin is for what the model does between two updates, and that shrinks with the picture (a model near the plane
        // is drawn the size of the eye's distance to it, so a small window moves little): scale it with the window, not below a quarter.
        margin *= Math.max(0.55, Math.min(1.0, Math.max(maxx - minx, maxy - miny) / 1.5));
        int cc = g.cellCols(), cr = g.cellRows();
        double x0 = Math.max(0, minx - margin), x1 = Math.min(cc, maxx + margin);
        double y0 = Math.max(0, miny - margin), y1 = Math.min(cr, maxy + margin);
        if (x1 <= x0 || y1 <= y0) return null;
        return new double[]{x0, y0, x1, y1};
    }

    /** The tiles {t0c, t0r, wt, ht} of the f-maps-per-block grid that cover the rectangle. */
    static int[] tiles(double[] r, int f, int cc, int cr) {
        int t0c = Math.max(0, (int) Math.floor(r[0] * f + 1e-9)), t1c = Math.min(cc * f, (int) Math.ceil(r[2] * f - 1e-9));
        int t0r = Math.max(0, (int) Math.floor(r[1] * f + 1e-9)), t1r = Math.min(cr * f, (int) Math.ceil(r[3] * f - 1e-9));
        return new int[]{t0c, t0r, Math.max(1, t1c - t0c), Math.max(1, t1r - t0r)};
    }

    /**
     * One step of the planning, shared by the render job and by the simulation in the tests: brings one viewer's plans (one per face,
     * null = none) up to date for this eye. A plan is kept while the model still fits its window and a clearly finer grid would not
     * fit; a plan that borrows the frames of a face that has come into view is dropped; a new plan keeps the frames of the maps it
     * has in common with the one it replaces.
     *
     * @param pts    the model's vertices (x, y, z each, box-local; npts of them), or null to use the box bmin..bmax around it
     * @param detail how fine a grid is worth it, as a multiple of what the screen shows at the eye's distance from the face (0 = no limit)
     * @param since per face: when (ms) a clearly finer grid first became possible, 0 = not now. A finer grid replaces all the maps
     *              of the face, so it is only taken once it has been possible for {@link #REFINE_MS}; a window the plan no longer
     *              covers is replanned at once
     * @param keys  per face: what the last (failed or successful) planning was for, so that it is not repeated every job
     * @param owner per frame: the face whose plan holds it, or -1
     * @return whether any plan changed
     */
    /**
     * Maps per block the screen can show of a face seen from this distance: a map pixel (1 / (128 F) block on the face plane, whatever
     * the depth of the model behind it) is one screen pixel when F = screen height / (2 d tan(fov / 2) 128); for 1080 px and 70 degrees that is
     * about 6 / d. Finer than that cannot be seen, only sent.
     */
    static final double SCREEN_MAPS = 1080.0 / (2 * Math.tan(Math.toRadians(35)) * 128);

    /** The finest grid worth planning for this face and eye: what the screen can show (times detail), within fMax. */
    static int detailCap(FaceGeometry g, double[] eye, double detail, double refDist, int fMax, int n) {
        int cap = Math.min(fMax, 31);
        double d = Math.max(0.05, g.nSign * (g.origin[g.nAxis] - eye[g.nAxis]));
        // the box's own grid (n maps per block) looks the way it does at refDist; keeping that look while the viewer comes closer takes n * refDist / d
        if (refDist > 0) cap = Math.min(cap, (int) Math.ceil(n * refDist / d));
        if (detail <= 0) return Math.max(n, cap);
        return Math.max(n, Math.min(cap, (int) Math.ceil(detail * SCREEN_MAPS / d)));
    }

    /** Blocks added around the window a new plan is laid out for, so that the model can move a little without a new grid. */
    static final double SLACK = 0.15;

    /** How long a clearly finer grid has to stay possible before the face switches to it. */
    static final long REFINE_MS = 2500;
    /** The least time between two new plans made only to get frames into the client's view. */
    static final long HOST_MS = 600;
    /** The same when the finer grid has at least 1.6 times as many maps per block (the viewer has come close: no waiting). */
    static final long REFINE_FAST_MS = 0;
    /** A finer grid worth this many percent of the current one is taken at once (less: after REFINE_MS). */
    static final int FAST_PERCENT = 135;

    private static boolean refine(Index ix, int f, double[] rect, int[] win, int fMax, int reach, double[] eye, double[] look, int[] owner, Plan old, long[] since, long nowMs) {
        int pot = potential(ix, f, rect, win, fMax, reach, eye, look, owner);
        if (pot < old.f + 2) { since[f] = 0; return false; }
        if (since[f] == 0) since[f] = nowMs;
        // a much finer grid (the viewer has come close and stopped) is worth taking sooner than a slightly finer one
        return nowMs - since[f] >= (pot * 100 >= old.f * FAST_PERCENT ? REFINE_FAST_MS : REFINE_MS);
    }

    static boolean update(Index ix, int n, double[] eye, double[] look, double[] bmin, double[] bmax, float[] pts, int npts, int fMax, double detail, double refDist, int reach,
                          Plan[] plans, long[] keys, long[] since, long nowMs, int[] owner) {
        boolean changed = false;
        // plans whose lender faces have come into view go first, so that frames are free for the others
        for (FaceGeometry g : ix.geo) {
            Plan p = plans[g.index];
            if (p == null) continue;
            boolean bad = false;
            for (FaceGeometry l : ix.geo) if ((p.lenders >> l.index & 1) != 0 && front(l, eye)) bad = true;
            if (!bad) continue;
            for (int h : p.host) owner[h] = -1;
            plans[g.index] = null;
            keys[g.index] = 0;
            changed = true;
        }
        for (FaceGeometry g : ix.geo) {
            final int f = g.index;
            final Plan old = plans[f];
            final double[] need = pts != null ? rect(g, eye, pts, npts, 0.25) : rect(g, eye, bmin, bmax, 0.25);   // what has to be covered
            final double[] rect = pts != null ? rect(g, eye, pts, npts, 0.25 + SLACK) : rect(g, eye, bmin, bmax, 0.25 + SLACK); // what a new plan is laid out for: room to grow without replanning
            final int[] win = cells(g, need);
            final int cap = detailCap(g, eye, detail, refDist, fMax, n);
            Plan np = old;
            boolean reason = false;
            if (win == null || cap <= n) { // the whole face, or the screen cannot show more than the box's own grid: nothing to gain
                np = null;
                keys[f] = 0; // the next window is planned afresh
                since[f] = 0;
            } else if ((reason = old == null || !old.covers(need) || old.f > Math.min(cap, 31) * 13 / 10 + 1 || old.f > Math.min(fMax, 31) || old.reach != reach
                    || refine(ix, f, rect, win, cap, reach, eye, look, owner, old, since, nowMs)) || (nowMs - old.builtMs >= HOST_MS && hostsOutOfView(ix, old, eye, look, g))) {
                since[f] = 0;
                long key = java.util.Arrays.hashCode(new int[]{(int) Math.floor(rect[0] * 16), (int) Math.floor(rect[1] * 16), (int) Math.ceil(rect[2] * 16), (int) Math.ceil(rect[3] * 16)}) * 31L + cap * 7L + reach + lookKey(look) * 1009L;
                if (key != keys[f]) {
                    keys[f] = key;
                    if (old != null) for (int h : old.host) owner[h] = -1; // its frames are free for the new plan to use
                    Plan b = build(ix, f, n, rect, cap, reach, eye, look, owner, old);
                    if (b == null && old != null && old.covers(need)) b = old;
                    // the frames alone are no reason for a new plan unless it has fewer frames the client does not draw
                    if (!reason && b != null && b != old && outCount(ix, b, eye, look, g) >= outCount(ix, old, eye, look, g)) b = old;
                    if (b != null && old != null && b.f == old.f && b.t0c == old.t0c && b.t0r == old.t0r && b.wt == old.wt && b.ht == old.ht && java.util.Arrays.equals(b.host, old.host)) b = old;
                    np = b;
                    if (np != null && np != old) { np.builtMs = nowMs; np.builtDist = g.nSign * (g.origin[g.nAxis] - eye[g.nAxis]); np.builtCap = detail <= 0 ? 0 : (int) Math.ceil(detail * SCREEN_MAPS / Math.max(0.05, np.builtDist)); }
                    if (np != null) for (int h : np.host) owner[h] = f;
                }
            }
            if (np == old) continue;
            if (np == null && old != null) for (int h : old.host) owner[h] = -1;
            plans[f] = np;
            changed = true;
        }
        return changed;
    }

    /** Every frame of the box with the block cell it hangs in, found by cell: built once per box. */
    static final class Index {
        final FaceGeometry[] geo;
        final int[] base;
        final int total;
        final int[] faceOf, cx, cy, cz;
        final java.util.HashMap<Long, int[]> cell = new java.util.HashMap<>();

        Index(FaceGeometry[] geo, int[] base) {
            this.geo = geo; this.base = base;
            this.total = base[FaceGeometry.FACES];
            faceOf = new int[total]; cx = new int[total]; cy = new int[total]; cz = new int[total];
            java.util.HashMap<Long, java.util.ArrayList<Integer>> tmp = new java.util.HashMap<>();
            for (FaceGeometry g : geo) {
                for (int t = 0; t < g.tiles(); t++) {
                    int idx = base[g.index] + t;
                    int[] c = g.frameCell(t % g.cols, t / g.cols);
                    faceOf[idx] = g.index; cx[idx] = c[0]; cy[idx] = c[1]; cz[idx] = c[2];
                    tmp.computeIfAbsent(key(c[0], c[1], c[2]), k -> new java.util.ArrayList<>()).add(idx);
                }
            }
            for (var e : tmp.entrySet()) {
                int[] a = new int[e.getValue().size()];
                for (int i = 0; i < a.length; i++) a[i] = e.getValue().get(i);
                cell.put(e.getKey(), a);
            }
        }

        static long key(int x, int y, int z) { return ((long) (x + 4096) << 40) | ((long) (y + 4096) << 20) | (z + 4096); }
    }

    /** The face on the other side of the box (same axis, opposite direction), or -1. */
    static int opposite(Index ix, int face) {
        FaceGeometry g = ix.geo[face];
        for (FaceGeometry o : ix.geo) if (o.nAxis == g.nAxis && o.nSign == -g.nSign) return o.index;
        return -1;
    }

    /**
     * How far (in cells) a frame of {@code hostFace} may hang from the cell it draws for, along axis {@code axis}. The frames on the face
     * behind the box lie on the line of sight through the window, so on the screen they sit where the picture is: the client cannot cull
     * them, however far they are along the normal (the header can carry up to RELOC_MAX). Sideways, and for every other face, the
     * {@code reach} setting still holds, because there a frame can drift out of the view.
     */
    private static int allow(int axis, int hostFace, int opp, int nAxis, int lim) {
        return lim > 0 && hostFace == opp && axis == nAxis ? ControlBlock.RELOC_MAX : lim; // reach 0 still means: borrow nothing
    }

    /** Is the frame within the allowed distance of the cell {@code c} on every axis? */
    private static boolean within(Index ix, int idx, int[] c, int lim, int opp, int nAxis) {
        int hf = ix.faceOf[idx];
        return Math.abs(c[0] - ix.cx[idx]) <= allow(0, hf, opp, nAxis, lim) && Math.abs(c[1] - ix.cy[idx]) <= allow(1, hf, opp, nAxis, lim)
                && Math.abs(c[2] - ix.cz[idx]) <= allow(2, hf, opp, nAxis, lim);
    }

    /** Is the eye in front of the face's plane (the face can be seen, and is drawn)? */
    static boolean front(FaceGeometry g, double[] e) {
        return g.nSign * (g.origin[g.nAxis] - e[g.nAxis]) > 1e-3;
    }

    private static boolean free(Index ix, int face, double[] eye, int[] owner, int idx) {
        if (owner[idx] >= 0) return false;
        int f = ix.faceOf[idx];
        return f == face || !front(ix.geo[f], eye);
    }

    /** Frames a window could use (its own face's, and those of the faces out of view), counted within reach of the window. */
    private static int available(Index ix, int face, FaceGeometry wg, double[] eye, double[] look, int[] owner, int reach) {
        final double[] lk = look != null ? look : inward(ix.geo[face]);
        int[] a = wg.frameCell(0, 0), b = wg.frameCell(wg.cols - 1, wg.rows - 1);
        int[] lo = new int[3], hi = new int[3];
        for (int i = 0; i < 3; i++) { lo[i] = Math.min(a[i], b[i]) - reach; hi[i] = Math.max(a[i], b[i]) + reach; }
        boolean[] ok = new boolean[FaceGeometry.FACES];
        for (int f = 0; f < FaceGeometry.FACES; f++) ok[f] = f == face || !front(ix.geo[f], eye);
        final int opp = opposite(ix, face), nAx = ix.geo[face].nAxis;
        int n = 0;
        for (int idx = 0; idx < ix.total; idx++) {
            if (!ok[ix.faceOf[idx]] || owner[idx] >= 0 && owner[idx] != face) continue;
            if (ix.faceOf[idx] == face && !inView(ix, idx, eye, lk)) continue; // a blind spot of the face itself carries nothing
            int[] cc = {ix.cx[idx], ix.cy[idx], ix.cz[idx]};
            boolean in = true;
            for (int i = 0; i < 3 && in; i++) {
                int extra = allow(i, ix.faceOf[idx], opp, nAx, reach) - reach; // more room along the normal for the face behind
                in = cc[i] >= lo[i] - extra && cc[i] <= hi[i] + extra;
            }
            if (in) n++;
        }
        return n;
    }

    /** The finest grid a window could get if all frames in reach could be used: a quick bound, no assignment. */
    static int potential(Index ix, int face, double[] rect, int[] win, int fMax, int reach, double[] eye, int[] owner) {
        return potential(ix, face, rect, win, fMax, reach, eye, null, owner);
    }

    static int potential(Index ix, int face, double[] rect, int[] win, int fMax, int reach, double[] eye, double[] look, int[] owner) {
        FaceGeometry wg = ix.geo[face].window(1, win[0], win[1], win[2], win[3]);
        return finest(ix.geo[face], rect, available(ix, face, wg, eye, look, owner, reach), Math.min(fMax, 31), 1);
    }

    /**
     * The grids focus uses: about 1.2 times as fine as the one before. With every size allowed, a window that grows or shrinks a little
     * changes the grid by one map per block each time (and every map of the face is sent again); on these steps the same grid keeps fitting
     * and only the new maps have to be sent, while the sharpness still follows the distance in steps too small to notice.
     */
    private static final int[] LADDER = {2, 3, 4, 5, 6, 7, 8, 10, 12, 14, 16, 19, 22, 26, 31};

    /** The finest grid on the ladder (maps per block, at most cap, above {@code above}) whose tiles over the rectangle fit into av frames, or {@code above}. */
    private static int finest(FaceGeometry g, double[] rect, int av, int cap, int above) {
        for (int i = LADDER.length - 1; i >= 0; i--) {
            int f = LADDER[i];
            if (f > cap) continue;
            if (f <= above) break;
            int[] t = tiles(rect, f, g.cellCols(), g.cellRows());
            if ((long) t[2] * t[3] <= av) return f;
        }
        return above;
    }

    private static final int[][][] RINGS = new int[8][][];
    static {
        for (int r = 0; r <= 7; r++) {
            java.util.ArrayList<int[]> l = new java.util.ArrayList<>();
            for (int dx = -r; dx <= r; dx++) for (int dy = -r; dy <= r; dy++) for (int dz = -r; dz <= r; dz++)
                if (Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz))) == r) l.add(new int[]{dx, dy, dz});
            RINGS[r] = l.toArray(new int[0][]);
        }
    }

    /**
     * Lays out the finest grid (up to {@code fMax}, at most 31) for the window, every map carried by a frame at most {@code reach}
     * cells from the cell it draws. A map takes a frame of its own cell first; what it needs beyond that comes from the nearest free
     * frames: the face's own, and those of faces the eye is behind (they are not drawn, so their frames are idle).
     *
     * @param owner per frame: the face of the plan that holds it, or -1 (the plan being built must not hold any)
     * @return the plan, or null when no grid finer than n fits
     */
    static Plan build(Index ix, int face, int n, int[] win, int fMax, int reach, double[] eye, int[] owner, Plan prev) {
        return build(ix, face, n, new double[]{win[0], win[1], win[0] + win[2], win[1] + win[3]}, fMax, reach, eye, null, owner, prev);
    }

    static Plan build(Index ix, int face, int n, double[] rect, int fMax, int reach, double[] eye, double[] look, int[] owner, Plan prev) {
        int cap = Math.min(fMax, 31);
        FaceGeometry bg = ix.geo[face];
        int[] win = cells(bg, rect);
        if (win == null) win = new int[]{0, 0, bg.cellCols(), bg.cellRows()};
        FaceGeometry w1 = bg.window(1, win[0], win[1], win[2], win[3]);
        int av = available(ix, face, w1, eye, look, owner, reach);
        int f0 = finest(bg, rect, av, cap, n);
        // Keep the grid of the plan this one replaces if it still fits, unless a clearly finer one does: with the same grid the maps that
        // stay in the window keep their frames (and so their pictures), and only the new ones have to be sent. A grid that changes
        // back and forth (the model's arms go out and in) would leave pieces of two grids on the face while the maps trickle out.
        if (prev != null && prev.f > n && prev.f <= cap && f0 < prev.f + 2) {
            Plan p = tryBuild(ix, face, rect, prev.f, reach, eye, look, owner, prev);
            if (p != null) return p;
        }
        int tries = 0;
        for (int i = LADDER.length - 1; i >= 0 && tries < 6; i--) {
            int f = LADDER[i];
            if (f > f0) continue;
            if (f <= n) break;
            tries++;
            Plan p = tryBuild(ix, face, rect, f, reach, eye, look, owner, prev);
            if (p != null) return p;
        }
        return null;
    }

    /** The direction of looking straight at a face: used when the viewer's own is not known. */
    private static double[] inward(FaceGeometry g) {
        double[] d = new double[3];
        d[g.nAxis] = g.nSign;
        return d;
    }

    /** The view direction in steps of 10 degrees: a plan is laid out again for another step only if some of its frames are out of view. */
    private static long lookKey(double[] look) {
        if (look == null) return 0;
        double yaw = Math.toDegrees(Math.atan2(look[0], look[2])), pitch = Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, look[1]))));
        return (long) Math.floor(yaw / 10) * 64 + (long) Math.floor(pitch / 10) + 5000;
    }

    /** Is a frame of this plan outside the view (so that the client would not draw it)? Then the plan is laid out again with others. */
    private static boolean hostsOutOfView(Index ix, Plan p, double[] eye, double[] look, FaceGeometry g) {
        return outCount(ix, p, eye, look, g) > 0;
    }

    private static int outCount(Index ix, Plan p, double[] eye, double[] look, FaceGeometry g) {
        double[] l = look != null ? look : inward(g);
        int n = 0;
        for (int h : p.host) if (viewScore(ix, h, eye, l, REAL_TAN_H, REAL_TAN_V) > 0) n++;
        return n;
    }

    /** The client's view frustum as far as we can tell (70 degrees, 16:9), and a narrower one that a plan is laid out for, to have room to turn. */
    static final double REAL_TAN_V = Math.tan(Math.toRadians(35)), REAL_TAN_H = REAL_TAN_V * 16.0 / 9.0;
    static final double PLAN_TAN_V = Math.tan(Math.toRadians(26)), PLAN_TAN_H = Math.tan(Math.toRadians(40));

    /** The middle of a frame: its cell, on the plane of its face. */
    private static double[] centre(Index ix, int idx) {
        FaceGeometry g = ix.geo[ix.faceOf[idx]];
        double[] c = {ix.cx[idx] + 0.5, ix.cy[idx] + 0.5, ix.cz[idx] + 0.5};
        c[g.nAxis] = g.origin[g.nAxis];
        return c;
    }

    /**
     * How far outside the view a frame is, in screen halves (0 = on the edge, below 0 = inside; behind the eye: very large). The client skips a
     * frame whose box (0.75 blocks, grown by 0.5) is outside its view frustum, so a map on such a frame is a hole in the picture.
     */
    private static double viewScore(Index ix, int idx, double[] eye, double[] look, double tanH, double tanV) {
        double fl = Math.sqrt(look[0] * look[0] + look[1] * look[1] + look[2] * look[2]);
        double fx = look[0] / fl, fy = look[1] / fl, fz = look[2] / fl;
        double rx = -fz, rz = fx, rl = Math.sqrt(rx * rx + rz * rz);
        if (rl < 1e-6) { rx = 1; rz = 0; rl = 1; }
        rx /= rl; rz /= rl;
        double ux = -rz * fy, uy = rz * fx - rx * fz, uz = rx * fy;
        double[] c = centre(ix, idx);
        double dx = c[0] - eye[0], dy = c[1] - eye[1], dz = c[2] - eye[2];
        final double h = 0.875;
        double z = dx * fx + dy * fy + dz * fz, x = dx * rx + dz * rz, y = dx * ux + dy * uy + dz * uz;
        if (z + h < 0.05) return 1e6 - z;
        double zz = z + h;
        return Math.max((Math.abs(x) - h) / (zz * tanH), (Math.abs(y) - h) / (zz * tanV));
    }

    /**
     * Is the frame in front of the viewer's eyes: does its box (what the client tests) touch the view frustum, the narrowed one a plan is
     * laid out for? A frame of the face itself that is not (to the side, behind the eye) is a blind spot: its map would be a hole.
     */
    static boolean inView(Index ix, int idx, double[] eye, double[] look) {
        double fl = Math.sqrt(look[0] * look[0] + look[1] * look[1] + look[2] * look[2]);
        double fx = look[0] / fl, fy = look[1] / fl, fz = look[2] / fl;
        double rx = -fz, rz = fx, rl = Math.sqrt(rx * rx + rz * rz);
        if (rl < 1e-6) { rx = 1; rz = 0; rl = 1; }
        rx /= rl; rz /= rl;
        double ux = -rz * fy, uy = rz * fx - rx * fz, uz = rx * fy;
        double[] c = centre(ix, idx);
        double dx = c[0] - eye[0], dy = c[1] - eye[1], dz = c[2] - eye[2];
        final double h = 0.875;
        double z = dx * fx + dy * fy + dz * fz, x = dx * rx + dz * rz, y = dx * ux + dy * uy + dz * uz;
        if (z + h < 0.05) return false;
        double zz = z + h;
        return Math.abs(x) - h <= zz * PLAN_TAN_H && Math.abs(y) - h <= zz * PLAN_TAN_V;
    }

    private static Plan tryBuild(Index ix, int face, double[] rect, int f, int reach, double[] eye, double[] look0, int[] owner, Plan prev) {
        final double[] look = look0 != null ? look0 : inward(ix.geo[face]);
        final FaceGeometry bg = ix.geo[face];
        final int[] tw = tiles(rect, f, bg.cellCols(), bg.cellRows());
        final FaceGeometry wg = bg.tileWindow(f, tw[0], tw[1], tw[2], tw[3]);
        final int nt = wg.tiles();
        final int[] host = new int[nt];
        java.util.Arrays.fill(host, -1);
        final boolean[] used = new boolean[ix.total];
        final int[][] tcell = new int[nt][];
        for (int t = 0; t < nt; t++) tcell[t] = wg.frameCell(t % wg.cols, t / wg.cols);
        final int lim = Math.min(Math.min(reach, 7), ControlBlock.RELOC_MAX);
        final int opp = opposite(ix, face), nAx = bg.nAxis;
        // The client draws an item frame only if the frame's own box (0.75 blocks, grown by 0.5) is in the view frustum, whatever the shader
        // does with its picture: a frame to the side of the line of sight, or behind the eye, is not drawn, and its map is a hole in the picture.
        // So a map takes a frame that is well inside the view (the one nearest to the map's own cell among those); only if there is none,
        // the frame nearest to being in view.
        // the frames within reach of the window
        int[] lo = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE}, hi = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        for (int t = 0; t < nt; t++) for (int i = 0; i < 3; i++) { lo[i] = Math.min(lo[i], tcell[t][i]); hi[i] = Math.max(hi[i], tcell[t][i]); }
        final boolean[] faceOk = new boolean[FaceGeometry.FACES];
        for (int g2 = 0; g2 < FaceGeometry.FACES; g2++) faceOk[g2] = g2 == face || !front(ix.geo[g2], eye);
        int nc = 0;
        int[] cand = new int[64];
        for (int idx = 0; idx < ix.total; idx++) {
            if (!faceOk[ix.faceOf[idx]] || owner[idx] >= 0) continue;
            if (ix.faceOf[idx] == face && !inView(ix, idx, eye, look)) continue; // the face's own frames: only those in front of the eyes
            int[] cc = {ix.cx[idx], ix.cy[idx], ix.cz[idx]};
            boolean in = true;
            for (int i = 0; i < 3 && in; i++) {
                int a = allow(i, ix.faceOf[idx], opp, nAx, lim);
                in = cc[i] >= lo[i] - a && cc[i] <= hi[i] + a;
            }
            if (!in) continue;
            if (nc == cand.length) cand = java.util.Arrays.copyOf(cand, nc * 2);
            cand[nc++] = idx;
        }
        final double[] sc = new double[nc];
        for (int i = 0; i < nc; i++) sc[i] = viewScore(ix, cand[i], eye, look, PLAN_TAN_H, PLAN_TAN_V);
        // pass 0: a map that was in the previous plan (same grid) keeps its frame, unless that frame is out of the view and a frame in view is free
        if (prev != null && prev.f == f) {
            for (int t = 0; t < nt; t++) {
                int x = tw[0] + t % wg.cols - prev.t0c, y = tw[1] + t / wg.cols - prev.t0r;
                if (x < 0 || y < 0 || x >= prev.geo.cols || y >= prev.geo.rows) continue;
                int h = prev.host[y * prev.geo.cols + x];
                if (used[h] || owner[h] >= 0 || !(ix.faceOf[h] == face || !front(ix.geo[ix.faceOf[h]], eye))) continue;
                if (ix.faceOf[h] == face && !inView(ix, h, eye, look)) continue; // it has become a blind spot
                if (viewScore(ix, h, eye, look, PLAN_TAN_H, PLAN_TAN_V) > 0) {
                    boolean better = false;
                    for (int k = 0; k < nc && !better; k++) {
                        int idx = cand[k];
                        if (idx == h || used[idx] || sc[k] > 0) continue;
                        better = within(ix, idx, tcell[t], lim, opp, nAx);
                    }
                    if (better) continue;
                }
                used[h] = true;
                host[t] = h;
            }
        }
        for (int t = 0; t < nt; t++) {
            if (host[t] >= 0) continue;
            int got = -1;
            double best = Double.MAX_VALUE;
            for (int k = 0; k < nc; k++) {
                int idx = cand[k];
                if (used[idx]) continue;
                if (!within(ix, idx, tcell[t], lim, opp, nAx)) continue;
                int dx = Math.abs(tcell[t][0] - ix.cx[idx]), dy = Math.abs(tcell[t][1] - ix.cy[idx]), dz = Math.abs(tcell[t][2] - ix.cz[idx]);
                int hf = ix.faceOf[idx];
                // inside the view: the nearest to the map's cell, own face first, then the face behind the box (straight behind the cell:
                // only the sideways distance counts, it is on the line of sight), then the other faces; outside: the least outside
                double lateral = hf == opp ? Math.max(nAx == 0 ? 0 : dx, Math.max(nAx == 1 ? 0 : dy, nAx == 2 ? 0 : dz)) : Math.max(dx, Math.max(dy, dz));
                double cost = sc[k] <= 0 ? lateral + (hf == face ? 0 : hf == opp ? 0.25 : 0.5) : 100 + sc[k];
                if (cost < best) { best = cost; got = idx; }
            }
            if (got < 0) return null;
            used[got] = true;
            host[t] = got;
        }
        final byte[][] header = new byte[nt][];
        int lenders = 0;
        for (int t = 0; t < nt; t++) {
            int h = host[t];
            if (ix.faceOf[h] != face) lenders |= 1 << ix.faceOf[h];
            int tc = t % wg.cols, tr = t / wg.cols;
            int[] th = ControlBlock.tileHeader(wg, tc, tr);
            byte[] base = ControlBlock.pixels(th[0], th[1], th[2], th[3], 1);
            int[] delta = {tcell[t][0] - ix.cx[h], tcell[t][1] - ix.cy[h], tcell[t][2] - ix.cz[h]};
            int du = ControlBlock.uOf(th[0], delta), dv = ControlBlock.vOf(th[0], delta), dn = ControlBlock.nOf(th[0], delta);
            int dnMax = ix.faceOf[h] == opp ? ControlBlock.RELOC_MAX : lim;
            if (Math.abs(du) > lim || Math.abs(dv) > lim || Math.abs(dn) > dnMax) return null;
            header[t] = ControlBlock.relocate(base, du, dv, dn);
        }
        Plan made = new Plan(face, tw[0], tw[1], tw[2], tw[3], f, wg, host, header, lenders);
        made.reach = reach;
        return made;
    }
}
