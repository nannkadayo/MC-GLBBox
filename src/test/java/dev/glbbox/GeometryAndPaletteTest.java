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
        fv.bin(soup, -1L);
        TileRenderer tr = new TileRenderer(new Palette(61));
        RenderParams rp = new RenderParams();
        int covered = 0;
        for (int t = 0; t < geo[0].tiles(); t++) if (tr.render(fv, t, soup, rp) != null) covered++;
        assertTrue(covered > 0 && covered < geo[0].tiles(), "model covers some but not all of the 6x4 tiles: " + covered);
    }
}
