package dev.glbbox.box;

import dev.glbbox.render.ControlBlock;
import dev.glbbox.render.FaceGeometry;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FocusTest {
    private static final int N = 3;
    private static final FaceGeometry[] GEO = FaceGeometry.create(5, 5, 5, N);
    private static final int[] BASE = FaceGeometry.faceBase(GEO);
    /** A model of 1 x 2 x 1 blocks standing in the middle of the 5 x 5 x 5 box. */
    private static final double[] BMIN = {2.0, 0.5, 2.0}, BMAX = {3.0, 2.5, 3.0};

    private static FaceGeometry south() { return GEO[1]; }

    @Test
    void farAwayTheModelNeedsTheWholeFaceOrMost() {
        // eye 40 blocks in front of the south face: the model projects to about its own size, around the middle
        double[] eye = {2.5, 1.5, 45.0};
        int[] w = Focus.window(south(), eye, BMIN, BMAX, 0.25);
        // a 1 x 2 model: a window of a few cells, not the whole 5 x 5 face
        assertNotNull(w);
        assertTrue(w[2] <= 3 && w[3] <= 4, "window " + java.util.Arrays.toString(w));
    }

    @Test
    void closeUpTheWindowShrinksTowardsTheEye() {
        double[] far = {2.5, 1.5, 9.0}, near = {2.5, 1.5, 5.3};
        int[] wf = Focus.window(south(), far, BMIN, BMAX, 0.25);
        int[] wn = Focus.window(south(), near, BMIN, BMAX, 0.25);
        assertNotNull(wf);
        assertNotNull(wn);
        assertTrue(wn[2] * wn[3] <= wf[2] * wf[3], "near " + java.util.Arrays.toString(wn) + " far " + java.util.Arrays.toString(wf));
        assertEquals(1, wn[2]);
    }

    @Test
    void noWindowWhenTheEyeIsNotInFrontOfThePlane() {
        assertNull(Focus.window(south(), new double[]{2.5, 1.5, 2.0}, BMIN, BMAX, 0.25));
    }

    @Test
    void aModelThatFillsTheFaceLeavesItAlone() {
        double[] eye = {2.5, 2.5, 5.2};
        assertNull(Focus.window(south(), eye, new double[]{0, 0, 0}, new double[]{5, 5, 5}, 0.25));
    }

    private static final Focus.Index IX = new Focus.Index(GEO, BASE);
    /** The eye is in front of the south face (z large) and level with the model. */
    private static final double[] EYE = {2.5, 1.5, 7.0};

    private static int[] noOwner() {
        int[] o = new int[IX.total];
        java.util.Arrays.fill(o, -1);
        return o;
    }

    @Test
    void thePlanUsesEveryMapOnceAndKeepsWithinReach() {
        int[] win = {2, 1, 1, 2}; // one block wide, two tall
        Focus.Plan p = Focus.build(IX, 1, N, win, 12, 2, EYE, noOwner(), null);
        assertNotNull(p);
        assertTrue(p.f > N, "finer than the box: " + p.f);
        assertEquals(win[2] * win[3] * p.f * p.f, p.host.length);
        Set<Integer> seen = new HashSet<>();
        for (int h : p.host) assertTrue(seen.add(h), "frame used twice: " + h);
        for (int tr = 0; tr < p.geo.rows; tr++) {
            for (int tc = 0; tc < p.geo.cols; tc++) {
                int t = tr * p.geo.cols + tc;
                int[] th = ControlBlock.tileHeader(p.geo, tc, tr);
                assertEquals(p.f, th[1]);
                assertTrue(th[2] >= 0 && th[2] < p.f && th[3] >= 0 && th[3] < p.f);
                int hl = th[1] > 15 ? 12 : 9;
                if (p.header[t].length > hl) {
                    int magic = ControlBlock.nibbleOfPalette(p.header[t][hl]);
                    assertTrue(magic == ControlBlock.RELOC_MAGIC || magic == ControlBlock.RELOC3_MAGIC);
                    assertEquals(hl + (magic == ControlBlock.RELOC_MAGIC ? ControlBlock.RELOC_TEXELS : ControlBlock.RELOC3_TEXELS), p.header[t].length);
                    for (int k = 1; k < (magic == ControlBlock.RELOC_MAGIC ? 3 : 4); k++) // u, v: within reach; n: the face behind may be further
                        assertTrue(Math.abs(ControlBlock.nibbleOfPalette(p.header[t][hl + k]) - 8) <= (k == 3 ? ControlBlock.RELOC_MAX : 2), "reach");
                }
            }
        }
    }

    @Test
    void framesOfFacesOutOfViewAreLentButNotThoseInView() {
        // the eye sees the south face only: the north face (opposite) and the sides are out of view and may lend frames (as far as the
        // client draws them: those behind the eye are not used, so a plan takes fewer than the frames of all faces would allow)
        Focus.Plan p = Focus.build(IX, 1, N, new int[]{2, 2, 1, 1}, 31, 7, EYE, noOwner(), null);
        assertNotNull(p);
        for (int h : p.host) {
            int face = IX.faceOf[h];
            assertTrue(face == 1 || !Focus.front(GEO[face], EYE), "frame of a face in view: " + face);
        }
    }

    @Test
    void framesHeldByAnotherPlanAreNotTaken() {
        int[] owner = noOwner();
        Focus.Plan a = Focus.build(IX, 1, N, new int[]{2, 2, 1, 1}, 31, 7, EYE, owner, null);
        assertNotNull(a);
        for (int h : a.host) owner[h] = 1;
        Focus.Plan b = Focus.build(IX, 1, N, new int[]{1, 1, 1, 1}, 31, 7, EYE, owner, null);
        if (b != null) for (int h : b.host) assertTrue(owner[h] < 0, "frame already held: " + h);
    }

    @Test
    void aSmallerWindowGetsAFinerGrid() {
        Focus.Plan one = Focus.build(IX, 1, N, new int[]{2, 2, 1, 1}, 31, 7, EYE, noOwner(), null);
        Focus.Plan nine = Focus.build(IX, 1, N, new int[]{1, 1, 3, 3}, 31, 7, EYE, noOwner(), null);
        assertNotNull(one);
        assertNotNull(nine);
        assertTrue(one.f > nine.f, one.f + " vs " + nine.f);
    }

    /**
     * The frames of the face behind the box are on the line of sight through the window, so they lend first and may hang as far as the
     * header carries along the normal (a 5-thick box is 6 cells from front to back, more than reach 2); sideways reach still holds.
     */
    @Test
    void theFaceBehindTheBoxLendsAlongTheLineOfSight() {
        FaceGeometry[] g5 = FaceGeometry.create(5, 5, 5, 3);
        Focus.Index ix = new Focus.Index(g5, FaceGeometry.faceBase(g5));
        int[] owner = new int[ix.total];
        java.util.Arrays.fill(owner, -1);
        double[] eye = {2.5, 1.6, 5.3}; // 0.3 blocks in front of the south face, looking north
        int face = 1, behind = Focus.opposite(ix, face);
        assertEquals(0, behind);
        Focus.Plan p = Focus.build(ix, face, 3, new double[]{2.0, 1.0, 3.0, 3.0}, 31, 2, eye, new double[]{0, 0, -1}, owner, null);
        assertNotNull(p);
        int lent = 0;
        for (int t = 0; t < p.host.length; t++) {
            int h = p.host[t];
            assertTrue(ix.faceOf[h] == face || ix.faceOf[h] == behind, "only the face itself and the one behind it lend here: " + ix.faceOf[h]);
            if (ix.faceOf[h] == behind) lent++;
            int[] tc = p.geo.frameCell(t % p.geo.cols, t / p.geo.cols);
            assertTrue(Math.abs(tc[0] - ix.cx[h]) <= 2 && Math.abs(tc[1] - ix.cy[h]) <= 2, "sideways within reach");
        }
        assertTrue(lent > 0, "the face behind lends");
        assertEquals(1 << behind, p.lenders);
    }

    /** The face's own frames are used only where they are in front of the viewer's eyes: a frame in a blind spot would carry a hole. */
    @Test
    void ownFramesInABlindSpotAreNotUsed() {
        FaceGeometry[] g3 = FaceGeometry.create(3, 3, 3, 3);
        Focus.Index ix = new Focus.Index(g3, FaceGeometry.faceBase(g3));
        int[] owner = new int[ix.total];
        java.util.Arrays.fill(owner, -1);
        double[] eye = {0.2, 1.6, 3.3}; // at the left edge of the south face ...
        double yaw = Math.toRadians(60);
        double[] look = {-Math.sin(yaw), 0, -Math.cos(yaw)}; // ... looking 60 degrees away to the left: the right of the face is behind the shoulder
        Focus.Plan p = Focus.build(ix, 1, 3, new double[]{0.0, 1.0, 1.0, 2.0}, 31, 2, eye, look, owner, null);
        assertNotNull(p);
        int own = 0;
        for (int h : p.host) {
            if (ix.faceOf[h] != 1) continue;
            own++;
            assertTrue(Focus.inView(ix, h, eye, look), "own frame in a blind spot: " + h);
        }
        assertTrue(own > 0, "the frames in front of the eyes are still used");
    }

    @Test
    void withoutReachNothingIsBorrowed() {
        assertNull(Focus.build(IX, 1, N, new int[]{2, 2, 1, 1}, 12, 0, EYE, noOwner(), null));
    }

    @Test
    void theWindowGeometryMatchesTheFacesOwnTiles() {
        FaceGeometry g = south();
        FaceGeometry w = g.window(N, 1, 2, 2, 2); // same density: tile (0,0) of the window is the face's tile (1 * N, 2 * N)
        double[] a = w.tileCenter(0, 0), b = g.tileCenter(1 * N, 2 * N);
        for (int i = 0; i < 3; i++) assertEquals(b[i], a[i], 1e-9);
        assertEquals(2 * N, w.cols);
        assertEquals(2 * N, w.rows);
    }

    /**
     * End to end: where the shader puts each map of a plan (its host frame's cell + relocation + the position the header gives inside
     * the cell) is where the plan's window geometry says the tile is, whatever face the frame is from.
     */
    @Test
    void everyMapLandsOnItsWindowTile() {
        FaceGeometry[] big = FaceGeometry.create(5, 5, 5, 3);
        int[] bb = FaceGeometry.faceBase(big);
        Focus.Index ix = new Focus.Index(big, bb);
        double[][] wins = {{2, 2, 3, 3}, {1, 1, 3, 3}, {0, 3, 2, 4}, {3, 0, 4, 2},
                {2.3, 2.1, 2.7, 2.6}, {1.37, 0.9, 2.2, 1.9}, {0.05, 3.4, 0.9, 3.7}}; // whole cells and parts of cells
        double[][] eyes = {{2.5, 2.5, 9.0}, {2.5, 2.5, -4.0}, {9.0, 2.5, 2.5}, {2.5, 9.0, 2.5}};
        int checked = 0;
        for (int face = 0; face < 6; face++) {
            double[] eye = eyes[face % 4];
            for (double[] win : wins) {
                int[] owner = new int[ix.total];
                java.util.Arrays.fill(owner, -1);
                Focus.Plan p = Focus.build(ix, face, 3, win, 31, 7, eye, null, owner, null);
                if (p == null) continue;
                assertTrue(p.covers(win), "the plan covers the rectangle");
                FaceGeometry g = p.geo;
                for (int t = 0; t < p.host.length; t++) {
                    int tc = t % g.cols, tr = t / g.cols;
                    int[] th = ControlBlock.tileHeader(g, tc, tr);
                    int h = p.host[t];
                    int[] cell = {ix.cx[h], ix.cy[h], ix.cz[h]};
                    // decode the header the way the shader does
                    int hl = th[1] > 15 ? 12 : 9;
                    int du = 0, dv = 0, dn = 0;
                    if (p.header[t].length > hl) {
                        int magic = ControlBlock.nibbleOfPalette(p.header[t][hl]);
                        du = ControlBlock.nibbleOfPalette(p.header[t][hl + 1]) - 8;
                        dv = ControlBlock.nibbleOfPalette(p.header[t][hl + 2]) - 8;
                        if (magic == ControlBlock.RELOC3_MAGIC) dn = ControlBlock.nibbleOfPalette(p.header[t][hl + 3]) - 8;
                    }
                    int[] U = ControlBlock.axisU(th[0]), V = ControlBlock.axisV(th[0]), Nn = ControlBlock.axisN(th[0]);
                    double[] pos = new double[3];
                    for (int a = 0; a < 3; a++) {
                        pos[a] = cell[a] + 0.5 + U[a] * du + V[a] * dv + Nn[a] * dn
                                + U[a] * ((th[2] + 0.5) / th[1] - 0.5) + V[a] * ((th[3] + 0.5) / th[1] - 0.5);
                    }
                    double[] want = g.tileCenter(tc, tr);
                    for (int a = 0; a < 3; a++) {
                        if (Nn[a] != 0) continue; // the plane's own offset along the normal is the same for every map
                        assertEquals(want[a], pos[a], 1e-6, "face " + face + " win " + java.util.Arrays.toString(win) + " tile " + t + " axis " + a + " host face " + ix.faceOf[h]);
                    }
                    checked++;
                }
            }
        }
        assertTrue(checked > 100, "checked " + checked);
    }

    @Test
    void aGrownWindowKeepsTheFramesOfTheMapsThatStay() {
        int[] owner = noOwner();
        Focus.Plan a = Focus.build(IX, 1, N, new int[]{2, 2, 1, 1}, 6, 7, EYE, owner, null);
        assertNotNull(a);
        for (int h : a.host) owner[h] = -1; // the caller frees the old plan's frames before it builds the next
        Focus.Plan b = Focus.build(IX, 1, N, new int[]{2, 2, 2, 1}, 6, 7, EYE, owner, a);
        assertNotNull(b);
        assertEquals(a.f, b.f);
        // the maps of the first cell are the same absolute tiles: same frames, same headers
        for (int ty = 0; ty < a.f; ty++) {
            for (int tx = 0; tx < a.f; tx++) {
                int ta = ty * a.geo.cols + tx, tb = ty * b.geo.cols + tx;
                assertEquals(a.host[ta], b.host[tb]);
                assertTrue(java.util.Arrays.equals(a.header[ta], b.header[tb]));
            }
        }
    }
}
