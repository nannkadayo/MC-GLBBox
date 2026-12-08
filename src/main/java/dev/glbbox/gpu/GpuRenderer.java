package dev.glbbox.gpu;

import dev.glbbox.glb.GlbModel;
import dev.glbbox.glb.Texture;
import dev.glbbox.gpu.CL.Buf;
import dev.glbbox.render.FaceView;
import dev.glbbox.render.Palette;
import dev.glbbox.render.RenderParams;
import dev.glbbox.render.Soup;

import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * GPU backend for the map-tile renderer (OpenCL through the Java foreign-function API). The CPU still projects the
 * model and bins triangles per tile ({@link FaceView}); this class then rasterises and shades the requested tiles on
 * the GPU and hands back the same 128x128 palette-index arrays the CPU {@code TileRenderer} would produce.
 *
 * <p>All GPU work is serialised ({@code synchronized}); a render job uploads the triangle soup once per frame
 * ({@link #beginFrame}) and then asks for tiles face by face ({@link #renderTiles}).
 */
public final class GpuRenderer implements AutoCloseable {
    private static final int TS = FaceView.MAP;
    private static final long VIS_BUDGET = 192L << 20;

    private final CL cl = new CL();
    private MemorySegment program;
    private final MemorySegment[] kernels = new MemorySegment[3]; // raster, resolve, clear_vis
    private boolean closed;

    private final Map<GlbModel, ModelGpu> models = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<GlbModel, ModelGpu> e) {
            if (size() > 8) {
                e.getValue().release(cl);
                return true;
            }
            return false;
        }
    };
    private Buf srgb;
    private Palette cachedPalette;
    private Buf lutBuf, encBuf;
    // scratch buffers, grown on demand
    private Buf bSx, bSy, bIw, bP, bQ, bEntryTri, bEntryTile, bSlotXY, bSlotAmp, bVis, bOut;

    public volatile long frames, tiles;
    public volatile double lastMs;

    /** @throws RuntimeException (usually {@code CL.CLException}) when no usable OpenCL GPU is available */
    public static GpuRenderer create() {
        GpuRenderer g = new GpuRenderer();
        try {
            g.init();
            return g;
        } catch (RuntimeException | Error e) {
            g.close();
            throw e;
        }
    }

    private GpuRenderer() {}

    private void init() {
        cl.init();
        if (!cl.deviceExtensions.contains("cl_khr_int64_extended_atomics")) {
            throw new CL.CLException("the GPU '" + cl.deviceName + "' has no 64-bit atomics (cl_khr_int64_extended_atomics)");
        }
        String src;
        try (InputStream in = GpuRenderer.class.getResourceAsStream("/dev/glbbox/gpu/render.cl")) {
            if (in == null) throw new CL.CLException("render.cl is missing from the plugin jar");
            src = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new CL.CLException("cannot read render.cl: " + e);
        }
        program = cl.buildKernels(src, "-cl-std=CL1.2", kernels, "raster", "resolve", "clear_vis");
        float[] lin = new float[256];
        System.arraycopy(Texture.SRGB_TO_LINEAR, 0, lin, 0, 256);
        srgb = cl.buffer(256 * 4L, true);
        cl.writeFloats(srgb, lin, 256);
        bP = cl.buffer(16 * 4L, true);
        bQ = cl.buffer(8 * 4L, true);
    }

    public String deviceName() { return cl.deviceName; }
    public long deviceMemory() { return cl.deviceMem; }

    // ------------------------------------------------------------------ per-model / per-palette data

    private static final class ModelGpu {
        Buf matf, mati, texi, lvli, texdata;

        void release(CL cl) {
            cl.release(matf); cl.release(mati); cl.release(texi); cl.release(lvli); cl.release(texdata);
        }
    }

    private ModelGpu modelFor(GlbModel m) {
        ModelGpu g = models.get(m);
        if (g != null) return g;
        // distinct textures / images (a Texture is an Image plus sampler state)
        IdentityHashMap<Texture, Integer> texIdx = new IdentityHashMap<>();
        List<Texture> texs = new ArrayList<>();
        for (GlbModel.Material mat : m.materials) {
            for (Texture t : new Texture[]{mat.baseTex, mat.mrTex, mat.emissiveTex}) {
                if (t != null && !texIdx.containsKey(t)) { texIdx.put(t, texs.size()); texs.add(t); }
            }
        }
        IdentityHashMap<Texture.Image, Integer> imgFirstLevel = new IdentityHashMap<>();
        List<Texture.Image> imgs = new ArrayList<>();
        int levels = 0;
        long bytes = 0;
        for (Texture t : texs) {
            Texture.Image im = t.image();
            if (!imgFirstLevel.containsKey(im)) {
                imgFirstLevel.put(im, levels);
                imgs.add(im);
                levels += im.w.length;
                for (byte[] d : im.data) bytes += d.length;
            }
        }
        if (bytes > Integer.MAX_VALUE - 16) throw new CL.CLException("model textures are too large for the GPU path");
        int[] lvli = new int[Math.max(1, levels) * 4];
        byte[] tex = new byte[(int) Math.max(4, bytes)];
        int li = 0, off = 0;
        for (Texture.Image im : imgs) {
            for (int l = 0; l < im.w.length; l++) {
                lvli[li * 4] = off;
                lvli[li * 4 + 1] = im.w[l];
                lvli[li * 4 + 2] = im.h[l];
                System.arraycopy(im.data[l], 0, tex, off, im.data[l].length);
                off += im.data[l].length;
                li++;
            }
        }
        int[] texi = new int[Math.max(1, texs.size()) * 8];
        for (int i = 0; i < texs.size(); i++) {
            Texture t = texs.get(i);
            texi[i * 8] = imgFirstLevel.get(t.image());
            texi[i * 8 + 1] = t.image().w.length;
            texi[i * 8 + 2] = t.wrapS();
            texi[i * 8 + 3] = t.wrapT();
            texi[i * 8 + 4] = t.nearest() ? 1 : 0;
            texi[i * 8 + 5] = t.width();
            texi[i * 8 + 6] = t.height();
        }
        int nm = Math.max(1, m.materials.length);
        float[] matf = new float[nm * 16];
        int[] mati = new int[nm * 8];
        for (int i = 0; i < m.materials.length; i++) {
            GlbModel.Material mat = m.materials[i];
            System.arraycopy(mat.baseColor, 0, matf, i * 16, 4);
            matf[i * 16 + 4] = mat.metallic;
            matf[i * 16 + 5] = mat.roughness;
            System.arraycopy(mat.emissive, 0, matf, i * 16 + 6, 3);
            matf[i * 16 + 9] = mat.alphaCutoff;
            if (mat.baseUvXf != null) System.arraycopy(mat.baseUvXf, 0, matf, i * 16 + 10, 6);
            mati[i * 8] = mat.baseTex == null ? -1 : texIdx.get(mat.baseTex);
            mati[i * 8 + 1] = mat.mrTex == null ? -1 : texIdx.get(mat.mrTex);
            mati[i * 8 + 2] = mat.emissiveTex == null ? -1 : texIdx.get(mat.emissiveTex);
            mati[i * 8 + 3] = mat.needsAlphaTest() ? 1 : 0;
            mati[i * 8 + 4] = mat.unlit ? 1 : 0;
            mati[i * 8 + 5] = mat.baseUvXf != null ? 1 : 0;
        }
        g = new ModelGpu();
        g.matf = cl.buffer(matf.length * 4L, true);
        g.mati = cl.buffer(mati.length * 4L, true);
        g.texi = cl.buffer(texi.length * 4L, true);
        g.lvli = cl.buffer(lvli.length * 4L, true);
        g.texdata = cl.buffer(tex.length, true);
        cl.writeFloats(g.matf, matf, matf.length);
        cl.writeInts(g.mati, mati, mati.length);
        cl.writeInts(g.texi, texi, texi.length);
        cl.writeInts(g.lvli, lvli, lvli.length);
        cl.writeBytes(g.texdata, tex, tex.length);
        models.put(m, g);
        return g;
    }

    private void usePalette(Palette p) {
        if (p == cachedPalette) return;
        cl.release(lutBuf);
        cl.release(encBuf);
        lutBuf = cl.buffer(p.lut.length, true);
        cl.writeBytes(lutBuf, p.lut, p.lut.length);
        encBuf = cl.buffer(Palette.ENCODE.length * 4L, true);
        cl.writeFloats(encBuf, Palette.ENCODE, Palette.ENCODE.length);
        cachedPalette = p;
    }

    private Buf grow(Buf cur, long bytes, boolean readOnly) {
        if (cur != null && cur.size >= bytes) return cur;
        cl.release(cur);
        return cl.buffer(Math.max(bytes, cur == null ? 0 : cur.size * 3 / 2), readOnly);
    }

    // ------------------------------------------------------------------ frames

    /** The triangle soup of one render job, uploaded once. Close it when the job is done. */
    public final class Frame implements AutoCloseable {
        final Soup soup;
        final ModelGpu model;
        final Buf pos, nrm, uv, col, tri, mat;
        final boolean hasCol;

        private Frame(Soup soup, ModelGpu model) {
            this.soup = soup;
            this.model = model;
            int vc = soup.vcount, tc = soup.tcount;
            pos = cl.buffer(vc * 12L, true);
            nrm = cl.buffer(vc * 12L, true);
            uv = cl.buffer(vc * 8L, true);
            hasCol = soup.col != null;
            col = cl.buffer(hasCol ? vc * 16L : 16, true);
            tri = cl.buffer(tc * 12L, true);
            mat = cl.buffer(tc * 4L, true);
            cl.writeFloats(pos, soup.pos, vc * 3);
            cl.writeFloats(nrm, soup.nrm, vc * 3);
            cl.writeFloats(uv, soup.uv, vc * 2);
            if (hasCol) cl.writeFloats(col, soup.col, vc * 4);
            cl.writeInts(tri, soup.tri, tc * 3);
            cl.writeInts(mat, soup.mat, tc);
        }

        @Override
        public void close() {
            synchronized (GpuRenderer.this) {
                if (closed) return;
                cl.release(pos); cl.release(nrm); cl.release(uv); cl.release(col); cl.release(tri); cl.release(mat);
            }
        }
    }

    public synchronized Frame beginFrame(Soup soup, Palette palette) {
        if (closed) throw new CL.CLException("GPU renderer is closed");
        usePalette(palette);
        return new Frame(soup, modelFor(soup.model));
    }

    // ------------------------------------------------------------------ rendering

    /**
     * Renders the wanted tiles of one face view (already projected and binned on the CPU).
     *
     * @param wanted per-tile flags, or null for every tile
     * @return per tile: 16384 palette indices, or null when transparent / not wanted
     */
    public synchronized byte[][] renderTiles(Frame f, FaceView fv, boolean[] wanted, RenderParams rp) {
        if (closed) throw new CL.CLException("GPU renderer is closed");
        long t0 = System.nanoTime();
        final int ss = Math.max(1, Math.min(4, rp.ss));
        final int W = TS * ss;
        final byte bg = rp.background >= 0 ? (byte) rp.background : 0;
        byte[][] result = new byte[fv.tiles][];
        int[] todo = new int[fv.tiles];
        int nTodo = 0;
        for (int tile = 0; tile < fv.tiles; tile++) {
            if (wanted != null && !wanted[tile]) continue;
            if (fv.counts[tile] == 0) {
                if (bg != 0) {
                    byte[] o = new byte[TS * TS];
                    java.util.Arrays.fill(o, bg);
                    result[tile] = o;
                }
                continue;
            }
            todo[nTodo++] = tile;
        }
        if (nTodo == 0) return result;

        // per-face vertex data and per-render parameters
        final int vc = f.soup.vcount;
        bSx = grow(bSx, vc * 4L, true);
        bSy = grow(bSy, vc * 4L, true);
        bIw = grow(bIw, vc * 4L, true);
        cl.writeFloats(bSx, fv.sx, vc);
        cl.writeFloats(bSy, fv.sy, vc);
        cl.writeFloats(bIw, fv.iw, vc);
        float[] p = new float[16];
        p[0] = rp.ambientSky; p[1] = rp.ambientGround; p[2] = rp.key; p[3] = rp.headlight; p[4] = rp.specular;
        p[5] = rp.exposure; p[6] = rp.lx; p[7] = rp.ly; p[8] = rp.lz; p[9] = rp.mipBias; p[10] = rp.edgeThreshold;
        p[11] = (float) fv.ex; p[12] = (float) fv.ey; p[13] = (float) fv.ez;
        cl.writeFloats(bP, p, 16);
        int[] q = new int[8];
        q[0] = ss;
        q[1] = f.hasCol ? 1 : 0;
        q[2] = rp.specularEnabled ? 1 : 0;
        q[3] = bg & 0xFF;
        cl.writeInts(bQ, q, 8);

        long visBytesPerSlot = (long) W * W * 8L;
        long budget = Math.min(VIS_BUDGET, Math.max(visBytesPerSlot, cl.deviceMaxAlloc / 2));
        int maxSlots = (int) Math.max(1, Math.min(nTodo, budget / visBytesPerSlot));

        for (int start = 0; start < nTodo; start += maxSlots) {
            int slots = Math.min(maxSlots, nTodo - start);
            int entries = 0;
            for (int s = 0; s < slots; s++) entries += fv.counts[todo[start + s]];
            int[] entryTri = new int[entries], entryTile = new int[entries];
            int[] slotXY = new int[slots * 2];
            float[] slotAmp = new float[slots];
            int e = 0;
            for (int s = 0; s < slots; s++) {
                int tile = todo[start + s];
                int cnt = fv.counts[tile];
                System.arraycopy(fv.lists[tile], 0, entryTri, e, cnt);
                java.util.Arrays.fill(entryTile, e, e + cnt, s);
                e += cnt;
                slotXY[s * 2] = tile % fv.cols;
                slotXY[s * 2 + 1] = tile / fv.cols;
                slotAmp[s] = ditherAmp(rp, fv.tileDistance(tile));
            }
            bEntryTri = grow(bEntryTri, entries * 4L, true);
            bEntryTile = grow(bEntryTile, entries * 4L, true);
            bSlotXY = grow(bSlotXY, slots * 8L, true);
            bSlotAmp = grow(bSlotAmp, slots * 4L, true);
            bVis = grow(bVis, slots * visBytesPerSlot, false);
            bOut = grow(bOut, (long) slots * TS * TS, false);
            cl.writeInts(bEntryTri, entryTri, entries);
            cl.writeInts(bEntryTile, entryTile, entries);
            cl.writeInts(bSlotXY, slotXY, slots * 2);
            cl.writeFloats(bSlotAmp, slotAmp, slots);

            long visCount = (long) slots * W * W;
            MemorySegment kClear = kernels[2];
            cl.argBuf(kClear, 0, bVis);
            clearVis(kClear, visCount);

            MemorySegment kr = kernels[0];
            cl.argBuf(kr, 0, bEntryTri);
            cl.argBuf(kr, 1, bEntryTile);
            cl.argBuf(kr, 2, bSlotXY);
            cl.argInt(kr, 3, entries);
            cl.argInt(kr, 4, W);
            cl.argBuf(kr, 5, bVis);
            sceneArgs(kr, 6, f);
            cl.run(kr, entries);

            MemorySegment kv = kernels[1];
            cl.argBuf(kv, 0, bVis);
            cl.argBuf(kv, 1, bSlotXY);
            cl.argBuf(kv, 2, bSlotAmp);
            cl.argBuf(kv, 3, lutBuf);
            cl.argBuf(kv, 4, encBuf);
            cl.argBuf(kv, 5, bOut);
            cl.argInt(kv, 6, W);
            cl.argInt(kv, 7, slots);
            sceneArgs(kv, 8, f);
            cl.run(kv, (long) slots * TS * TS);

            byte[] out = new byte[slots * TS * TS];
            cl.readBytes(bOut, out, out.length); // blocking: waits for the whole in-order queue
            for (int s = 0; s < slots; s++) {
                int o = s * TS * TS;
                boolean any = bg != 0;
                if (!any) {
                    for (int i = 0; i < TS * TS; i++) {
                        if (out[o + i] != 0) { any = true; break; }
                    }
                }
                if (any) {
                    byte[] tileBytes = new byte[TS * TS];
                    System.arraycopy(out, o, tileBytes, 0, TS * TS);
                    result[todo[start + s]] = tileBytes;
                }
            }
        }
        tiles += nTodo;
        frames++;
        lastMs = (System.nanoTime() - t0) / 1e6;
        return result;
    }

    private void clearVis(MemorySegment k, long count) {
        cl.argLong(k, 1, count);
        cl.run(k, count);
    }

    private void sceneArgs(MemorySegment k, int i, Frame f) {
        Buf[] b = {f.pos, f.nrm, f.uv, f.col, f.tri, f.mat, bSx, bSy, bIw, f.model.matf, f.model.mati, f.model.texi,
                f.model.lvli, f.model.texdata, srgb, bP, bQ};
        for (int n = 0; n < b.length; n++) cl.argBuf(k, i + n, b[n]);
    }

    private static float ditherAmp(RenderParams rp, double dist) {
        float k = (float) ((dist - rp.ditherNearDist) / Math.max(1e-3, rp.ditherFarDist - rp.ditherNearDist));
        k = k < 0f ? 0f : k > 1f ? 1f : k;
        float strength = (rp.ditherNear + (rp.ditherFar - rp.ditherNear) * k) * rp.ditherScale;
        return strength * 30f;
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        for (ModelGpu m : models.values()) m.release(cl);
        models.clear();
        for (Buf b : new Buf[]{srgb, lutBuf, encBuf, bSx, bSy, bIw, bP, bQ, bEntryTri, bEntryTile, bSlotXY, bSlotAmp, bVis, bOut}) cl.release(b);
        cl.close(kernels, program);
    }
}
