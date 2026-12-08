#version 330
#extension GL_ARB_separate_shader_objects : require

// GLBBox "mapctl": item-frame maps that carry a control block in their first 9 pixels are re-placed by the shader.
//
//   * An item-frame map is a quad with integer corners, a plane 1.01/128 in front of the wall, white vertex colour and
//     UV (0|1, 0|1). From the fractional part of the absolute position (Position - CameraOffset) the vertex shader
//     knows the frame's facing; with the UV it knows which corner of the block face it is (ItemFrameRenderer, 26.3).
//   * The first 9 texels of the map (row 0) are palette colours that encode 9 nibbles:
//         0xA 0x5 0xC  magic | normal | N | i | j | span | checksum
//     normal = facing of the DISPLAY plane (0 N,1 S,2 W,3 E,4 U,5 D), N = grid size, (i,j) = this map's grid cell,
//     span = how many grid cells the map covers along each axis (0/1 = one; more = a coarser map for a viewer far away).
//     Grids larger than 15 do not fit a nibble: the header then has N = 0 and three more texels (9..11):
//     N & 15 | high bits (N, i, j, span: one each) | N&15 ^ high ^ 0xE, and i, j, span hold their low four bits.
//     The quad is moved to cell (i,j) of an NxN grid on that display plane, at span/N size, whatever its own facing is.
//   * Maps without a valid control block (every vanilla map) are drawn exactly as before.
// The fragment shader replaces the control texels (9, or 12 with the extended header) by the row below.

#if !defined(IS_GUI) && !defined(IS_SEE_THROUGH)
#include <minecraft:fog.glsl>
#include <minecraft:sample_lightmap.glsl>
#endif

#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
#if !defined(IS_GUI)
#include <minecraft:globals.glsl>
#endif

layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;
layout(location = 2) in vec2 UV0;
#if !defined(IS_GUI) && !defined(IS_SEE_THROUGH)
layout(location = 3) in ivec2 UV2;
#endif

#if !defined(IS_GUI)
uniform sampler2D Sampler0;
#endif
#if !defined(IS_GUI) && !defined(IS_SEE_THROUGH)
uniform sampler2D Sampler2;
layout(location = 0) out float sphericalVertexDistance;
layout(location = 1) out float cylindricalVertexDistance;
#endif

layout(location = 2) out vec4 vertexColor;
layout(location = 3) out vec2 texCoord0;
layout(location = 4) out float ctlFlag;

#if !defined(IS_GUI)
const float MAP_PLANE = 1.01 / 128.0;
const float MAP_REACH = 0.5 - MAP_PLANE;     // plane distance from the block centre (0.4921094)
const float MAP_TOL = 0.0015;

// Facing codes: 0 NORTH(-z) 1 SOUTH(+z) 2 WEST(-x) 3 EAST(+x) 4 UP(+y) 5 DOWN(-y)
const vec3 FACE_DIR[6] = vec3[6](vec3(0, 0, -1), vec3(0, 0, 1), vec3(-1, 0, 0), vec3(1, 0, 0), vec3(0, 1, 0), vec3(0, -1, 0));
// Corner offset from the block-face centre = FACE_U * (u - 0.5) + FACE_V * (v - 0.5)   (from ItemFrameRenderer/MapRenderer)
const vec3 FACE_U[6] = vec3[6](vec3(-1, 0, 0), vec3(1, 0, 0), vec3(0, 0, 1), vec3(0, 0, -1), vec3(1, 0, 0), vec3(1, 0, 0));
const vec3 FACE_V[6] = vec3[6](vec3(0, -1, 0), vec3(0, -1, 0), vec3(0, -1, 0), vec3(0, -1, 0), vec3(0, 0, 1), vec3(0, 0, -1));

// The 16 palette colours (full-brightness base colours) that stand for the nibbles 0..15.
const vec3 CTL_REF[16] = vec3[16](
    vec3(25.0, 25.0, 25.0) / 255.0,
    vec3(255.0, 255.0, 255.0) / 255.0,
    vec3(255.0, 0.0, 0.0) / 255.0,
    vec3(0.0, 124.0, 0.0) / 255.0,
    vec3(64.0, 64.0, 255.0) / 255.0,
    vec3(229.0, 229.0, 51.0) / 255.0,
    vec3(178.0, 76.0, 216.0) / 255.0,
    vec3(216.0, 127.0, 51.0) / 255.0,
    vec3(0.0, 217.0, 58.0) / 255.0,
    vec3(92.0, 219.0, 213.0) / 255.0,
    vec3(242.0, 127.0, 165.0) / 255.0,
    vec3(76.0, 76.0, 76.0) / 255.0,
    vec3(153.0, 153.0, 153.0) / 255.0,
    vec3(151.0, 109.0, 77.0) / 255.0,
    vec3(112.0, 2.0, 0.0) / 255.0,
    vec3(51.0, 76.0, 178.0) / 255.0);

bool onLattice(float f) {
    return f < MAP_TOL || f > 1.0 - MAP_TOL;
}

float planeSide(float f) {
    if (abs(f - MAP_PLANE) < MAP_TOL) return 1.0;
    if (abs(f - (1.0 - MAP_PLANE)) < MAP_TOL) return -1.0;
    return 0.0;
}

// -1 when the vertex is not a lattice-aligned item-frame map vertex, else the facing code of the frame
int frameFacing(vec3 pos) {
    vec3 p = pos - CameraOffset;                 // absolute position minus CameraBlockPos (an integer vector)
    vec3 fr = p - floor(p);
    float sx = planeSide(fr.x), sy = planeSide(fr.y), sz = planeSide(fr.z);
    if (sz != 0.0 && onLattice(fr.x) && onLattice(fr.y)) return sz > 0.0 ? 1 : 0;
    if (sx != 0.0 && onLattice(fr.y) && onLattice(fr.z)) return sx > 0.0 ? 3 : 2;
    if (sy != 0.0 && onLattice(fr.x) && onLattice(fr.z)) return sy > 0.0 ? 4 : 5;
    return -1;
}

int nibbleOf(vec4 c) {
    if (c.a < 0.99) return -1;
    for (int i = 0; i < 16; i++) {
        vec3 d = abs(c.rgb - CTL_REF[i]);
        if (d.x < 0.012 && d.y < 0.012 && d.z < 0.012) return i;
    }
    return -1;
}

// Offset to add to the vertex; flag = 1 when the map carries a valid control block (2 with the extended header).
vec3 mapControlOffset(vec3 pos, vec4 color, vec2 uv, out float flag) {
    flag = 0.0;
    if (color.r < 0.999 || color.g < 0.999 || color.b < 0.999 || color.a < 0.999) return vec3(0.0);
    if ((uv.x != 0.0 && uv.x != 1.0) || (uv.y != 0.0 && uv.y != 1.0)) return vec3(0.0);
    int f = frameFacing(pos);
    if (f < 0) return vec3(0.0);

    int n[9];
    int sum = 0;
    for (int k = 0; k < 9; k++) {
        n[k] = nibbleOf(texelFetch(Sampler0, ivec2(k, 0), 0));
        if (n[k] < 0) return vec3(0.0);
        if (k < 8) sum ^= n[k];
    }
    if (n[0] != 10 || n[1] != 5 || n[2] != 12 || n[8] != sum) return vec3(0.0);
    int disp = n[3], cells = n[4], gi = n[5], gj = n[6], span = n[7];
    float ctl = 1.0;
    if (cells == 0) {
        // extended header (grids larger than 15): three more texels carry the fifth bit of N, i, j and span
        int e0 = nibbleOf(texelFetch(Sampler0, ivec2(9, 0), 0));
        int e1 = nibbleOf(texelFetch(Sampler0, ivec2(10, 0), 0));
        int e2 = nibbleOf(texelFetch(Sampler0, ivec2(11, 0), 0));
        if (e0 < 0 || e1 <= 0 || e2 != (e0 ^ e1 ^ 14)) return vec3(0.0);
        cells = e0 + 16 * (e1 & 1);
        gi += 16 * ((e1 >> 1) & 1);
        gj += 16 * ((e1 >> 2) & 1);
        span += 16 * ((e1 >> 3) & 1);
        ctl = 2.0;
    }
    span = max(span, 1);
    if (disp > 5 || cells < 1 || gi + span > cells || gj + span > cells) return vec3(0.0);

    // the map covers span x span cells of the grid (1 normally; more for a viewer far away: level of detail)
    float inv = 1.0 / float(cells);
    float sp = float(span);
    vec3 current = -FACE_DIR[f] * MAP_REACH + FACE_U[f] * (uv.x - 0.5) + FACE_V[f] * (uv.y - 0.5);
    vec3 target = -FACE_DIR[disp] * MAP_REACH
        + FACE_U[disp] * ((float(gi) + 0.5 * sp) * inv - 0.5) + FACE_V[disp] * ((float(gj) + 0.5 * sp) * inv - 0.5)
        + (FACE_U[disp] * (uv.x - 0.5) + FACE_V[disp] * (uv.y - 0.5)) * inv * sp;
    flag = ctl;
    return target - current;
}
#endif

void main() {
    vec3 pos = Position;
    float ctl = 0.0;
#if !defined(IS_GUI)
    pos += mapControlOffset(Position, Color, UV0, ctl);
#endif
    gl_Position = ProjMat * ModelViewMat * vec4(pos, 1.0);

#if !defined(IS_GUI) && !defined(IS_SEE_THROUGH)
    sphericalVertexDistance = fog_spherical_distance(pos);
    cylindricalVertexDistance = fog_cylindrical_distance(pos);
    // controlled maps are drawn at full brightness (their own light level is not part of the picture)
    vertexColor = ctl > 0.5 ? Color : Color * sample_lightmap(Sampler2, UV2);
#else
    vertexColor = Color;
#endif
    texCoord0 = UV0;
    ctlFlag = ctl;
}
