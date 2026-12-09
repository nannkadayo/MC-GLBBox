package dev.glbbox;

import dev.glbbox.render.ControlBlock;
import dev.glbbox.render.FaceGeometry;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The upscale modes (x4, x16): every map of a box gets a control block, and the maps of a block cell never collide. */
class ControlBlockTest {
    @Test
    void controlBlockHasMagicAndChecksumAndUsesDistinctPaletteColours() {
        int[] n = ControlBlock.nibbles(5, 4, 3, 1, 2);
        assertEquals(ControlBlock.TEXELS, n.length);
        assertEquals(10, n[0]);
        assertEquals(5, n[1]);
        assertEquals(12, n[2]);
        assertEquals(2, n[7], "depth");
        int x = 0;
        for (int k = 0; k < ControlBlock.TEXELS - 1; k++) x ^= n[k];
        assertEquals(x, n[ControlBlock.TEXELS - 1]);
        byte[] px = ControlBlock.pixels(5, 4, 3, 1, 2);
        assertEquals(ControlBlock.TEXELS, px.length);
        Set<Integer> colours = new HashSet<>();
        for (int c : ControlBlock.PALETTE) colours.add(c);
        assertEquals(16, colours.size(), "16 different palette colours for 16 nibble values");
        for (int c : ControlBlock.PALETTE) assertTrue(c >= 4 && c < 248 && (c & 3) == 2, "full-brightness base colour: " + c);
    }

    @Test
    void gridsLargerThan15UseTheExtendedHeader() {
        int[] n = ControlBlock.nibbles(3, 18, 17, 1, 2);
        assertEquals(ControlBlock.TEXELS + ControlBlock.EXT_TEXELS, n.length);
        assertEquals(0, n[4], "grid size field 0 marks the extension");
        assertEquals(17 & 15, n[5]);
        assertEquals(1, n[6]);
        assertEquals(2, n[7]);
        int x = 0;
        for (int k = 0; k < ControlBlock.TEXELS - 1; k++) x ^= n[k];
        assertEquals(x, n[ControlBlock.TEXELS - 1], "the base checksum covers the low nibbles");
        assertEquals(18 & 15, n[9]);
        int hi = n[10];
        assertEquals(18, (n[9] + 16 * (hi & 1)));
        assertEquals(17, (n[5] + 16 * ((hi >> 1) & 1)));
        assertEquals(1, (n[6] + 16 * ((hi >> 2) & 1)));
        assertEquals(2, (n[7] + 16 * ((hi >> 3) & 1)));
        assertEquals(n[9] ^ n[10] ^ ControlBlock.EXT_MAGIC, n[11]);
        assertEquals(12, ControlBlock.pixels(3, 18, 17, 1, 2).length);
        assertEquals(9, ControlBlock.pixels(3, 15, 14, 1, 1).length, "15 and below keep the 9-texel header");
        // N = 16, span 16: low nibbles are all 0, the high bits carry it
        int[] m = ControlBlock.nibbles(0, 16, 0, 0, 16);
        assertEquals(0, m[4]);
        assertEquals(1 | (1 << 3), m[10]);
    }

    @Test
    void parallaxExtensionCarriesTheEyeAfterTheHeader() {
        byte[] base = ControlBlock.pixels(3, 4, 1, 2, 1);
        assertSame(base, ControlBlock.extend(base, 1.0, 2.0, 3.0, 0, 15, 15), "depth 0: no extension");
        assertEquals(-1, ControlBlock.parStart(base));
        byte[] ext = ControlBlock.extend(base, 12.25, -3.5, 100.75, 6, 15, 5);
        assertEquals(base.length + ControlBlock.PAR_TEXELS, ext.length);
        assertEquals(base.length, ControlBlock.parStart(ext));
        for (int k = 0; k < base.length; k++) assertEquals(base[k], ext[k]);
        int[] n = new int[ControlBlock.PAR_TEXELS];
        for (int k = 0; k < n.length; k++) n[k] = ControlBlock.nibbleOfPalette(ext[base.length + k]);
        assertEquals(ControlBlock.PAR_MAGIC, n[0]);
        assertEquals(64, n[1] * 16 + n[2], "x: .25 of a block -> 64/256");
        assertEquals(128, n[3] * 16 + n[4], "y: -3.5 -> .5");
        assertEquals(192, n[5] * 16 + n[6], "z: .75");
        assertEquals(6, n[7]);
        assertEquals(15, n[8], "weight along the right axis");
        assertEquals(5, n[9], "weight along the down axis");
        int x = 0;
        for (int k = 0; k < n.length - 1; k++) x ^= n[k];
        assertEquals(x, n[n.length - 1]);
        // after the extended grid header (grids larger than 15) it starts at texel 12
        byte[] big = ControlBlock.pixels(3, 18, 3, 5, 1);
        assertEquals(12, big.length);
        assertEquals(12, ControlBlock.parStart(ControlBlock.extend(big, 0.5, 0.5, 0.5, 3, 15, 15)));
        int[] w = ControlBlock.parNibbles(0.9999, 0.0, 0.0, 1, 15, 15);
        assertEquals(0, w[1] * 16 + w[2], "a fraction that rounds up to a whole block wraps to 0");
        for (int v = 0; v < 16; v++) assertEquals(v, ControlBlock.nibbleOfPalette((byte) ControlBlock.PALETTE[v]));
    }

    @Test
    void layersNeededForEachGrid() {
        assertEquals(1, ControlBlock.layers(1));
        assertEquals(1, ControlBlock.layers(2));
        assertEquals(1, ControlBlock.layers(4)); // 16 maps all hang in the face cell: fixed frames may overlap
        assertTrue(ControlBlock.supported(1) && ControlBlock.supported(2) && ControlBlock.supported(4) && ControlBlock.supported(3) && ControlBlock.supported(5) && ControlBlock.supported(6) && ControlBlock.supported(7) && ControlBlock.supported(18) && ControlBlock.supported(31) && !ControlBlock.supported(32));
    }

    private static void everyBlockCellHasDistinctSubMaps(int k) {
        int sx = 3, sy = 4, sz = 5;
        FaceGeometry[] geo = FaceGeometry.create(sx, sy, sz, k);
        int[] base = FaceGeometry.faceBase(geo);
        int[][] ctl = ControlBlock.forGeometry(geo, base);
        assertEquals(FaceGeometry.mapCount(sx, sy, sz, k), ctl.length);
        for (FaceGeometry g : geo) {
            Set<String> frames = new HashSet<>();
            Set<String> cells = new HashSet<>();
            for (int tr = 0; tr < g.rows; tr++) {
                for (int tc = 0; tc < g.cols; tc++) {
                    int[] c = ctl[base[g.index] + tr * g.cols + tc];
                    assertEquals(ControlBlock.displayCode(g.index), c[0]);
                    assertEquals(k, c[1]);
                    assertTrue(c[2] >= 0 && c[2] < k && c[3] >= 0 && c[3] < k);
                    assertTrue(c[4] >= 0 && c[4] < ControlBlock.layers(k) && c[5] >= 0 && c[5] < ControlBlock.SLOTS);
                    int[] cell = g.frameCell(tc, tr);
                    cells.add(cell[0] + "," + cell[1] + "," + cell[2]);
                    assertEquals(0, c[4], "every frame hangs in the face cell");
                    // never two maps on the same slot of the face's grid
                    String frame = cell[0] + "," + cell[1] + "," + cell[2] + "/" + c[2] + "," + c[3];
                    assertTrue(frames.add(frame), g.name + " tile (" + tc + "," + tr + ") shares a grid slot with another tile");
                }
            }
            assertEquals(g.tiles(), frames.size());
            assertEquals(g.tiles() / (k * k), cells.size(), g.name + ": k*k maps per block cell");
        }
    }

    @Test
    void everyBlockCellOfAnUpscaledBoxHasDistinctSubMapsOnEveryFace() {
        everyBlockCellHasDistinctSubMaps(2);
        everyBlockCellHasDistinctSubMaps(3);
        everyBlockCellHasDistinctSubMaps(5);
        everyBlockCellHasDistinctSubMaps(4);
        everyBlockCellHasDistinctSubMaps(6);
        everyBlockCellHasDistinctSubMaps(7);
        everyBlockCellHasDistinctSubMaps(8);
        everyBlockCellHasDistinctSubMaps(9);
        everyBlockCellHasDistinctSubMaps(10);
        everyBlockCellHasDistinctSubMaps(11);
        everyBlockCellHasDistinctSubMaps(12);
        everyBlockCellHasDistinctSubMaps(13);
        everyBlockCellHasDistinctSubMaps(14);
        everyBlockCellHasDistinctSubMaps(15);
        everyBlockCellHasDistinctSubMaps(16);
        everyBlockCellHasDistinctSubMaps(17);
        everyBlockCellHasDistinctSubMaps(18);
        everyBlockCellHasDistinctSubMaps(19);
        everyBlockCellHasDistinctSubMaps(20);
        everyBlockCellHasDistinctSubMaps(21);
    }

    @Test
    void sixteenSubMapsOfACellReuseTheSixFacings() {
        FaceGeometry[] geo = FaceGeometry.create(2, 2, 2, 4);
        int[] base = FaceGeometry.faceBase(geo);
        int[][] ctl = ControlBlock.forGeometry(geo, base);
        FaceGeometry g = geo[0];
        // the 16 tiles of the first cell: every facing is used (3, 3, 3, 3, 2, 2 times), all in the face cell (layer 0)
        int[] perFacing = new int[6];
        for (int tr = 0; tr < 4; tr++) for (int tc = 0; tc < 4; tc++) {
            int[] c = ctl[base[g.index] + tr * g.cols + tc];
            assertEquals(0, c[4]);
            perFacing[c[5]]++;
        }
        assertEquals(16, java.util.Arrays.stream(perFacing).sum());
        for (int n : perFacing) assertTrue(n >= 2 && n <= 3, "facing used " + n + " times");
    }

    @Test
    void sizesOfAThreeByThreeByThreeBox() {
        assertEquals(36, FaceGeometry.create(3, 3, 3, 2)[0].tiles());
        assertEquals(216, FaceGeometry.mapCount(3, 3, 3, 2));
        assertEquals(144, FaceGeometry.create(3, 3, 3, 4)[0].tiles());
        assertEquals(864, FaceGeometry.mapCount(3, 3, 3, 4));
        assertEquals(1944, FaceGeometry.mapCount(3, 3, 3, 6));
    }

    private static void lodGroupsCoverTheirFineCells(int n, int span) {
        int sx = 3, sy = 2, sz = 4;
        FaceGeometry[] fine = FaceGeometry.create(sx, sy, sz, n);
        int[] fb = FaceGeometry.faceBase(fine);
        int[][] fc = ControlBlock.forGeometry(fine, fb);
        FaceGeometry[] coarse = FaceGeometry.create(sx, sy, sz, n / span);
        int[] cb = FaceGeometry.faceBase(coarse);
        int[][] hdr = ControlBlock.lodHeaders(coarse, cb, span, n);
        assertEquals(FaceGeometry.mapCount(sx, sy, sz, n / span), hdr.length);
        for (FaceGeometry g : fine) {
            FaceGeometry cg = coarse[g.index];
            for (int tr = 0; tr < g.rows; tr++) {
                for (int tc = 0; tc < g.cols; tc++) {
                    int[] f = fc[fb[g.index] + tr * g.cols + tc];
                    int[] h = hdr[cb[g.index] + (tr / span) * cg.cols + tc / span];
                    String where = g.name + " n=" + n + " span=" + span + " fine tile (" + tc + "," + tr + ")";
                    assertEquals(f[0], h[0], where + ": same display facing");
                    assertEquals(n, h[1]);
                    assertEquals(span, h[4]);
                    assertTrue(f[2] >= h[2] && f[2] < h[2] + span && f[3] >= h[3] && f[3] < h[3] + span,
                            where + ": its cell (" + f[2] + "," + f[3] + ") must lie in the group at (" + h[2] + "," + h[3] + ")");
                }
            }
        }
    }

    @Test
    void levelOfDetailGroupsCoverExactlyTheirFineCells() {
        lodGroupsCoverTheirFineCells(6, 2);
        lodGroupsCoverTheirFineCells(6, 3);
        lodGroupsCoverTheirFineCells(6, 6);
        lodGroupsCoverTheirFineCells(4, 2);
        lodGroupsCoverTheirFineCells(4, 4);
        lodGroupsCoverTheirFineCells(2, 2);
        lodGroupsCoverTheirFineCells(3, 3);
    }
}
