package dev.glbbox.glb;

/**
 * Mip-mapped RGBA8 (sRGB-encoded) texture with trilinear sampling that returns linear-light colour.
 * Immutable and thread-safe.
 */
public final class Texture {
    public static final float[] SRGB_TO_LINEAR = new float[256];

    static {
        for (int i = 0; i < 256; i++) {
            double c = i / 255.0;
            SRGB_TO_LINEAR[i] = (float) (c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4));
        }
    }

    /** Shared decoded image + mip chain (RGBA, 4 bytes per texel). */
    public static final class Image {
        public final byte[][] data;
        public final int[] w;
        public final int[] h;

        Image(byte[][] data, int[] w, int[] h) {
            this.data = data;
            this.w = w;
            this.h = h;
        }

        /** Build a mip chain from ARGB pixels, discarding top levels larger than maxSize. */
        public static Image fromArgb(int[] argb, int w, int h, int maxSize) {
            byte[] base = new byte[w * h * 4];
            for (int i = 0; i < w * h; i++) {
                int p = argb[i];
                base[i * 4] = (byte) (p >> 16);
                base[i * 4 + 1] = (byte) (p >> 8);
                base[i * 4 + 2] = (byte) p;
                base[i * 4 + 3] = (byte) (p >>> 24);
            }
            java.util.ArrayList<byte[]> levels = new java.util.ArrayList<>();
            java.util.ArrayList<int[]> dims = new java.util.ArrayList<>();
            levels.add(base);
            dims.add(new int[]{w, h});
            byte[] cur = base;
            int cw = w, ch = h;
            while (cw > 1 || ch > 1) {
                int nw = Math.max(1, cw / 2), nh = Math.max(1, ch / 2);
                cur = halve(cur, cw, ch, nw, nh);
                cw = nw;
                ch = nh;
                levels.add(cur);
                dims.add(new int[]{cw, ch});
            }
            int skip = 0;
            while (skip < levels.size() - 1 && (dims.get(skip)[0] > maxSize || dims.get(skip)[1] > maxSize)) skip++;
            int n = levels.size() - skip;
            byte[][] d = new byte[n][];
            int[] ww = new int[n], hh = new int[n];
            for (int i = 0; i < n; i++) {
                d[i] = levels.get(skip + i);
                ww[i] = dims.get(skip + i)[0];
                hh[i] = dims.get(skip + i)[1];
            }
            return new Image(d, ww, hh);
        }

        private static byte[] halve(byte[] src, int sw, int sh, int dw, int dh) {
            byte[] dst = new byte[dw * dh * 4];
            for (int y = 0; y < dh; y++) {
                int y0 = Math.min(sh - 1, y * 2), y1 = Math.min(sh - 1, y * 2 + 1);
                for (int x = 0; x < dw; x++) {
                    int x0 = Math.min(sw - 1, x * 2), x1 = Math.min(sw - 1, x * 2 + 1);
                    int[] idx = {(y0 * sw + x0) * 4, (y0 * sw + x1) * 4, (y1 * sw + x0) * 4, (y1 * sw + x1) * 4};
                    float r = 0, g = 0, b = 0, a = 0;
                    for (int k : idx) {
                        r += SRGB_TO_LINEAR[src[k] & 0xFF];
                        g += SRGB_TO_LINEAR[src[k + 1] & 0xFF];
                        b += SRGB_TO_LINEAR[src[k + 2] & 0xFF];
                        a += (src[k + 3] & 0xFF);
                    }
                    int o = (y * dw + x) * 4;
                    dst[o] = encode(r * 0.25f);
                    dst[o + 1] = encode(g * 0.25f);
                    dst[o + 2] = encode(b * 0.25f);
                    dst[o + 3] = (byte) Math.round(a * 0.25f);
                }
            }
            return dst;
        }

        private static byte encode(float lin) {
            double c = lin <= 0.0031308 ? lin * 12.92 : 1.055 * Math.pow(lin, 1 / 2.4) - 0.055;
            return (byte) Math.max(0, Math.min(255, (int) Math.round(c * 255.0)));
        }
    }

    public static final int REPEAT = 10497, CLAMP = 33071, MIRROR = 33648;

    private final Image img;
    private final int wrapS, wrapT;
    private final boolean nearest;

    public Texture(Image img, int wrapS, int wrapT, boolean nearest) {
        this.img = img;
        this.wrapS = wrapS;
        this.wrapT = wrapT;
        this.nearest = nearest;
    }

    public int width() { return img.w[0]; }
    public int height() { return img.h[0]; }

    // read-only views for the GPU backend (it uploads the mip chain and re-implements sample())
    public Image image() { return img; }
    public int wrapS() { return wrapS; }
    public int wrapT() { return wrapT; }
    public boolean nearest() { return nearest; }

    private static int wrap(int i, int n, int mode) {
        switch (mode) {
            case CLAMP:
                return i < 0 ? 0 : Math.min(i, n - 1);
            case MIRROR: {
                int m = Math.floorMod(i, 2 * n);
                return m < n ? m : 2 * n - 1 - m;
            }
            default:
                return Math.floorMod(i, n);
        }
    }

    /**
     * Sample at (u, v) with the given mip level of detail. Writes linear r,g,b and alpha (0..1) into out[0..3].
     */
    public void sample(float u, float v, float lod, float[] out) {
        int maxL = img.w.length - 1;
        if (lod <= 0f || maxL == 0) {
            out[0] = out[1] = out[2] = out[3] = 0f;
            level(0, u, v, 1f, out);
            return;
        }
        if (lod >= maxL) {
            out[0] = out[1] = out[2] = out[3] = 0f;
            level(maxL, u, v, 1f, out);
            return;
        }
        int l0 = (int) lod;
        float f = lod - l0;
        out[0] = out[1] = out[2] = out[3] = 0f;
        level(l0, u, v, 1f - f, out);
        if (f > 0f) level(l0 + 1, u, v, f, out);
    }

    /** Adds weight * bilinear(level) into out. */
    private void level(int lvl, float u, float v, float wgt, float[] out) {
        byte[] d = img.data[lvl];
        int w = img.w[lvl], h = img.h[lvl];
        float x = u * w - 0.5f, y = v * h - 0.5f;
        if (nearest && lvl == 0) {
            int xi = wrap((int) Math.floor(x + 0.5f), w, wrapS), yi = wrap((int) Math.floor(y + 0.5f), h, wrapT);
            int k = (yi * w + xi) * 4;
            out[0] += SRGB_TO_LINEAR[d[k] & 0xFF] * wgt;
            out[1] += SRGB_TO_LINEAR[d[k + 1] & 0xFF] * wgt;
            out[2] += SRGB_TO_LINEAR[d[k + 2] & 0xFF] * wgt;
            out[3] += (d[k + 3] & 0xFF) * (1f / 255f) * wgt;
            return;
        }
        int x0 = (int) Math.floor(x), y0 = (int) Math.floor(y);
        float fx = x - x0, fy = y - y0;
        int xa = wrap(x0, w, wrapS), xb = wrap(x0 + 1, w, wrapS);
        int ya = wrap(y0, h, wrapT), yb = wrap(y0 + 1, h, wrapT);
        int k00 = (ya * w + xa) * 4, k10 = (ya * w + xb) * 4, k01 = (yb * w + xa) * 4, k11 = (yb * w + xb) * 4;
        float w00 = (1 - fx) * (1 - fy) * wgt, w10 = fx * (1 - fy) * wgt, w01 = (1 - fx) * fy * wgt, w11 = fx * fy * wgt;
        float[] lin = SRGB_TO_LINEAR;
        out[0] += lin[d[k00] & 0xFF] * w00 + lin[d[k10] & 0xFF] * w10 + lin[d[k01] & 0xFF] * w01 + lin[d[k11] & 0xFF] * w11;
        out[1] += lin[d[k00 + 1] & 0xFF] * w00 + lin[d[k10 + 1] & 0xFF] * w10 + lin[d[k01 + 1] & 0xFF] * w01 + lin[d[k11 + 1] & 0xFF] * w11;
        out[2] += lin[d[k00 + 2] & 0xFF] * w00 + lin[d[k10 + 2] & 0xFF] * w10 + lin[d[k01 + 2] & 0xFF] * w01 + lin[d[k11 + 2] & 0xFF] * w11;
        out[3] += ((d[k00 + 3] & 0xFF) * w00 + (d[k10 + 3] & 0xFF) * w10 + (d[k01 + 3] & 0xFF) * w01 + (d[k11 + 3] & 0xFF) * w11) * (1f / 255f);
    }
}
