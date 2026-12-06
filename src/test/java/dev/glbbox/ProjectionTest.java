package dev.glbbox;

import dev.glbbox.glb.GlbLoader;
import dev.glbbox.glb.GlbModel;
import dev.glbbox.render.FaceGeometry;
import dev.glbbox.render.Palette;
import dev.glbbox.render.RenderParams;
import dev.glbbox.sample.SampleGlb;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks the perspective projection analytically against the sample model (cube of edge 0.85 centred in the box
 * at t=0, rendered in unfitted mode so model units == blocks).
 */
class ProjectionTest {
    static GlbModel model;
    static Palette pal;
    static RenderHarness.Scene scene;

    @BeforeAll
    static void setup() throws Exception {
        model = GlbLoader.parse(SampleGlb.cubeAndMoon(), null, 1024);
        pal = new Palette(61);
        scene = new RenderHarness.Scene(model, false, 2.4);
        scene.pose(0.0);
    }

    private static boolean opaque(byte[][] tiles, int x, int y) {
        byte[] t = tiles[(y / 128) * 3 + x / 128];
        return t != null && (t[(y % 128) * 128 + x % 128] & 0xFF) >= 4;
    }

    /** Extent of opaque pixels along row y within [x0, x1]. */
    private static int[] rowExtent(byte[][] tiles, int y, int x0, int x1) {
        int lo = -1, hi = -1;
        for (int x = x0; x <= x1; x++) if (opaque(tiles, x, y)) { if (lo < 0) lo = x; hi = x; }
        return new int[]{lo, hi};
    }

    @Test
    void centredEyeSeesFrontFaceOfCubeAtAnalyticPosition() {
        RenderParams rp = new RenderParams();
        rp.ss = 3;
        byte[][] tiles = RenderHarness.renderFace(scene, 0 /* north */, 1.5, 1.5, -3.0, rp, pal);
        // front face z = 1.5-0.425 = 1.075, plane z = -0.0703125, eye z = -3
        double dE = 3.0 - FaceGeometry.PLANE_OFFSET;
        double t = dE / (1.075 + 3.0);
        double half = 0.425 * t * 128;
        int[] ext = rowExtent(tiles, 192, 100, 260);
        assertEquals(192 - half, ext[0], 1.6, "left edge");
        assertEquals(192 + half, ext[1] + 1, 1.6, "right edge");
        // vertical extent through column 192
        int lo = -1, hi = -1;
        for (int y = 100; y < 260; y++) if (opaque(tiles, 192, y)) { if (lo < 0) lo = y; hi = y; }
        assertEquals(192 - half, lo, 1.6, "top edge");
        assertEquals(192 + half, hi + 1, 1.6, "bottom edge");
    }

    @Test
    void offAxisEyeShowsParallaxAndSideFace() {
        RenderParams rp = new RenderParams();
        rp.ss = 3;
        byte[][] tiles = RenderHarness.renderFace(scene, 0, 3.5, 1.5, -3.0, rp, pal);
        double dE = 3.0 - FaceGeometry.PLANE_OFFSET;
        // north face: pixel X = (3 - xPlane) * 128
        double tFront = dE / (1.075 + 3.0), tBack = dE / (1.925 + 3.0);
        double xFrontNear = 3.5 + (1.925 - 3.5) * tFront;   // right edge of front face (smaller X in pixels)
        double xFrontFar = 3.5 + (1.075 - 3.5) * tFront;    // left edge of front face
        double xBack = 3.5 + (1.925 - 3.5) * tBack;          // far edge of the visible +x side face
        int[] ext = rowExtent(tiles, 192, 30, 260);
        assertEquals((3 - xBack) * 128, ext[0], 2.0, "side face outer edge (parallax)");
        assertEquals((3 - xFrontFar) * 128, ext[1] + 1, 2.0, "front face inner edge");
        assertTrue((3 - xFrontNear) * 128 > ext[0], "front face edge lies inside the side face");
    }

    @Test
    void backFacingFaceStaysEmpty() {
        RenderParams rp = new RenderParams();
        byte[][] tiles = RenderHarness.renderFace(scene, 1 /* south */, 1.5, 1.5, -3.0, rp, pal);
        for (byte[] t : tiles) assertEquals(null, t);
    }

    @Test
    void everyFaceRendersFromItsOwnSide() {
        RenderParams rp = new RenderParams();
        rp.ss = 2;
        double[][] eyes = {{1.5, 1.5, -3}, {1.5, 1.5, 6}, {-3, 1.5, 1.5}, {6, 1.5, 1.5}, {1.5, -3, 1.5}, {1.5, 6, 1.5}};
        for (int f = 0; f < 6; f++) {
            byte[][] tiles = RenderHarness.renderFace(scene, f, eyes[f][0], eyes[f][1], eyes[f][2], rp, pal);
            assertTrue(opaque(tiles, 192, 192), "face " + FaceGeometry.ALL[f].name + " should show the model centre");
        }
    }
}
