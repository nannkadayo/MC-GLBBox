// GLBBox GPU tile renderer: OpenCL C port of dev.glbbox.render.TileRenderer.
//   raster  : one work item per (tile, triangle) entry; writes depth+triangle id into the visibility buffer
//             with a 64-bit atomic max (nearer = larger 1/depth; ties go to the lower triangle index, like the CPU).
//   resolve : one work item per map pixel; shades the SS*SS samples, box-filters, dithers, matches the palette.
// Keep the shading maths identical to TileRenderer.shade()/resolve() - the unit test compares both backends.

#pragma OPENCL EXTENSION cl_khr_int64_base_atomics : enable
#pragma OPENCL EXTENSION cl_khr_int64_extended_atomics : enable

#define TS 128
#define EPSV (-1e-5f)

typedef struct {
    __global const float* pos;
    __global const float* nrm;
    __global const float* uv;
    __global const float* col;
    __global const int* tri;
    __global const int* mat;
    __global const float* sx;
    __global const float* sy;
    __global const float* iw;
    __global const float* matf;   // 16 floats per material: base rgba, metallic, roughness, emissive rgb, alphaCutoff, uv xf (6)
    __global const int* mati;     // 8 ints per material: baseTex, mrTex, emissiveTex, alphaTest, unlit, hasUvXf, -, -
    __global const int* texi;     // 8 ints per texture: firstLevel, levels, wrapS, wrapT, nearest, width, height, -
    __global const int* lvli;     // 4 ints per mip level: byte offset, width, height, -
    __global const uchar* texdata;
    __global const float* srgb;   // 256-entry sRGB -> linear table
    __global const float* P;      // 0 ambSky 1 ambGround 2 key 3 head 4 spec 5 exposure 6-8 light dir 9 mipBias 10 edgeThreshold 11-13 eye
    __global const int* Q;        // 0 ss 1 hasCol 2 specEnabled 3 background palette index (0 = none)
} Sc;

#define SCENE_PARAMS \
    __global const float* pos, __global const float* nrm, __global const float* uv, __global const float* col, \
    __global const int* tri, __global const int* mat, __global const float* sx, __global const float* sy, \
    __global const float* iw, __global const float* matf, __global const int* mati, __global const int* texi, \
    __global const int* lvli, __global const uchar* texdata, __global const float* srgb, \
    __global const float* P, __global const int* Q

#define MAKE_SC Sc sc = { pos, nrm, uv, col, tri, mat, sx, sy, iw, matf, mati, texi, lvli, texdata, srgb, P, Q };

// ---------------------------------------------------------------------------------------------- textures

int wrapi(int i, int n, int mode) {
    if (mode == 33071) return i < 0 ? 0 : min(i, n - 1);                      // CLAMP
    if (mode == 33648) {                                                       // MIRROR
        int m = i % (2 * n);
        if (m < 0) m += 2 * n;
        return m < n ? m : 2 * n - 1 - m;
    }
    int m = i % n;                                                             // REPEAT
    return m < 0 ? m + n : m;
}

void tex_level(const Sc* s, int t, int lvl, float u, float v, float wgt, float* o) {
    int first = s->texi[t * 8];
    int wrapS = s->texi[t * 8 + 2], wrapT = s->texi[t * 8 + 3], nearest = s->texi[t * 8 + 4];
    int li = (first + lvl) * 4;
    int base = s->lvli[li], w = s->lvli[li + 1], h = s->lvli[li + 2];
    __global const uchar* d = s->texdata + base;
    float x = u * w - 0.5f, y = v * h - 0.5f;
    if (nearest != 0 && lvl == 0) {
        int xi = wrapi((int)floor(x + 0.5f), w, wrapS), yi = wrapi((int)floor(y + 0.5f), h, wrapT);
        int k = (yi * w + xi) * 4;
        o[0] += s->srgb[d[k]] * wgt;
        o[1] += s->srgb[d[k + 1]] * wgt;
        o[2] += s->srgb[d[k + 2]] * wgt;
        o[3] += (float)d[k + 3] * (1.0f / 255.0f) * wgt;
        return;
    }
    int x0 = (int)floor(x), y0 = (int)floor(y);
    float fx = x - x0, fy = y - y0;
    int xa = wrapi(x0, w, wrapS), xb = wrapi(x0 + 1, w, wrapS);
    int ya = wrapi(y0, h, wrapT), yb = wrapi(y0 + 1, h, wrapT);
    int k00 = (ya * w + xa) * 4, k10 = (ya * w + xb) * 4, k01 = (yb * w + xa) * 4, k11 = (yb * w + xb) * 4;
    float w00 = (1 - fx) * (1 - fy) * wgt, w10 = fx * (1 - fy) * wgt, w01 = (1 - fx) * fy * wgt, w11 = fx * fy * wgt;
    o[0] += s->srgb[d[k00]] * w00 + s->srgb[d[k10]] * w10 + s->srgb[d[k01]] * w01 + s->srgb[d[k11]] * w11;
    o[1] += s->srgb[d[k00 + 1]] * w00 + s->srgb[d[k10 + 1]] * w10 + s->srgb[d[k01 + 1]] * w01 + s->srgb[d[k11 + 1]] * w11;
    o[2] += s->srgb[d[k00 + 2]] * w00 + s->srgb[d[k10 + 2]] * w10 + s->srgb[d[k01 + 2]] * w01 + s->srgb[d[k11 + 2]] * w11;
    o[3] += ((float)d[k00 + 3] * w00 + (float)d[k10 + 3] * w10 + (float)d[k01 + 3] * w01 + (float)d[k11 + 3] * w11) * (1.0f / 255.0f);
}

void tex_sample(const Sc* s, int t, float u, float v, float lod, float* o) {
    int maxL = s->texi[t * 8 + 1] - 1;
    o[0] = o[1] = o[2] = o[3] = 0.0f;
    if (lod <= 0.0f || maxL == 0) { tex_level(s, t, 0, u, v, 1.0f, o); return; }
    if (lod >= (float)maxL) { tex_level(s, t, maxL, u, v, 1.0f, o); return; }
    int l0 = (int)lod;
    float f = lod - (float)l0;
    tex_level(s, t, l0, u, v, 1.0f - f, o);
    if (f > 0.0f) tex_level(s, t, l0 + 1, u, v, f, o);
}

float log2fast(float x) {
    return (float)as_int(x) * 1.1920929E-7f - 126.94269504f;
}

float clamp01f(float x) {
    return x < 0.0f ? 0.0f : (x > 1.0f ? 1.0f : x);
}

// ---------------------------------------------------------------------------------------------- alpha test

int alpha_pass(const Sc* s, int t, float px, float py, float ox, float oy, float ssf) {
    int i0 = s->tri[t * 3], i1 = s->tri[t * 3 + 1], i2 = s->tri[t * 3 + 2];
    float X0 = (s->sx[i0] - ox) * ssf, Y0 = (s->sy[i0] - oy) * ssf;
    float X1 = (s->sx[i1] - ox) * ssf, Y1 = (s->sy[i1] - oy) * ssf;
    float X2 = (s->sx[i2] - ox) * ssf, Y2 = (s->sy[i2] - oy) * ssf;
    float area = (X1 - X0) * (Y2 - Y0) - (X2 - X0) * (Y1 - Y0);
    float inv = area != 0.0f ? 1.0f / area : 0.0f;
    float w0 = s->iw[i0], w1 = s->iw[i1], w2 = s->iw[i2];
    int m = s->mat[t];
    float l0 = ((X1 - px) * (Y2 - py) - (X2 - px) * (Y1 - py)) * inv;
    float l1 = ((X2 - px) * (Y0 - py) - (X0 - px) * (Y2 - py)) * inv;
    float l2 = 1.0f - l0 - l1;
    float q0 = l0 * w0, q1 = l1 * w1, q2 = l2 * w2;
    float d = q0 + q1 + q2;
    float rd = d > 1e-20f ? 1.0f / d : 0.0f;
    q0 *= rd; q1 *= rd; q2 *= rd;
    float a = s->matf[m * 16 + 3];
    int bt = s->mati[m * 8];
    if (bt >= 0) {
        float u = q0 * s->uv[i0 * 2] + q1 * s->uv[i1 * 2] + q2 * s->uv[i2 * 2];
        float v = q0 * s->uv[i0 * 2 + 1] + q1 * s->uv[i1 * 2 + 1] + q2 * s->uv[i2 * 2 + 1];
        if (s->mati[m * 8 + 5] != 0) {
            __global const float* x = s->matf + m * 16 + 10;
            float nu = x[0] * u + x[1] * v + x[2], nv = x[3] * u + x[4] * v + x[5];
            u = nu; v = nv;
        }
        float t4[4];
        tex_sample(s, bt, u, v, 0.0f, t4);
        a *= t4[3];
    }
    if (s->Q[1] != 0) a *= q0 * s->col[i0 * 4 + 3] + q1 * s->col[i1 * 4 + 3] + q2 * s->col[i2 * 4 + 3];
    return a >= s->matf[m * 16 + 9];
}

// ---------------------------------------------------------------------------------------------- shading

float3 shade(const Sc* s, int t, float px, float py, float ox, float oy, float ssf) {
    int i0 = s->tri[t * 3], i1 = s->tri[t * 3 + 1], i2 = s->tri[t * 3 + 2];
    float X0 = (s->sx[i0] - ox) * ssf, Y0 = (s->sy[i0] - oy) * ssf;
    float X1 = (s->sx[i1] - ox) * ssf, Y1 = (s->sy[i1] - oy) * ssf;
    float X2 = (s->sx[i2] - ox) * ssf, Y2 = (s->sy[i2] - oy) * ssf;
    float area = (X1 - X0) * (Y2 - Y0) - (X2 - X0) * (Y1 - Y0);
    float inv = area != 0.0f ? 1.0f / area : 0.0f;
    int frontFacing = area < 0.0f;
    float w0 = s->iw[i0], w1 = s->iw[i1], w2 = s->iw[i2];
    int m = s->mat[t];
    float u0 = s->uv[i0 * 2], v0 = s->uv[i0 * 2 + 1];
    float u1 = s->uv[i1 * 2], v1 = s->uv[i1 * 2 + 1];
    float u2 = s->uv[i2 * 2], v2 = s->uv[i2 * 2 + 1];
    float b0x = (Y1 - Y2) * inv, b0y = (X2 - X1) * inv;
    float b1x = (Y2 - Y0) * inv, b1y = (X0 - X2) * inv;
    float b2x = (Y0 - Y1) * inv, b2y = (X1 - X0) * inv;
    float Dx = b0x * w0 + b1x * w1 + b2x * w2;
    float Dy = b0y * w0 + b1y * w1 + b2y * w2;
    float Nux = b0x * w0 * u0 + b1x * w1 * u1 + b2x * w2 * u2;
    float Nuy = b0y * w0 * u0 + b1y * w1 * u1 + b2y * w2 * u2;
    float Nvx = b0x * w0 * v0 + b1x * w1 * v1 + b2x * w2 * v2;
    float Nvy = b0y * w0 * v0 + b1y * w1 * v1 + b2y * w2 * v2;

    float l0 = ((X1 - px) * (Y2 - py) - (X2 - px) * (Y1 - py)) * inv;
    float l1 = ((X2 - px) * (Y0 - py) - (X0 - px) * (Y2 - py)) * inv;
    float l2 = 1.0f - l0 - l1;
    float q0 = l0 * w0, q1 = l1 * w1, q2 = l2 * w2;
    float d = q0 + q1 + q2;
    float rd = d > 1e-20f ? 1.0f / d : 0.0f;
    q0 *= rd; q1 *= rd; q2 *= rd;

    float u = q0 * u0 + q1 * u1 + q2 * u2;
    float v = q0 * v0 + q1 * v1 + q2 * v2;

    __global const float* mf = s->matf + m * 16;
    __global const int* mi = s->mati + m * 8;
    int baseTex = mi[0], mrTex = mi[1], emTex = mi[2], unlit = mi[4], hasXf = mi[5];
    float br = mf[0], bg = mf[1], bb = mf[2];
    float metallic = mf[4], rough = mf[5];
    float lod = 0.0f;
    if (baseTex >= 0 || mrTex >= 0 || emTex >= 0) {
        float dudx = (Nux - u * Dx) * rd, dudy = (Nuy - u * Dy) * rd;
        float dvdx = (Nvx - v * Dx) * rd, dvdy = (Nvy - v * Dy) * rd;
        int tt = baseTex >= 0 ? baseTex : (mrTex >= 0 ? mrTex : emTex);
        float tw = (float)s->texi[tt * 8 + 5], th = (float)s->texi[tt * 8 + 6];
        float gx = dudx * tw, hx = dvdx * th, gy = dudy * tw, hy = dvdy * th;
        float rho2 = max(gx * gx + hx * hx, gy * gy + hy * hy);
        if (hasXf != 0) rho2 *= fabs(mf[10] * mf[14] - mf[11] * mf[13]);
        lod = rho2 > 1e-12f ? 0.5f * log2fast(rho2) + s->P[9] : 0.0f;
        if (lod < 0.0f) lod = 0.0f;
    }
    float tu = u, tv = v;
    if (hasXf != 0) {
        tu = mf[10] * u + mf[11] * v + mf[12];
        tv = mf[13] * u + mf[14] * v + mf[15];
    }
    float t4[4], m4[4];
    if (baseTex >= 0) {
        tex_sample(s, baseTex, tu, tv, lod, t4);
        br *= t4[0]; bg *= t4[1]; bb *= t4[2];
    }
    if (s->Q[1] != 0) {
        br *= q0 * s->col[i0 * 4] + q1 * s->col[i1 * 4] + q2 * s->col[i2 * 4];
        bg *= q0 * s->col[i0 * 4 + 1] + q1 * s->col[i1 * 4 + 1] + q2 * s->col[i2 * 4 + 1];
        bb *= q0 * s->col[i0 * 4 + 2] + q1 * s->col[i1 * 4 + 2] + q2 * s->col[i2 * 4 + 2];
    }
    if (mrTex >= 0) {
        tex_sample(s, mrTex, tu, tv, lod, m4);
        rough *= m4[1];
        metallic *= m4[2];
    }
    float er = mf[6], eg = mf[7], eb = mf[8];
    if ((er != 0.0f || eg != 0.0f || eb != 0.0f) && emTex >= 0) {
        tex_sample(s, emTex, tu, tv, lod, m4);
        er *= m4[0]; eg *= m4[1]; eb *= m4[2];
    }

    if (unlit != 0) {
        return (float3)(clamp01f(br + er), clamp01f(bg + eg), clamp01f(bb + eb));
    }

    float nx = q0 * s->nrm[i0 * 3] + q1 * s->nrm[i1 * 3] + q2 * s->nrm[i2 * 3];
    float ny = q0 * s->nrm[i0 * 3 + 1] + q1 * s->nrm[i1 * 3 + 1] + q2 * s->nrm[i2 * 3 + 1];
    float nz = q0 * s->nrm[i0 * 3 + 2] + q1 * s->nrm[i1 * 3 + 2] + q2 * s->nrm[i2 * 3 + 2];
    float nl = sqrt(nx * nx + ny * ny + nz * nz);
    if (nl > 1e-12f) { nl = 1.0f / nl; nx *= nl; ny *= nl; nz *= nl; } else { nx = 0.0f; ny = 1.0f; nz = 0.0f; }
    if (!frontFacing) { nx = -nx; ny = -ny; nz = -nz; }

    float wx = q0 * s->pos[i0 * 3] + q1 * s->pos[i1 * 3] + q2 * s->pos[i2 * 3];
    float wy = q0 * s->pos[i0 * 3 + 1] + q1 * s->pos[i1 * 3 + 1] + q2 * s->pos[i2 * 3 + 1];
    float wz = q0 * s->pos[i0 * 3 + 2] + q1 * s->pos[i1 * 3 + 2] + q2 * s->pos[i2 * 3 + 2];
    float vx = s->P[11] - wx, vy = s->P[12] - wy, vz = s->P[13] - wz;
    float vl = sqrt(vx * vx + vy * vy + vz * vz);
    if (vl > 1e-12f) { vl = 1.0f / vl; vx *= vl; vy *= vl; vz *= vl; }

    float lx = s->P[6], ly = s->P[7], lz = s->P[8];
    float hemi = s->P[1] + (s->P[0] - s->P[1]) * (ny * 0.5f + 0.5f);
    float diff = max(0.0f, nx * lx + ny * ly + nz * lz);
    float head = max(0.0f, nx * vx + ny * vy + nz * vz);
    float light = (hemi + s->P[2] * diff + s->P[3] * head) * s->P[5];
    float dk = 1.0f - 0.5f * metallic;
    float r = br * dk * light, g = bg * dk * light, b = bb * dk * light;

    float specular = s->P[4];
    if (s->Q[2] != 0 && specular > 0.0f && diff > 0.0f) {
        float hx = lx + vx, hy = ly + vy, hz = lz + vz;
        float hl = sqrt(hx * hx + hy * hy + hz * hz);
        if (hl > 1e-6f) {
            float nh = max(0.0f, (nx * hx + ny * hy + nz * hz) / hl);
            float rr = max(0.05f, min(1.0f, rough));
            float pw = 2.0f / (rr * rr) - 2.0f;
            int k = pw <= 4.0f ? 2 : (pw >= 256.0f ? 8 : (int)(log2fast(pw) + 0.5f));
            float sp = nh;
            for (int q = 0; q < k; q++) sp *= sp;
            float amt = sp * specular * diff * (1.0f - 0.7f * rr);
            float sr = 0.04f + (br - 0.04f) * metallic, sg = 0.04f + (bg - 0.04f) * metallic, sb = 0.04f + (bb - 0.04f) * metallic;
            r += amt * (sr * 6.0f);
            g += amt * (sg * 6.0f);
            b += amt * (sb * 6.0f);
        }
    }
    return (float3)(clamp01f(r + er), clamp01f(g + eg), clamp01f(b + eb));
}

// ---------------------------------------------------------------------------------------------- kernels

__kernel void clear_vis(__global ulong* vis, ulong n) {
    ulong g = get_global_id(0);
    if (g < n) vis[g] = 0;
}

__kernel void raster(__global const int* entryTri, __global const int* entryTile, __global const int* slotXY,
                     int nEntries, int W, __global ulong* vis, SCENE_PARAMS) {
    int g = (int)get_global_id(0);
    if (g >= nEntries) return;
    MAKE_SC
    int t = entryTri[g];
    int slot = entryTile[g];
    float ox = (float)(slotXY[slot * 2] * TS), oy = (float)(slotXY[slot * 2 + 1] * TS);
    float ssf = (float)Q[0];
    int a = tri[t * 3], b = tri[t * 3 + 1], c = tri[t * 3 + 2];
    float x0 = (sx[a] - ox) * ssf, y0 = (sy[a] - oy) * ssf;
    float x1 = (sx[b] - ox) * ssf, y1 = (sy[b] - oy) * ssf;
    float x2 = (sx[c] - ox) * ssf, y2 = (sy[c] - oy) * ssf;
    float area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0);
    if (area == 0.0f) return;
    float minx = min(x0, min(x1, x2)), maxx = max(x0, max(x1, x2));
    float miny = min(y0, min(y1, y2)), maxy = max(y0, max(y1, y2));
    int ix0 = max(0, (int)ceil(minx - 0.5f)), ix1 = min(W - 1, (int)floor(maxx - 0.5f));
    int iy0 = max(0, (int)ceil(miny - 0.5f)), iy1 = min(W - 1, (int)floor(maxy - 0.5f));
    if (ix0 > ix1 || iy0 > iy1) return;
    float inv = 1.0f / area;
    float b0x = (y1 - y2) * inv, b1x = (y2 - y0) * inv, b2x = (y0 - y1) * inv;
    float w0 = iw[a], w1 = iw[b], w2 = iw[c];
    int alpha = mati[mat[t] * 8 + 3] != 0;
    ulong low = (ulong)(0xFFFFFFFFu - (uint)t);
    size_t base = (size_t)slot * (size_t)W * (size_t)W;
    for (int j = iy0; j <= iy1; j++) {
        float py = (float)j + 0.5f, px = (float)ix0 + 0.5f;
        float l0 = ((x1 - px) * (y2 - py) - (x2 - px) * (y1 - py)) * inv;
        float l1 = ((x2 - px) * (y0 - py) - (x0 - px) * (y2 - py)) * inv;
        float l2 = ((x0 - px) * (y1 - py) - (x1 - px) * (y0 - py)) * inv;
        for (int i = ix0; i <= ix1; i++, l0 += b0x, l1 += b1x, l2 += b2x) {
            if (l0 < EPSV || l1 < EPSV || l2 < EPSV) continue;
            float z = l0 * w0 + l1 * w1 + l2 * w2;
            if (z <= 0.0f) continue;
            if (alpha && !alpha_pass(&sc, t, (float)i + 0.5f, py, ox, oy, ssf)) continue;
            ulong key = ((ulong)as_uint(z) << 32) | low;
            atom_max(&vis[base + (size_t)j * (size_t)W + (size_t)i], key);
        }
    }
}

float ign(int x, int y) {
    float f = 0.06711056f * (float)x + 0.00583715f * (float)y;
    f -= floor(f);
    float g = 52.9829189f * f;
    return g - floor(g);
}

__kernel void resolve(__global const ulong* vis, __global const int* slotXY, __global const float* slotAmp,
                      __global const uchar* lut, __global const float* enc, __global uchar* out, int W, int nSlots,
                      SCENE_PARAMS) {
    size_t gid = get_global_id(0);
    if (gid >= (size_t)nSlots * TS * TS) return;
    MAKE_SC
    int slot = (int)(gid / (TS * TS));
    int rem = (int)(gid % (TS * TS));
    int x = rem % TS, y = rem / TS;
    int SS = Q[0];
    int total = SS * SS;
    int need = max(1, (int)ceil(P[10] * (float)total - 1e-4f));
    float amp = slotAmp[slot];
    int tx = slotXY[slot * 2], ty = slotXY[slot * 2 + 1];
    float ox = (float)(tx * TS), oy = (float)(ty * TS), ssf = (float)SS;
    size_t base = (size_t)slot * (size_t)W * (size_t)W;
    float sr = 0.0f, sg = 0.0f, sb = 0.0f;
    int cnt = 0;
    for (int j = 0; j < SS; j++) {
        size_t row = base + (size_t)(y * SS + j) * (size_t)W + (size_t)(x * SS);
        for (int i = 0; i < SS; i++) {
            ulong k = vis[row + i];
            if (k == 0) continue;
            int t = (int)(0xFFFFFFFFu - (uint)(k & 0xFFFFFFFFul));
            float3 c = shade(&sc, t, (float)(x * SS + i) + 0.5f, (float)(y * SS + j) + 0.5f, ox, oy, ssf);
            sr += c.x; sg += c.y; sb += c.z;
            cnt++;
        }
    }
    uchar idx;
    if (cnt >= need) {
        float f = 1.0f / (float)cnt;
        float r = enc[(int)(sr * f * 4095.0f + 0.5f)];
        float g = enc[(int)(sg * f * 4095.0f + 0.5f)];
        float b = enc[(int)(sb * f * 4095.0f + 0.5f)];
        if (amp > 0.01f) {
            float nz = (ign(tx * TS + x, ty * TS + y) - 0.5f) * amp;
            r += nz; g += nz; b += nz;
        }
        int ri = r < 0.0f ? 0 : (r > 255.0f ? 255 : (int)(r + 0.5f));
        int gi = g < 0.0f ? 0 : (g > 255.0f ? 255 : (int)(g + 0.5f));
        int bi = b < 0.0f ? 0 : (b > 255.0f ? 255 : (int)(b + 0.5f));
        idx = lut[((ri >> 2) << 12) | ((gi >> 2) << 6) | (bi >> 2)];
    } else {
        idx = (uchar)Q[3];
    }
    out[gid] = idx;
}
