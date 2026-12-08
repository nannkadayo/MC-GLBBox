package dev.glbbox;

import dev.glbbox.glb.GlbLoader;
import dev.glbbox.glb.GlbModel;
import dev.glbbox.gpu.GpuRenderer;
import dev.glbbox.render.FaceGeometry;
import dev.glbbox.render.FaceView;
import dev.glbbox.render.Palette;
import dev.glbbox.render.RenderParams;
import dev.glbbox.render.TileRenderer;
import dev.glbbox.sample.SampleGlb;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The GPU backend must reproduce the CPU renderer (up to float rounding at a few palette boundaries). */
class GpuRendererTest {
    static GpuRenderer gpu;
    static String skipReason;

    @BeforeAll
    static void open() {
        try {
            gpu = GpuRenderer.create();
            System.out.println("GPU: " + gpu.deviceName());
        } catch (Throwable t) {
            skipReason = String.valueOf(t);
        }
    }

    @AfterAll
    static void close() {
        if (gpu != null) gpu.close();
    }

    private static void compare(int density, int ss, double eyeX, double eyeY, double eyeZ, double t) throws Exception {
        Assumptions.assumeTrue(gpu != null, "no OpenCL GPU: " + skipReason);
        GlbModel model = GlbLoader.parse(SampleGlb.cubeAndMoon(), null, 512);
        RenderHarness.Scene scene = new RenderHarness.Scene(model, false, 2.4);
        scene.pose(t);
        Palette pal = new Palette(61);
        RenderParams rp = new RenderParams();
        rp.ss = ss;
        FaceGeometry[] geo = FaceGeometry.create(3, 3, 3, density);
        FaceView fv = new FaceView(geo[0]);
        assertTrue(fv.setup(eyeX, eyeY, eyeZ));
        fv.project(scene.soup);
        fv.bin(scene.soup, null);

        TileRenderer cpu = new TileRenderer(pal);
        byte[][] ref = new byte[fv.tiles][];
        for (int i = 0; i < fv.tiles; i++) ref[i] = cpu.render(fv, i, scene.soup, rp);

        byte[][] got;
        try (GpuRenderer.Frame frame = gpu.beginFrame(scene.soup, pal)) {
            got = gpu.renderTiles(frame, fv, null, rp);
        }
        assertEquals(ref.length, got.length);
        long total = 0, diff = 0;
        int nonEmpty = 0;
        for (int i = 0; i < ref.length; i++) {
            assertEquals(ref[i] == null, got[i] == null, "tile " + i + " transparent on one backend only");
            if (ref[i] == null) continue;
            nonEmpty++;
            for (int k = 0; k < ref[i].length; k++) {
                total++;
                if (ref[i][k] != got[i][k]) diff++;
            }
        }
        assertTrue(nonEmpty > 0, "scene must put something on the face");
        double frac = diff / (double) total;
        System.out.printf("density %d ss %d: %d tiles, %d/%d pixels differ (%.3f%%), gpu %.1f ms%n",
                density, ss, nonEmpty, diff, total, frac * 100, gpu.lastMs);
        assertTrue(frac < 0.01, "GPU output differs from CPU in " + diff + " of " + total + " pixels");
    }

    /** Heavy real model from the test server (skipped when it is not there): correctness and a rough speed comparison. */
    @Test
    void matchesCpuOnTheDancingModelAndIsFaster() throws Exception {
        Assumptions.assumeTrue(gpu != null, "no OpenCL GPU: " + skipReason);
        java.nio.file.Path p = java.nio.file.Path.of("..", "srv", "plugins", "GLBBox", "models", "miku_dance.glb");
        Assumptions.assumeTrue(java.nio.file.Files.exists(p), "model not found: " + p.toAbsolutePath());
        GlbModel model = GlbLoader.parse(java.nio.file.Files.readAllBytes(p), null, 1024);
        RenderHarness.Scene scene = new RenderHarness.Scene(model, true, 2.4);
        scene.pose(10.0);
        Palette pal = new Palette(61);
        for (int density : new int[]{1, 4}) {
            RenderParams rp = new RenderParams();
            rp.ss = 2;
            FaceGeometry[] geo = FaceGeometry.create(3, 3, 3, density);
            FaceView fv = new FaceView(geo[0]);
            assertTrue(fv.setup(1.5, 1.4, -3.0));
            fv.project(scene.soup);
            fv.bin(scene.soup, null);
            int busy = 0;
            for (int i = 0; i < fv.tiles; i++) if (fv.counts[i] > 0) busy++;

            TileRenderer cpu = new TileRenderer(pal);
            byte[][] ref = new byte[fv.tiles][];
            for (int i = 0; i < fv.tiles; i++) ref[i] = cpu.render(fv, i, scene.soup, rp); // warm up
            long c0 = System.nanoTime();
            for (int i = 0; i < fv.tiles; i++) ref[i] = cpu.render(fv, i, scene.soup, rp);
            double cpuMs = (System.nanoTime() - c0) / 1e6;

            byte[][] got = null;
            double gpuMs = 0;
            try (GpuRenderer.Frame frame = gpu.beginFrame(scene.soup, pal)) {
                gpu.renderTiles(frame, fv, null, rp); // warm up
                long g0 = System.nanoTime();
                got = gpu.renderTiles(frame, fv, null, rp);
                gpuMs = (System.nanoTime() - g0) / 1e6;
            }
            long total = 0, diff = 0;
            for (int i = 0; i < ref.length; i++) {
                assertEquals(ref[i] == null, got[i] == null, "tile " + i);
                if (ref[i] == null) continue;
                for (int k = 0; k < ref[i].length; k++) { total++; if (ref[i][k] != got[i][k]) diff++; }
            }
            System.out.printf("miku density %d: %d busy tiles of %d | CPU 1 thread %.1f ms | GPU %.1f ms | %.3f%% pixels differ%n",
                    density, busy, fv.tiles, cpuMs, gpuMs, 100.0 * diff / Math.max(1, total));
            assertTrue(diff / (double) Math.max(1, total) < 0.01);
        }
    }

    @Test
    void matchesCpuAtSupersampling2() throws Exception {
        compare(1, 2, 1.5, 1.5, -5.0, 1.3);
    }

    @Test
    void matchesCpuAtSupersampling1And3() throws Exception {
        compare(1, 1, 0.9, 2.0, -4.0, 0.4);
        compare(1, 3, 2.1, 1.0, -6.0, 2.2);
    }

    @Test
    void matchesCpuForOffAxisEyeNearTheBox() throws Exception {
        compare(1, 2, 0.4, 2.6, -1.8, 3.1);
    }
}
