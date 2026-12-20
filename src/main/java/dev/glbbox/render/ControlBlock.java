package dev.glbbox.render;

/**
 * The "control block" of the upscale modes (x4, x16): the first 9 pixels of a map are palette colours that tell the
 * resource pack's vertex shader (glbbox_mapctl, text.vsh) where to draw this map. Keep the numbers in sync with the shader.
 *
 * <p>Layout, one nibble per pixel (nibble -> palette colour via {@link #PALETTE}):
 * <pre>0xA 0x5 0xC | display facing | grid size N | cell i | cell j | depth | xor of the first eight</pre>
 * (grids larger than 15 add three texels, see {@link #nibbles})
 * "display facing" is the face the picture belongs on (shader codes: 0 N, 1 S, 2 W, 3 E, 4 UP, 5 DOWN); the shader
 * draws the map at 1/N size in cell (i, j) of an N x N grid on that face's block-face, whichever way the item frame
 * itself hangs. All frames of a face cell hang in that one cell (fixed frames may overlap, so a facing is reused when
 * N * N > 6). The 8th nibble is the "span": 0 or 1 = the map covers one cell; s > 1 = it stands in for s x s cells (level of detail).
 */
public final class ControlBlock {
    private ControlBlock() {}

    public static final int TEXELS = 9;
    /** Palette index (a full-brightness base colour) for each nibble value 0..15. */
    public static final int[] PALETTE = {118, 34, 18, 30, 50, 74, 66, 62, 134, 126, 82, 86, 90, 42, 142, 102};
    /** Frames per block cell: one per facing. */
    public static final int SLOTS = 6;

    // Direction of a map's right / down axis for a map shown on each display facing (shader codes), as ItemFrameRenderer draws it
    private static final int[][] EU = {{-1, 0, 0}, {1, 0, 0}, {0, 0, 1}, {0, 0, -1}, {1, 0, 0}, {1, 0, 0}};
    private static final int[][] ED = {{0, 0, -1}, {0, 0, 1}, {-1, 0, 0}, {1, 0, 0}, {0, 1, 0}, {0, -1, 0}}; // FACE_DIR
    private static final int[][] EV = {{0, -1, 0}, {0, -1, 0}, {0, -1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};

    /** Is k a supported grid size (maps per block along an axis)? */
    public static boolean supported(int k) {
        return k >= 1 && k <= 31; // grid size, cell and span: 5 bits (one nibble, plus one bit in the extended header)
    }

    /**
     * Layers of block cells (counted outwards from the face) that k x k maps per block need. One: "fixed" item frames
     * may overlap, so several frames with the same facing share the cell next to the face. (A frame whose real position
     * lies in front of or behind the picture is dropped by the client's culling when that position is out of view,
     * which tiles from outer layers suffered from; keeping every frame in the face cell avoids it.)
     */
    public static int layers(int k) {
        return 1;
    }

    /** Shader facing code of a {@link FaceGeometry} face (north, south, west, east, down, up). */
    public static int displayCode(int faceIndex) {
        return faceIndex == 4 ? 5 : faceIndex == 5 ? 4 : faceIndex;
    }

    /** Which layer (0 = the cell next to the face) the sub-map with index gj*k+gi hangs in: always the face cell. */
    public static int layerOf(int sub) {
        return 0;
    }

    /** Which facing (shader facing code 0..5) the frame of the sub-map hangs on; sub-maps beyond six reuse the facings. */
    public static int slotOf(int sub) {
        return sub % SLOTS;
    }

    /** Texels of the optional parallax extension that follows the header (at texel 9, or 12 after the extended grid header). */
    public static final int PAR_TEXELS = 11;
    /** Magic nibble of the parallax extension. */
    public static final int PAR_MAGIC = 3;
    /** The extension's depth nibble counts in this many blocks. */
    public static final double DEPTH_UNIT = 0.25;

    /** Texels of the optional relocation extension that follows the base header (before the parallax extension). */
    public static final int RELOC_TEXELS = 4;
    /** Texels of the relocation extension that also moves a map along the face's normal. */
    public static final int RELOC3_TEXELS = 5;
    /** Magic nibble of that extension. */
    public static final int RELOC3_MAGIC = 7;
    /** Magic nibble of the relocation extension. */
    public static final int RELOC_MAGIC = 6;
    /** Largest block shift (in either direction) the extension can carry: a nibble holding shift + 8. */
    public static final int RELOC_MAX = 7;

    /**
     * Right (U) and down (V) axes, in box-local axes, of a map shown on each display facing (shader codes); the unit
     * a relocation is counted in: whole block cells.
     */
    public static int uOf(int disp, int[] delta) {
        int s = 0;
        for (int i = 0; i < 3; i++) s += delta[i] * EU[disp][i];
        return s;
    }

    public static int vOf(int disp, int[] delta) {
        int s = 0;
        for (int i = 0; i < 3; i++) s += delta[i] * EV[disp][i];
        return s;
    }

    /** The shader's FACE_U / FACE_V / FACE_DIR of a display facing code (box-local axes). */
    public static int[] axisU(int disp) { return EU[disp].clone(); }
    public static int[] axisV(int disp) { return EV[disp].clone(); }
    public static int[] axisN(int disp) { return ED[disp].clone(); }

    /** Cells along the display face's outward direction (FACE_DIR). */
    public static int nOf(int disp, int[] delta) {
        int s = 0;
        for (int i = 0; i < 3; i++) s += delta[i] * ED[disp][i];
        return s;
    }

    /** Nibbles of the relocation extension: magic | du + 8 | dv + 8 | xor of the three. */
    public static int[] relocNibbles(int du, int dv) {
        int[] n = new int[RELOC_TEXELS];
        n[0] = RELOC_MAGIC;
        n[1] = Math.max(-8, Math.min(7, du)) + 8;
        n[2] = Math.max(-8, Math.min(7, dv)) + 8;
        n[3] = n[0] ^ n[1] ^ n[2];
        return n;
    }

    /**
     * A header that also tells the shader to draw the map in another block cell than the one its frame hangs in: (du, dv) cells
     * along the display face's right / down axes. This lets a frame stand in for a picture elsewhere on the same face (focus mode).
     * (0, 0) adds nothing. The extension sits right after the base header, before the parallax extension.
     */
    public static byte[] relocate(byte[] base, int du, int dv) {
        if (base == null || (du == 0 && dv == 0)) return base;
        int[] n = relocNibbles(du, dv);
        byte[] b = new byte[base.length + RELOC_TEXELS];
        System.arraycopy(base, 0, b, 0, base.length);
        for (int k = 0; k < RELOC_TEXELS; k++) b[base.length + k] = (byte) PALETTE[n[k]];
        return b;
    }

    /** Like {@link #relocate(byte[], int, int)}, and dn cells along the display face's normal (five texels when dn is not 0). */
    public static byte[] relocate(byte[] base, int du, int dv, int dn) {
        if (dn == 0) return relocate(base, du, dv);
        if (base == null) return null;
        int a = Math.max(-8, Math.min(7, du)) + 8, b = Math.max(-8, Math.min(7, dv)) + 8, c = Math.max(-8, Math.min(7, dn)) + 8;
        int[] n = {RELOC3_MAGIC, a, b, c, RELOC3_MAGIC ^ a ^ b ^ c};
        byte[] r = new byte[base.length + RELOC3_TEXELS];
        System.arraycopy(base, 0, r, 0, base.length);
        for (int k = 0; k < RELOC3_TEXELS; k++) r[base.length + k] = (byte) PALETTE[n[k]];
        return r;
    }

    /**
     * {display facing code, grid size, cell i, cell j} of tile (tc, tr) of a geometry: the same as one entry of
     * {@link #forGeometry}, for one tile of any geometry (also a window onto a face, see {@link FaceGeometry#window}).
     */
    public static int[] tileHeader(FaceGeometry g, int tc, int tr) {
        int k = g.k;
        int disp = displayCode(g.index);
        double[] p = g.tileCenter(tc, tr);
        double[] off = new double[3];
        for (int i = 0; i < 3; i++) {
            if (i == g.nAxis) continue;
            off[i] = p[i] - (Math.floor(p[i]) + 0.5);
        }
        double u = 0, v = 0;
        for (int i = 0; i < 3; i++) { u += off[i] * EU[disp][i]; v += off[i] * EV[disp][i]; }
        int gi = Math.max(0, Math.min(k - 1, (int) Math.floor((u + 0.5) * k)));
        int gj = Math.max(0, Math.min(k - 1, (int) Math.floor((v + 0.5) * k)));
        return new int[]{disp, k, gi, gj};
    }

    /** Inverse of {@link #PALETTE}: the nibble a palette index stands for, or -1. */
    public static int nibbleOfPalette(byte paletteIndex) {
        for (int i = 0; i < PALETTE.length; i++) if (PALETTE[i] == (paletteIndex & 0xFF)) return i;
        return -1;
    }

    /**
     * Nibbles of the parallax extension: magic, eye x/y/z as the fraction of a block (two nibbles each, 1/256), depth,
     * the weights (0..15 = 0..1) of the correction along the face's right (U) and down (V) axes, xor.
     * The weights let the server switch off the sliding across an edge that another visible face shares (see HOW_IT_WORKS 14.9).
     */
    public static int[] parNibbles(double ex, double ey, double ez, int depth, int wu, int wv) {
        int[] n = new int[PAR_TEXELS];
        n[0] = PAR_MAGIC;
        double[] e = {ex, ey, ez};
        for (int a = 0; a < 3; a++) {
            int q = (int) Math.round((e[a] - Math.floor(e[a])) * 256.0) & 255;
            n[1 + 2 * a] = q >> 4;
            n[2 + 2 * a] = q & 15;
        }
        n[7] = Math.max(0, Math.min(15, depth));
        n[8] = Math.max(0, Math.min(15, wu));
        n[9] = Math.max(0, Math.min(15, wv));
        for (int k = 0; k < PAR_TEXELS - 1; k++) n[PAR_TEXELS - 1] ^= n[k];
        return n;
    }

    /**
     * The header of a map that also tells the shader which eye position the picture was rendered for: the shader moves the
     * map by (eye now - this eye) * depth / (distance + depth), so that between two updates the picture follows the real
     * camera instead of standing still (see HOW_IT_WORKS 14.9). The extension is appended after the base header.
     *
     * @param base  the header pixels (from {@link #pixels}: 9, or 12 for grids larger than 15)
     * @param depth how far behind the face the model sits, in {@link #DEPTH_UNIT} (0 = no correction, base only)
     * @param wu,wv weights 0..15 of the correction along the face's right / down axes
     */
    public static byte[] extend(byte[] base, double ex, double ey, double ez, int depth, int wu, int wv) {
        if (base == null || depth <= 0) return base;
        int[] n = parNibbles(ex, ey, ez, depth, wu, wv);
        byte[] b = new byte[base.length + PAR_TEXELS];
        System.arraycopy(base, 0, b, 0, base.length);
        for (int k = 0; k < PAR_TEXELS; k++) b[base.length + k] = (byte) PALETTE[n[k]];
        return b;
    }

    /** First texel of the parallax extension in a header, or -1 when it has none (a plain header has at most 12 texels). */
    public static int parStart(byte[] header) {
        return header != null && header.length >= TEXELS + PAR_TEXELS ? header.length - PAR_TEXELS : -1;
    }

    /** Texels of the extended header (grids larger than 15): see {@link #nibbles}. */
    public static final int EXT_TEXELS = 3;
    /** The extended header says so by a grid size of 0 in the base header (never valid there). */
    public static final int EXT_MAGIC = 14;

    /**
     * The header nibbles. Values up to 15 fit the 9-nibble header. A grid larger than 15 (cells, i, j or span above 15) needs a
     * fifth bit: the header then has a grid size of 0 in its fourth field (the sign of the extension) and three more texels:
     * <pre>... | 0 | i & 15 | j & 15 | span & 15 | xor | N & 15 | high bits (N, i, j, span) | N&15 ^ high ^ 0xE</pre>
     */
    public static int[] nibbles(int display, int cells, int gi, int gj, int span) {
        boolean ext = cells > 15 || gi > 15 || gj > 15 || span > 15;
        int[] n = new int[ext ? TEXELS + EXT_TEXELS : TEXELS];
        n[0] = 10; n[1] = 5; n[2] = 12; n[3] = display;
        n[4] = ext ? 0 : cells;
        n[5] = gi & 15; n[6] = gj & 15; n[7] = span & 15;
        for (int k = 0; k < TEXELS - 1; k++) n[TEXELS - 1] ^= n[k];
        if (ext) {
            n[TEXELS] = cells & 15;
            n[TEXELS + 1] = (cells >> 4) | ((gi >> 4) << 1) | ((gj >> 4) << 2) | ((span >> 4) << 3);
            n[TEXELS + 2] = n[TEXELS] ^ n[TEXELS + 1] ^ EXT_MAGIC;
        }
        return n;
    }

    /** The control pixels (palette indices) to put at the top-left of the map. */
    public static byte[] pixels(int display, int cells, int gi, int gj, int span) {
        int[] n = nibbles(display, cells, gi, gj, span);
        byte[] b = new byte[n.length];
        for (int k = 0; k < n.length; k++) b[k] = (byte) PALETTE[n[k]];
        return b;
    }

    /**
     * Headers for the "level of detail" mode: a viewer far from the box gets maps that each cover span x span of the fine
     * cells. {@code coarse} is the geometry of the coarser grid (k / span maps per block); the result, indexed like its
     * maps, is {display facing code, n, first fine cell i, first fine cell j, span} for the map that stands in for the group.
     */
    public static int[][] lodHeaders(FaceGeometry[] coarse, int[] coarseBase, int span, int n) {
        int[][] c = forGeometry(coarse, coarseBase);
        int[][] out = new int[c.length][];
        for (int i = 0; i < c.length; i++) out[i] = new int[]{c[i][0], n, c[i][2] * span, c[i][3] * span, span};
        return out;
    }

    /**
     * For every map of an upscaled box: {display facing code, grid size, cell i, cell j, depth, slot}, indexed like the
     * box's maps. The cell a tile belongs to is the block cell outside the face that its centre lies over; (i, j) is the
     * tile's position inside that cell along the map's right / down axes.
     */
    public static int[][] forGeometry(FaceGeometry[] geo, int[] faceBase) {
        int total = faceBase[geo.length];
        int[][] out = new int[total][];
        for (FaceGeometry g : geo) {
            int k = g.k;
            int disp = displayCode(g.index);
            for (int tr = 0; tr < g.rows; tr++) {
                for (int tc = 0; tc < g.cols; tc++) {
                    int[] th = tileHeader(g, tc, tr);
                    int gi = th[2], gj = th[3];
                    int sub = gj * k + gi;
                    out[faceBase[g.index] + tr * g.cols + tc] = new int[]{disp, k, gi, gj, layerOf(sub), slotOf(sub)};
                }
            }
        }
        return out;
    }
}
