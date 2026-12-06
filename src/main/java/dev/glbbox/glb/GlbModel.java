package dev.glbbox.glb;

/** Immutable, flattened glTF model: scene graph, animations and one global vertex/triangle pool. */
public final class GlbModel {
    public String name = "model";
    /** Non-fatal problems found while loading (unsupported image formats etc.). */
    public final java.util.List<String> warnings = new java.util.ArrayList<>();

    public Node[] nodes = new Node[0];
    /** Parents-before-children ordering of every node. */
    public int[] nodeOrder = new int[0];
    public Skin[] skins = new Skin[0];
    public Anim[] anims = new Anim[0];
    /** Last entry is the default material used by primitives without one. */
    public Material[] materials = new Material[0];
    public DrawItem[] items = new DrawItem[0];

    public int vertexCount;
    public int triCount;
    /** Static per-vertex attributes of the global pool. */
    public float[] uv = new float[0];
    /** RGBA vertex colour (4 per vertex) or null if no primitive has COLOR_0. */
    public float[] col;
    /** Global triangle indices (3 per triangle) and material per triangle. */
    public int[] tri = new int[0];
    public int[] triMat = new int[0];

    public static final class Node {
        public String name;
        public int parent = -1;
        public int[] children = new int[0];
        public int mesh = -1;
        public int skin = -1;
        public double[] t = {0, 0, 0};
        public double[] r = {0, 0, 0, 1};
        public double[] s = {1, 1, 1};
        /** Non-null when the node was authored with a matrix. */
        public double[] matrix;
        public float[] weights;
    }

    public static final class Skin {
        public int[] joints = new int[0];
        /** Inverse bind matrices, 16 doubles per joint. */
        public double[] ibm = new double[0];
    }

    public static final int PATH_T = 0, PATH_R = 1, PATH_S = 2, PATH_W = 3;
    public static final int INTERP_LINEAR = 0, INTERP_STEP = 1, INTERP_CUBIC = 2;

    public static final class Channel {
        public int node;
        public int path;
        public int interp;
        public float[] times = new float[0];
        public float[] values = new float[0];
        /** Components per key (3, 4 or number of morph targets). */
        public int comps;
    }

    public static final class Anim {
        public String name;
        public Channel[] channels = new Channel[0];
        public double duration;
    }

    public static final int ALPHA_OPAQUE = 0, ALPHA_MASK = 1, ALPHA_BLEND = 2;

    public static final class Material {
        public String name = "default";
        public float[] baseColor = {1, 1, 1, 1};
        public Texture baseTex;
        public float[] baseUvXf;       // 2x3 affine (a,b,tx,c,d,ty) or null
        public float metallic = 0f;
        public float roughness = 0.8f;
        public Texture mrTex;          // G=roughness, B=metallic
        public float[] emissive = {0, 0, 0};
        public Texture emissiveTex;
        public int alphaMode = ALPHA_OPAQUE;
        public float alphaCutoff = 0.5f;
        public boolean doubleSided;
        public boolean unlit;

        public boolean needsAlphaTest() {
            return alphaMode != ALPHA_OPAQUE;
        }
    }

    public static final class DrawItem {
        public int node;
        public int skin = -1;
        public int vOff;
        public int vCount;
        public float[] pos;
        public float[] nrm;
        /** 4 joint indices and 4 weights per vertex, or null. */
        public int[] joints;
        public float[] weights;
        public float[][] morphPos;
        public float[][] morphNrm;
        public float[] baseWeights;
    }

    public double maxAnimDuration() {
        double d = 0;
        for (Anim a : anims) d = Math.max(d, a.duration);
        return d;
    }

    public int findAnim(String n) {
        if (n == null) return -1;
        for (int i = 0; i < anims.length; i++) {
            if (n.equalsIgnoreCase(anims[i].name)) return i;
        }
        try {
            int idx = Integer.parseInt(n);
            if (idx >= 0 && idx < anims.length) return idx;
        } catch (NumberFormatException ignored) {
        }
        return -1;
    }
}
