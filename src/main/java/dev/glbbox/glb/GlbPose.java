package dev.glbbox.glb;

/**
 * Evaluates a model's animation at a point in time and writes world-space (placement-transformed)
 * vertex positions and normals for the whole global vertex pool. Not thread-safe; one instance per box.
 */
public final class GlbPose {
    private final GlbModel m;
    private final int nn;
    private final double[] lt, lr, ls;
    private final float[][] lw;
    private final boolean[] animated;
    private final double[][] global;
    private final double[] local = new double[16];
    private final double[] pm = new double[16];
    private final float[][] skinMats;
    private final boolean[] skinDone;
    private final float[] nm = new float[9];
    private final double[] tmpV = new double[4];
    private float[] boundsPos;

    public GlbPose(GlbModel model) {
        this.m = model;
        this.nn = model.nodes.length;
        lt = new double[nn * 3];
        lr = new double[nn * 4];
        ls = new double[nn * 3];
        lw = new float[nn][];
        animated = new boolean[nn];
        global = new double[nn][16];
        skinMats = new float[model.skins.length][];
        for (int i = 0; i < model.skins.length; i++) skinMats[i] = new float[model.skins[i].joints.length * 12];
        skinDone = new boolean[model.skins.length];
        for (GlbModel.Anim a : model.anims) for (GlbModel.Channel c : a.channels) animated[c.node] = true;
    }

    private void resetLocals() {
        for (int i = 0; i < nn; i++) {
            GlbModel.Node n = m.nodes[i];
            System.arraycopy(n.t, 0, lt, i * 3, 3);
            System.arraycopy(n.r, 0, lr, i * 4, 4);
            System.arraycopy(n.s, 0, ls, i * 3, 3);
            if (n.weights != null) {
                if (lw[i] == null || lw[i].length != n.weights.length) lw[i] = new float[n.weights.length];
                System.arraycopy(n.weights, 0, lw[i], 0, n.weights.length);
            } else {
                lw[i] = null;
            }
        }
    }

    private void applyAnim(GlbModel.Anim a, double t) {
        for (GlbModel.Channel c : a.channels) {
            float[] times = c.times;
            int keys = times.length;
            int i0, i1;
            float f;
            if (t <= times[0] || keys == 1) { i0 = i1 = 0; f = 0; }
            else if (t >= times[keys - 1]) { i0 = i1 = keys - 1; f = 0; }
            else {
                int lo = 0, hi = keys - 1;
                while (hi - lo > 1) {
                    int mid = (lo + hi) >>> 1;
                    if (times[mid] <= t) lo = mid; else hi = mid;
                }
                i0 = lo;
                i1 = lo + 1;
                f = (float) ((t - times[i0]) / (times[i1] - times[i0]));
            }
            int cn = c.comps;
            float[] v = c.values;
            double[] out = tmpV;
            float[] wout = null;
            if (c.path == GlbModel.PATH_W) {
                if (lw[c.node] == null || lw[c.node].length != cn) lw[c.node] = new float[cn];
                wout = lw[c.node];
            }
            for (int k = 0; k < cn; k++) {
                double r;
                switch (c.interp) {
                    case GlbModel.INTERP_STEP:
                        r = v[i0 * cn + k];
                        break;
                    case GlbModel.INTERP_CUBIC: {
                        double p0 = v[(i0 * 3 + 1) * cn + k], p1 = v[(i1 * 3 + 1) * cn + k];
                        if (i0 == i1) { r = p0; break; }
                        double dt = times[i1] - times[i0];
                        double m0 = v[(i0 * 3 + 2) * cn + k] * dt, m1 = v[(i1 * 3) * cn + k] * dt;
                        double f2 = f * f, f3 = f2 * f;
                        r = (2 * f3 - 3 * f2 + 1) * p0 + (f3 - 2 * f2 + f) * m0 + (-2 * f3 + 3 * f2) * p1 + (f3 - f2) * m1;
                        break;
                    }
                    default:
                        r = v[i0 * cn + k];
                        if (i1 != i0 && c.path != GlbModel.PATH_R) r += (v[i1 * cn + k] - r) * f;
                        break;
                }
                if (k < 4) out[k] = r;
                if (wout != null) wout[k] = (float) r;
            }
            if (c.path == GlbModel.PATH_R) {
                if (c.interp == GlbModel.INTERP_LINEAR && i1 != i0) {
                    slerp(v, i0 * 4, i1 * 4, f, out);
                }
                System.arraycopy(out, 0, lr, c.node * 4, 4);
            } else if (c.path == GlbModel.PATH_T) {
                System.arraycopy(out, 0, lt, c.node * 3, 3);
            } else if (c.path == GlbModel.PATH_S) {
                System.arraycopy(out, 0, ls, c.node * 3, 3);
            }
        }
    }

    private static void slerp(float[] v, int a, int b, float t, double[] out) {
        double ax = v[a], ay = v[a + 1], az = v[a + 2], aw = v[a + 3];
        double bx = v[b], by = v[b + 1], bz = v[b + 2], bw = v[b + 3];
        double dot = ax * bx + ay * by + az * bz + aw * bw;
        if (dot < 0) { bx = -bx; by = -by; bz = -bz; bw = -bw; dot = -dot; }
        double s0, s1;
        if (dot > 0.9995) {
            s0 = 1 - t;
            s1 = t;
        } else {
            double th = Math.acos(Math.min(1.0, dot));
            double sin = Math.sin(th);
            s0 = Math.sin((1 - t) * th) / sin;
            s1 = Math.sin(t * th) / sin;
        }
        out[0] = s0 * ax + s1 * bx;
        out[1] = s0 * ay + s1 * by;
        out[2] = s0 * az + s1 * bz;
        out[3] = s0 * aw + s1 * bw;
    }

    /**
     * @param anim      animation to apply (nullable = bind pose)
     * @param time      time in seconds (already looped/clamped by the caller)
     * @param placement model-space to output-space matrix (column-major)
     * @param outPos    receives 3 floats per vertex (length >= 3 * vertexCount)
     * @param outNrm    receives 3 floats per vertex, normalised
     */
    public void evaluate(GlbModel.Anim anim, double time, double[] placement, float[] outPos, float[] outNrm) {
        resetLocals();
        if (anim != null) applyAnim(anim, time);
        double[] t3 = new double[3];
        for (int idx = 0; idx < m.nodeOrder.length; idx++) {
            int ni = m.nodeOrder[idx];
            GlbModel.Node n = m.nodes[ni];
            if (n.matrix != null && !animated[ni]) {
                System.arraycopy(n.matrix, 0, local, 0, 16);
            } else {
                t3[0] = lt[ni * 3]; t3[1] = lt[ni * 3 + 1]; t3[2] = lt[ni * 3 + 2];
                double[] q = {lr[ni * 4], lr[ni * 4 + 1], lr[ni * 4 + 2], lr[ni * 4 + 3]};
                double[] s = {ls[ni * 3], ls[ni * 3 + 1], ls[ni * 3 + 2]};
                Mat4.trs(t3, q, s, local);
            }
            if (n.parent < 0) System.arraycopy(local, 0, global[ni], 0, 16);
            else Mat4.mul(global[n.parent], local, global[ni]);
        }
        java.util.Arrays.fill(skinDone, false);

        for (GlbModel.DrawItem it : m.items) {
            float[] w = null;
            if (it.morphPos != null) {
                float[] nw = lw[it.node];
                w = (nw != null && nw.length == it.morphPos.length) ? nw : it.baseWeights;
            }
            if (it.skin >= 0) {
                if (!skinDone[it.skin]) {
                    computeSkin(it.skin, placement);
                    skinDone[it.skin] = true;
                }
                skinItem(it, skinMats[it.skin], w, outPos, outNrm);
            } else {
                Mat4.mul(placement, global[it.node], pm);
                Mat4.normalMatrix(pm, nm);
                rigidItem(it, pm, nm, w, outPos, outNrm);
            }
        }
    }

    private void computeSkin(int si, double[] placement) {
        GlbModel.Skin s = m.skins[si];
        double[] a = new double[16], b = new double[16];
        for (int j = 0; j < s.joints.length; j++) {
            int jn = s.joints[j];
            System.arraycopy(s.ibm, j * 16, b, 0, 16);
            Mat4.mul(placement, global[jn], pm);
            Mat4.mul(pm, b, a);
            float[] o = skinMats[si];
            for (int r = 0; r < 3; r++) {
                for (int c = 0; c < 4; c++) o[j * 12 + r * 4 + c] = (float) a[c * 4 + r];
            }
        }
    }

    private void rigidItem(GlbModel.DrawItem it, double[] M, float[] N, float[] w, float[] outPos, float[] outNrm) {
        float m00 = (float) M[0], m10 = (float) M[1], m20 = (float) M[2];
        float m01 = (float) M[4], m11 = (float) M[5], m21 = (float) M[6];
        float m02 = (float) M[8], m12 = (float) M[9], m22 = (float) M[10];
        float tx = (float) M[12], ty = (float) M[13], tz = (float) M[14];
        for (int v = 0; v < it.vCount; v++) {
            float px = it.pos[v * 3], py = it.pos[v * 3 + 1], pz = it.pos[v * 3 + 2];
            float nx = it.nrm[v * 3], ny = it.nrm[v * 3 + 1], nz = it.nrm[v * 3 + 2];
            if (w != null) {
                for (int t = 0; t < w.length; t++) {
                    float wt = w[t];
                    if (wt == 0f) continue;
                    float[] mp = it.morphPos[t];
                    px += wt * mp[v * 3]; py += wt * mp[v * 3 + 1]; pz += wt * mp[v * 3 + 2];
                    float[] mn = it.morphNrm[t];
                    if (mn != null) { nx += wt * mn[v * 3]; ny += wt * mn[v * 3 + 1]; nz += wt * mn[v * 3 + 2]; }
                }
            }
            int o = (it.vOff + v) * 3;
            outPos[o] = m00 * px + m01 * py + m02 * pz + tx;
            outPos[o + 1] = m10 * px + m11 * py + m12 * pz + ty;
            outPos[o + 2] = m20 * px + m21 * py + m22 * pz + tz;
            float ox = N[0] * nx + N[1] * ny + N[2] * nz;
            float oy = N[3] * nx + N[4] * ny + N[5] * nz;
            float oz = N[6] * nx + N[7] * ny + N[8] * nz;
            float l = (float) Math.sqrt(ox * ox + oy * oy + oz * oz);
            if (l > 1e-12f) { l = 1f / l; ox *= l; oy *= l; oz *= l; }
            outNrm[o] = ox; outNrm[o + 1] = oy; outNrm[o + 2] = oz;
        }
    }

    private void skinItem(GlbModel.DrawItem it, float[] jm, float[] w, float[] outPos, float[] outNrm) {
        int[] J = it.joints;
        float[] W = it.weights;
        int jointCount = jm.length / 12;
        for (int v = 0; v < it.vCount; v++) {
            float px = it.pos[v * 3], py = it.pos[v * 3 + 1], pz = it.pos[v * 3 + 2];
            float nx = it.nrm[v * 3], ny = it.nrm[v * 3 + 1], nz = it.nrm[v * 3 + 2];
            if (w != null) {
                for (int t = 0; t < w.length; t++) {
                    float wt = w[t];
                    if (wt == 0f) continue;
                    float[] mp = it.morphPos[t];
                    px += wt * mp[v * 3]; py += wt * mp[v * 3 + 1]; pz += wt * mp[v * 3 + 2];
                    float[] mn = it.morphNrm[t];
                    if (mn != null) { nx += wt * mn[v * 3]; ny += wt * mn[v * 3 + 1]; nz += wt * mn[v * 3 + 2]; }
                }
            }
            float X = 0, Y = 0, Z = 0, NX = 0, NY = 0, NZ = 0, sum = 0;
            for (int k = 0; k < 4; k++) {
                float wt = W[v * 4 + k];
                if (wt == 0f) continue;
                int j = J[v * 4 + k];
                if (j < 0 || j >= jointCount) continue;
                int b = j * 12;
                X += wt * (jm[b] * px + jm[b + 1] * py + jm[b + 2] * pz + jm[b + 3]);
                Y += wt * (jm[b + 4] * px + jm[b + 5] * py + jm[b + 6] * pz + jm[b + 7]);
                Z += wt * (jm[b + 8] * px + jm[b + 9] * py + jm[b + 10] * pz + jm[b + 11]);
                NX += wt * (jm[b] * nx + jm[b + 1] * ny + jm[b + 2] * nz);
                NY += wt * (jm[b + 4] * nx + jm[b + 5] * ny + jm[b + 6] * nz);
                NZ += wt * (jm[b + 8] * nx + jm[b + 9] * ny + jm[b + 10] * nz);
                sum += wt;
            }
            int o = (it.vOff + v) * 3;
            if (sum <= 0f) {
                outPos[o] = px; outPos[o + 1] = py; outPos[o + 2] = pz;
                outNrm[o] = nx; outNrm[o + 1] = ny; outNrm[o + 2] = nz;
                continue;
            }
            float l = (float) Math.sqrt(NX * NX + NY * NY + NZ * NZ);
            if (l > 1e-12f) { l = 1f / l; NX *= l; NY *= l; NZ *= l; }
            outPos[o] = X; outPos[o + 1] = Y; outPos[o + 2] = Z;
            outNrm[o] = NX; outNrm[o + 1] = NY; outNrm[o + 2] = NZ;
        }
    }

    /**
     * Bounds in model space over the animation, sampled {@code samples} times. Returns
     * {minx, miny, minz, maxx, maxy, maxz, medianMinY, maxPoseWidthX, maxPoseWidthZ, maxPoseHeight}:
     * the first six are the union over all samples; medianMinY is the median of each sample's lowest point (where
     * the feet usually are); the last three are the largest size of any single pose (ignores travelling around).
     */
    public float[] bounds(GlbModel.Anim anim, int samples) {
        if (boundsPos == null) boundsPos = new float[Math.max(3, m.vertexCount * 3)];
        float[] nrmTmp = new float[boundsPos.length];
        float[] b = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE, 0f, 0f, 0f, 0f};
        double[] id = Mat4.identity();
        int n = anim == null || anim.duration <= 0 ? 1 : Math.max(1, samples);
        float[] mins = new float[n];
        for (int s = 0; s < n; s++) {
            double t = n == 1 ? 0 : anim.duration * s / (double) n;
            evaluate(anim, t, id, boundsPos, nrmTmp);
            float[] lo = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE};
            float[] hi = {-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
            for (int i = 0; i < m.vertexCount; i++) {
                for (int k = 0; k < 3; k++) {
                    float v = boundsPos[i * 3 + k];
                    if (v < lo[k]) lo[k] = v;
                    if (v > hi[k]) hi[k] = v;
                }
            }
            for (int k = 0; k < 3; k++) {
                if (lo[k] < b[k]) b[k] = lo[k];
                if (hi[k] > b[3 + k]) b[3 + k] = hi[k];
            }
            mins[s] = lo[1];
            b[7] = Math.max(b[7], hi[0] - lo[0]);
            b[8] = Math.max(b[8], hi[2] - lo[2]);
            b[9] = Math.max(b[9], hi[1] - lo[1]);
        }
        if (m.vertexCount == 0) return new float[]{-0.5f, -0.5f, -0.5f, 0.5f, 0.5f, 0.5f, -0.5f, 1f, 1f, 1f};
        java.util.Arrays.sort(mins);
        b[6] = mins[n / 2];
        return b;
    }
}
