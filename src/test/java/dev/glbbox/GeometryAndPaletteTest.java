package dev.glbbox;

import dev.glbbox.glb.GlbLoader;
import dev.glbbox.glb.GlbModel;
import dev.glbbox.render.FaceGeometry;
import dev.glbbox.glb.GlbPose;
import dev.glbbox.render.FaceView;
import dev.glbbox.render.Palette;
import dev.glbbox.render.Placement;
import dev.glbbox.render.RenderParams;
import dev.glbbox.render.Soup;
import dev.glbbox.render.TileRenderer;
import dev.glbbox.sample.SampleGlb;
import org.bukkit.map.MapPalette;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeometryAndPaletteTest {

    @Test
    void frameCellsAreDistinctOutsideAndAdjacentToTheCube() {
        Set<String> seen = new HashSet<>();
        for (FaceGeometry g : FaceGeometry.ALL) {
            for (int tr = 0; tr < 3; tr++) {
                for (int tc = 0; tc < 3; tc++) {
                    int[] c = g.frameCell(tc, tr);
                    assertTrue(seen.add(c[0] + "," + c[1] + "," + c[2]), "duplicate frame cell on " + g.name);
                    boolean inside = c[0] >= 0 && c[0] < 3 && c[1] >= 0 && c[1] < 3 && c[2] >= 0 && c[2] < 3;
                    assertTrue(!inside, "frame cell must be outside the cube");
                    // the supporting block (cell - D) must be a cube block
                    int sx = c[0] - g.dx, sy = c[1] - g.dy, sz = c[2] - g.dz;
                    assertTrue(sx >= 0 && sx < 3 && sy >= 0 && sy < 3 && sz >= 0 && sz < 3,
                            "support block of " + g.name + " tile " + tc + "," + tr + " is not part of the cube");
                }
            }
        }
        assertEquals(54, seen.size());
    }

    @Test
    void orientationOverridesKeepTheGeometryConsistent() {
        try {
            for (int rot = 0; rot < 4; rot++) {
                for (boolean mirror : new boolean[]{false, true}) {
                    for (FaceGeometry g : FaceGeometry.ALL) {
                        FaceGeometry.setOrientation(g.index, rot, mirror);
                        // R and Dn are perpendicular unit axes, both perpendicular to the face normal
                        assertTrue(g.rAxis != g.cAxis && g.rAxis != g.nAxis && g.cAxis != g.nAxis);
                        Set<String> cells = new HashSet<>();
                        for (int tr = 0; tr < 3; tr++) for (int tc = 0; tc < 3; tc++) {
                            int[] c = g.frameCell(tc, tr);
                            assertTrue(cells.add(c[0] + "," + c[1] + "," + c[2]));
                            int sx = c[0] - g.dx, sy = c[1] - g.dy, sz = c[2] - g.dz;
                            assertTrue(sx >= 0 && sx < 3 && sy >= 0 && sy < 3 && sz >= 0 && sz < 3);
                        }
                    }
                }
            }
        } finally {
            for (FaceGeometry g : FaceGeometry.ALL) FaceGeometry.setOrientation(g.index, 0, false);
        }
    }

    @Test
    void paletteMatchesBukkitMapPalette() {
        Palette p = new Palette(61);
        int checked = 0;
        for (int idx = 4; idx < 248; idx++) {
            Color c;
            try {
                c = MapPalette.getColor((byte) idx);
            } catch (RuntimeException e) {
                continue; // this Bukkit build does not know the index
            }
            int rgb = p.rgb[idx];
            assertEquals(c.getRed(), rgb >> 16 & 255, 1, "red of index " + idx);
            assertEquals(c.getGreen(), rgb >> 8 & 255, 1, "green of index " + idx);
            assertEquals(c.getBlue(), rgb & 255, 1, "blue of index " + idx);
            checked++;
        }
        assertTrue(checked >= 200, "only " + checked + " palette entries could be compared");
    }

    @Test
    void everyPaletteColourMapsToItself() {
        Palette p = new Palette(61);
        for (int idx = 4; idx < 248; idx++) {
            int rgb = p.rgb[idx];
            int got = p.nearestRgb(rgb);
            // quantisation to 6 bits may pick a neighbour with an almost identical colour; require a near match
            int g = p.rgb[got];
            int d = Math.abs((rgb >> 16 & 255) - (g >> 16 & 255)) + Math.abs((rgb >> 8 & 255) - (g >> 8 & 255)) + Math.abs((rgb & 255) - (g & 255));
            assertTrue(d <= 24, "index " + idx + " mapped to " + got + " (delta " + d + ")");
        }
    }

    @Test
    void sampleGlbLoadsWithAnimationAndTexture() throws Exception {
        GlbModel m = GlbLoader.parse(SampleGlb.cubeAndMoon(), null, 512);
        assertEquals(2, m.items.length);
        assertEquals(1, m.anims.length);
        assertEquals(6.0, m.anims[0].duration, 1e-6);
        assertTrue(m.materials[0].baseTex != null, "texture decoded");
        assertEquals(12 + 14 * 20 * 2, m.triCount);
        assertTrue(m.warnings.isEmpty());
    }

    @Test
    void arbitraryBoxSizesHaveConsistentFrames() {
        int[][] dims = {{1, 1, 1}, {5, 4, 6}, {8, 8, 8}, {2, 7, 3}};
        for (int[] d : dims) {
            FaceGeometry[] geo = FaceGeometry.create(d[0], d[1], d[2]);
            Set<String> seen = new HashSet<>();
            int total = 0;
            for (FaceGeometry g : geo) {
                total += g.tiles();
                for (int tr = 0; tr < g.rows; tr++) {
                    for (int tc = 0; tc < g.cols; tc++) {
                        int[] c = g.frameCell(tc, tr);
                        assertTrue(seen.add(c[0] + "," + c[1] + "," + c[2]), "duplicate cell, size " + java.util.Arrays.toString(d));
                        boolean inside = c[0] >= 0 && c[0] < d[0] && c[1] >= 0 && c[1] < d[1] && c[2] >= 0 && c[2] < d[2];
                        assertTrue(!inside);
                        int sx = c[0] - g.dx, sy = c[1] - g.dy, sz = c[2] - g.dz;
                        assertTrue(sx >= 0 && sx < d[0] && sy >= 0 && sy < d[1] && sz >= 0 && sz < d[2], "unsupported frame");
                    }
                }
            }
            assertEquals(FaceGeometry.mapCount(d[0], d[1], d[2]), total);
            assertEquals(total, seen.size());
        }
    }

    @Test
    void boxesBeyondEightBlocksBinAndRenderEveryTile() throws Exception {
        // 20x12x20: the north face has 20x12 = 240 tiles (the old 64-tile bitmask would have broken it)
        int sx = 20, sy = 12, sz = 20;
        GlbModel m = GlbLoader.parse(SampleGlb.cubeAndMoon(), null, 512);
        GlbPose pose = new GlbPose(m);
        double[] placement = Placement.compute(pose.bounds(m.anims[0], 8), 1.0, -1, true, 0, 0, 0, 0, 0, 0, sx, sy, sz);
        Soup soup = new Soup(m, sx, sy, sz);
        pose.evaluate(m.anims[0], 0.0, placement, soup.pos, soup.nrm);
        soup.build();
        FaceGeometry[] geo = FaceGeometry.create(sx, sy, sz);
        assertEquals(240, geo[0].tiles());
        FaceView all = new FaceView(geo[0]);
        assertTrue(all.setup(sx / 2.0, sy / 2.0, -30));
        all.project(soup);
        all.bin(soup, null);
        // every listed triangle's projected bounds really overlap the tile it is listed under
        int listed = 0;
        for (int k = 0; k < all.tiles; k++) {
            int tx = k % all.cols, ty = k / all.cols;
            for (int i = 0; i < all.counts[k]; i++) {
                int t = all.lists[k][i];
                float minx = Float.MAX_VALUE, maxx = -Float.MAX_VALUE, miny = Float.MAX_VALUE, maxy = -Float.MAX_VALUE;
                for (int v = 0; v < 3; v++) {
                    int vi = soup.tri[t * 3 + v];
                    minx = Math.min(minx, all.sx[vi]); maxx = Math.max(maxx, all.sx[vi]);
                    miny = Math.min(miny, all.sy[vi]); maxy = Math.max(maxy, all.sy[vi]);
                }
                assertTrue(maxx >= tx * 128f && minx < (tx + 1) * 128f && maxy >= ty * 128f && miny < (ty + 1) * 128f,
                        "triangle " + t + " listed under tile " + k + " but does not overlap it");
                listed++;
            }
        }
        assertTrue(listed > 0, "something was binned");
        // a tile with index >= 64 must be renderable and binned like the rest
        int high = 0;
        for (int k = 64; k < all.tiles; k++) high += all.counts[k];
        assertTrue(high > 0, "tiles with index >= 64 receive triangles");

        // restricting to a subset of tiles yields exactly the same lists for those tiles and nothing elsewhere
        boolean[] wanted = new boolean[all.tiles];
        for (int k = 100; k < 130; k++) wanted[k] = true;
        FaceView sub = new FaceView(geo[0]);
        assertTrue(sub.setup(sx / 2.0, sy / 2.0, -30));
        sub.project(soup);
        sub.bin(soup, wanted);
        for (int k = 0; k < all.tiles; k++) {
            if (!wanted[k]) { assertEquals(0, sub.counts[k], "unwanted tile " + k + " must stay empty"); continue; }
            assertEquals(all.counts[k], sub.counts[k], "tile " + k);
            for (int i = 0; i < all.counts[k]; i++) assertEquals(all.lists[k][i], sub.lists[k][i]);
        }

        // visibleTiles hands back flags for an arbitrary number of tiles
        boolean[] vis = all.visibleTiles(0f, 0f, 1f, Math.toRadians(60));
        assertTrue(vis != null && vis.length == all.tiles);
    }

    @Test
    void higherDensityMakesSmallerMapsOnTheSameFaces() {
        int sx = 3, sy = 2, sz = 4;
        for (int k : new int[]{1, 4, 8}) {
            FaceGeometry[] geo = FaceGeometry.create(sx, sy, sz, k);
            FaceGeometry[] base = FaceGeometry.create(sx, sy, sz, 1);
            int total = 0;
            for (int f = 0; f < FaceGeometry.FACES; f++) {
                FaceGeometry g = geo[f], b = base[f];
                assertEquals(b.cols * k, g.cols, "cols, k=" + k);
                assertEquals(b.rows * k, g.rows, "rows, k=" + k);
                assertEquals(128 * k, g.pixelsPerBlock());
                total += g.tiles();
                // same face rectangle: the outer edges of the tile grid do not move with the density
                double[] first = g.tileCenter(0, 0), last = g.tileCenter(g.cols - 1, g.rows - 1);
                double[] bFirst = b.tileCenter(0, 0), bLast = b.tileCenter(b.cols - 1, b.rows - 1);
                for (int i = 0; i < 3; i++) {
                    double half = 0.5 / k - 0.5; // first tile centre sits half a (smaller) tile inside the corner
                    int sign = g.rAxis == i ? g.rSign : g.cAxis == i ? g.cSign : 0;
                    assertEquals(bFirst[i] + sign * (0.5 / k - 0.5), first[i], 1e-9, "first tile, face " + f + " axis " + i);
                    assertEquals(bLast[i] - sign * (0.5 / k - 0.5), last[i], 1e-9, "last tile, face " + f + " axis " + i);
                }
                // right x up = outward normal, as the item-display rotation assumes
                int[][] bs = g.basis();
                int[] r = bs[0], u = bs[1], n = bs[2];
                assertEquals(n[0], r[1] * u[2] - r[2] * u[1]);
                assertEquals(n[1], r[2] * u[0] - r[0] * u[2]);
                assertEquals(n[2], r[0] * u[1] - r[1] * u[0]);
            }
            assertEquals(FaceGeometry.mapCount(sx, sy, sz, k), total);
            assertEquals(k * k * FaceGeometry.mapCount(sx, sy, sz, 1), total);
        }
    }

    @Test
    void projectionScalesPixelCoordinatesWithDensity() throws Exception {
        GlbModel m = GlbLoader.parse(SampleGlb.cubeAndMoon(), null, 512);
        GlbPose pose = new GlbPose(m);
        double[] placement = Placement.compute(pose.bounds(m.anims[0], 8), 1.0, -1, true, 0, 0, 0, 0, 0, 0, 3, 3, 3);
        Soup soup = new Soup(m, 3, 3, 3);
        pose.evaluate(m.anims[0], 0.0, placement, soup.pos, soup.nrm);
        soup.build();
        FaceView one = new FaceView(FaceGeometry.create(3, 3, 3, 1)[0]);
        FaceView four = new FaceView(FaceGeometry.create(3, 3, 3, 4)[0]);
        assertTrue(one.setup(1.2, 1.6, -4.0) && four.setup(1.2, 1.6, -4.0));
        one.project(soup);
        four.project(soup);
        int checked = 0;
        for (int i = 0; i < soup.vcount; i++) {
            if (one.iw[i] <= 0f) continue;
            assertEquals(one.sx[i] * 4f, four.sx[i], Math.abs(one.sx[i]) * 1e-4f + 1e-3f);
            assertEquals(one.sy[i] * 4f, four.sy[i], Math.abs(one.sy[i]) * 1e-4f + 1e-3f);
            checked++;
        }
        assertTrue(checked > 0);
        // the finer grid bins the same triangles into 4x4 tiles per original tile
        one.bin(soup, null);
        four.bin(soup, null);
        assertEquals(12 * 12, four.tiles);
        int a = 0, b = 0;
        for (int k = 0; k < one.tiles; k++) a += one.counts[k];
        for (int k = 0; k < four.tiles; k++) b += four.counts[k];
        assertTrue(b >= a, "more (smaller) tiles never see fewer triangle references");
    }

    @Test
    void virtualEyeIsSharedByAllFacesAndKeptOffTheBox() {
        double m = 1.5;
        double lim = m + FaceGeometry.PLANE_OFFSET; // distances are measured from the map plane, just outside the box
        // 0.3 in front of the north face (z = 0 side), lateral position untouched
        double[] e = dev.glbbox.render.EyeClamp.pushOut(new double[]{1.2, 1.7, -0.3}, 3, 3, 3, m);
        assertEquals(1.2, e[0], 1e-12);
        assertEquals(1.7, e[1], 1e-12);
        assertEquals(-lim, e[2], 1e-12);
        // near an edge: two faces are in view; the SAME point, exactly lim from the box, pushed straight away from it
        double[] c = dev.glbbox.render.EyeClamp.pushOut(new double[]{-0.4, 1.0, -0.3}, 3, 3, 3, m);
        assertEquals(lim, Math.sqrt(c[0] * c[0] + c[2] * c[2]), 1e-9, "distance from the box edge (0, y, 0)");
        assertEquals(1.0, c[1], 1e-12);
        assertEquals(-0.4 / -0.3, c[0] / c[2], 1e-9, "pushed along the line from the edge through the eye");
        // beyond the south/east sides too
        double[] f = dev.glbbox.render.EyeClamp.pushOut(new double[]{3.2, 3.9, 2.0}, 3, 3, 3, m);
        assertEquals(2.0, f[2], 1e-12, "inside the z range: not pushed along z");
        assertEquals(lim, Math.sqrt((f[0] - 3) * (f[0] - 3) + (f[1] - 3) * (f[1] - 3)), 1e-9);
        // far away, inside the box, and the off switch: unchanged
        assertEquals(-9.0, dev.glbbox.render.EyeClamp.pushOut(new double[]{1, 1, -9}, 3, 3, 3, m)[2], 1e-12);
        assertEquals(1.5, dev.glbbox.render.EyeClamp.pushOut(new double[]{1.5, 1.5, 1.5}, 3, 3, 3, m)[2], 1e-12);
        assertEquals(-0.3, dev.glbbox.render.EyeClamp.pushOut(new double[]{1, 1, -0.3}, 3, 3, 3, 0)[2], 1e-12);

        // no visible face is drawn for an eye pressed against its plane
        FaceGeometry[] geo = FaceGeometry.create(3, 3, 3);
        for (FaceGeometry g : geo) {
            FaceView fv = new FaceView(g);
            // pushed radially, so next to an edge a face is a bit closer than m (about m * cos(angle)), never pressed on
            if (fv.setup(c[0], c[1], c[2])) assertTrue(fv.dE >= 0.5 * m, g.name + " face is only " + fv.dE + " from the virtual eye");
        }
    }

    /** The reported bug: the picture jumped when the player walked past an edge of the box. */
    @Test
    void virtualEyeMovesContinuouslyWhenTheRealEyeWalksAroundTheBox() {
        double m = 1.5, step = 0.01;
        double[] prev = null;
        // along the front of the box, 0.5 from the north face, from beyond the west edge to beyond the east edge
        for (double x = -3; x <= 6; x += step) {
            double[] v = dev.glbbox.render.EyeClamp.pushOut(new double[]{x, 1.5, -0.5}, 3, 3, 3, m);
            if (prev != null) {
                double jump = Math.hypot(Math.hypot(v[0] - prev[0], v[1] - prev[1]), v[2] - prev[2]);
                assertTrue(jump <= 4 * step, "virtual eye jumped by " + jump + " at x=" + x);
            }
            prev = v;
        }
        // around the corner on a circle 0.4 from the edge, from the west face's side to the north face's side, staying
        // outside the box (walking THROUGH a window plane makes that face disappear, which is not a jump of the eye)
        prev = null;
        for (double a = -1.55; a <= 3.13; a += 0.002) {
            double[] v = dev.glbbox.render.EyeClamp.pushOut(new double[]{-0.4 * Math.cos(a), 1.5, -0.4 * Math.sin(a)}, 3, 3, 3, m);
            if (prev != null) assertTrue(Math.hypot(v[0] - prev[0], v[2] - prev[2]) < 0.05, "jump at angle " + a);
            prev = v;
        }
    }

    @Test
    void realEyeIsKeptForVisibilityWhileTheVirtualEyeDrawsThePicture() {
        FaceGeometry[] geo = FaceGeometry.create(3, 3, 3);
        FaceView fv = new FaceView(geo[0]);
        assertTrue(fv.setup(1.2, 1.7, -1.5));
        fv.setRealEye(1.2, 1.7, -0.3);
        assertEquals(-1.5, fv.ez, 1e-12);
        assertEquals(-0.3, fv.realEz, 1e-12);
        assertEquals(1.5, fv.dE, 1e-2);
    }

    @Test
    void mapCountDoesNotOverflowSilently() {
        assertEquals(2 * (20 * 12 + 12 * 20 + 20 * 20), FaceGeometry.mapCount(20, 12, 20));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> FaceGeometry.mapCount(Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE));
    }

    @Test
    void largeBoxStandsModelOnTheFloorAndRendersIt() throws Exception {
        GlbModel m = GlbLoader.parse(SampleGlb.cubeAndMoon(), null, 512);
        GlbPose pose = new GlbPose(m);
        float[] b = pose.bounds(m.anims[0], 8);
        double[] placement = Placement.compute(b, 1.0, -1, true, 0, 0, 0, 0, 0, 0, 6, 4, 6);
        Soup soup = new Soup(m, 6, 4, 6);
        pose.evaluate(m.anims[0], 0.0, placement, soup.pos, soup.nrm);
        soup.build();
        float minY = Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (int i = 0; i < m.vertexCount; i++) {
            minY = Math.min(minY, soup.pos[i * 3 + 1]);
            maxY = Math.max(maxY, soup.pos[i * 3 + 1]);
        }
        assertEquals(0.0, minY, 0.02, "feet/bottom stands on the floor");
        assertTrue(maxY <= 4 * 0.97, "auto fit keeps the model inside the box");
        FaceGeometry[] geo = FaceGeometry.create(6, 4, 6);
        FaceView fv = new FaceView(geo[0]);
        assertTrue(fv.setup(3, 2, -6));
        fv.project(soup);
        fv.bin(soup, null);
        TileRenderer tr = new TileRenderer(new Palette(61));
        RenderParams rp = new RenderParams();
        int covered = 0;
        for (int t = 0; t < geo[0].tiles(); t++) if (tr.render(fv, t, soup, rp) != null) covered++;
        assertTrue(covered > 0 && covered < geo[0].tiles(), "model covers some but not all of the 6x4 tiles: " + covered);
    }
}
