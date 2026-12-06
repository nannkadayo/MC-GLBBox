package dev.glbbox.render;

import java.util.stream.IntStream;

/**
 * Minecraft map colour palette plus a 64^3 RGB -> palette-index lookup table built with OKLab distance,
 * so that colour matching is perceptual rather than raw RGB.
 */
public final class Palette {
    /** Vanilla MapColor base colours indexed by base id (0 = transparent). */
    public static final int[] BASE_RGB = {
            0x000000, 0x7FB238, 0xF7E9A3, 0xC7C7C7, 0xFF0000, 0xA0A0FF, 0xA7A7A7, 0x007C00,
            0xFFFFFF, 0xA4A8B8, 0x976D4D, 0x707070, 0x4040FF, 0x8F7748, 0xFFFCF5, 0xD87F33,
            0xB24CD8, 0x6699D8, 0xE5E533, 0x7FCC19, 0xF27FA5, 0x4C4C4C, 0x999999, 0x4C7F99,
            0x7F3FB2, 0x334CB2, 0x664C33, 0x667F33, 0x993333, 0x191919, 0xFAEE4D, 0x5CDBD5,
            0x4A80FF, 0x00D93A, 0x815631, 0x700200, 0xD1B1A1, 0x9F5224, 0x95576C, 0x706C8A,
            0xBA8524, 0x677535, 0xA04D4E, 0x392923, 0x876B62, 0x575C5C, 0x7A4958, 0x4C3E5C,
            0x4C3223, 0x4C522A, 0x8E3C2E, 0x251610, 0xBD3031, 0x943F61, 0x5C191D, 0x167E86,
            0x3A8E8C, 0x562C3E, 0x14B485, 0x646464, 0xD8AF93, 0x7FA796
    };
    private static final int[] SHADE_MUL = {180, 220, 255, 135};

    /** sRGB-encode table: linear 0..1 sampled in 4096 steps -> 0..255 (float). */
    public static final float[] ENCODE = new float[4097];

    static {
        for (int i = 0; i <= 4096; i++) {
            double c = i / 4096.0;
            ENCODE[i] = (float) (255.0 * (c <= 0.0031308 ? 12.92 * c : 1.055 * Math.pow(c, 1 / 2.4) - 0.055));
        }
    }

    public final int maxBase;
    /** rgb[i] for palette index i (0..255); -1 for unusable indices. */
    public final int[] rgb = new int[256];
    public final byte[] lut = new byte[64 * 64 * 64];

    /** @param maxBase highest base-colour id to use (1..61). */
    public Palette(int maxBase) {
        this.maxBase = Math.max(1, Math.min(BASE_RGB.length - 1, maxBase));
        java.util.Arrays.fill(rgb, -1);
        int n = 0;
        int[] cand = new int[256];
        for (int base = 1; base <= this.maxBase; base++) {
            for (int s = 0; s < 4; s++) {
                int c = BASE_RGB[base];
                int r = (c >> 16 & 0xFF) * SHADE_MUL[s] / 255;
                int g = (c >> 8 & 0xFF) * SHADE_MUL[s] / 255;
                int b = (c & 0xFF) * SHADE_MUL[s] / 255;
                int idx = base * 4 + s;
                rgb[idx] = (r << 16) | (g << 8) | b;
                cand[n++] = idx;
            }
        }
        final int count = n;
        final float[][] lab = new float[count][];
        for (int i = 0; i < count; i++) lab[i] = oklab(rgb[cand[i]] >> 16 & 0xFF, rgb[cand[i]] >> 8 & 0xFF, rgb[cand[i]] & 0xFF);
        IntStream.range(0, 64).parallel().forEach(r6 -> {
            for (int g6 = 0; g6 < 64; g6++) {
                for (int b6 = 0; b6 < 64; b6++) {
                    float[] l = oklab((r6 << 2) | 2, (g6 << 2) | 2, (b6 << 2) | 2);
                    float best = Float.MAX_VALUE;
                    int bi = 0;
                    for (int i = 0; i < count; i++) {
                        float dl = l[0] - lab[i][0], da = l[1] - lab[i][1], db = l[2] - lab[i][2];
                        float d = dl * dl + da * da + db * db;
                        if (d < best) { best = d; bi = i; }
                    }
                    lut[(r6 << 12) | (g6 << 6) | b6] = (byte) cand[bi];
                }
            }
        });
    }

    private static float[] oklab(int r8, int g8, int b8) {
        double r = lin(r8), g = lin(g8), b = lin(b8);
        double l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b);
        double m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b);
        double s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b);
        return new float[]{
                (float) (0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s),
                (float) (1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s),
                (float) (0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s)};
    }

    private static double lin(int v) {
        double c = v / 255.0;
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    /** Palette index (0..255) nearest to the given sRGB colour. */
    public int nearest(int r, int g, int b) {
        return lut[((r >> 2) << 12) | ((g >> 2) << 6) | (b >> 2)] & 0xFF;
    }

    public int nearestRgb(int rgb24) {
        return nearest(rgb24 >> 16 & 0xFF, rgb24 >> 8 & 0xFF, rgb24 & 0xFF);
    }
}
