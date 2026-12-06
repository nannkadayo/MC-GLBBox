package dev.glbbox.glb;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/** Minimal but fairly complete glTF 2.0 / GLB loader (meshes, materials, textures, skins, morphs, animations). */
public final class GlbLoader {
    private static final int MAX_VERTICES = 4_000_000;

    private final JsonObject root;
    private final byte[] bin;
    private final Path dir;
    private final int maxTex;
    private final byte[][] bufferCache;
    private final Texture.Image[] imageCache;
    private final Texture[] textureCache;
    private final List<String> warnings = new ArrayList<>();

    private GlbLoader(JsonObject root, byte[] bin, Path dir, int maxTex) {
        this.root = root;
        this.bin = bin;
        this.dir = dir;
        this.maxTex = maxTex;
        this.bufferCache = new byte[arr("buffers").size()][];
        this.imageCache = new Texture.Image[arr("images").size()];
        this.textureCache = new Texture[arr("textures").size()];
    }

    public static GlbModel load(Path file, int maxTextureSize) throws IOException {
        System.setProperty("java.awt.headless", "true");
        byte[] data = Files.readAllBytes(file);
        GlbModel m = parse(data, file.toAbsolutePath().getParent(), maxTextureSize);
        String n = file.getFileName().toString();
        m.name = n.contains(".") ? n.substring(0, n.lastIndexOf('.')) : n;
        return m;
    }

    public static GlbModel parse(byte[] data, Path baseDir, int maxTextureSize) throws IOException {
        JsonObject json;
        byte[] bin = null;
        if (data.length >= 12 && le32(data, 0) == 0x46546C67) {
            int version = le32(data, 4);
            if (version != 2) throw new IOException("GLB version " + version + " is not supported (need 2)");
            int total = Math.min(le32(data, 8), data.length);
            int pos = 12;
            json = null;
            while (pos + 8 <= total) {
                int len = le32(data, pos);
                int type = le32(data, pos + 4);
                pos += 8;
                if (len < 0 || pos + len > data.length) throw new IOException("Corrupt GLB chunk");
                if (type == 0x4E4F534A && json == null) {
                    json = JsonParser.parseString(new String(data, pos, len, StandardCharsets.UTF_8)).getAsJsonObject();
                } else if (type == 0x004E4942 && bin == null) {
                    bin = Arrays.copyOfRange(data, pos, pos + len);
                }
                pos += (len + 3) & ~3;
            }
            if (json == null) throw new IOException("GLB has no JSON chunk");
        } else {
            try {
                json = JsonParser.parseString(new String(data, StandardCharsets.UTF_8)).getAsJsonObject();
            } catch (RuntimeException e) {
                throw new IOException("Not a GLB/glTF file", e);
            }
        }
        for (JsonElement e : arr(json, "extensionsRequired")) {
            String ext = e.getAsString();
            if (ext.equals("KHR_draco_mesh_compression") || ext.equals("EXT_meshopt_compression")) {
                throw new IOException("Compressed GLB (" + ext + ") is not supported. Decompress it first, e.g. "
                        + "`gltf-transform copy in.glb out.glb` or `gltfpack` without -c.");
            }
        }
        GlbLoader l = new GlbLoader(json, bin, baseDir, Math.max(16, maxTextureSize));
        GlbModel m = l.build();
        m.warnings.addAll(l.warnings);
        return m;
    }

    // ------------------------------------------------------------------ json helpers

    private JsonArray arr(String k) {
        return arr(root, k);
    }

    private static JsonArray arr(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonArray() ? o.getAsJsonArray(k) : new JsonArray();
    }

    private JsonObject at(String k, int i) throws IOException {
        JsonArray a = arr(k);
        if (i < 0 || i >= a.size()) throw new IOException("Bad index " + i + " into " + k);
        return a.get(i).getAsJsonObject();
    }

    private static int geti(JsonObject o, String k, int def) {
        return o != null && o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsInt() : def;
    }

    private static float getf(JsonObject o, String k, float def) {
        return o != null && o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsFloat() : def;
    }

    private static boolean getb(JsonObject o, String k, boolean def) {
        return o != null && o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsBoolean() : def;
    }

    private static String gets(JsonObject o, String k, String def) {
        return o != null && o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : def;
    }

    private static JsonObject geto(JsonObject o, String k) {
        return o != null && o.has(k) && o.get(k).isJsonObject() ? o.getAsJsonObject(k) : null;
    }

    private static float[] getfa(JsonObject o, String k, float[] def) {
        if (o == null || !o.has(k) || !o.get(k).isJsonArray()) return def;
        JsonArray a = o.getAsJsonArray(k);
        float[] r = new float[a.size()];
        for (int i = 0; i < r.length; i++) r[i] = a.get(i).getAsFloat();
        return r;
    }

    private static double[] getda(JsonObject o, String k, double[] def) {
        if (o == null || !o.has(k) || !o.get(k).isJsonArray()) return def;
        JsonArray a = o.getAsJsonArray(k);
        double[] r = new double[a.size()];
        for (int i = 0; i < r.length; i++) r[i] = a.get(i).getAsDouble();
        return r;
    }

    private static int le32(byte[] d, int p) {
        return (d[p] & 0xFF) | ((d[p + 1] & 0xFF) << 8) | ((d[p + 2] & 0xFF) << 16) | ((d[p + 3] & 0xFF) << 24);
    }

    // ------------------------------------------------------------------ buffers & accessors

    private byte[] buffer(int i) throws IOException {
        if (i < 0 || i >= bufferCache.length) throw new IOException("Bad buffer index " + i);
        if (bufferCache[i] == null) {
            JsonObject b = at("buffers", i);
            String uri = gets(b, "uri", null);
            if (uri == null) {
                if (bin == null) throw new IOException("Buffer " + i + " has no data (missing BIN chunk)");
                bufferCache[i] = bin;
            } else {
                bufferCache[i] = readUri(uri);
            }
        }
        return bufferCache[i];
    }

    private byte[] readUri(String uri) throws IOException {
        if (uri.startsWith("data:")) {
            int comma = uri.indexOf(',');
            if (comma < 0) throw new IOException("Bad data URI");
            return Base64.getDecoder().decode(uri.substring(comma + 1));
        }
        if (dir == null) throw new IOException("External resource '" + uri + "' cannot be resolved");
        Path base = dir.toAbsolutePath().normalize();
        Path p = base.resolve(URLDecoder.decode(uri, StandardCharsets.UTF_8)).normalize();
        if (!p.startsWith(base)) throw new IOException("Resource path escapes the model folder: " + uri);
        return Files.readAllBytes(p);
    }

    private static int numComps(String type) {
        switch (type) {
            case "SCALAR": return 1;
            case "VEC2": return 2;
            case "VEC3": return 3;
            case "VEC4":
            case "MAT2": return 4;
            case "MAT3": return 9;
            case "MAT4": return 16;
            default: return 1;
        }
    }

    private static int compSize(int ct) {
        switch (ct) {
            case 5120:
            case 5121: return 1;
            case 5122:
            case 5123: return 2;
            default: return 4;
        }
    }

    private static float fcomp(byte[] d, int p, int ct, boolean norm) {
        switch (ct) {
            case 5126: return Float.intBitsToFloat(le32(d, p));
            case 5120: { int v = d[p]; return norm ? Math.max(v / 127f, -1f) : v; }
            case 5121: { int v = d[p] & 0xFF; return norm ? v / 255f : v; }
            case 5122: { int v = (short) ((d[p] & 0xFF) | (d[p + 1] << 8)); return norm ? Math.max(v / 32767f, -1f) : v; }
            case 5123: { int v = (d[p] & 0xFF) | ((d[p + 1] & 0xFF) << 8); return norm ? v / 65535f : v; }
            case 5125: return (float) (le32(d, p) & 0xFFFFFFFFL);
            default: return 0f;
        }
    }

    private static int icomp(byte[] d, int p, int ct) {
        switch (ct) {
            case 5120: return d[p];
            case 5121: return d[p] & 0xFF;
            case 5122: return (short) ((d[p] & 0xFF) | (d[p + 1] << 8));
            case 5123: return (d[p] & 0xFF) | ((d[p + 1] & 0xFF) << 8);
            case 5125: return le32(d, p);
            case 5126: return (int) Float.intBitsToFloat(le32(d, p));
            default: return 0;
        }
    }

    private float[] readFloats(int ai) throws IOException {
        JsonObject a = at("accessors", ai);
        int count = geti(a, "count", 0);
        int ct = geti(a, "componentType", 5126);
        int nc = numComps(gets(a, "type", "SCALAR"));
        boolean norm = getb(a, "normalized", false);
        float[] out = new float[count * nc];
        if (a.has("bufferView")) {
            JsonObject bv = at("bufferViews", geti(a, "bufferView", 0));
            byte[] d = buffer(geti(bv, "buffer", 0));
            int base = geti(bv, "byteOffset", 0) + geti(a, "byteOffset", 0);
            int cs = compSize(ct);
            int stride = geti(bv, "byteStride", 0);
            if (stride == 0) stride = cs * nc;
            for (int i = 0; i < count; i++) {
                int p = base + i * stride;
                for (int c = 0; c < nc; c++) out[i * nc + c] = fcomp(d, p + c * cs, ct, norm);
            }
        }
        JsonObject sp = geto(a, "sparse");
        if (sp != null) {
            int sc = geti(sp, "count", 0);
            int[] idx = readSparseIndices(geto(sp, "indices"), sc);
            JsonObject vals = geto(sp, "values");
            JsonObject bv = at("bufferViews", geti(vals, "bufferView", 0));
            byte[] d = buffer(geti(bv, "buffer", 0));
            int base = geti(bv, "byteOffset", 0) + geti(vals, "byteOffset", 0);
            int cs = compSize(ct);
            for (int i = 0; i < sc; i++) {
                for (int c = 0; c < nc; c++) {
                    out[idx[i] * nc + c] = fcomp(d, base + (i * nc + c) * cs, ct, norm);
                }
            }
        }
        return out;
    }

    private int[] readSparseIndices(JsonObject ind, int count) throws IOException {
        JsonObject bv = at("bufferViews", geti(ind, "bufferView", 0));
        byte[] d = buffer(geti(bv, "buffer", 0));
        int base = geti(bv, "byteOffset", 0) + geti(ind, "byteOffset", 0);
        int ct = geti(ind, "componentType", 5125);
        int cs = compSize(ct);
        int[] r = new int[count];
        for (int i = 0; i < count; i++) r[i] = icomp(d, base + i * cs, ct);
        return r;
    }

    private int[] readInts(int ai) throws IOException {
        JsonObject a = at("accessors", ai);
        int count = geti(a, "count", 0);
        int ct = geti(a, "componentType", 5125);
        int nc = numComps(gets(a, "type", "SCALAR"));
        int[] out = new int[count * nc];
        if (a.has("bufferView")) {
            JsonObject bv = at("bufferViews", geti(a, "bufferView", 0));
            byte[] d = buffer(geti(bv, "buffer", 0));
            int base = geti(bv, "byteOffset", 0) + geti(a, "byteOffset", 0);
            int cs = compSize(ct);
            int stride = geti(bv, "byteStride", 0);
            if (stride == 0) stride = cs * nc;
            for (int i = 0; i < count; i++) {
                int p = base + i * stride;
                for (int c = 0; c < nc; c++) out[i * nc + c] = icomp(d, p + c * cs, ct);
            }
        }
        JsonObject sp = geto(a, "sparse");
        if (sp != null) {
            int sc = geti(sp, "count", 0);
            int[] idx = readSparseIndices(geto(sp, "indices"), sc);
            JsonObject vals = geto(sp, "values");
            JsonObject bv = at("bufferViews", geti(vals, "bufferView", 0));
            byte[] d = buffer(geti(bv, "buffer", 0));
            int base = geti(bv, "byteOffset", 0) + geti(vals, "byteOffset", 0);
            int cs = compSize(ct);
            for (int i = 0; i < sc; i++) {
                for (int c = 0; c < nc; c++) out[idx[i] * nc + c] = icomp(d, base + (i * nc + c) * cs, ct);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ textures & materials

    private Texture.Image image(int i) {
        if (i < 0 || i >= imageCache.length) return null;
        if (imageCache[i] != null) return imageCache[i];
        try {
            JsonObject im = at("images", i);
            byte[] bytes;
            if (im.has("bufferView")) {
                JsonObject bv = at("bufferViews", geti(im, "bufferView", 0));
                byte[] d = buffer(geti(bv, "buffer", 0));
                int off = geti(bv, "byteOffset", 0);
                bytes = Arrays.copyOfRange(d, off, off + geti(bv, "byteLength", 0));
            } else {
                bytes = readUri(gets(im, "uri", ""));
            }
            BufferedImage bi = ImageIO.read(new ByteArrayInputStream(bytes));
            if (bi == null) {
                warnings.add("Image " + i + " has an unsupported format (" + gets(im, "mimeType", "?") + "); ignored");
                return null;
            }
            int w = bi.getWidth(), h = bi.getHeight();
            int[] argb = bi.getRGB(0, 0, w, h, null, 0, w);
            imageCache[i] = Texture.Image.fromArgb(argb, w, h, maxTex);
        } catch (IOException | RuntimeException e) {
            warnings.add("Image " + i + " could not be decoded: " + e.getMessage());
        }
        return imageCache[i];
    }

    private Texture texture(int ti) {
        if (ti < 0 || ti >= textureCache.length) return null;
        if (textureCache[ti] != null) return textureCache[ti];
        try {
            JsonObject t = at("textures", ti);
            Texture.Image im = image(geti(t, "source", -1));
            if (im == null) return null;
            int wrapS = Texture.REPEAT, wrapT = Texture.REPEAT;
            boolean nearest = false;
            if (t.has("sampler")) {
                JsonObject s = at("samplers", geti(t, "sampler", 0));
                wrapS = geti(s, "wrapS", Texture.REPEAT);
                wrapT = geti(s, "wrapT", Texture.REPEAT);
                nearest = geti(s, "magFilter", 9729) == 9728;
            }
            textureCache[ti] = new Texture(im, wrapS, wrapT, nearest);
        } catch (IOException e) {
            warnings.add("Texture " + ti + ": " + e.getMessage());
        }
        return textureCache[ti];
    }

    private float[] uvTransform(JsonObject texInfo) {
        JsonObject ext = geto(geto(texInfo, "extensions"), "KHR_texture_transform");
        if (ext == null) return null;
        float[] off = getfa(ext, "offset", new float[]{0, 0});
        float[] sc = getfa(ext, "scale", new float[]{1, 1});
        float rot = getf(ext, "rotation", 0f);
        float c = (float) Math.cos(rot), s = (float) Math.sin(rot);
        return new float[]{c * sc[0], s * sc[1], off[0], -s * sc[0], c * sc[1], off[1]};
    }

    private GlbModel.Material material(JsonObject m) {
        GlbModel.Material r = new GlbModel.Material();
        r.name = gets(m, "name", "material");
        r.metallic = 1f;
        r.roughness = 1f;
        JsonObject pbr = geto(m, "pbrMetallicRoughness");
        if (pbr != null) {
            r.baseColor = getfa(pbr, "baseColorFactor", r.baseColor);
            r.metallic = getf(pbr, "metallicFactor", 1f);
            r.roughness = getf(pbr, "roughnessFactor", 1f);
            JsonObject bt = geto(pbr, "baseColorTexture");
            if (bt != null) {
                r.baseTex = texture(geti(bt, "index", -1));
                r.baseUvXf = uvTransform(bt);
            }
            JsonObject mr = geto(pbr, "metallicRoughnessTexture");
            if (mr != null) r.mrTex = texture(geti(mr, "index", -1));
        }
        JsonObject ext = geto(m, "extensions");
        JsonObject sg = geto(ext, "KHR_materials_pbrSpecularGlossiness");
        if (sg != null && pbr == null) {
            r.baseColor = getfa(sg, "diffuseFactor", r.baseColor);
            JsonObject dt = geto(sg, "diffuseTexture");
            if (dt != null) {
                r.baseTex = texture(geti(dt, "index", -1));
                r.baseUvXf = uvTransform(dt);
            }
            r.metallic = 0f;
            r.roughness = 1f - getf(sg, "glossinessFactor", 1f);
        }
        r.emissive = getfa(m, "emissiveFactor", r.emissive);
        JsonObject es = geto(ext, "KHR_materials_emissive_strength");
        if (es != null) {
            float k = getf(es, "emissiveStrength", 1f);
            r.emissive = new float[]{r.emissive[0] * k, r.emissive[1] * k, r.emissive[2] * k};
        }
        JsonObject et = geto(m, "emissiveTexture");
        if (et != null) r.emissiveTex = texture(geti(et, "index", -1));
        String am = gets(m, "alphaMode", "OPAQUE");
        r.alphaMode = am.equals("MASK") ? GlbModel.ALPHA_MASK : am.equals("BLEND") ? GlbModel.ALPHA_BLEND : GlbModel.ALPHA_OPAQUE;
        r.alphaCutoff = r.alphaMode == GlbModel.ALPHA_BLEND ? 0.5f : getf(m, "alphaCutoff", 0.5f);
        r.doubleSided = getb(m, "doubleSided", false);
        r.unlit = ext != null && ext.has("KHR_materials_unlit");
        if (r.alphaMode != GlbModel.ALPHA_OPAQUE && r.baseTex == null && r.baseColor[3] >= r.alphaCutoff) {
            r.alphaMode = GlbModel.ALPHA_OPAQUE;
        }
        return r;
    }

    // ------------------------------------------------------------------ geometry

    private static final class Prim {
        float[] pos, nrm, uv, col, weights;
        int[] joints, idx;
        int mat;
        float[][] mpos, mnrm;
    }

    private static float[] expand(float[] src, int comps, int[] idx) {
        if (src == null) return null;
        float[] r = new float[idx.length * comps];
        for (int i = 0; i < idx.length; i++) System.arraycopy(src, idx[i] * comps, r, i * comps, comps);
        return r;
    }

    private static int[] expandI(int[] src, int comps, int[] idx) {
        if (src == null) return null;
        int[] r = new int[idx.length * comps];
        for (int i = 0; i < idx.length; i++) System.arraycopy(src, idx[i] * comps, r, i * comps, comps);
        return r;
    }

    private Prim primitive(JsonObject p, int materialCount) throws IOException {
        JsonObject at = geto(p, "attributes");
        if (at == null || !at.has("POSITION")) return null;
        int mode = geti(p, "mode", 4);
        if (mode < 4) return null; // points / lines are not rendered
        Prim r = new Prim();
        r.pos = readFloats(geti(at, "POSITION", 0));
        int n = r.pos.length / 3;
        if (at.has("NORMAL")) r.nrm = readFloats(geti(at, "NORMAL", 0));
        if (at.has("TEXCOORD_0")) r.uv = readFloats(geti(at, "TEXCOORD_0", 0));
        if (at.has("COLOR_0")) {
            JsonObject ca = at("accessors", geti(at, "COLOR_0", 0));
            int nc = numComps(gets(ca, "type", "VEC4"));
            float[] c = readFloats(geti(at, "COLOR_0", 0));
            r.col = new float[n * 4];
            for (int i = 0; i < n; i++) {
                r.col[i * 4] = c[i * nc];
                r.col[i * 4 + 1] = c[i * nc + 1];
                r.col[i * 4 + 2] = c[i * nc + 2];
                r.col[i * 4 + 3] = nc == 4 ? c[i * nc + 3] : 1f;
            }
        }
        if (at.has("JOINTS_0") && at.has("WEIGHTS_0")) {
            r.joints = readInts(geti(at, "JOINTS_0", 0));
            r.weights = readFloats(geti(at, "WEIGHTS_0", 0));
        }
        int[] raw;
        if (p.has("indices")) raw = readInts(geti(p, "indices", 0));
        else {
            raw = new int[n];
            for (int i = 0; i < n; i++) raw[i] = i;
        }
        r.idx = toTriangles(raw, mode);
        for (int v : r.idx) if (v < 0 || v >= n) throw new IOException("Index out of range in primitive");
        r.mat = p.has("material") ? geti(p, "material", -1) : -1;
        if (r.mat >= materialCount) r.mat = -1;

        JsonArray targets = arr(p, "targets");
        if (targets.size() > 0) {
            r.mpos = new float[targets.size()][];
            r.mnrm = new float[targets.size()][];
            for (int t = 0; t < targets.size(); t++) {
                JsonObject to = targets.get(t).getAsJsonObject();
                r.mpos[t] = to.has("POSITION") ? readFloats(geti(to, "POSITION", 0)) : new float[n * 3];
                r.mnrm[t] = to.has("NORMAL") ? readFloats(geti(to, "NORMAL", 0)) : null;
            }
        }
        if (r.nrm == null) {
            // Flat shading requires unwelded vertices.
            int[] ix = r.idx;
            r.pos = expand(r.pos, 3, ix);
            r.uv = expand(r.uv, 2, ix);
            r.col = expand(r.col, 4, ix);
            r.joints = expandI(r.joints, 4, ix);
            r.weights = expand(r.weights, 4, ix);
            if (r.mpos != null) {
                for (int t = 0; t < r.mpos.length; t++) {
                    r.mpos[t] = expand(r.mpos[t], 3, ix);
                    r.mnrm[t] = expand(r.mnrm[t], 3, ix);
                }
            }
            n = ix.length;
            r.idx = new int[n];
            for (int i = 0; i < n; i++) r.idx[i] = i;
            r.nrm = new float[n * 3];
            for (int t = 0; t + 2 < n; t += 3) {
                float ax = r.pos[(t + 1) * 3] - r.pos[t * 3], ay = r.pos[(t + 1) * 3 + 1] - r.pos[t * 3 + 1], az = r.pos[(t + 1) * 3 + 2] - r.pos[t * 3 + 2];
                float bx = r.pos[(t + 2) * 3] - r.pos[t * 3], by = r.pos[(t + 2) * 3 + 1] - r.pos[t * 3 + 1], bz = r.pos[(t + 2) * 3 + 2] - r.pos[t * 3 + 2];
                float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
                float l = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
                if (l > 0) { nx /= l; ny /= l; nz /= l; }
                for (int k = 0; k < 3; k++) {
                    r.nrm[(t + k) * 3] = nx;
                    r.nrm[(t + k) * 3 + 1] = ny;
                    r.nrm[(t + k) * 3 + 2] = nz;
                }
            }
        }
        if (r.weights != null) {
            // Normalise weights so skinning never shrinks geometry towards the origin.
            for (int i = 0; i < n; i++) {
                float s = r.weights[i * 4] + r.weights[i * 4 + 1] + r.weights[i * 4 + 2] + r.weights[i * 4 + 3];
                if (s > 1e-6f) {
                    for (int k = 0; k < 4; k++) r.weights[i * 4 + k] /= s;
                }
            }
        }
        return r;
    }

    private static int[] toTriangles(int[] raw, int mode) {
        if (mode == 4) return raw.length % 3 == 0 ? raw : Arrays.copyOf(raw, raw.length - raw.length % 3);
        int n = raw.length;
        if (n < 3) return new int[0];
        int[] out = new int[(n - 2) * 3];
        int o = 0;
        if (mode == 5) {
            for (int i = 0; i + 2 < n; i++) {
                if ((i & 1) == 0) { out[o++] = raw[i]; out[o++] = raw[i + 1]; out[o++] = raw[i + 2]; }
                else { out[o++] = raw[i + 1]; out[o++] = raw[i]; out[o++] = raw[i + 2]; }
            }
        } else {
            for (int i = 1; i + 1 < n; i++) { out[o++] = raw[0]; out[o++] = raw[i]; out[o++] = raw[i + 1]; }
        }
        return out;
    }

    // ------------------------------------------------------------------ top-level build

    private GlbModel build() throws IOException {
        GlbModel m = new GlbModel();

        // materials (+ default)
        JsonArray mats = arr("materials");
        m.materials = new GlbModel.Material[mats.size() + 1];
        for (int i = 0; i < mats.size(); i++) m.materials[i] = material(mats.get(i).getAsJsonObject());
        GlbModel.Material def = new GlbModel.Material();
        def.baseColor = new float[]{0.8f, 0.8f, 0.8f, 1f};
        m.materials[mats.size()] = def;
        int defMat = mats.size();

        // nodes
        JsonArray na = arr("nodes");
        int nn = na.size();
        m.nodes = new GlbModel.Node[nn];
        for (int i = 0; i < nn; i++) {
            JsonObject o = na.get(i).getAsJsonObject();
            GlbModel.Node n = new GlbModel.Node();
            n.name = gets(o, "name", "node" + i);
            n.mesh = geti(o, "mesh", -1);
            n.skin = geti(o, "skin", -1);
            double[] mat = getda(o, "matrix", null);
            if (mat != null && mat.length == 16) n.matrix = mat;
            n.t = getda(o, "translation", n.t);
            n.r = getda(o, "rotation", n.r);
            n.s = getda(o, "scale", n.s);
            n.weights = getfa(o, "weights", null);
            JsonArray ch = arr(o, "children");
            n.children = new int[ch.size()];
            for (int k = 0; k < ch.size(); k++) n.children[k] = ch.get(k).getAsInt();
            m.nodes[i] = n;
        }
        for (int i = 0; i < nn; i++) {
            for (int c : m.nodes[i].children) {
                if (c >= 0 && c < nn) m.nodes[c].parent = i;
            }
        }
        ArrayList<Integer> order = new ArrayList<>();
        for (int i = 0; i < nn; i++) if (m.nodes[i].parent < 0) dfs(m, i, order, 0);
        m.nodeOrder = order.stream().mapToInt(Integer::intValue).toArray();

        // skins
        JsonArray sa = arr("skins");
        m.skins = new GlbModel.Skin[sa.size()];
        for (int i = 0; i < sa.size(); i++) {
            JsonObject o = sa.get(i).getAsJsonObject();
            GlbModel.Skin s = new GlbModel.Skin();
            JsonArray j = arr(o, "joints");
            s.joints = new int[j.size()];
            for (int k = 0; k < j.size(); k++) s.joints[k] = j.get(k).getAsInt();
            s.ibm = new double[s.joints.length * 16];
            if (o.has("inverseBindMatrices")) {
                float[] f = readFloats(geti(o, "inverseBindMatrices", 0));
                for (int k = 0; k < Math.min(f.length, s.ibm.length); k++) s.ibm[k] = f[k];
            } else {
                for (int k = 0; k < s.joints.length; k++) {
                    s.ibm[k * 16] = s.ibm[k * 16 + 5] = s.ibm[k * 16 + 10] = s.ibm[k * 16 + 15] = 1;
                }
            }
            m.skins[i] = s;
        }

        // meshes -> primitives
        JsonArray ma = arr("meshes");
        Prim[][] meshPrims = new Prim[ma.size()][];
        float[][] meshWeights = new float[ma.size()][];
        for (int i = 0; i < ma.size(); i++) {
            JsonObject mo = ma.get(i).getAsJsonObject();
            JsonArray ps = arr(mo, "primitives");
            ArrayList<Prim> list = new ArrayList<>();
            for (JsonElement pe : ps) {
                Prim p = primitive(pe.getAsJsonObject(), mats.size());
                if (p != null) list.add(p);
            }
            meshPrims[i] = list.toArray(new Prim[0]);
            meshWeights[i] = getfa(mo, "weights", null);
        }

        // scene roots
        ArrayList<Integer> roots = new ArrayList<>();
        JsonArray scenes = arr("scenes");
        if (scenes.size() > 0) {
            int si = Math.max(0, Math.min(scenes.size() - 1, geti(root, "scene", 0)));
            for (JsonElement e : arr(scenes.get(si).getAsJsonObject(), "nodes")) roots.add(e.getAsInt());
        } else {
            for (int i = 0; i < nn; i++) if (m.nodes[i].parent < 0) roots.add(i);
        }
        ArrayList<Integer> reach = new ArrayList<>();
        for (int r : roots) if (r >= 0 && r < nn) dfs(m, r, reach, 0);

        // draw items
        ArrayList<GlbModel.DrawItem> items = new ArrayList<>();
        long totalV = 0;
        int totalT = 0;
        boolean anyCol = false;
        for (int ni : reach) {
            GlbModel.Node node = m.nodes[ni];
            if (node.mesh < 0 || node.mesh >= meshPrims.length) continue;
            for (Prim p : meshPrims[node.mesh]) {
                GlbModel.DrawItem di = new GlbModel.DrawItem();
                di.node = ni;
                di.skin = (p.joints != null && node.skin >= 0 && node.skin < m.skins.length) ? node.skin : -1;
                di.vCount = p.pos.length / 3;
                di.pos = p.pos;
                di.nrm = p.nrm;
                if (di.skin >= 0) {
                    di.joints = p.joints;
                    di.weights = p.weights;
                }
                if (p.mpos != null) {
                    di.morphPos = p.mpos;
                    di.morphNrm = p.mnrm;
                    float[] w = node.weights != null ? node.weights : meshWeights[node.mesh];
                    di.baseWeights = w != null ? w : new float[p.mpos.length];
                }
                di.vOff = (int) totalV;
                totalV += di.vCount;
                totalT += p.idx.length / 3;
                if (totalV > MAX_VERTICES) throw new IOException("Model is too large (more than " + MAX_VERTICES + " vertices)");
                if (p.col != null) anyCol = true;
                items.add(di);
                // stash primitive for the second pass
                primStash.add(p);
            }
        }
        m.items = items.toArray(new GlbModel.DrawItem[0]);
        m.vertexCount = (int) totalV;
        m.triCount = totalT;
        m.uv = new float[m.vertexCount * 2];
        m.col = anyCol ? new float[m.vertexCount * 4] : null;
        if (anyCol) Arrays.fill(m.col, 1f);
        m.tri = new int[totalT * 3];
        m.triMat = new int[totalT];
        int to = 0;
        for (int i = 0; i < m.items.length; i++) {
            GlbModel.DrawItem di = m.items[i];
            Prim p = primStash.get(i);
            if (p.uv != null) System.arraycopy(p.uv, 0, m.uv, di.vOff * 2, Math.min(p.uv.length, di.vCount * 2));
            if (p.col != null) System.arraycopy(p.col, 0, m.col, di.vOff * 4, di.vCount * 4);
            int mat = p.mat >= 0 ? p.mat : defMat;
            for (int t = 0; t < p.idx.length / 3; t++) {
                m.tri[to * 3] = p.idx[t * 3] + di.vOff;
                m.tri[to * 3 + 1] = p.idx[t * 3 + 1] + di.vOff;
                m.tri[to * 3 + 2] = p.idx[t * 3 + 2] + di.vOff;
                m.triMat[to] = mat;
                to++;
            }
        }
        primStash.clear();

        // animations
        JsonArray aa = arr("animations");
        m.anims = new GlbModel.Anim[aa.size()];
        for (int i = 0; i < aa.size(); i++) m.anims[i] = animation(aa.get(i).getAsJsonObject(), i, nn);
        return m;
    }

    private final ArrayList<Prim> primStash = new ArrayList<>();

    private void dfs(GlbModel m, int n, List<Integer> out, int depth) {
        if (depth > 512) return;
        out.add(n);
        for (int c : m.nodes[n].children) if (c >= 0 && c < m.nodes.length) dfs(m, c, out, depth + 1);
    }

    private GlbModel.Anim animation(JsonObject o, int index, int nodeCount) throws IOException {
        GlbModel.Anim a = new GlbModel.Anim();
        a.name = gets(o, "name", "animation" + index);
        JsonArray samplers = arr(o, "samplers");
        ArrayList<GlbModel.Channel> chans = new ArrayList<>();
        for (JsonElement ce : arr(o, "channels")) {
            JsonObject c = ce.getAsJsonObject();
            JsonObject target = geto(c, "target");
            if (target == null || !target.has("node")) continue;
            int node = geti(target, "node", -1);
            if (node < 0 || node >= nodeCount) continue;
            String path = gets(target, "path", "");
            int pi;
            switch (path) {
                case "translation": pi = GlbModel.PATH_T; break;
                case "rotation": pi = GlbModel.PATH_R; break;
                case "scale": pi = GlbModel.PATH_S; break;
                case "weights": pi = GlbModel.PATH_W; break;
                default: continue;
            }
            int si = geti(c, "sampler", -1);
            if (si < 0 || si >= samplers.size()) continue;
            JsonObject s = samplers.get(si).getAsJsonObject();
            GlbModel.Channel ch = new GlbModel.Channel();
            ch.node = node;
            ch.path = pi;
            String interp = gets(s, "interpolation", "LINEAR");
            ch.interp = interp.equals("STEP") ? GlbModel.INTERP_STEP : interp.equals("CUBICSPLINE") ? GlbModel.INTERP_CUBIC : GlbModel.INTERP_LINEAR;
            ch.times = readFloats(geti(s, "input", 0));
            ch.values = readFloats(geti(s, "output", 0));
            int keys = ch.times.length;
            if (keys == 0) continue;
            int per = ch.interp == GlbModel.INTERP_CUBIC ? 3 : 1;
            ch.comps = pi == GlbModel.PATH_R ? 4 : pi == GlbModel.PATH_W ? ch.values.length / (keys * per) : 3;
            if (ch.comps <= 0 || ch.values.length < keys * per * ch.comps) continue;
            a.duration = Math.max(a.duration, ch.times[keys - 1]);
            chans.add(ch);
        }
        a.channels = chans.toArray(new GlbModel.Channel[0]);
        return a;
    }
}
