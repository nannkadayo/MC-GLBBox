package dev.glbbox.render;

import dev.glbbox.glb.GlbModel;

/**
 * One face of a box as seen from one viewer's eye: projects the shared triangle soup through the eye onto
 * the face's map plane (central projection), then bins the triangles per 128x128 map tile.
 *
 * <p>For a vertex V the ray from the eye E hits the plane at E + (V-E)*t with t = dE / depth, where
 * depth = (V-E).n_in and dE is the eye's distance to the plane. 1/depth is affine in plane coordinates, so
 * perspective-correct interpolation of attributes is exact.
 */
public final class FaceView {
    public static final int MAP = FaceGeometry.MAP;

    public final FaceGeometry g;
    public final int cols, rows, tiles;
    public double ex, ey, ez;
    public boolean front;
    public float dE, a, b;
    /** Per-vertex plane coordinates in map pixels, and 1/depth. */
    public float[] sx = new float[0], sy = new float[0], iw = new float[0];
    /** Per triangle: inclusive tile rectangle {tx0, ty0, tx1, ty1} it overlaps; tx0 &lt; 0 = culled. */
    public int[] triRect = new int[0];
    public final int[][] lists;
    public final int[] counts;

    public FaceView(FaceGeometry g) {
        this.g = g;
        this.cols = g.cols;
        this.rows = g.rows;
        this.tiles = g.tiles();
        this.lists = new int[tiles][];
        this.counts = new int[tiles];
        for (int i = 0; i < lists.length; i++) lists[i] = new int[0];
    }

    /**
     * The viewer's real eye, used only to decide which tiles are in view. {@link #ex} etc. is the eye the picture is
     * rendered for: the same point unless a debug virtual eye is in use (see {@link EyeClamp}).
     */
    public double realEx, realEy, realEz;

    public void setRealEye(double x, double y, double z) {
        realEx = x;
        realEy = y;
        realEz = z;
    }

    /** @return true if the eye is outside the face plane (face can show content). */
    public boolean setup(double ex, double ey, double ez) {
        this.ex = ex;
        this.ey = ey;
        this.ez = ez;
        setRealEye(ex, ey, ez);
        double[] e = {ex, ey, ez};
        double d = g.nSign * (g.origin[g.nAxis] - e[g.nAxis]);
        dE = (float) d;
        a = (float) (g.rSign * (e[g.rAxis] - g.origin[g.rAxis]));
        b = (float) (g.cSign * (e[g.cAxis] - g.origin[g.cAxis]));
        front = d > 1e-3;
        return front;
    }

    public void project(Soup s) {
        int n = s.vcount;
        if (sx.length < n) {
            int cap = Math.max(n, sx.length * 3 / 2);
            sx = new float[cap];
            sy = new float[cap];
            iw = new float[cap];
        }
        final int nA = g.nAxis, rA = g.rAxis, cA = g.cAxis;
        final float nS = g.nSign, rS = g.rSign, cS = g.cSign;
        final float[] eye = {(float) ex, (float) ey, (float) ez};
        final float en = eye[nA], er = eye[rA], ec = eye[cA];
        final float[] p = s.pos;
        final float dE = this.dE, a = this.a, b = this.b;
        final float ppb = g.pixelsPerBlock(); // map pixels per block (128 * density)
        for (int i = 0; i < n; i++) {
            float z = nS * (p[i * 3 + nA] - en);
            if (z < 1e-5f) {
                iw[i] = 0f;
                sx[i] = sy[i] = 0f;
                continue;
            }
            float t = dE / z;
            sx[i] = (a + rS * (p[i * 3 + rA] - er) * t) * ppb;
            sy[i] = (b + cS * (p[i * 3 + cA] - ec) * t) * ppb;
            iw[i] = 1f / z;
        }
    }

    /**
     * Cull (degenerate, back-facing, off-plane) triangles and bin the remainder per tile.
     *
     * @param wanted tiles (tileIndex = row*cols+col) that will actually be rendered; null = all of them
     */
    public void bin(Soup s, boolean[] wanted) {
        int tc = s.tcount;
        if (triRect.length < tc * 4) triRect = new int[Math.max(tc * 4, triRect.length * 3 / 2)];
        java.util.Arrays.fill(counts, 0);
        GlbModel.Material[] mats = s.model.materials;
        final int[] tri = s.tri;
        final float pw = cols * MAP, ph = rows * MAP;
        for (int t = 0; t < tc; t++) {
            triRect[t * 4] = -1;
            int i0 = tri[t * 3], i1 = tri[t * 3 + 1], i2 = tri[t * 3 + 2];
            if (iw[i0] <= 0f || iw[i1] <= 0f || iw[i2] <= 0f) continue;
            float x0 = sx[i0], y0 = sy[i0], x1 = sx[i1], y1 = sy[i1], x2 = sx[i2], y2 = sy[i2];
            float area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0);
            if (area == 0f || area != area) continue;
            if (area > 0f && !mats[s.mat[t]].doubleSided) continue; // back-facing
            float minx = Math.min(x0, Math.min(x1, x2)), maxx = Math.max(x0, Math.max(x1, x2));
            float miny = Math.min(y0, Math.min(y1, y2)), maxy = Math.max(y0, Math.max(y1, y2));
            if (maxx < 0f || miny > ph || minx >= pw || maxy < 0f) continue;
            int tx0 = Math.max(0, (int) Math.floor(minx / MAP)), tx1 = Math.min(cols - 1, (int) Math.floor(maxx / MAP));
            int ty0 = Math.max(0, (int) Math.floor(miny / MAP)), ty1 = Math.min(rows - 1, (int) Math.floor(maxy / MAP));
            boolean any = false;
            for (int ty = ty0; ty <= ty1; ty++) {
                for (int tx = tx0; tx <= tx1; tx++) {
                    int k = ty * cols + tx;
                    if (wanted == null || wanted[k]) { counts[k]++; any = true; }
                }
            }
            if (!any) continue;
            triRect[t * 4] = tx0;
            triRect[t * 4 + 1] = ty0;
            triRect[t * 4 + 2] = tx1;
            triRect[t * 4 + 3] = ty1;
        }
        for (int k = 0; k < tiles; k++) {
            if (lists[k].length < counts[k]) lists[k] = new int[Math.max(counts[k], lists[k].length * 3 / 2)];
        }
        int[] fill = new int[tiles];
        for (int t = 0; t < tc; t++) {
            int tx0 = triRect[t * 4];
            if (tx0 < 0) continue;
            int ty0 = triRect[t * 4 + 1], tx1 = triRect[t * 4 + 2], ty1 = triRect[t * 4 + 3];
            for (int ty = ty0; ty <= ty1; ty++) {
                for (int tx = tx0; tx <= tx1; tx++) {
                    int k = ty * cols + tx;
                    if (wanted == null || wanted[k]) lists[k][fill[k]++] = t;
                }
            }
        }
    }

    /**
     * Which tiles lie inside the viewer's (generous) view cone. Tiles behind the viewer are skipped.
     *
     * @param look unit look direction in box-local axes
     * @param coneRad half angle in radians
     * @return per-tile flags (index = row*cols+col), or null when no tile is visible
     */
    public boolean[] visibleTiles(float lookX, float lookY, float lookZ, double coneRad) {
        boolean[] mask = null;
        double r = 0.75 / g.k; // bounding radius of one tile (half diagonal of a 1/k block square, with margin)
        for (int tr = 0; tr < rows; tr++) {
            for (int tcx = 0; tcx < cols; tcx++) {
                double[] c = g.tileCenter(tcx, tr);
                double vx = c[0] - realEx, vy = c[1] - realEy, vz = c[2] - realEz; // visibility: the real eye
                double dist = Math.sqrt(vx * vx + vy * vy + vz * vz);
                boolean vis;
                if (dist <= r) vis = true;
                else {
                    double cos = (vx * lookX + vy * lookY + vz * lookZ) / dist;
                    double ang = Math.acos(Math.max(-1, Math.min(1, cos)));
                    vis = ang <= coneRad + Math.asin(Math.min(1.0, r / dist));
                }
                if (vis) {
                    if (mask == null) mask = new boolean[tiles];
                    mask[tr * cols + tcx] = true;
                }
            }
        }
        return mask;
    }

    /** Distance from the eye to the centre of a tile (used for dither / LOD). */
    public double tileDistance(int tile) {
        double[] c = g.tileCenter(tile % cols, tile / cols);
        double dx = c[0] - ex, dy = c[1] - ey, dz = c[2] - ez;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
