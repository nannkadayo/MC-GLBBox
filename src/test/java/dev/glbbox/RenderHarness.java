package dev.glbbox;

import dev.glbbox.glb.GlbLoader;
import dev.glbbox.glb.GlbModel;
import dev.glbbox.glb.GlbPose;
import dev.glbbox.render.FaceGeometry;
import dev.glbbox.render.FaceView;
import dev.glbbox.render.Palette;
import dev.glbbox.render.PatternRenderer;
import dev.glbbox.render.Placement;
import dev.glbbox.render.RenderParams;
import dev.glbbox.render.Soup;
import dev.glbbox.render.TileRenderer;
import dev.glbbox.sample.SampleGlb;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

/** Offline renderer: turns a GLB + eye position into the 3x3 map tiles of one face and writes PNGs. */
public final class RenderHarness {
    public static final class Scene {
        public final GlbModel model;
        public final GlbPose pose;
        public final Soup soup;
        public final double[] placement;
        public final GlbModel.Anim anim;

        public Scene(GlbModel model, boolean fit, double fitSize) {
            this.model = model;
            this.pose = new GlbPose(model);
            this.anim = model.anims.length > 0 ? model.anims[0] : null;
            float[] b = fit ? pose.bounds(anim, 24) : null;
            this.placement = Placement.compute(b, 1.0, fitSize, false, 0, 0, 0, 0, 0, 0);
            this.soup = new Soup(model);
        }

        public void pose(double t) {
            pose.evaluate(anim, t, placement, soup.pos, soup.nrm);
            soup.build();
        }
    }

    /** Renders one face for the given eye (box-local) into 9 tiles (null = transparent). */
    public static byte[][] renderFace(Scene sc, int face, double ex, double ey, double ez, RenderParams rp, Palette pal) {
        FaceView fv = new FaceView(FaceGeometry.ALL[face]);
        byte[][] tiles = new byte[9][];
        if (!fv.setup(ex, ey, ez)) return tiles;
        fv.project(sc.soup);
        fv.bin(sc.soup, null); // all 9 tiles
        TileRenderer tr = new TileRenderer(pal);
        for (int t = 0; t < 9; t++) tiles[t] = tr.render(fv, t, sc.soup, rp);
        return tiles;
    }

    public static BufferedImage compose(byte[][] tiles, Palette pal) {
        BufferedImage img = new BufferedImage(384, 384, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 384; y++) {
            for (int x = 0; x < 384; x++) {
                byte[] t = tiles[(y / 128) * 3 + x / 128];
                int idx = t == null ? 0 : t[(y % 128) * 128 + x % 128] & 0xFF;
                int rgb;
                if (idx < 4) rgb = (((x / 8) + (y / 8)) & 1) == 0 ? 0x2A2A2A : 0x363636; // transparent -> dark checker
                else rgb = pal.rgb[idx];
                img.setRGB(x, y, rgb);
            }
        }
        return img;
    }

    public static BufferedImage scaled(BufferedImage src, int factor) {
        BufferedImage out = new BufferedImage(src.getWidth() * factor, src.getHeight() * factor, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < out.getHeight(); y++) for (int x = 0; x < out.getWidth(); x++) out.setRGB(x, y, src.getRGB(x / factor, y / factor));
        return out;
    }

    public static void main(String[] args) throws Exception {
        String glb = args.length > 0 ? args[0] : "";
        Path out = Path.of(args.length > 1 ? args[1] : "render-out");
        Files.createDirectories(out);
        GlbModel model = glb.isEmpty() ? GlbLoader.parse(SampleGlb.cubeAndMoon(), null, 1024) : GlbLoader.load(Path.of(glb), 1024);
        System.out.println("Loaded " + model.name + ": tris=" + model.triCount + " verts=" + model.vertexCount
                + " anims=" + model.anims.length + " materials=" + model.materials.length);
        Palette pal = new Palette(61);
        Scene sc = new Scene(model, true, 2.4);
        System.out.println("BOUNDS " + java.util.Arrays.toString(new GlbPose(model).bounds(model.anims.length > 0 ? model.anims[0] : null, 64)));
        RenderParams rp = new RenderParams();
        rp.ss = 2;

        // Front views from every side + an off-axis view at several times.
        double[][] eyes = {
                {1.5, 1.5, -4.0},      // north face, centred
                {4.6, 2.6, -3.2},      // north+east+up, oblique
                {1.5, 1.5, -1.0},      // very close to the north face
        };
        double[] times = {0.0, 1.0, 2.5};
        if (args.length > 2 && !args[2].isEmpty()) {
            String[] ts = args[2].split(",");
            times = new double[ts.length];
            for (int k = 0; k < ts.length; k++) times[k] = Double.parseDouble(ts[k]);
        }
        for (int ei = 0; ei < eyes.length; ei++) {
            for (double t : times) {
                sc.pose(t);
                for (int f = 0; f < 6; f++) {
                    byte[][] tiles = renderFace(sc, f, eyes[ei][0], eyes[ei][1], eyes[ei][2], rp, pal);
                    boolean any = false;
                    for (byte[] x : tiles) any |= x != null;
                    if (!any) continue;
                    BufferedImage img = scaled(compose(tiles, pal), 2);
                    String name = "eye" + ei + "_t" + t + "_" + FaceGeometry.ALL[f].name + ".png";
                    ImageIO.write(img, "png", new File(out.toFile(), name));
                    System.out.println("wrote " + name);
                }
            }
        }
        // quality comparison: dither strength x supersampling, cropped around the model, 4x zoom
        sc.pose(1.0);
        double[] eye = {1.5, 1.7, -2.2};
        int[][] variants = {{1, 0}, {2, 0}, {2, 50}, {2, 100}, {3, 50}};
        BufferedImage cmp = new BufferedImage(variants.length * 260, 260, BufferedImage.TYPE_INT_RGB);
        for (int vi = 0; vi < variants.length; vi++) {
            RenderParams q = new RenderParams();
            q.ss = variants[vi][0];
            q.ditherScale = variants[vi][1] / 100f;
            q.ditherNear = q.ditherFar = 1f;
            byte[][] tiles = renderFace(sc, 0, eye[0], eye[1], eye[2], q, pal);
            BufferedImage face = compose(tiles, pal);
            BufferedImage crop = scaled(face.getSubimage(112, 112, 160, 160), 1);
            for (int y = 0; y < 260; y++) {
                for (int x = 0; x < 260; x++) {
                    int sx = Math.min(159, x * 160 / 260), sy = Math.min(159, y * 160 / 260);
                    cmp.setRGB(vi * 260 + x, y, crop.getRGB(sx, sy));
                }
            }
        }
        ImageIO.write(cmp, "png", new File(out.toFile(), "quality_compare.png"));

        // orientation test patterns
        for (int f = 0; f < 6; f++) {
            byte[][] tiles = new byte[9][];
            for (int t = 0; t < 9; t++) tiles[t] = PatternRenderer.tile(f, t);
            ImageIO.write(compose(tiles, pal), "png", new File(out.toFile(), "pattern_" + FaceGeometry.ALL[f].name + ".png"));
        }
    }
}
