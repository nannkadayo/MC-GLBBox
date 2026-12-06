package dev.glbbox.render;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;

/** Writes what a viewer would see on one face of a box as a PNG; used by /glbbox snapshot. */
public final class Snapshot {
    private Snapshot() {}

    public static BufferedImage compose(byte[][] tiles, FaceGeometry g, Palette pal, int zoom) {
        int w = g.pxW(), h = g.pxH();
        BufferedImage img = new BufferedImage(w * zoom, h * zoom, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                byte[] t = tiles[(y / 128) * g.cols + x / 128];
                int idx = t == null ? 0 : t[(y % 128) * 128 + x % 128] & 0xFF;
                int rgb = idx < 4 ? ((((x / 8) + (y / 8)) & 1) == 0 ? 0x2A2A2A : 0x363636) : pal.rgb[idx];
                for (int dy = 0; dy < zoom; dy++) for (int dx = 0; dx < zoom; dx++) img.setRGB(x * zoom + dx, y * zoom + dy, rgb);
            }
        }
        return img;
    }

    /** Renders the faces visible from the (box-local) eye and writes one PNG per face. @return files written. */
    public static java.util.List<File> render(Soup soup, FaceGeometry[] geo, double ex, double ey, double ez,
                                              RenderParams rp, Palette pal, File dir, String prefix) throws IOException {
        dir.mkdirs();
        java.util.List<File> out = new java.util.ArrayList<>();
        TileRenderer tr = new TileRenderer(pal);
        for (FaceGeometry g : geo) {
            FaceView fv = new FaceView(g);
            if (!fv.setup(ex, ey, ez)) continue;
            fv.project(soup);
            fv.bin(soup, g.tiles() >= 64 ? -1L : (1L << g.tiles()) - 1);
            byte[][] tiles = new byte[g.tiles()][];
            for (int t = 0; t < g.tiles(); t++) tiles[t] = tr.render(fv, t, soup, rp);
            File f = new File(dir, prefix + "_" + g.name + ".png");
            ImageIO.write(compose(tiles, g, pal, g.cols * g.rows > 16 ? 1 : 2), "png", f);
            out.add(f);
        }
        return out;
    }
}
