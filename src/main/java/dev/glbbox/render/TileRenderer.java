package dev.glbbox.render;

import dev.glbbox.glb.GlbModel;

import java.util.Arrays;

/**
 * Software rasteriser for one 128x128 map tile: supersampled visibility buffer (depth + triangle id), then
 * deferred shading with trilinear texture filtering, then box-filtered resolve, distance-adaptive ordered
 * dithering and perceptual palette matching. One instance per worker thread (not thread-safe).
 */
public final class TileRenderer {
    private static final float EPS = -1e-5f;
    private static final int TS = FaceView.MAP;

    private final Palette pal;
    private float[] zbuf = new float[0];
    private int[] tid = new int[0];
    private final float[] t4 = new float[4];
    private final float[] m4 = new float[4];

    // current render context
    private Soup s;
    private FaceView fv;
    private RenderParams rp;
    private float ox, oy;
    private int ss;
    private float eyeX, eyeY, eyeZ;
    private GlbModel.Material[] mats;

    // current triangle setup
    private int curT = -1;
    private int i0, i1, i2;
    private float X0, Y0, X1, Y1, X2, Y2, inv;
    private float w0, w1, w2;
    private float u0, v0, u1, v1, u2, v2;
    private float Dx, Dy, Nux, Nuy, Nvx, Nvy;
    private boolean frontFacing;
    private GlbModel.Material M;
    private float outR, outG, outB;

    public TileRenderer(Palette pal) {
        this.pal = pal;
    }

    /**
     * @return 16384 palette indices (row-major), or null when the tile is entirely transparent.
     */
    public byte[] render(FaceView fv, int tile, Soup s, RenderParams rp) {
        this.fv = fv;
        this.s = s;
        this.rp = rp;
        this.mats = s.model.materials;
        this.ss = Math.max(1, Math.min(4, rp.ss));
        this.eyeX = (float) fv.ex;
        this.eyeY = (float) fv.ey;
        this.eyeZ = (float) fv.ez;
        int tx = tile % fv.cols, ty = tile / fv.cols;
        this.ox = tx * TS;
        this.oy = ty * TS;
        int cnt = fv.counts[tile];
        byte bg = rp.background >= 0 ? (byte) rp.background : 0;
        if (cnt == 0) {
            if (bg == 0) return null;
            byte[] out = new byte[TS * TS];
            Arrays.fill(out, bg);
            return out;
        }
        int[] list = fv.lists[tile];
        final int W = TS * ss;
        final int n = W * W;
        if (zbuf.length < n) {
            zbuf = new float[n];
            tid = new int[n];
        }
        Arrays.fill(zbuf, 0, n, 0f);
        Arrays.fill(tid, 0, n, -1);
        curT = -1;

        rasterise(list, cnt, W);
        return resolve(tx, ty, W, bg, fv.tileDistance(tile));
    }

    // ------------------------------------------------------------------ rasterisation

    private void rasterise(int[] list, int cnt, int W) {
        final float[] sx = fv.sx, sy = fv.sy, iw = fv.iw;
        final int[] tri = s.tri;
        final float ssf = ss;
        for (int li = 0; li < cnt; li++) {
            int t = list[li];
            int a = tri[t * 3], b = tri[t * 3 + 1], c = tri[t * 3 + 2];
            float x0 = (sx[a] - ox) * ssf, y0 = (sy[a] - oy) * ssf;
            float x1 = (sx[b] - ox) * ssf, y1 = (sy[b] - oy) * ssf;
            float x2 = (sx[c] - ox) * ssf, y2 = (sy[c] - oy) * ssf;
            float area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0);
            if (area == 0f) continue;
            float minx = Math.min(x0, Math.min(x1, x2)), maxx = Math.max(x0, Math.max(x1, x2));
            float miny = Math.min(y0, Math.min(y1, y2)), maxy = Math.max(y0, Math.max(y1, y2));
            int ix0 = Math.max(0, (int) Math.ceil(minx - 0.5f)), ix1 = Math.min(W - 1, (int) Math.floor(maxx - 0.5f));
            int iy0 = Math.max(0, (int) Math.ceil(miny - 0.5f)), iy1 = Math.min(W - 1, (int) Math.floor(maxy - 0.5f));
            if (ix0 > ix1 || iy0 > iy1) continue;
            float inv = 1f / area;
            float b0x = (y1 - y2) * inv, b1x = (y2 - y0) * inv, b2x = (y0 - y1) * inv;
            float w0 = iw[a], w1 = iw[b], w2 = iw[c];
            boolean alpha = mats[s.mat[t]].needsAlphaTest();
            for (int j = iy0; j <= iy1; j++) {
                float py = j + 0.5f, px = ix0 + 0.5f;
                float l0 = ((x1 - px) * (y2 - py) - (x2 - px) * (y1 - py)) * inv;
                float l1 = ((x2 - px) * (y0 - py) - (x0 - px) * (y2 - py)) * inv;
                float l2 = ((x0 - px) * (y1 - py) - (x1 - px) * (y0 - py)) * inv;
                int idx = j * W + ix0;
                for (int i = ix0; i <= ix1; i++, idx++, l0 += b0x, l1 += b1x, l2 += b2x) {
                    if (l0 < EPS || l1 < EPS || l2 < EPS) continue;
                    float z = l0 * w0 + l1 * w1 + l2 * w2;
                    if (z <= zbuf[idx]) continue;
                    if (alpha && !alphaPass(t, i + 0.5f, py)) continue;
                    zbuf[idx] = z;
                    tid[idx] = t;
                }
            }
        }
    }

    private boolean alphaPass(int t, float px, float py) {
        if (t != curT) setup(t);
        float l0 = ((X1 - px) * (Y2 - py) - (X2 - px) * (Y1 - py)) * inv;
        float l1 = ((X2 - px) * (Y0 - py) - (X0 - px) * (Y2 - py)) * inv;
        float l2 = 1f - l0 - l1;
        float q0 = l0 * w0, q1 = l1 * w1, q2 = l2 * w2;
        float d = q0 + q1 + q2;
        float rd = d > 1e-20f ? 1f / d : 0f;
        q0 *= rd; q1 *= rd; q2 *= rd;
        float a = M.baseColor[3];
        if (M.baseTex != null) {
            float u = q0 * u0 + q1 * u1 + q2 * u2, v = q0 * v0 + q1 * v1 + q2 * v2;
            if (M.baseUvXf != null) {
                float[] x = M.baseUvXf;
                float nu = x[0] * u + x[1] * v + x[2], nv = x[3] * u + x[4] * v + x[5];
                u = nu; v = nv;
            }
            M.baseTex.sample(u, v, 0f, t4);
            a *= t4[3];
        }
        if (s.col != null) a *= q0 * s.col[i0 * 4 + 3] + q1 * s.col[i1 * 4 + 3] + q2 * s.col[i2 * 4 + 3];
        return a >= M.alphaCutoff;
    }

    // ------------------------------------------------------------------ shading

    private void setup(int t) {
        curT = t;
        i0 = s.tri[t * 3];
        i1 = s.tri[t * 3 + 1];
        i2 = s.tri[t * 3 + 2];
        final float ssf = ss;
        X0 = (fv.sx[i0] - ox) * ssf; Y0 = (fv.sy[i0] - oy) * ssf;
        X1 = (fv.sx[i1] - ox) * ssf; Y1 = (fv.sy[i1] - oy) * ssf;
        X2 = (fv.sx[i2] - ox) * ssf; Y2 = (fv.sy[i2] - oy) * ssf;
        float area = (X1 - X0) * (Y2 - Y0) - (X2 - X0) * (Y1 - Y0);
        inv = area != 0f ? 1f / area : 0f;
        frontFacing = area < 0f;
        w0 = fv.iw[i0]; w1 = fv.iw[i1]; w2 = fv.iw[i2];
        M = mats[s.mat[t]];
        u0 = s.uv[i0 * 2]; v0 = s.uv[i0 * 2 + 1];
        u1 = s.uv[i1 * 2]; v1 = s.uv[i1 * 2 + 1];
        u2 = s.uv[i2 * 2]; v2 = s.uv[i2 * 2 + 1];
        float b0x = (Y1 - Y2) * inv, b0y = (X2 - X1) * inv;
        float b1x = (Y2 - Y0) * inv, b1y = (X0 - X2) * inv;
        float b2x = (Y0 - Y1) * inv, b2y = (X1 - X0) * inv;
        Dx = b0x * w0 + b1x * w1 + b2x * w2;
        Dy = b0y * w0 + b1y * w1 + b2y * w2;
        Nux = b0x * w0 * u0 + b1x * w1 * u1 + b2x * w2 * u2;
        Nuy = b0y * w0 * u0 + b1y * w1 * u1 + b2y * w2 * u2;
        Nvx = b0x * w0 * v0 + b1x * w1 * v1 + b2x * w2 * v2;
        Nvy = b0y * w0 * v0 + b1y * w1 * v1 + b2y * w2 * v2;
    }

    private static float log2fast(float x) {
        return Float.floatToRawIntBits(x) * 1.1920929E-7f - 126.94269504f;
    }

    /** Shades sample (px,py) of triangle t; result in outR/outG/outB (linear, clamped to 0..1). */
    private void shade(int t, float px, float py) {
        if (t != curT) setup(t);
        float l0 = ((X1 - px) * (Y2 - py) - (X2 - px) * (Y1 - py)) * inv;
        float l1 = ((X2 - px) * (Y0 - py) - (X0 - px) * (Y2 - py)) * inv;
        float l2 = 1f - l0 - l1;
        float q0 = l0 * w0, q1 = l1 * w1, q2 = l2 * w2;
        float d = q0 + q1 + q2;
        float rd = d > 1e-20f ? 1f / d : 0f;
        q0 *= rd; q1 *= rd; q2 *= rd;

        float u = q0 * u0 + q1 * u1 + q2 * u2;
        float v = q0 * v0 + q1 * v1 + q2 * v2;

        float br = M.baseColor[0], bg = M.baseColor[1], bb = M.baseColor[2];
        float metallic = M.metallic, rough = M.roughness;
        float lod = 0f;
        if (M.baseTex != null || M.mrTex != null || M.emissiveTex != null) {
            float dudx = (Nux - u * Dx) * rd, dudy = (Nuy - u * Dy) * rd;
            float dvdx = (Nvx - v * Dx) * rd, dvdy = (Nvy - v * Dy) * rd;
            float tw = M.baseTex != null ? M.baseTex.width() : M.mrTex != null ? M.mrTex.width() : M.emissiveTex.width();
            float th = M.baseTex != null ? M.baseTex.height() : M.mrTex != null ? M.mrTex.height() : M.emissiveTex.height();
            float gx = dudx * tw, hx = dvdx * th, gy = dudy * tw, hy = dvdy * th;
            float rho2 = Math.max(gx * gx + hx * hx, gy * gy + hy * hy);
            if (M.baseUvXf != null) {
                float[] x = M.baseUvXf;
                rho2 *= Math.abs(x[0] * x[4] - x[1] * x[3]);
            }
            lod = rho2 > 1e-12f ? 0.5f * log2fast(rho2) + rp.mipBias : 0f;
            if (lod < 0f) lod = 0f;
        }
        float tu = u, tv = v;
        if (M.baseUvXf != null) {
            float[] x = M.baseUvXf;
            tu = x[0] * u + x[1] * v + x[2];
            tv = x[3] * u + x[4] * v + x[5];
        }
        if (M.baseTex != null) {
            M.baseTex.sample(tu, tv, lod, t4);
            br *= t4[0]; bg *= t4[1]; bb *= t4[2];
        }
        if (s.col != null) {
            br *= q0 * s.col[i0 * 4] + q1 * s.col[i1 * 4] + q2 * s.col[i2 * 4];
            bg *= q0 * s.col[i0 * 4 + 1] + q1 * s.col[i1 * 4 + 1] + q2 * s.col[i2 * 4 + 1];
            bb *= q0 * s.col[i0 * 4 + 2] + q1 * s.col[i1 * 4 + 2] + q2 * s.col[i2 * 4 + 2];
        }
        if (M.mrTex != null) {
            M.mrTex.sample(tu, tv, lod, m4);
            rough *= m4[1];
            metallic *= m4[2];
        }
        float er = M.emissive[0], eg = M.emissive[1], eb = M.emissive[2];
        if ((er != 0f || eg != 0f || eb != 0f) && M.emissiveTex != null) {
            M.emissiveTex.sample(tu, tv, lod, m4);
            er *= m4[0]; eg *= m4[1]; eb *= m4[2];
        }

        if (M.unlit) {
            outR = clamp01(br + er);
            outG = clamp01(bg + eg);
            outB = clamp01(bb + eb);
            return;
        }

        float nx = q0 * s.nrm[i0 * 3] + q1 * s.nrm[i1 * 3] + q2 * s.nrm[i2 * 3];
        float ny = q0 * s.nrm[i0 * 3 + 1] + q1 * s.nrm[i1 * 3 + 1] + q2 * s.nrm[i2 * 3 + 1];
        float nz = q0 * s.nrm[i0 * 3 + 2] + q1 * s.nrm[i1 * 3 + 2] + q2 * s.nrm[i2 * 3 + 2];
        float nl = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (nl > 1e-12f) { nl = 1f / nl; nx *= nl; ny *= nl; nz *= nl; } else { nx = 0; ny = 1; nz = 0; }
        if (!frontFacing) { nx = -nx; ny = -ny; nz = -nz; }

        float wx = q0 * s.pos[i0 * 3] + q1 * s.pos[i1 * 3] + q2 * s.pos[i2 * 3];
        float wy = q0 * s.pos[i0 * 3 + 1] + q1 * s.pos[i1 * 3 + 1] + q2 * s.pos[i2 * 3 + 1];
        float wz = q0 * s.pos[i0 * 3 + 2] + q1 * s.pos[i1 * 3 + 2] + q2 * s.pos[i2 * 3 + 2];
        float vx = eyeX - wx, vy = eyeY - wy, vz = eyeZ - wz;
        float vl = (float) Math.sqrt(vx * vx + vy * vy + vz * vz);
        if (vl > 1e-12f) { vl = 1f / vl; vx *= vl; vy *= vl; vz *= vl; }

        float hemi = rp.ambientGround + (rp.ambientSky - rp.ambientGround) * (ny * 0.5f + 0.5f);
        float diff = Math.max(0f, nx * rp.lx + ny * rp.ly + nz * rp.lz);
        float head = Math.max(0f, nx * vx + ny * vy + nz * vz);
        float light = (hemi + rp.key * diff + rp.headlight * head) * rp.exposure;
        float dk = 1f - 0.5f * metallic;
        float r = br * dk * light, g = bg * dk * light, b = bb * dk * light;

        if (rp.specularEnabled && rp.specular > 0f && diff > 0f) {
            float hx = rp.lx + vx, hy = rp.ly + vy, hz = rp.lz + vz;
            float hl = (float) Math.sqrt(hx * hx + hy * hy + hz * hz);
            if (hl > 1e-6f) {
                float nh = Math.max(0f, (nx * hx + ny * hy + nz * hz) / hl);
                float rr = Math.max(0.05f, Math.min(1f, rough));
                float pw = 2f / (rr * rr) - 2f;
                int k = pw <= 4f ? 2 : pw >= 256f ? 8 : (int) (log2fast(pw) + 0.5f);
                float sp = nh;
                for (int q = 0; q < k; q++) sp *= sp;
                float amt = sp * rp.specular * diff * (1f - 0.7f * rr);
                float sr = 0.04f + (br - 0.04f) * metallic, sg = 0.04f + (bg - 0.04f) * metallic, sb = 0.04f + (bb - 0.04f) * metallic;
                r += amt * (sr * 6f);
                g += amt * (sg * 6f);
                b += amt * (sb * 6f);
            }
        }
        outR = clamp01(r + er);
        outG = clamp01(g + eg);
        outB = clamp01(b + eb);
    }

    private static float clamp01(float x) {
        return x < 0f ? 0f : x > 1f ? 1f : x;
    }

    // ------------------------------------------------------------------ resolve

    private static float ign(int x, int y) {
        float f = 0.06711056f * x + 0.00583715f * y;
        f -= (float) Math.floor(f);
        float g = 52.9829189f * f;
        return g - (float) Math.floor(g);
    }

    private byte[] resolve(int tx, int ty, int W, byte bg, double dist) {
        final int SS = ss;
        final int total = SS * SS;
        final int need = Math.max(1, (int) Math.ceil(rp.edgeThreshold * total - 1e-4f));
        // dither amplitude from eye distance
        float k = (float) ((dist - rp.ditherNearDist) / Math.max(1e-3, rp.ditherFarDist - rp.ditherNearDist));
        k = k < 0f ? 0f : k > 1f ? 1f : k;
        float strength = (rp.ditherNear + (rp.ditherFar - rp.ditherNear) * k) * rp.ditherScale;
        final float amp = strength * 30f;

        byte[] out = new byte[TS * TS];
        boolean any = false;
        final float inv = 1f / 4096f;
        final float[] enc = Palette.ENCODE;
        for (int y = 0; y < TS; y++) {
            for (int x = 0; x < TS; x++) {
                float sr = 0, sg = 0, sb = 0;
                int c = 0;
                for (int j = 0; j < SS; j++) {
                    int row = (y * SS + j) * W + x * SS;
                    for (int i = 0; i < SS; i++) {
                        int t = tid[row + i];
                        if (t < 0) continue;
                        shade(t, x * SS + i + 0.5f, y * SS + j + 0.5f);
                        sr += outR; sg += outG; sb += outB;
                        c++;
                    }
                }
                byte idx;
                if (c >= need) {
                    float f = 1f / c;
                    float r = enc[(int) (sr * f * 4095f + 0.5f)];
                    float g = enc[(int) (sg * f * 4095f + 0.5f)];
                    float b = enc[(int) (sb * f * 4095f + 0.5f)];
                    if (amp > 0.01f) {
                        float nz = (ign(tx * TS + x, ty * TS + y) - 0.5f) * amp;
                        r += nz; g += nz; b += nz;
                    }
                    int ri = r < 0f ? 0 : r > 255f ? 255 : (int) (r + 0.5f);
                    int gi = g < 0f ? 0 : g > 255f ? 255 : (int) (g + 0.5f);
                    int bi = b < 0f ? 0 : b > 255f ? 255 : (int) (b + 0.5f);
                    idx = pal.lut[((ri >> 2) << 12) | ((gi >> 2) << 6) | (bi >> 2)];
                    any = true;
                } else {
                    idx = bg;
                    if (bg != 0) any = true;
                }
                out[y * TS + x] = idx;
            }
        }
        return any ? out : null;
    }
}
