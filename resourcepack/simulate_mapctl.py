"""Offline check of glbbox_mapctl/.../text.vsh: the same maths as the shader (facing detection, control-block decode,
re-placement), fed with the vertices ItemFrameRenderer/MapRenderer (26.3) produce.
  * the facing table is cross-checked against an independent model of the PoseStack transform chain
  * every physical facing x every display facing x grid sizes: corners must form the right sub-square on the display plane
    with the same winding as a vanilla frame facing that way (otherwise back-face culling would hide it)
  * maps without a valid control block must be left alone
Run:  python -I simulate_mapctl.py   (standard library only)"""
import math, random, struct

def f32(x): return struct.unpack("f", struct.pack("f", x))[0]
def frac(x): return x - math.floor(x)

MAP_PLANE = 1.01 / 128.0
MAP_REACH = 0.5 - MAP_PLANE
TOL = 0.0015
DIR = [(0,0,-1), (0,0,1), (-1,0,0), (1,0,0), (0,1,0), (0,-1,0)]            # N S W E U D
U = [(-1,0,0), (1,0,0), (0,0,1), (0,0,-1), (1,0,0), (1,0,0)]
V = [(0,-1,0), (0,-1,0), (0,-1,0), (0,-1,0), (0,0,1), (0,0,-1)]
NAMES = ["NORTH", "SOUTH", "WEST", "EAST", "UP", "DOWN"]
BASES = [29, 8, 4, 7, 12, 18, 16, 15, 33, 31, 20, 21, 22, 10, 35, 25]
RGB = {29: (25,25,25), 8: (255,255,255), 4: (255,0,0), 7: (0,124,0), 12: (64,64,255), 18: (229,229,51), 16: (178,76,216),
       15: (216,127,51), 33: (0,217,58), 31: (92,219,213), 20: (242,127,165), 21: (76,76,76), 22: (153,153,153),
       10: (151,109,77), 35: (112,2,0), 25: (51,76,178)}
REF = [tuple(c / 255.0 for c in RGB[b]) for b in BASES]

# ---- independent model of ItemFrameRenderer.submit + MapRenderer (invisible frame, rotation 0) --------------------
def rx(a): c, s = math.cos(math.radians(a)), math.sin(math.radians(a)); return [[1,0,0],[0,c,-s],[0,s,c]]
def ry(a): c, s = math.cos(math.radians(a)), math.sin(math.radians(a)); return [[c,0,s],[0,1,0],[-s,0,c]]
def rz(a): c, s = math.cos(math.radians(a)), math.sin(math.radians(a)); return [[c,-s,0],[s,c,0],[0,0,1]]
def mm(a, b): return [[sum(a[i][k]*b[k][j] for k in range(3)) for j in range(3)] for i in range(3)]
def mv(m, v): return [sum(m[i][k]*v[k] for k in range(3)) for i in range(3)]
YROT = {0: 180.0, 1: 0.0, 2: 90.0, 3: 270.0}
VERTS = [((0,128,-0.01),(0,1)), ((128,128,-0.01),(1,1)), ((128,0,-0.01),(1,0)), ((0,0,-0.01),(0,0))]
def client_vertex(face, uv_vertex):
    (x, y, z), uv = uv_vertex
    xr, yr = (0.0, 180.0 - YROT[face]) if face < 4 else (-90.0 * (1 if face == 4 else -1), 180.0)
    R = mm(rx(xr), ry(yr))
    p = mv(rz(180.0), [(x - 64) / 128.0, (y - 64) / 128.0, (z - 1.0) / 128.0])
    return mv(R, [p[0], p[1], p[2] + 0.5]), uv     # offset from the cell centre

for face in range(6):
    for vert in VERTS:
        w, uv = client_vertex(face, vert)
        mine = [-DIR[face][i] * MAP_REACH + U[face][i] * (uv[0] - 0.5) + V[face][i] * (uv[1] - 0.5) for i in range(3)]
        assert max(abs(w[i] - mine[i]) for i in range(3)) < 1e-6, (NAMES[face], uv, w, mine)
print("facing table matches the independent transform-chain model for all 6 facings")

# ---- shader port ---------------------------------------------------------------------------------------------------
def on_lattice(f): return f < TOL or f > 1.0 - TOL
def plane_side(f):
    if abs(f - MAP_PLANE) < TOL: return 1.0
    if abs(f - (1.0 - MAP_PLANE)) < TOL: return -1.0
    return 0.0
def frame_facing(pos, cam_off):
    fr = [frac(pos[i] - cam_off[i]) for i in range(3)]
    sx, sy, sz = (plane_side(c) for c in fr)
    if sz != 0 and on_lattice(fr[0]) and on_lattice(fr[1]): return 1 if sz > 0 else 0
    if sx != 0 and on_lattice(fr[1]) and on_lattice(fr[2]): return 3 if sx > 0 else 2
    if sy != 0 and on_lattice(fr[0]) and on_lattice(fr[2]): return 4 if sy > 0 else 5
    return -1
def nibble_of(c):
    if c[3] < 0.99: return -1
    for i, r in enumerate(REF):
        if all(abs(c[k] - r[k]) < 0.012 for k in range(3)): return i
    return -1
def parallax_shift(block_centre, vtx, disp, texels, cam_off, at):
    """Port of parallaxShift() in text.vsh: None = no (valid) extension."""
    if len(texels) < at + 11: return None
    e = []
    sm = 0
    for k in range(11):
        v = nibble_of(texels[at + k])
        if v < 0: return None
        e.append(v)
        if k < 10: sm ^= v
    if e[0] != 3 or e[10] != sm: return None
    depth = e[7] * 0.25
    if depth <= 0: return None
    eye0 = [(e[1] * 16 + e[2]) / 256.0, (e[3] * 16 + e[4]) / 256.0, (e[5] * 16 + e[6]) / 256.0]
    cam_frac = [-c for c in cam_off]
    d = [cam_frac[i] - eye0[i] for i in range(3)]
    d = [x - math.floor(x + 0.5) for x in d]
    dist = MAP_REACH - sum(block_centre[i] * DIR[disp][i] for i in range(3))
    if dist <= 0.02: return [0.0, 0.0, 0.0]
    def smooth(x):
        t = min(max((x - 0.3) / 0.15, 0.0), 1.0)
        return t * t * (3.0 - 2.0 * t)
    du = sum(d[i] * U[disp][i] for i in range(3)); dv = sum(d[i] * V[disp][i] for i in range(3)); dn = sum(d[i] * DIR[disp][i] for i in range(3))
    du *= 1.0 - smooth(abs(du)); dv *= 1.0 - smooth(abs(dv)); dn *= 1.0 - smooth(abs(dn))
    h1 = dist
    h0 = h1 - dn
    if h0 < 0.05: h0 = h1
    a_ = h1 * (h0 + depth) / (h0 * (h1 + depth))
    k0 = depth / (h0 + depth)
    x0u = sum(vtx[i] * U[disp][i] for i in range(3)); x0v = sum(vtx[i] * V[disp][i] for i in range(3))
    su = (a_ * (x0u + du * k0) - x0u) * (e[8] / 15.0)
    sv = (a_ * (x0v + dv * k0) - x0v) * (e[9] / 15.0)
    sh = [su * U[disp][i] + sv * V[disp][i] for i in range(3)]
    ln = math.sqrt(sum(x * x for x in sh))
    if ln > 0.6: sh = [x * 0.6 / ln for x in sh]
    return sh

def shader_offset(pos, color, uv, cam_off, texels):
    if min(color) < 0.999: return None
    if uv[0] not in (0.0, 1.0) or uv[1] not in (0.0, 1.0): return None
    f = frame_facing(pos, cam_off)
    if f < 0: return None
    n = []
    s = 0
    for k in range(9):
        v = nibble_of(texels[k])
        if v < 0: return None
        n.append(v)
        if k < 8: s ^= v
    if n[0] != 10 or n[1] != 5 or n[2] != 12 or n[8] != s: return None
    disp, cells, gi, gj, span = n[3], n[4], n[5], n[6], n[7]
    if cells == 0:                      # extended header (grids larger than 15)
        e = [nibble_of(texels[9 + k]) if len(texels) > 9 + k else -1 for k in range(3)]
        if e[0] < 0 or e[1] <= 0 or e[2] != (e[0] ^ e[1] ^ 14): return None
        cells = e[0] + 16 * (e[1] & 1); gi += 16 * ((e[1] >> 1) & 1); gj += 16 * ((e[1] >> 2) & 1); span += 16 * ((e[1] >> 3) & 1)
    hl = 12 if len(texels) > 9 and nibble_of(texels[4]) == 0 else 9     # header length (the extended header has N = 0)
    span = max(span, 1)
    if disp > 5 or cells < 1 or gi + span > cells or gj + span > cells: return None
    inv = 1.0 / cells
    cur = [-DIR[f][i] * MAP_REACH + U[f][i] * (uv[0] - 0.5) + V[f][i] * (uv[1] - 0.5) for i in range(3)]
    tgt = [-DIR[disp][i] * MAP_REACH + U[disp][i] * ((gi + 0.5 * span) * inv - 0.5) + V[disp][i] * ((gj + 0.5 * span) * inv - 0.5)
           + (U[disp][i] * (uv[0] - 0.5) + V[disp][i] * (uv[1] - 0.5)) * inv * span for i in range(3)]
    off = [tgt[i] - cur[i] for i in range(3)]
    rel = [0.0, 0.0, 0.0]
    if len(texels) > hl + 3 and nibble_of(texels[hl]) == 6:                          # relocation extension
        rb, rc, rd = (nibble_of(texels[hl + k]) for k in (1, 2, 3))
        if rb >= 0 and rc >= 0 and rd == (6 ^ rb ^ rc):
            rel = [U[disp][i] * (rb - 8) + V[disp][i] * (rc - 8) for i in range(3)]
            off = [off[i] + rel[i] for i in range(3)]
            hl += 4
    elif len(texels) > hl + 4 and nibble_of(texels[hl]) == 7:                        # relocation extension with a normal component
        rb, rc, rd, re = (nibble_of(texels[hl + k]) for k in (1, 2, 3, 4))
        if rb >= 0 and rc >= 0 and rd >= 0 and re == (7 ^ rb ^ rc ^ rd):
            rel = [U[disp][i] * (rb - 8) + V[disp][i] * (rc - 8) + DIR[disp][i] * (rd - 8) for i in range(3)]
            off = [off[i] + rel[i] for i in range(3)]
            hl += 5
    sh = parallax_shift([pos[i] - cur[i] + rel[i] for i in range(3)], [pos[i] + off[i] for i in range(3)], disp, texels, cam_off, hl)
    if sh is not None: off = [off[i] + sh[i] for i in range(3)]
    return off

def control_texels(disp, cells, gi, gj, span=0, corrupt=False, eye=None, depth=0, wu=15, wv=15, reloc=None):
    ext = cells > 15 or gi > 15 or gj > 15 or span > 15
    nib = [10, 5, 12, disp, 0 if ext else cells, gi & 15, gj & 15, span & 15]
    s = 0
    for v in nib: s ^= v
    nib.append(s ^ (1 if corrupt else 0))
    if ext:
        hi = (cells >> 4) | ((gi >> 4) << 1) | ((gj >> 4) << 2) | ((span >> 4) << 3)
        nib += [cells & 15, hi, (cells & 15) ^ hi ^ 14]
    if reloc is not None:
        if len(reloc) > 2 and reloc[2] != 0:
            rn = [7, reloc[0] + 8, reloc[1] + 8, reloc[2] + 8]
        else:
            rn = [6, reloc[0] + 8, reloc[1] + 8]
        x = 0
        for v in rn: x ^= v
        nib += rn + [x]
    if eye is not None:
        pe = [3]
        for a in range(3):
            q = int(round((eye[a] - math.floor(eye[a])) * 256.0)) & 255
            pe += [q >> 4, q & 15]
        pe += [depth, wu, wv]
        x = 0
        for v in pe: x ^= v
        nib += pe + [x]
    return [(*[f32(c) for c in REF[v]], 1.0) for v in nib]

def cross(a, b): return [a[1]*b[2]-a[2]*b[1], a[2]*b[0]-a[0]*b[2], a[0]*b[1]-a[1]*b[0]]
def sub(a, b): return [a[i]-b[i] for i in range(3)]
def winding(quad): return cross(sub(quad[1], quad[0]), sub(quad[3], quad[0]))      # V0,V1,V3 of the emitted order

random.seed(3)
checked = 0
for trial in range(300):
    cell = [random.randint(-200, 200) for _ in range(3)]
    cam = [random.uniform(-200, 200) for _ in range(3)]
    cam_off = [f32(math.floor(cam[i]) - cam[i]) for i in range(3)]
    centre = [cell[i] + 0.5 for i in range(3)]
    for phys in range(6):
        for disp in range(6):
            for cells, span in ((1, 1), (2, 1), (3, 1), (4, 1), (6, 1), (4, 2), (6, 2), (6, 3), (6, 6), (4, 4), (2, 2), (3, 3), (5, 1), (7, 1), (7, 7), (8, 1), (8, 2), (8, 4), (8, 8), (9, 1), (9, 3), (10, 1), (10, 5), (10, 10), (11, 1), (11, 11), (12, 1), (12, 4), (12, 12), (13, 1), (13, 13), (14, 1), (14, 7), (15, 1), (15, 5), (15, 15), (16, 1), (16, 2), (16, 16), (17, 1), (17, 17), (18, 1), (18, 3), (18, 18), (19, 19), (20, 5), (21, 7), (21, 21)):
                gi, gj = span * random.randrange(cells // span), span * random.randrange(cells // span)
                texels = control_texels(disp, cells, gi, gj, 0 if span == 1 and random.random() < 0.5 else span)  # span 0 and 1 mean the same
                own = list(centre)
                quad = []
                for vert in VERTS:
                    w, uv = client_vertex(phys, vert)
                    world = [own[i] + w[i] for i in range(3)]
                    rel = [f32(world[i] - cam[i]) for i in range(3)]
                    off = shader_offset(rel, (1.0, 1.0, 1.0, 1.0), uv, cam_off, texels)
                    assert off is not None, ("control block not recognised", NAMES[phys], uv)
                    quad.append([world[i] + off[i] for i in range(3)])
                # expected: sub-square (gi,gj) of the display plane
                axis = [i for i in range(3) if DIR[disp][i] != 0][0]
                plane = centre[axis] - DIR[disp][axis] * MAP_REACH
                for q in quad: assert abs(q[axis] - plane) < 2e-3, ("not on the display plane", q[axis], plane)
                inplane = [i for i in range(3) if i != axis]
                for i in inplane:
                    vals = [q[i] for q in quad]
                    assert abs((max(vals) - min(vals)) - span / cells) < 2e-3, ("wrong size", NAMES[phys], NAMES[disp], cells)
                # corner positions: exactly the vanilla n-quad shrunk into cell (gi,gj)
                for q, vert in zip(quad, VERTS):
                    w, uv = client_vertex(disp, vert)
                    inv = 1.0 / cells
                    want = [centre[i] - DIR[disp][i] * MAP_REACH + U[disp][i] * ((gi + 0.5 * span) * inv - 0.5) + V[disp][i] * ((gj + 0.5 * span) * inv - 0.5)
                            + (U[disp][i] * (uv[0] - 0.5) + V[disp][i] * (uv[1] - 0.5)) * inv * span for i in range(3)]
                    assert max(abs(q[i] - want[i]) for i in range(3)) < 2e-3, ("corner", NAMES[phys], NAMES[disp])
                # same winding as a vanilla frame facing `disp` -> visible from the display side, not culled
                ref = winding([[centre[i] + client_vertex(disp, v)[0][i] for i in range(3)] for v in VERTS])
                got = winding(quad)
                dot = sum(ref[i] * got[i] for i in range(3))
                assert dot > 0, ("winding flipped", NAMES[phys], NAMES[disp])
                checked += 1
print("re-placement verified: %d (physical facing x display facing x grid/span x random cell/camera) combinations" % checked)

# ---- parallax extension: the shifted map must show what a window shows when the camera has moved ----------------------
def ray_window(eye, point, centre, disp):
    """Where the segment eye->point crosses the display plane of the block cell `centre`."""
    axis = [i for i in range(3) if DIR[disp][i] != 0][0]
    plane = centre[axis] - DIR[disp][axis] * MAP_REACH
    t = (plane - eye[axis]) / (point[axis] - eye[axis])
    return [eye[i] + (point[i] - eye[i]) * t for i in range(3)]

random.seed(11)
pchecked = 0
for trial in range(600):
    cell = [random.randint(-200, 200) for _ in range(3)]
    centre = [cell[i] + 0.5 for i in range(3)]
    disp = random.randrange(6)
    phys = random.randrange(6)
    axis = [i for i in range(3) if DIR[disp][i] != 0][0]
    nrm = DIR[disp]
    plane = centre[axis] - nrm[axis] * MAP_REACH
    depth_q = random.randint(1, 15)
    h = depth_q * 0.25
    dist = random.uniform(0.6, 8.0)
    lat = [random.uniform(-1.0, 1.0) for _ in range(3)]
    eye0 = [centre[i] + lat[i] * (1 if i != axis else 0) for i in range(3)]
    eye0[axis] = plane + nrm[axis] * dist
    move = [random.uniform(-0.3, 0.3) for _ in range(3)]
    eye1 = [eye0[i] + move[i] * (1 if i != axis else 0) for i in range(3)]          # tangential camera movement only
    tgt0 = [centre[i] + random.uniform(-0.5, 0.5) * (1 if i != axis else 0) for i in range(3)]
    tgt0[axis] = plane
    t = (dist + h) / dist
    X = [eye0[i] + (tgt0[i] - eye0[i]) * t for i in range(3)]                       # a model point exactly h behind the plane
    p0 = ray_window(eye0, X, centre, disp)
    p1 = ray_window(eye1, X, centre, disp)
    want = [p1[i] - p0[i] for i in range(3)]
    cam = list(eye1)
    cam_off = [f32(math.floor(cam[i]) - cam[i]) for i in range(3)]
    cells = random.choice((1, 4, 6, 18, 21))                                        # 18 and 21: the extended grid header
    texels = control_texels(disp, cells, 0, 0, 0, eye=eye0, depth=depth_q)
    base = control_texels(disp, cells, 0, 0, 0)
    quad, base_quad = [], []
    for vert in VERTS:
        w, uv = client_vertex(phys, vert)
        world = [centre[i] + w[i] for i in range(3)]
        rel = [f32(world[i] - cam[i]) for i in range(3)]
        off = shader_offset(rel, (1.0, 1.0, 1.0, 1.0), uv, cam_off, texels)
        assert off is not None
        quad.append([world[i] + off[i] for i in range(3)])
        off = shader_offset(rel, (1.0, 1.0, 1.0, 1.0), uv, cam_off, base)
        base_quad.append([world[i] + off[i] for i in range(3)])
    got = [sum(quad[v][i] - base_quad[v][i] for v in range(4)) / 4 for i in range(3)]
    err = max(abs(got[i] - want[i]) for i in range(3))
    assert err < 0.004, ("parallax shift differs from the window geometry", NAMES[disp], got, want, err)
    for v in range(4):                                                              # (nearly) rigid: the stored eye is rounded to 1/256, which leaves a few mm of scaling
        d = [quad[v][i] - base_quad[v][i] for i in range(3)]
        assert max(abs(d[i] - got[i]) for i in range(3)) < 3e-3
    pchecked += 1
print("parallax extension verified against window ray-casting: %d random cases (shift error < 4 mm)" % pchecked)

# ---- the same when the camera also moved towards / away from the plane (the picture then has to scale) ---------------
random.seed(23)
nchecked = 0
worst = 0.0
for trial in range(600):
    cell = [random.randint(-200, 200) for _ in range(3)]
    centre = [cell[i] + 0.5 for i in range(3)]
    disp = random.randrange(6)
    phys = random.randrange(6)
    axis = [i for i in range(3) if DIR[disp][i] != 0][0]
    nrm = DIR[disp]
    plane = centre[axis] - nrm[axis] * MAP_REACH
    depth_q = random.randint(2, 15)
    h = depth_q * 0.25
    dist = random.uniform(1.0, 8.0)
    eye0 = [centre[i] + random.uniform(-1.0, 1.0) for i in range(3)]
    eye0[axis] = plane + nrm[axis] * dist
    move = [random.uniform(-0.2, 0.2) for _ in range(3)]                             # tangential
    dn_true = random.uniform(-0.28, 0.28)                                            # along the normal (inside the 0.3 fade-in)
    eye1 = [eye0[i] + move[i] * (1 if i != axis else 0) for i in range(3)]
    eye1[axis] = eye0[axis] + nrm[axis] * dn_true
    tgt0 = [centre[i] + random.uniform(-0.5, 0.5) * (1 if i != axis else 0) for i in range(3)]
    tgt0[axis] = plane
    t = (dist + h) / dist
    X = [eye0[i] + (tgt0[i] - eye0[i]) * t for i in range(3)]                        # a model point exactly h behind the plane
    p0 = ray_window(eye0, X, centre, disp)
    p1 = ray_window(eye1, X, centre, disp)
    cam = list(eye1)
    cam_off = [f32(math.floor(cam[i]) - cam[i]) for i in range(3)]
    texels = control_texels(disp, 1, 0, 0, 0, eye=eye0, depth=depth_q)
    base = control_texels(disp, 1, 0, 0, 0)
    quad, base_quad = [], []
    for vert in VERTS:
        w, uv = client_vertex(phys, vert)
        world = [centre[i] + w[i] for i in range(3)]
        rel = [f32(world[i] - cam[i]) for i in range(3)]
        off = shader_offset(rel, (1.0, 1.0, 1.0, 1.0), uv, cam_off, texels)
        quad.append([world[i] + off[i] for i in range(3)])
        off = shader_offset(rel, (1.0, 1.0, 1.0, 1.0), uv, cam_off, base)
        base_quad.append([world[i] + off[i] for i in range(3)])
    e1 = [base_quad[1][i] - base_quad[0][i] for i in range(3)]
    e2 = [base_quad[3][i] - base_quad[0][i] for i in range(3)]
    q = [p0[i] - base_quad[0][i] for i in range(3)]
    ss = sum(q[i] * e1[i] for i in range(3)) / sum(x * x for x in e1)
    tt = sum(q[i] * e2[i] for i in range(3)) / sum(x * x for x in e2)
    got = [quad[0][i] + ss * (quad[1][i] - quad[0][i]) + tt * (quad[3][i] - quad[0][i]) for i in range(3)]   # where the shifted picture shows p0
    err = max(abs(got[i] - p1[i]) for i in range(3))
    worst = max(worst, err)
    assert err < 0.006, ("scaled picture differs from the window geometry", NAMES[disp], dn_true, got, p1, err)
    nchecked += 1
print("parallax extension with movement along the plane normal: %d random cases (worst error %.2f mm)" % (nchecked, worst * 1000))

# ---- relocation extension: a frame draws a picture in another block cell of the same face (focus mode) -----------------
random.seed(31)
rchecked = 0
for trial in range(600):
    cell = [random.randint(-200, 200) for _ in range(3)]
    centre = [cell[i] + 0.5 for i in range(3)]
    disp = random.randrange(6)
    phys = random.randrange(6)
    du, dv = random.randint(-7, 7), random.randint(-8, 7)
    dn = random.choice((0, 0, random.randint(-8, 7)))
    centre_t = [centre[i] + U[disp][i] * du + V[disp][i] * dv + DIR[disp][i] * dn for i in range(3)]
    cells = random.choice((2, 6, 12, 18, 21))                                       # 18, 21: the extended grid header
    gi, gj = random.randrange(cells), random.randrange(cells)
    cam = [centre[i] + random.uniform(-2.0, 2.0) for i in range(3)]
    cam_off = [f32(math.floor(cam[i]) - cam[i]) for i in range(3)]
    use_par = random.random() < 0.6
    eye = [cam[i] + random.uniform(-0.1, 0.1) for i in range(3)] if use_par else None
    depth_q = random.randint(2, 15)
    plain = control_texels(disp, cells, gi, gj, 1, eye=eye, depth=depth_q if use_par else 0)
    moved = control_texels(disp, cells, gi, gj, 1, eye=eye, depth=depth_q if use_par else 0, reloc=(du, dv, dn))
    for vert in VERTS:
        w, uv = client_vertex(phys, vert)
        world_h = [centre[i] + w[i] for i in range(3)]
        world_t = [centre_t[i] + w[i] for i in range(3)]
        rel_h = [f32(world_h[i] - cam[i]) for i in range(3)]
        rel_t = [f32(world_t[i] - cam[i]) for i in range(3)]
        oh = shader_offset(rel_h, (1.0, 1.0, 1.0, 1.0), uv, cam_off, moved)
        ot = shader_offset(rel_t, (1.0, 1.0, 1.0, 1.0), uv, cam_off, plain)
        assert oh is not None and ot is not None
        ph = [world_h[i] + oh[i] for i in range(3)]
        pt = [world_t[i] + ot[i] for i in range(3)]
        err = max(abs(ph[i] - pt[i]) for i in range(3))
        assert err < 2e-3 or (not use_par and err < 1e-4), ("relocated map is not where the target cell's own map would be", NAMES[disp], du, dv, dn, err)
    rchecked += 1
bad = control_texels(1, 6, 1, 1, 1, reloc=(2, 1))
bad[-1] = bad[3]                                                                    # corrupt the xor of the relocation: ignored
cam_b = [10.5, 64.5, -20.5]; co_b = [f32(math.floor(c) - c) for c in cam_b]
rel_b = [f32(4.0 - cam_b[0]), f32(3.0 - cam_b[1]), f32(8.0 + MAP_PLANE - cam_b[2])]
ob = shader_offset(rel_b, (1,1,1,1), (0.0, 1.0), co_b, bad)
oz = shader_offset(rel_b, (1,1,1,1), (0.0, 1.0), co_b, control_texels(1, 6, 1, 1, 1))
assert max(abs(ob[i] - oz[i]) for i in range(3)) < 1e-6
print("relocation extension: %d random cases, a relocated map lands exactly where the target cell's own map would (bad xor: ignored)" % rchecked)
cam = [10.3, 64.7, -20.1]; cam_off = [f32(math.floor(c) - c) for c in cam]
rel_ok = [f32(4.0 - cam[0]), f32(3.0 - cam[1]), f32(8.0 + MAP_PLANE - cam[2])]
for cells in (2, 18):
    b0 = shader_offset(rel_ok, (1,1,1,1), (0.0, 1.0), cam_off, control_texels(0, cells, 1, 1, 1))
    a0 = shader_offset(rel_ok, (1,1,1,1), (0.0, 1.0), cam_off, control_texels(0, cells, 1, 1, 1, eye=cam, depth=6))
    assert max(abs(a0[i] - b0[i]) for i in range(3)) < 0.004, (a0, b0)            # camera where the picture was drawn: no shift
    bad_p = control_texels(0, cells, 1, 1, 1, eye=[0.3, 0.4, 0.5], depth=6); bad_p[-2] = bad_p[3]
    c0 = shader_offset(rel_ok, (1,1,1,1), (0.0, 1.0), cam_off, bad_p)
    assert max(abs(c0[i] - b0[i]) for i in range(3)) < 1e-6                         # bad checksum: ignored
    z0 = shader_offset(rel_ok, (1,1,1,1), (0.0, 1.0), cam_off, control_texels(0, cells, 1, 1, 1, eye=[0.3, 0.4, 0.5], depth=0))
    assert max(abs(z0[i] - b0[i]) for i in range(3)) < 1e-6                         # depth 0: no extension
# a camera that has moved on by half a block or more is ambiguous (the stored eye is only a fraction): no shift, no jump
for far in (0.45, 0.5, 0.55, 0.6, 0.9, 1.3, 1.5, 2.7):
    for cells in (2, 18):
        cam_f = [10.0 + 0.5 + far, 64.0 + 0.5, -20.0 + 0.5]                         # `far` blocks along x from the eye's fraction
        co = [f32(math.floor(c) - c) for c in cam_f]
        rel_f = [f32(4.0 - cam_f[0]), f32(3.0 - cam_f[1]), f32(8.0 + MAP_PLANE - cam_f[2])]
        bb = shader_offset(rel_f, (1,1,1,1), (0.0, 1.0), co, control_texels(0, cells, 1, 1, 1))
        aa = shader_offset(rel_f, (1,1,1,1), (0.0, 1.0), co, control_texels(0, cells, 1, 1, 1, eye=[0.5, 0.5, 0.5], depth=6))
        wrapped = far - math.floor(far + 0.5)                                       # what the shader sees: the difference mod 1
        if abs(wrapped) >= 0.45:
            assert max(abs(aa[i] - bb[i]) for i in range(3)) < 1e-6, ("not faded out", far, aa, bb)
        elif abs(wrapped) < 0.3 and abs(wrapped) > 0.05:
            assert max(abs(aa[i] - bb[i]) for i in range(3)) > 1e-4, ("no correction where one is due", far)
print("extension: ambiguous (half a block or more) camera movement: no correction")
# the weights switch off the sliding along one face axis (the neighbouring face is visible there): no gap opens across that edge
cam_w = [10.5 + 0.2, 64.5 + 0.2, -20.5]; co_w = [f32(math.floor(c) - c) for c in cam_w]
rel_w = [f32(4.0 - cam_w[0]), f32(3.0 - cam_w[1]), f32(8.0 + MAP_PLANE - cam_w[2])]
for cells in (2, 18):
    base_w = shader_offset(rel_w, (1,1,1,1), (0.0, 1.0), co_w, control_texels(0, cells, 1, 1, 1))
    def moved(wu, wv):
        o = shader_offset(rel_w, (1,1,1,1), (0.0, 1.0), co_w, control_texels(0, cells, 1, 1, 1, eye=[0.5, 0.5, 0.5], depth=6, wu=wu, wv=wv))
        return [o[i] - base_w[i] for i in range(3)]
    full, noU, noV, none_ = moved(15, 15), moved(0, 15), moved(15, 0), moved(0, 0)
    # display facing 0 (north): right axis = -x, down axis = -y
    assert abs(full[0]) > 1e-3 and abs(full[1]) > 1e-3
    assert abs(noU[0]) < 1e-9 and abs(noU[1] - full[1]) < 1e-9, ("weight U", noU, full)
    assert abs(noV[1]) < 1e-9 and abs(noV[0] - full[0]) < 1e-9, ("weight V", noV, full)
    assert max(abs(x) for x in none_) < 1e-9
    half = moved(8, 15)
    assert abs(half[0] - full[0] * 8 / 15) < 1e-9
print("extension: per-axis weights scale / switch off the sliding")
print("extension: no shift when the camera is where the picture was drawn; bad checksum / depth 0: ignored")

# untouched: bad magic, bad checksum, ordinary colours, wrong UV, off-lattice positions
cam = [10.3, 64.7, -20.1]; cam_off = [math.floor(c) - c for c in cam]
good = control_texels(0, 2, 1, 1, 1)
bad = control_texels(0, 2, 1, 1, 1, corrupt=True)
rel = [f32(c - cam[i]) for i, c in enumerate([4.5, 3.5, 8.0 + 0.0078906])]   # a lattice-aligned SOUTH-facing map corner... plane offset on z
rel_ok = [f32(4.0 - cam[0]), f32(3.0 - cam[1]), f32(8.0 + MAP_PLANE - cam[2])]
assert shader_offset(rel_ok, (1,1,1,1), (0.0, 1.0), cam_off, good) is not None
assert shader_offset(rel_ok, (1,1,1,1), (0.0, 1.0), cam_off, bad) is None
vanilla = [(random.random(), random.random(), random.random(), 1.0) for _ in range(9)]
assert shader_offset(rel_ok, (1,1,1,1), (0.0, 1.0), cam_off, vanilla) is None
assert shader_offset(rel_ok, (1,1,1,1), (0.3, 1.0), cam_off, good) is None
assert shader_offset(rel_ok, (1,0.5,1,1), (0.0, 1.0), cam_off, good) is None
off_lattice = [f32(4.2 - cam[0]), f32(3.0 - cam[1]), f32(8.0 + MAP_PLANE - cam[2])]
assert shader_offset(off_lattice, (1,1,1,1), (0.0, 1.0), cam_off, good) is None
bad_ext = control_texels(0, 18, 3, 3, 3)
bad_ext[11] = bad_ext[3]
assert shader_offset(rel_ok, (1,1,1,1), (0.0, 1.0), cam_off, bad_ext) is None
print("maps without a valid control block (bad magic/checksum, vanilla colours, wrong UV/colour, off-lattice): untouched")
print("OK")
