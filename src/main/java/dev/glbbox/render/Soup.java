package dev.glbbox.render;

import dev.glbbox.glb.GlbModel;

import java.util.Arrays;

/**
 * Per-frame triangle soup in box-local coordinates, clipped to the [0,3]^3 volume. The first
 * {@code baseV} vertices are the model pool (written by GlbPose); clipping appends extra vertices.
 * Shared (read-only) by every viewer's rasteriser during a frame.
 */
public final class Soup {
    /** Clip volume [0,lx]x[0,ly]x[0,lz]. */
    public final float lx, ly, lz;

    public final GlbModel model;
    public final int baseV;
    public float[] pos, nrm, uv, col;
    public int vcount;
    public int[] tri, mat;
    public int tcount;

    private byte[] oc;
    private final float[][] polyA = new float[12][12];
    private final float[][] polyB = new float[12][12];

    public Soup(GlbModel m) {
        this(m, 3, 3, 3);
    }

    public Soup(GlbModel m, int sx, int sy, int sz) {
        this.model = m;
        this.lx = sx;
        this.ly = sy;
        this.lz = sz;
        this.baseV = m.vertexCount;
        int cap = baseV + 4096;
        pos = new float[cap * 3];
        nrm = new float[cap * 3];
        uv = new float[cap * 2];
        System.arraycopy(m.uv, 0, uv, 0, m.uv.length);
        if (m.col != null) {
            col = new float[cap * 4];
            Arrays.fill(col, 1f);
            System.arraycopy(m.col, 0, col, 0, m.col.length);
        }
        tri = new int[Math.max(3, m.triCount * 3 + 3 * 512)];
        mat = new int[Math.max(1, m.triCount + 512)];
        oc = new byte[baseV];
    }

    /** Call after the pose was evaluated into {@link #pos} / {@link #nrm}. */
    public void build() {
        vcount = baseV;
        tcount = 0;
        for (int i = 0; i < baseV; i++) {
            float x = pos[i * 3], y = pos[i * 3 + 1], z = pos[i * 3 + 2];
            int c = 0;
            if (x < 0) c |= 1; else if (x > lx) c |= 2;
            if (y < 0) c |= 4; else if (y > ly) c |= 8;
            if (z < 0) c |= 16; else if (z > lz) c |= 32;
            if (!(x == x && y == y && z == z)) c = 63; // NaN guard: drop
            oc[i] = (byte) c;
        }
        int[] mt = model.tri;
        int[] mm = model.triMat;
        for (int t = 0; t < model.triCount; t++) {
            int a = mt[t * 3], b = mt[t * 3 + 1], c = mt[t * 3 + 2];
            int o0 = oc[a], o1 = oc[b], o2 = oc[c];
            if ((o0 | o1 | o2) == 0) {
                addTri(a, b, c, mm[t]);
            } else if ((o0 & o1 & o2) != 0) {
                // completely outside one plane
            } else {
                clipTri(a, b, c, mm[t]);
            }
        }
    }

    private void addTri(int a, int b, int c, int material) {
        if (tcount * 3 + 3 > tri.length) tri = Arrays.copyOf(tri, tri.length * 2);
        if (tcount + 1 > mat.length) mat = Arrays.copyOf(mat, mat.length * 2);
        tri[tcount * 3] = a;
        tri[tcount * 3 + 1] = b;
        tri[tcount * 3 + 2] = c;
        mat[tcount] = material;
        tcount++;
    }

    private void load(float[] d, int v) {
        System.arraycopy(pos, v * 3, d, 0, 3);
        System.arraycopy(nrm, v * 3, d, 3, 3);
        d[6] = uv[v * 2];
        d[7] = uv[v * 2 + 1];
        if (col != null) System.arraycopy(col, v * 4, d, 8, 4);
        else { d[8] = d[9] = d[10] = d[11] = 1f; }
    }

    private int append(float[] s) {
        int v = vcount++;
        if (v >= uv.length / 2) grow();
        System.arraycopy(s, 0, pos, v * 3, 3);
        System.arraycopy(s, 3, nrm, v * 3, 3);
        uv[v * 2] = s[6];
        uv[v * 2 + 1] = s[7];
        if (col != null) System.arraycopy(s, 8, col, v * 4, 4);
        return v;
    }

    private void grow() {
        int cap = uv.length / 2 * 2;
        pos = Arrays.copyOf(pos, cap * 3);
        nrm = Arrays.copyOf(nrm, cap * 3);
        uv = Arrays.copyOf(uv, cap * 2);
        if (col != null) {
            int old = col.length;
            col = Arrays.copyOf(col, cap * 4);
            Arrays.fill(col, old, col.length, 1f);
        }
    }

    private void clipTri(int a, int b, int c, int material) {
        float[][] src = polyA, dst = polyB;
        load(src[0], a);
        load(src[1], b);
        load(src[2], c);
        int n = 3;
        for (int plane = 0; plane < 6 && n >= 3; plane++) {
            int axis = plane >> 1;
            boolean max = (plane & 1) == 1;
            int out = 0;
            for (int i = 0; i < n; i++) {
                float[] p = src[i], q = src[(i + 1) % n];
                float lim = axis == 0 ? lx : axis == 1 ? ly : lz;
                float dp = max ? lim - p[axis] : p[axis];
                float dq = max ? lim - q[axis] : q[axis];
                if (dp >= 0) copy(p, dst[out++]);
                if ((dp >= 0) != (dq >= 0)) {
                    float t = dp / (dp - dq);
                    float[] o = dst[out++];
                    for (int k = 0; k < 12; k++) o[k] = p[k] + (q[k] - p[k]) * t;
                    o[axis] = max ? lim : 0f; // exactly on the plane
                }
            }
            n = out;
            float[][] tmp = src; src = dst; dst = tmp;
        }
        if (n < 3) return;
        int base = vcount;
        for (int i = 0; i < n; i++) append(src[i]);
        for (int i = 1; i + 1 < n; i++) addTri(base, base + i, base + i + 1, material);
    }

    private static void copy(float[] s, float[] d) {
        System.arraycopy(s, 0, d, 0, 12);
    }
}
