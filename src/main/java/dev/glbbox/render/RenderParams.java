package dev.glbbox.render;

/** Per-render quality and lighting parameters (a snapshot, safe to read from worker threads). */
public final class RenderParams {
    /** Supersampling factor per axis (1..4). */
    public int ss = 2;
    /** Fraction of the SS*SS samples that must be covered for a map pixel to be opaque. */
    public float edgeThreshold = 0.5f;
    public float mipBias = 0f;

    /** Ordered-dither strength by eye distance: near/far strengths with a linear ramp between the distances. */
    public float ditherNearDist = 1.5f, ditherFarDist = 6f, ditherNear = 0.10f, ditherFar = 0.65f;
    public float ditherScale = 1f;

    public float ambientSky = 0.50f, ambientGround = 0.28f;
    public float key = 0.62f, headlight = 0.18f, specular = 0.35f, exposure = 1.0f;
    /** Unit vector pointing towards the key light (box-local axes: +x east, +y up, +z south). */
    public float lx = -0.45f, ly = 0.80f, lz = -0.40f;

    /** Palette index used for pixels that no geometry covers, or -1 for transparent. */
    public int background = -1;
    public boolean specularEnabled = true;

    public RenderParams copy() {
        RenderParams p = new RenderParams();
        p.ss = ss;
        p.edgeThreshold = edgeThreshold;
        p.mipBias = mipBias;
        p.ditherNearDist = ditherNearDist;
        p.ditherFarDist = ditherFarDist;
        p.ditherNear = ditherNear;
        p.ditherFar = ditherFar;
        p.ditherScale = ditherScale;
        p.ambientSky = ambientSky;
        p.ambientGround = ambientGround;
        p.key = key;
        p.headlight = headlight;
        p.specular = specular;
        p.exposure = exposure;
        p.lx = lx; p.ly = ly; p.lz = lz;
        p.background = background;
        p.specularEnabled = specularEnabled;
        return p;
    }

    public void setLightDir(float x, float y, float z) {
        float l = (float) Math.sqrt(x * x + y * y + z * z);
        if (l < 1e-6f) { x = 0; y = 1; z = 0; l = 1; }
        lx = x / l; ly = y / l; lz = z / l;
    }
}
