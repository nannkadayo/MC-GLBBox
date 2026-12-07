package dev.glbbox.render;

/** Static orientation test pattern: face letter, tile number, an "up" arrow and a border, per map tile. */
public final class PatternRenderer {
    private PatternRenderer() {}

    private static final int[] FACE_BASE = {25, 12, 28, 4, 19, 18}; // north blue, south water, west red, east fire, down lime, up yellow
    private static final String CHARS = "0123456789NSWEDU";
    private static final int[][] FONT = {
            {0b01110, 0b10001, 0b10011, 0b10101, 0b11001, 0b10001, 0b01110},
            {0b00100, 0b01100, 0b00100, 0b00100, 0b00100, 0b00100, 0b01110},
            {0b01110, 0b10001, 0b00001, 0b00010, 0b00100, 0b01000, 0b11111},
            {0b11110, 0b00001, 0b00001, 0b01110, 0b00001, 0b00001, 0b11110},
            {0b00010, 0b00110, 0b01010, 0b10010, 0b11111, 0b00010, 0b00010},
            {0b11111, 0b10000, 0b11110, 0b00001, 0b00001, 0b10001, 0b01110},
            {0b00110, 0b01000, 0b10000, 0b11110, 0b10001, 0b10001, 0b01110},
            {0b11111, 0b00001, 0b00010, 0b00100, 0b01000, 0b01000, 0b01000},
            {0b01110, 0b10001, 0b10001, 0b01110, 0b10001, 0b10001, 0b01110},
            {0b01110, 0b10001, 0b10001, 0b01111, 0b00001, 0b00010, 0b01100},
            {0b10001, 0b11001, 0b10101, 0b10011, 0b10001, 0b10001, 0b10001},
            {0b01111, 0b10000, 0b10000, 0b01110, 0b00001, 0b00001, 0b11110},
            {0b10001, 0b10001, 0b10001, 0b10101, 0b10101, 0b11011, 0b10001},
            {0b11111, 0b10000, 0b10000, 0b11110, 0b10000, 0b10000, 0b11111},
            {0b11110, 0b10001, 0b10001, 0b10001, 0b10001, 0b10001, 0b11110},
            {0b10001, 0b10001, 0b10001, 0b10001, 0b10001, 0b10001, 0b01110},
    };
    private static final String[] LETTER = {"N", "S", "W", "E", "D", "U"};
    private static final java.util.Map<Long, byte[]> CACHE = new java.util.HashMap<>();

    public static synchronized byte[] tile(int face, int tile) {
        return CACHE.computeIfAbsent(((long) face << 32) | tile, k -> draw(face, tile));
    }

    private static byte[] draw(int face, int tile) {
        byte[] px = new byte[128 * 128];
        int base = FACE_BASE[face];
        byte bg = (byte) (base * 4 + 1);
        byte fg = (byte) (8 * 4 + 2);    // white (snow)
        byte dark = (byte) (29 * 4 + 3); // black
        java.util.Arrays.fill(px, bg);
        for (int i = 0; i < 128; i++) {
            for (int b = 0; b < 3; b++) {
                px[b * 128 + i] = fg;
                px[(127 - b) * 128 + i] = fg;
                px[i * 128 + b] = fg;
                px[i * 128 + 127 - b] = fg;
            }
        }
        // arrow pointing to the map's top (row 0) in the top-right corner
        for (int y = 0; y < 26; y++) {
            int half = y / 2;
            for (int x = 100 - half; x <= 100 + half; x++) px[(8 + y) * 128 + x] = fg;
        }
        for (int y = 26; y < 46; y++) for (int x = 96; x <= 104; x++) px[(8 + y) * 128 + x] = fg;
        text(px, LETTER[face], 10, 10, 4, fg);
        if (tile < 10) text(px, Integer.toString(tile), 44, 40, 8, dark);
        else text(px, Integer.toString(tile), 22, 56, 6, dark);
        // corner marker: tile origin (0,0) gets a solid square so mirrored output is obvious
        for (int y = 4; y < 9; y++) for (int x = 4; x < 9; x++) px[y * 128 + x] = dark;
        return px;
    }

    private static void text(byte[] px, String s, int x0, int y0, int scale, byte color) {
        int x = x0;
        for (char ch : s.toCharArray()) {
            int gi = CHARS.indexOf(ch);
            if (gi < 0) continue;
            int[] g = FONT[gi];
            for (int r = 0; r < 7; r++) {
                for (int c = 0; c < 5; c++) {
                    if ((g[r] >> (4 - c) & 1) == 0) continue;
                    for (int dy = 0; dy < scale; dy++) {
                        for (int dx = 0; dx < scale; dx++) {
                            int X = x + c * scale + dx, Y = y0 + r * scale + dy;
                            if (X >= 0 && X < 128 && Y >= 0 && Y < 128) px[Y * 128 + X] = color;
                        }
                    }
                }
            }
            x += 6 * scale;
        }
    }
}
