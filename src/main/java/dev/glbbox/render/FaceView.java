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
    public long[] triMask = new long[0];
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

    /** @return true if the eye is outside the face plane (face can show content). */
    public boolean setup(double ex, double ey, double ez) {
        this.ex = ex;
        this.ey = ey;
        this.ez = ez;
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
        for (int i = 0; i < n; i++) {
            float z = nS * (p[i * 3 + nA] - en);
            if (z < 1e-5f) {
                iw[i] = 0f;
                sx[i] = sy[i] = 0f;
                continue;
            }
            float t = dE / z;
            sx[i] = (a + rS * (p[i * 3 + rA] - er) * t) * MAP;
            sy[i] = (b + cS * (p[i * 3 + cA] - ec) * t) * MAP;
            iw[i] = 1f / z;
        }
    }

    /**
     * Cull (degenerate, back-facing, off-plane) triangles and bin the remainder per tile.
     *
     * @param wanted bit mask of tiles (tileIndex = row*cols+col) that will actually be rendered
     */
    public void bin(Soup s, long wanted) {
        int tc = s.tcount;
        if (triMask.length < tc) triMask = new long[Math.max(tc, triMask.length * 3 / 2)];
        java.util.Arrays.fill(counts, 0);
        GlbModel.Material[] mats = s.model.materials;
        final int[] tri = s.tri;
        final float pw = cols * MAP, ph = rows * MAP;
        for (int t = 0; t < tc; t++) {
            triMask[t] = 0;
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
            long mask = 0;
            for (int ty = ty0; ty <= ty1; ty++) {
                for (int tx = tx0; tx <= tx1; tx++) {
                    long bit = 1L << (ty * cols + tx);
                    if ((wanted & bit) != 0) mask |= bit;
                }
            }
            if (mask == 0) continue;
            triMask[t] = mask;
            for (int k = 0; k < tiles; k++) if ((mask & (1L << k)) != 0) counts[k]++;
        }
        for (int k = 0; k < tiles; k++) {
            if (lists[k].length < counts[k]) lists[k] = new int[Math.max(counts[k], lists[k].length * 3 / 2)];
        }
        int[] fill = new int[tiles];
        for (int t = 0; t < tc; t++) {
            long mask = triMask[t];
            if (mask == 0) continue;
            for (int k = 0; k < tiles; k++) {
                if ((mask & (1L << k)) != 0) lists[k][fill[k]++] = t;
            }
        }
    }

    /**
     * Which tiles lie inside the viewer's (generous) view cone. Tiles behind the viewer are skipped.
     *
     * @param look unit look direction in box-local axes
     * @param coneRad half angle in radians
     */
    public long visibleTiles(float lookX, float lookY, float lookZ, double coneRad) {
        long mask = 0;
        double r = 0.75;
        for (int tr = 0; tr < rows; tr++) {
            for (int tcx = 0; tcx < cols; tcx++) {
                double[] c = g.tileCenter(tcx, tr);
                double vx = c[0] - ex, vy = c[1] - ey, vz = c[2] - ez;
                double dist = Math.sqrt(vx * vx + vy * vy + vz * vz);
                boolean vis;
                if (dist <= r) vis = true;
                else {
                    double cos = (vx * lookX + vy * lookY + vz * lookZ) / dist;
                    double ang = Math.acos(Math.max(-1, Math.min(1, cos)));
                    vis = ang <= coneRad + Math.asin(Math.min(1.0, r / dist));
                }
                if (vis) mask |= 1L << (tr * cols + tcx);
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
