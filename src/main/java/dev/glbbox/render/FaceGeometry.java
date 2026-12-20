package dev.glbbox.render;

/**
 * Geometry of the six "windows" of a box of sx*sy*sz blocks. Everything is expressed in box-local coordinates
 * where the volume spans [0,sx]x[0,sy]x[0,sz]. Each face is a plane PLANE_OFFSET outside the volume, holding
 * cols*rows maps; pixel (X,Y) of the face maps to O + R*(X/128) + Dn*(Y/128).
 */
public final class FaceGeometry {
    /** Distance of the rendered map plane from the supporting block surface (invisible frames draw it flush). */
    public static double PLANE_OFFSET = 0.0078125;
    public static final int FACES = 6;
    public static final int MAP = 128;

    /** Config-driven orientation correction per face (north, south, west, east, down, up). */
    private static final int[] ORI_ROT = new int[FACES];
    private static final boolean[] ORI_MIRROR = new boolean[FACES];

    public final int index;
    public final String name;
    /** Density: maps per block along each axis (1 = a map covers one block, 4 = a quarter of a block, ...). */
    public final int k;
    /** Outward direction == direction the item frames face. */
    public final int dx, dy, dz;
    public final int[] size;
    /** R (map column direction), Dn (map row direction), n (inward normal): axis index and sign. */
    public int rAxis, rSign, cAxis, cSign;
    public final int nAxis, nSign;
    public int rotate;
    public boolean mirror;
    /** Maps across (along R) and down (along Dn). */
    public int cols, rows;
    private final int[] baseR, baseDn;
    /** Top-left corner of the face on the map plane, box-local. */
    public final double[] origin = new double[3];

    private FaceGeometry(int index, String name, int[] size, int k, int dx, int dy, int dz, int[] r, int[] dn) {
        this.index = index;
        this.name = name;
        this.k = k;
        this.size = size.clone();
        this.dx = dx; this.dy = dy; this.dz = dz;
        baseR = r.clone();
        baseDn = dn.clone();
        int[] n = {-dx, -dy, -dz};
        nAxis = axisOf(n); nSign = signOf(n);
        rotate = ORI_ROT[index];
        mirror = ORI_MIRROR[index];
        recompute();
    }

    private static int axisOf(int[] v) {
        return v[0] != 0 ? 0 : v[1] != 0 ? 1 : 2;
    }

    private static int signOf(int[] v) {
        return v[0] != 0 ? v[0] : v[1] != 0 ? v[1] : v[2];
    }

    private static int[] neg(int[] v) {
        return new int[]{-v[0], -v[1], -v[2]};
    }

    void recompute() {
        int[] r = baseR.clone(), dn = baseDn.clone();
        if (mirror) r = neg(r);
        for (int k = 0; k < (rotate & 3); k++) {
            int[] nr = dn;
            dn = neg(r);
            r = nr;
        }
        rAxis = axisOf(r); rSign = signOf(r);
        cAxis = axisOf(dn); cSign = signOf(dn);
        cols = size[rAxis] * k;
        rows = size[cAxis] * k;
        double[] pc = {size[0] / 2.0 + dx * (size[0] / 2.0 + PLANE_OFFSET),
                size[1] / 2.0 + dy * (size[1] / 2.0 + PLANE_OFFSET),
                size[2] / 2.0 + dz * (size[2] / 2.0 + PLANE_OFFSET)};
        double[] o = pc.clone();
        o[rAxis] -= rSign * size[rAxis] / 2.0;
        o[cAxis] -= cSign * size[cAxis] / 2.0;
        System.arraycopy(o, 0, origin, 0, 3);
    }

    public int tiles() { return cols * rows; }
    public int pxW() { return cols * MAP; }
    public int pxH() { return rows * MAP; }
    /** Map pixels per block along an axis of the face. */
    public int pixelsPerBlock() { return MAP * k; }

    /** Box-local centre of tile (tc, tr) on the map plane. */
    public double[] tileCenter(int tc, int tr) {
        double[] p = origin.clone();
        p[rAxis] += rSign * (tc + 0.5) / k;
        p[cAxis] += cSign * (tr + 0.5) / k;
        return p;
    }

    /**
     * A window onto this face: {@code wc x hr} whole block cells starting at cell (c0, r0) (along the map's right / down axes),
     * laid out with {@code k2} maps per block. Tile (tc, tr) of the result sits where this face's tile would, only the grid is
     * different; the orientation settings are the same. Used by focus mode to put more maps on the part of a face that shows something.
     */
    public FaceGeometry window(int k2, int c0, int r0, int wc, int hr) {
        FaceGeometry w = new FaceGeometry(index, name, size, k2, dx, dy, dz, baseR, baseDn);
        w.rotate = rotate;
        w.mirror = mirror;
        w.recompute();
        w.cols = wc * k2;
        w.rows = hr * k2;
        w.origin[w.rAxis] += w.rSign * c0;
        w.origin[w.cAxis] += w.cSign * r0;
        return w;
    }

    /**
     * A window of {@code wt x ht} tiles of a {@code k2} maps-per-block grid that starts at tile (t0c, t0r) of that grid (counted from the
     * face's top-left corner), not necessarily on a block boundary. Tile (tc, tr) of the result is tile (t0c + tc, t0r + tr) of the grid.
     */
    public FaceGeometry tileWindow(int k2, int t0c, int t0r, int wt, int ht) {
        FaceGeometry w = new FaceGeometry(index, name, size, k2, dx, dy, dz, baseR, baseDn);
        w.rotate = rotate;
        w.mirror = mirror;
        w.recompute();
        w.cols = wt;
        w.rows = ht;
        w.origin[w.rAxis] += w.rSign * (double) t0c / k2;
        w.origin[w.cAxis] += w.cSign * (double) t0r / k2;
        return w;
    }

    /** Block cells across / down this face (along the map's right / down axes). */
    public int cellCols() { return size[rAxis]; }
    public int cellRows() { return size[cAxis]; }

    /** Unit vectors (box-local) of the face as seen from outside: {right, up, outward normal}; right x up = normal. */
    public int[][] basis() {
        int[] right = new int[3], up = new int[3], n = {dx, dy, dz};
        right[rAxis] = rSign;
        up[cAxis] = -cSign;
        return new int[][]{right, up, n};
    }

    /** Block (relative to the volume's min corner) holding the item frame for tile (tc, tr). */
    public int[] frameCell(int tc, int tr) {
        double[] p = tileCenter(tc, tr);
        double off = 0.5 - PLANE_OFFSET;
        return new int[]{
                (int) Math.floor(p[0] + dx * off),
                (int) Math.floor(p[1] + dy * off),
                (int) Math.floor(p[2] + dz * off)};
    }

    // ------------------------------------------------------------------ factory / globals

    /** The six faces of a box of the given size, using the current orientation/plane-offset settings. */
    public static FaceGeometry[] create(int sx, int sy, int sz) {
        return create(sx, sy, sz, 1);
    }

    /** @param k density: maps per block along each axis (>= 1) */
    public static FaceGeometry[] create(int sx, int sy, int sz, int k) {
        if (k < 1) throw new IllegalArgumentException("density must be >= 1");
        int[] s = {sx, sy, sz};
        return new FaceGeometry[]{
                new FaceGeometry(0, "north", s, k, 0, 0, -1, new int[]{-1, 0, 0}, new int[]{0, -1, 0}),
                new FaceGeometry(1, "south", s, k, 0, 0, 1, new int[]{1, 0, 0}, new int[]{0, -1, 0}),
                new FaceGeometry(2, "west", s, k, -1, 0, 0, new int[]{0, 0, 1}, new int[]{0, -1, 0}),
                new FaceGeometry(3, "east", s, k, 1, 0, 0, new int[]{0, 0, -1}, new int[]{0, -1, 0}),
                new FaceGeometry(4, "down", s, k, 0, -1, 0, new int[]{1, 0, 0}, new int[]{0, 0, -1}),
                new FaceGeometry(5, "up", s, k, 0, 1, 0, new int[]{1, 0, 0}, new int[]{0, 0, 1}),
        };
    }

    /** Default 3x3x3 geometry (tests, offline renderer). */
    public static final FaceGeometry[] ALL = create(3, 3, 3);

    /** Cumulative map-index offset of each face (length FACES+1); last entry = total map count. */
    public static int[] faceBase(FaceGeometry[] g) {
        int[] b = new int[g.length + 1];
        for (int i = 0; i < g.length; i++) b[i + 1] = b[i] + g[i].tiles();
        return b;
    }

    /** Total number of maps (= item frames) of a box; throws if it does not fit an int array. */
    public static int mapCount(int sx, int sy, int sz) {
        return mapCount(sx, sy, sz, 1);
    }

    public static int mapCount(int sx, int sy, int sz, int k) {
        long n = 2L * k * k * ((long) sx * sy + (long) sy * sz + (long) sx * sz);
        if (n > Integer.MAX_VALUE - 8) throw new IllegalArgumentException("箱が大きすぎます (地図の枚数が " + n + " 枚になります)");
        return (int) n;
    }

    /** Overrides the map orientation of one face (use when /glbbox debug shows it rotated or mirrored). */
    public static void setOrientation(int face, int rotate, boolean mirror) {
        ORI_ROT[face] = rotate & 3;
        ORI_MIRROR[face] = mirror;
        FaceGeometry f = ALL[face];
        f.rotate = rotate & 3;
        f.mirror = mirror;
        f.recompute();
    }

    public static void setPlaneOffset(double off) {
        PLANE_OFFSET = off;
        for (FaceGeometry f : ALL) f.recompute();
    }
}
