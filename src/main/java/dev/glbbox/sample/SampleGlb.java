package dev.glbbox.sample;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Generates a small self-contained sample GLB: a textured, vertex-coloured cube that spins, plus a metallic
 * moon orbiting it (node hierarchy + rotation animation). Used as the default demo model and by the tests.
 */
public final class SampleGlb {
    private SampleGlb() {}

    private static final class Writer {
        final ByteArrayOutputStream bin = new ByteArrayOutputStream();
        final JsonArray views = new JsonArray();
        final JsonArray accessors = new JsonArray();

        int view(byte[] data, Integer target) {
            while (bin.size() % 4 != 0) bin.write(0);
            JsonObject v = new JsonObject();
            v.addProperty("buffer", 0);
            v.addProperty("byteOffset", bin.size());
            v.addProperty("byteLength", data.length);
            if (target != null) v.addProperty("target", target);
            bin.write(data, 0, data.length);
            views.add(v);
            return views.size() - 1;
        }

        int accessor(int view, int componentType, int count, String type, float[] min, float[] max) {
            JsonObject a = new JsonObject();
            a.addProperty("bufferView", view);
            a.addProperty("componentType", componentType);
            a.addProperty("count", count);
            a.addProperty("type", type);
            if (min != null) a.add("min", farr(min));
            if (max != null) a.add("max", farr(max));
            accessors.add(a);
            return accessors.size() - 1;
        }

        int floats(float[] f, int count, String type, float[] min, float[] max, Integer target) {
            ByteBuffer bb = ByteBuffer.allocate(f.length * 4).order(ByteOrder.LITTLE_ENDIAN);
            for (float x : f) bb.putFloat(x);
            return accessor(view(bb.array(), target), 5126, count, type, min, max);
        }

        int shorts(int[] idx) {
            ByteBuffer bb = ByteBuffer.allocate(idx.length * 2).order(ByteOrder.LITTLE_ENDIAN);
            for (int i : idx) bb.putShort((short) i);
            return accessor(view(bb.array(), 34963), 5123, idx.length, "SCALAR", null, null);
        }
    }

    private static JsonArray farr(float... f) {
        JsonArray a = new JsonArray();
        for (float x : f) a.add(x);
        return a;
    }

    private static JsonArray iarr(int... f) {
        JsonArray a = new JsonArray();
        for (int x : f) a.add(x);
        return a;
    }

    private static float[] quatY(double deg) {
        double h = Math.toRadians(deg) / 2;
        return new float[]{0f, (float) Math.sin(h), 0f, (float) Math.cos(h)};
    }

    private static float[] quatAxis(double ax, double ay, double az, double deg) {
        double l = Math.sqrt(ax * ax + ay * ay + az * az);
        double h = Math.toRadians(deg) / 2, s = Math.sin(h) / l;
        return new float[]{(float) (ax * s), (float) (ay * s), (float) (az * s), (float) Math.cos(h)};
    }

    public static byte[] cubeAndMoon() {
        Writer w = new Writer();

        // ---- cube: 6 faces x 4 vertices
        float[][][] faces = {
                {{1, 0, 0}, {0, 0, -1}, {0, 1, 0}}, {{-1, 0, 0}, {0, 0, 1}, {0, 1, 0}},
                {{0, 1, 0}, {1, 0, 0}, {0, 0, -1}}, {{0, -1, 0}, {1, 0, 0}, {0, 0, 1}},
                {{0, 0, 1}, {1, 0, 0}, {0, 1, 0}}, {{0, 0, -1}, {-1, 0, 0}, {0, 1, 0}}};
        float[][] colors = {{1f, 0.45f, 0.45f}, {0.55f, 0.85f, 1f}, {0.6f, 1f, 0.6f}, {1f, 0.95f, 0.5f}, {1f, 0.7f, 1f}, {0.9f, 0.9f, 0.9f}};
        float[] cp = new float[24 * 3], cn = new float[24 * 3], cuv = new float[24 * 2], cc = new float[24 * 3];
        int[] ci = new int[36];
        float[][] corner = {{-1, -1}, {1, -1}, {1, 1}, {-1, 1}};
        float[][] cornerUv = {{0, 1}, {1, 1}, {1, 0}, {0, 0}};
        for (int f = 0; f < 6; f++) {
            float[] n = faces[f][0], u = faces[f][1], v = faces[f][2];
            for (int k = 0; k < 4; k++) {
                int vi = f * 4 + k;
                for (int a = 0; a < 3; a++) {
                    cp[vi * 3 + a] = n[a] * 0.5f + u[a] * 0.5f * corner[k][0] + v[a] * 0.5f * corner[k][1];
                    cn[vi * 3 + a] = n[a];
                    cc[vi * 3 + a] = colors[f][a];
                }
                cuv[vi * 2] = cornerUv[k][0];
                cuv[vi * 2 + 1] = cornerUv[k][1];
            }
            int b = f * 4;
            int[] t = {b, b + 1, b + 2, b, b + 2, b + 3};
            System.arraycopy(t, 0, ci, f * 6, 6);
        }
        int aCp = w.floats(cp, 24, "VEC3", new float[]{-.5f, -.5f, -.5f}, new float[]{.5f, .5f, .5f}, 34962);
        int aCn = w.floats(cn, 24, "VEC3", null, null, 34962);
        int aCuv = w.floats(cuv, 24, "VEC2", null, null, 34962);
        int aCc = w.floats(cc, 24, "VEC3", null, null, 34962);
        int aCi = w.shorts(ci);

        // ---- moon: UV sphere
        int L = 14, M = 20;
        float r = 0.32f;
        float[] sp = new float[(L + 1) * (M + 1) * 3], sn = new float[sp.length], su = new float[(L + 1) * (M + 1) * 2];
        for (int i = 0; i <= L; i++) {
            for (int j = 0; j <= M; j++) {
                double th = Math.PI * i / L, ph = 2 * Math.PI * j / M;
                float x = (float) (Math.sin(th) * Math.cos(ph)), y = (float) Math.cos(th), z = (float) (Math.sin(th) * Math.sin(ph));
                int vi = i * (M + 1) + j;
                sp[vi * 3] = x * r; sp[vi * 3 + 1] = y * r; sp[vi * 3 + 2] = z * r;
                sn[vi * 3] = x; sn[vi * 3 + 1] = y; sn[vi * 3 + 2] = z;
                su[vi * 2] = j / (float) M; su[vi * 2 + 1] = i / (float) L;
            }
        }
        int[] si = new int[L * M * 6];
        int o = 0;
        for (int i = 0; i < L; i++) {
            for (int j = 0; j < M; j++) {
                int a = i * (M + 1) + j, b = a + 1, c = a + (M + 1), d = c + 1;
                si[o++] = a; si[o++] = b; si[o++] = c;
                si[o++] = b; si[o++] = d; si[o++] = c;
            }
        }
        int aSp = w.floats(sp, (L + 1) * (M + 1), "VEC3", new float[]{-r, -r, -r}, new float[]{r, r, r}, 34962);
        int aSn = w.floats(sn, (L + 1) * (M + 1), "VEC3", null, null, 34962);
        int aSu = w.floats(su, (L + 1) * (M + 1), "VEC2", null, null, 34962);
        int aSi = w.shorts(si);

        // ---- texture
        BufferedImage img = new BufferedImage(128, 128, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 128; y++) {
            for (int x = 0; x < 128; x++) {
                boolean a = ((x / 16) + (y / 16)) % 2 == 0;
                int base = a ? 0xF2F2F2 : 0x9A9AA8;
                if (x % 16 == 0 || y % 16 == 0) base = 0x303040;
                if (Math.abs(x - y) < 2 || Math.abs(x + y - 127) < 2) base = 0xC03030;
                img.setRGB(x, y, base);
            }
        }
        byte[] png;
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            ImageIO.write(img, "png", bo);
            png = bo.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        int vImg = w.view(png, null);

        // ---- animation
        float[] times = {0f, 1.5f, 3f, 4.5f, 6f};
        int aT = w.floats(times, 5, "SCALAR", new float[]{0}, new float[]{6}, null);
        float[] q0 = new float[20], q1 = new float[20], q2 = new float[20];
        for (int k = 0; k < 5; k++) {
            System.arraycopy(quatY(90.0 * k), 0, q0, k * 4, 4);
            System.arraycopy(quatY(-90.0 * k), 0, q1, k * 4, 4);
            System.arraycopy(quatAxis(1, 0, 0, 90.0 * k), 0, q2, k * 4, 4);
        }
        int aQ0 = w.floats(q0, 5, "VEC4", null, null, null);
        int aQ1 = w.floats(q1, 5, "VEC4", null, null, null);
        int aQ2 = w.floats(q2, 5, "VEC4", null, null, null);

        // ---- JSON
        JsonObject root = new JsonObject();
        JsonObject asset = new JsonObject();
        asset.addProperty("version", "2.0");
        asset.addProperty("generator", "GLBBox sample");
        root.add("asset", asset);
        root.addProperty("scene", 0);
        JsonObject scene = new JsonObject();
        scene.add("nodes", iarr(0, 1));
        JsonArray scenes = new JsonArray();
        scenes.add(scene);
        root.add("scenes", scenes);

        JsonArray nodes = new JsonArray();
        JsonObject n0 = new JsonObject();
        n0.addProperty("name", "CubeSpin");
        n0.addProperty("mesh", 0);
        n0.add("scale", farr(0.85f, 0.85f, 0.85f));
        nodes.add(n0);
        JsonObject n1 = new JsonObject();
        n1.addProperty("name", "Orbit");
        n1.add("children", iarr(2));
        nodes.add(n1);
        JsonObject n2 = new JsonObject();
        n2.addProperty("name", "Moon");
        n2.addProperty("mesh", 1);
        n2.add("translation", farr(1.25f, 0.35f, 0f));
        nodes.add(n2);
        root.add("nodes", nodes);

        JsonArray meshes = new JsonArray();
        JsonObject m0 = new JsonObject();
        JsonObject p0 = new JsonObject();
        JsonObject at0 = new JsonObject();
        at0.addProperty("POSITION", aCp);
        at0.addProperty("NORMAL", aCn);
        at0.addProperty("TEXCOORD_0", aCuv);
        at0.addProperty("COLOR_0", aCc);
        p0.add("attributes", at0);
        p0.addProperty("indices", aCi);
        p0.addProperty("material", 0);
        JsonArray ps0 = new JsonArray();
        ps0.add(p0);
        m0.add("primitives", ps0);
        m0.addProperty("name", "Cube");
        meshes.add(m0);
        JsonObject m1 = new JsonObject();
        JsonObject p1 = new JsonObject();
        JsonObject at1 = new JsonObject();
        at1.addProperty("POSITION", aSp);
        at1.addProperty("NORMAL", aSn);
        at1.addProperty("TEXCOORD_0", aSu);
        p1.add("attributes", at1);
        p1.addProperty("indices", aSi);
        p1.addProperty("material", 1);
        JsonArray ps1 = new JsonArray();
        ps1.add(p1);
        m1.add("primitives", ps1);
        m1.addProperty("name", "Moon");
        meshes.add(m1);
        root.add("meshes", meshes);

        JsonArray materials = new JsonArray();
        JsonObject mat0 = new JsonObject();
        mat0.addProperty("name", "Crate");
        JsonObject pbr0 = new JsonObject();
        JsonObject bt = new JsonObject();
        bt.addProperty("index", 0);
        pbr0.add("baseColorTexture", bt);
        pbr0.addProperty("metallicFactor", 0.0);
        pbr0.addProperty("roughnessFactor", 0.6);
        mat0.add("pbrMetallicRoughness", pbr0);
        materials.add(mat0);
        JsonObject mat1 = new JsonObject();
        mat1.addProperty("name", "Gold");
        JsonObject pbr1 = new JsonObject();
        pbr1.add("baseColorFactor", farr(0.95f, 0.66f, 0.2f, 1f));
        pbr1.addProperty("metallicFactor", 0.75);
        pbr1.addProperty("roughnessFactor", 0.32);
        mat1.add("pbrMetallicRoughness", pbr1);
        materials.add(mat1);
        root.add("materials", materials);

        JsonArray textures = new JsonArray();
        JsonObject tex = new JsonObject();
        tex.addProperty("source", 0);
        tex.addProperty("sampler", 0);
        textures.add(tex);
        root.add("textures", textures);
        JsonArray images = new JsonArray();
        JsonObject im = new JsonObject();
        im.addProperty("bufferView", vImg);
        im.addProperty("mimeType", "image/png");
        images.add(im);
        root.add("images", images);
        JsonArray samplers = new JsonArray();
        JsonObject sa = new JsonObject();
        sa.addProperty("magFilter", 9729);
        sa.addProperty("minFilter", 9987);
        sa.addProperty("wrapS", 10497);
        sa.addProperty("wrapT", 10497);
        samplers.add(sa);
        root.add("samplers", samplers);

        JsonArray anims = new JsonArray();
        JsonObject an = new JsonObject();
        an.addProperty("name", "Spin");
        JsonArray samp = new JsonArray();
        JsonArray chans = new JsonArray();
        int[][] spec = {{0, aQ0}, {1, aQ1}, {2, aQ2}};
        for (int i = 0; i < 3; i++) {
            JsonObject s = new JsonObject();
            s.addProperty("input", aT);
            s.addProperty("output", spec[i][1]);
            s.addProperty("interpolation", "LINEAR");
            samp.add(s);
            JsonObject c = new JsonObject();
            c.addProperty("sampler", i);
            JsonObject tg = new JsonObject();
            tg.addProperty("node", spec[i][0]);
            tg.addProperty("path", "rotation");
            c.add("target", tg);
            chans.add(c);
        }
        an.add("samplers", samp);
        an.add("channels", chans);
        anims.add(an);
        root.add("animations", anims);

        root.add("accessors", w.accessors);
        root.add("bufferViews", w.views);
        JsonArray bufs = new JsonArray();
        JsonObject b0 = new JsonObject();
        byte[] binData = w.bin.toByteArray();
        b0.addProperty("byteLength", binData.length);
        bufs.add(b0);
        root.add("buffers", bufs);

        byte[] json = root.toString().getBytes(StandardCharsets.UTF_8);
        int jpad = (4 - json.length % 4) % 4, bpad = (4 - binData.length % 4) % 4;
        int total = 12 + 8 + json.length + jpad + 8 + binData.length + bpad;
        ByteBuffer out = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(0x46546C67).putInt(2).putInt(total);
        out.putInt(json.length + jpad).putInt(0x4E4F534A).put(json);
        for (int i = 0; i < jpad; i++) out.put((byte) 0x20);
        out.putInt(binData.length + bpad).putInt(0x004E4942).put(binData);
        for (int i = 0; i < bpad; i++) out.put((byte) 0);
        return out.array();
    }
}
