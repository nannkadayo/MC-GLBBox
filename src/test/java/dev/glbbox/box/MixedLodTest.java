package dev.glbbox.box;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.glbbox.render.ControlBlock;
import dev.glbbox.render.FaceGeometry;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class MixedLodTest {
    /** Every far map gets its own host among the near maps, in its own block cell, with an ordinary far-grid header. */
    private static void check(int sx, int sy, int sz, int n, int far) {
        FaceGeometry[] fine = FaceGeometry.create(sx, sy, sz, n);
        int[] fb = FaceGeometry.faceBase(fine);
        MixedLod.Tables t = MixedLod.build(sx, sy, sz, fine, fb, n, far);
        FaceGeometry[] cg = t.geo();
        int farMaps = t.base()[FaceGeometry.FACES];
        assertEquals(FaceGeometry.mapCount(sx, sy, sz, far), farMaps);
        Set<Integer> hosts = new HashSet<>();
        int[][] cc = ControlBlock.forGeometry(cg, t.base());
        for (FaceGeometry g : cg) {
            for (int tr = 0; tr < g.rows; tr++) {
                for (int tc = 0; tc < g.cols; tc++) {
                    int ci = t.base()[g.index] + tr * g.cols + tc;
                    int host = t.fineIdx()[ci];
                    assertTrue(hosts.add(host), "host used twice");
                    assertTrue(t.isRep()[host]);
                    // the host is a map of the same face, hanging in the same block cell
                    FaceGeometry fg = fine[g.index];
                    int local = host - fb[g.index];
                    assertTrue(local >= 0 && local < fg.tiles(), "host on another face");
                    int[] hc = fg.frameCell(local % fg.cols, local / fg.cols);
                    assertEquals(java.util.Arrays.toString(g.frameCell(tc, tr)), java.util.Arrays.toString(hc), "host in another cell");
                    assertNotNull(t.control()[host]);
                    assertEquals(java.util.Arrays.toString(ControlBlock.pixels(cc[ci][0], far, cc[ci][2], cc[ci][3], 1)),
                            java.util.Arrays.toString(t.control()[host]), "header is the far grid's own");
                }
            }
        }
        assertEquals(farMaps, hosts.size());
        int reps = 0;
        for (boolean b : t.isRep()) if (b) reps++;
        assertEquals(farMaps, reps);
    }

    @Test
    void nonDividingPairsGetHosts() {
        check(2, 3, 2, 5, 3);   // x25 / x9
        check(3, 3, 3, 6, 4);   // x36 / x16
        check(1, 2, 3, 11, 1);  // x121 / standard
        check(2, 2, 2, 11, 7);
    }

    @Test
    void dividingPairsStayOnTheClassicPath() {
        BoxData d = new BoxData();
        d.density = 6;
        d.dynamicMin = 3;
        assertTrue(!MixedLod.applies(d));
        d.dynamicMin = 4;
        assertTrue(MixedLod.applies(d));
    }
}
