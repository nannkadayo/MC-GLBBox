package dev.glbbox;

import dev.glbbox.glb.GlbLoader;
import dev.glbbox.glb.GlbModel;
import dev.glbbox.glb.GlbPose;
import dev.glbbox.render.FaceGeometry;
import dev.glbbox.render.FaceView;
import dev.glbbox.render.Palette;
import dev.glbbox.render.Placement;
import dev.glbbox.render.RenderParams;
import dev.glbbox.render.Soup;
import dev.glbbox.render.TileRenderer;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Path;

/**
 * Simulates what a player sees: renders the map tiles for an eye, then looks at the map window with a pinhole
 * camera (vertical FOV, given screen size) sampling map pixels with nearest-neighbour like the Minecraft client.
 * usage: ViewSim model.glb outDir boxSize fovDeg screenW screenH distance...
 */
public final class ViewSim {
    public static void main(String[] args) throws Exception {
        GlbModel model = GlbLoader.load(Path.of(args[0]), 2048);
        File out = new File(args[1]);
        out.mkdirs();
        int box = Integer.parseInt(args[2]);
        double fov = Math.toRadians(Double.parseDouble(args[3]));
        int sw = Integer.parseInt(args[4]), sh = Integer.parseInt(args[5]);
        Palette pal = new Palette(61);
        GlbPose pose = new GlbPose(model);
        GlbModel.Anim anim = model.anims.length > 0 ? model.anims[0] : null;
        float[] bounds = pose.bounds(anim, 32);
        double[] placement = Placement.compute(bounds, 1.0, -1, true, 0, 0, 0, 0, 0, 0, box, box, box);
        Soup soup = new Soup(model, box, box, box);
        pose.evaluate(anim, 20.0, placement, soup.pos, soup.nrm);
        soup.build();
        FaceGeometry[] geo = FaceGeometry.create(box, box, box);
        FaceGeometry g = geo[0]; // north face, viewer at -z looking +z
        double ph = Math.tan(fov / 2);
        for (int ai = 6; ai < args.length; ai++) {
            double d = Double.parseDouble(args[ai]);
            double ex = box / 2.0, ey = 1.62, ez = g.origin[2] - d; // d = distance from eye to the map plane
            FaceView fv = new FaceView(g);
            fv.setup(ex, ey, ez);
            fv.project(soup);
            fv.bin(soup, null);
            TileRenderer tr = new TileRenderer(pal);
            RenderParams rp = new RenderParams();
            byte[][] tiles = new byte[g.tiles()][];
            for (int t = 0; t < g.tiles(); t++) tiles[t] = tr.render(fv, t, soup, rp);
            BufferedImage img = new BufferedImage(sw, sh, BufferedImage.TYPE_INT_RGB);
            // camera looks horizontally along +z from the eye; vertical FOV `fov`
            double lookY = 0; // level look, slight downward bias so the whole body is visible
            for (int y = 0; y < sh; y++) {
                for (int x = 0; x < sw; x++) {
                    double ndcx = (x + 0.5) / sw * 2 - 1, ndcy = 1 - (y + 0.5) / sh * 2;
                    double dx = ndcx * ph * sw / sh, dy = ndcy * ph + lookY, dz = 1.0;
                    double t = d / dz;
                    double px = ex + dx * t, py = ey + dy * t;
                    // plane pixel coordinates of this ray
                    double X = (g.rSign * (px - g.origin[g.rAxis])) * 128.0;
                    double Y = (g.cSign * (py - g.origin[g.cAxis])) * 128.0;
                    int rgb;
                    int bg = ((int) (140 + 80 * (1 - (y / (double) sh)))) << 8;
                    rgb = 0x6FA0E0 - (y * 40 / sh) * 0x010100; // sky gradient
                    if (X >= 0 && Y >= 0 && X < g.pxW() && Y < g.pxH()) {
                        int mx = (int) X, my = (int) Y;
                        byte[] tile = tiles[(my / 128) * g.cols + mx / 128];
                        int idx = tile == null ? 0 : tile[(my % 128) * 128 + mx % 128] & 0xFF;
                        if (idx >= 4) rgb = pal.rgb[idx];
                    }
                    img.setRGB(x, y, rgb);
                }
            }
            // on-screen size of one map pixel at the screen centre
            double pxPerMap = (1.0 / 128) / d / (2 * ph / sh);
            String name = String.format("view_d%.1f.png", d);
            ImageIO.write(img, "png", new File(out, name));
            System.out.printf("distance %.1f blocks -> one map pixel = %.2f screen pixels (%s)%n", d, pxPerMap, name);
        }
    }
}
