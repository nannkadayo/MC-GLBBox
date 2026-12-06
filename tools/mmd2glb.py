#!/usr/bin/env python3
"""
mmd2glb.py - bake a MikuMikuDance model (PMX) + motion (VMD) into a skinned, animated GLB for GLBBox.

Pure standard library. Handles: PMX 2.0/2.1 vertices/materials/bones (incl. IK + append/"fuyo" transforms),
VMD bone keyframes with Bezier interpolation, CCD IK solving (legs), TGA/BMP/PNG textures.
Not handled: physics (hair/skirt stay rigid), morphs/expressions, camera, sphere/toon maps.

usage: mmd2glb.py model.pmx motion.vmd out.glb [--seconds N] [--start S] [--fps 30] [--scale 0.08] [--tex-max 1024]
"""
import json, math, os, struct, sys, zlib


# ----------------------------------------------------------------------------------------------- math
def qmul(a, b):
    ax, ay, az, aw = a
    bx, by, bz, bw = b
    return (aw * bx + ax * bw + ay * bz - az * by,
            aw * by - ax * bz + ay * bw + az * bx,
            aw * bz + ax * by - ay * bx + az * bw,
            aw * bw - ax * bx - ay * by - az * bz)


def qconj(a):
    return (-a[0], -a[1], -a[2], a[3])


def qnorm(a):
    n = math.sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2] + a[3] * a[3])
    return (0.0, 0.0, 0.0, 1.0) if n < 1e-12 else (a[0] / n, a[1] / n, a[2] / n, a[3] / n)


def qrot(q, v):
    x, y, z, w = q
    vx, vy, vz = v
    # v' = v + 2w(q x v) + 2 q x (q x v)
    tx = 2 * (y * vz - z * vy)
    ty = 2 * (z * vx - x * vz)
    tz = 2 * (x * vy - y * vx)
    return (vx + w * tx + (y * tz - z * ty),
            vy + w * ty + (z * tx - x * tz),
            vz + w * tz + (x * ty - y * tx))


def qaxis(axis, angle):
    s = math.sin(angle * 0.5)
    return (axis[0] * s, axis[1] * s, axis[2] * s, math.cos(angle * 0.5))


def qslerp(a, b, t):
    d = a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3]
    if d < 0:
        b = (-b[0], -b[1], -b[2], -b[3])
        d = -d
    if d > 0.9995:
        return qnorm(tuple(a[i] + (b[i] - a[i]) * t for i in range(4)))
    th = math.acos(min(1.0, d))
    sn = math.sin(th)
    s0 = math.sin((1 - t) * th) / sn
    s1 = math.sin(t * th) / sn
    return tuple(s0 * a[i] + s1 * b[i] for i in range(4))


IDENT = (0.0, 0.0, 0.0, 1.0)


def vsub(a, b):
    return (a[0] - b[0], a[1] - b[1], a[2] - b[2])


def vadd(a, b):
    return (a[0] + b[0], a[1] + b[1], a[2] + b[2])


def vlen(a):
    return math.sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2])


def vcross(a, b):
    return (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])


def vdot(a, b):
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


def q_to_euler_yxz(q):
    """Euler angles (x, y, z) for the MMD composition R = Ry * Rx * Rz."""
    x, y, z, w = q
    m21 = 2 * (y * z + w * x)
    sx = max(-1.0, min(1.0, m21))
    ex = math.asin(sx)
    if abs(sx) < 0.99999:
        ey = math.atan2(-2 * (x * z - w * y), 1 - 2 * (x * x + y * y))
        ez = math.atan2(-2 * (x * y - w * z), 1 - 2 * (x * x + z * z))
    else:
        ey = math.atan2(2 * (x * z + w * y), 1 - 2 * (y * y + z * z))
        ez = 0.0
    return ex, ey, ez


def euler_yxz_to_q(ex, ey, ez):
    qy = qaxis((0, 1, 0), ey)
    qx = qaxis((1, 0, 0), ex)
    qz = qaxis((0, 0, 1), ez)
    return qnorm(qmul(qy, qmul(qx, qz)))


# ----------------------------------------------------------------------------------------------- PMX
class Reader:
    def __init__(self, data):
        self.d = data
        self.p = 0

    def u(self, fmt):
        n = struct.calcsize(fmt)
        v = struct.unpack_from('<' + fmt, self.d, self.p)
        self.p += n
        return v if len(v) > 1 else v[0]

    def idx(self, size, signed=True):
        fmt = {1: 'b', 2: 'h', 4: 'i'}[size] if signed else {1: 'B', 2: 'H', 4: 'i'}[size]
        return self.u(fmt)

    def text(self, enc):
        n = self.u('i')
        b = self.d[self.p:self.p + n]
        self.p += n
        return b.decode('utf-16-le' if enc == 0 else 'utf-8', 'replace')


def parse_pmx(path):
    r = Reader(open(path, 'rb').read())
    if r.d[:4] != b'PMX ':
        raise SystemExit('not a PMX file')
    r.p = 4
    version = r.u('f')
    n_glob = r.u('B')
    g = [r.u('B') for _ in range(n_glob)]
    enc, add_uv, vsz, tsz, msz, bsz = g[0], g[1], g[2], g[3], g[4], g[5]
    name = r.text(enc); r.text(enc); r.text(enc); r.text(enc)
    nv = r.u('i')
    verts = []
    for _ in range(nv):
        pos = r.u('3f'); nrm = r.u('3f'); uv = r.u('2f')
        for _ in range(add_uv):
            r.u('4f')
        wt = r.u('B')
        if wt == 0:
            bones = [r.idx(bsz)]; weights = [1.0]
        elif wt == 1:
            b0, b1 = r.idx(bsz), r.idx(bsz); w0 = r.u('f')
            bones = [b0, b1]; weights = [w0, 1 - w0]
        elif wt in (2, 4):
            bones = [r.idx(bsz) for _ in range(4)]
            weights = list(r.u('4f'))
        else:  # SDEF treated as BDEF2
            b0, b1 = r.idx(bsz), r.idx(bsz); w0 = r.u('f')
            r.u('3f'); r.u('3f'); r.u('3f')
            bones = [b0, b1]; weights = [w0, 1 - w0]
        r.u('f')  # edge scale
        verts.append((pos, nrm, uv, bones, weights))
    nf = r.u('i')
    faces = [r.idx(vsz, False) for _ in range(nf)]
    nt = r.u('i')
    textures = [r.text(enc) for _ in range(nt)]
    nm = r.u('i')
    mats = []
    for _ in range(nm):
        mname = r.text(enc); r.text(enc)
        diffuse = r.u('4f'); r.u('3f'); r.u('f'); ambient = r.u('3f')
        flag = r.u('B'); r.u('4f'); r.u('f')
        tex = r.idx(tsz); r.idx(tsz); r.u('B')
        shared = r.u('B')
        if shared:
            r.u('B')
        else:
            r.idx(tsz)
        r.text(enc)
        count = r.u('i')
        mats.append(dict(name=mname, diffuse=diffuse, ambient=ambient, flag=flag, tex=tex, count=count))
    nb = r.u('i')
    bones = []
    for i in range(nb):
        bname = r.text(enc); r.text(enc)
        pos = r.u('3f'); parent = r.idx(bsz); layer = r.u('i'); flags = r.u('H')
        if flags & 0x0001:
            r.idx(bsz)
        else:
            r.u('3f')
        b = dict(name=bname, pos=pos, parent=parent, layer=layer, flags=flags, append=None, ik=None, index=i)
        if flags & 0x0300:
            ap = r.idx(bsz); ratio = r.u('f')
            b['append'] = (ap, ratio, bool(flags & 0x0100), bool(flags & 0x0200))
        if flags & 0x0400:
            r.u('3f')
        if flags & 0x0800:
            r.u('3f'); r.u('3f')
        if flags & 0x2000:
            r.u('i')
        if flags & 0x0020:
            target = r.idx(bsz); loop = r.u('i'); limit = r.u('f'); nl = r.u('i')
            links = []
            for _ in range(nl):
                lb = r.idx(bsz); has = r.u('B')
                mn = mx = None
                if has:
                    mn = r.u('3f'); mx = r.u('3f')
                links.append((lb, mn, mx))
            b['ik'] = dict(target=target, loop=loop, limit=limit, links=links)
        bones.append(b)
    return dict(name=name, version=version, verts=verts, faces=faces, textures=textures, mats=mats, bones=bones)


# ----------------------------------------------------------------------------------------------- VMD
def parse_vmd(path):
    d = open(path, 'rb').read()
    if not d.startswith(b'Vocaloid Motion Data'):
        raise SystemExit('not a VMD file')
    p = 30 + 20
    n = struct.unpack_from('<I', d, p)[0]
    p += 4
    tracks = {}
    for _ in range(n):
        raw = d[p:p + 15]
        name = raw.split(b'\x00')[0].decode('cp932', 'replace')
        frame = struct.unpack_from('<I', d, p + 15)[0]
        px, py, pz, qx, qy, qz, qw = struct.unpack_from('<7f', d, p + 19)
        ip = d[p + 47:p + 111]
        curves = []
        for c in range(4):
            curves.append((ip[16 * c] / 127.0, ip[16 * c + 4] / 127.0, ip[16 * c + 8] / 127.0, ip[16 * c + 12] / 127.0))
        tracks.setdefault(name, []).append((frame, (px, py, pz), qnorm((qx, qy, qz, qw)), curves))
        p += 111
    for k in tracks:
        tracks[k].sort(key=lambda t: t[0])
    return tracks


def bezier(c, x):
    x1, y1, x2, y2 = c
    if x1 == y1 and x2 == y2:
        return x
    lo, hi = 0.0, 1.0
    t = x
    for _ in range(10):
        bx = 3 * (1 - t) * (1 - t) * t * x1 + 3 * (1 - t) * t * t * x2 + t * t * t
        if abs(bx - x) < 1e-4:
            break
        if bx < x:
            lo = t
        else:
            hi = t
        t = (lo + hi) * 0.5
    return 3 * (1 - t) * (1 - t) * t * y1 + 3 * (1 - t) * t * t * y2 + t * t * t


class Track:
    def __init__(self, keys):
        self.keys = keys
        self.i = 0

    def sample(self, f):
        ks = self.keys
        if f <= ks[0][0]:
            return ks[0][1], ks[0][2]
        if f >= ks[-1][0]:
            return ks[-1][1], ks[-1][2]
        i = self.i
        if ks[i][0] > f:
            i = 0
        while ks[i + 1][0] <= f:
            i += 1
        self.i = i
        a, b = ks[i], ks[i + 1]
        t = (f - a[0]) / float(b[0] - a[0])
        cx, cy, cz, cr = b[3]
        tx, ty, tz = bezier(cx, t), bezier(cy, t), bezier(cz, t)
        pos = (a[1][0] + (b[1][0] - a[1][0]) * tx, a[1][1] + (b[1][1] - a[1][1]) * ty, a[1][2] + (b[1][2] - a[1][2]) * tz)
        return pos, qslerp(a[2], b[2], bezier(cr, t))


# ----------------------------------------------------------------------------------------------- skeleton solver
class Skeleton:
    def __init__(self, bones):
        self.bones = bones
        self.n = len(bones)
        self.rest = [tuple(b['pos']) for b in bones]
        self.offset = []
        for b in bones:
            self.offset.append(vsub(b['pos'], bones[b['parent']]['pos']) if b['parent'] >= 0 else tuple(b['pos']))
        self.order = sorted(range(self.n), key=lambda i: (bones[i]['layer'], i))
        self.lrot = [IDENT] * self.n
        self.ltrans = [(0.0, 0.0, 0.0)] * self.n
        self.grot = [IDENT] * self.n
        self.gpos = list(self.rest)
        self.anim_rot = [IDENT] * self.n
        self.anim_trans = [(0.0, 0.0, 0.0)] * self.n

    def update_global(self, i):
        b = self.bones[i]
        p = b['parent']
        lp = vadd(self.offset[i], self.ltrans[i])
        if p < 0:
            self.grot[i] = self.lrot[i]
            self.gpos[i] = lp
        else:
            self.grot[i] = qmul(self.grot[p], self.lrot[i])
            self.gpos[i] = vadd(self.gpos[p], qrot(self.grot[p], lp))

    def chain_to(self, target, stop):
        """bone indices from just below `stop` down to `target` (inclusive)."""
        path = []
        i = target
        while i >= 0 and i != stop:
            path.append(i)
            i = self.bones[i]['parent']
        path.reverse()
        return path

    def solve_ik(self, ib):
        ik = self.bones[ib]['ik']
        target = ik['target']
        goal = self.gpos[ib]
        for it in range(ik['loop']):
            if vlen(vsub(self.gpos[target], goal)) < 1e-4:
                break
            for (lb, mn, mx) in ik['links']:
                eff = self.gpos[target]
                inv = qconj(self.grot[lb])
                ve = qrot(inv, vsub(eff, self.gpos[lb]))
                vt = qrot(inv, vsub(goal, self.gpos[lb]))
                le, lt = vlen(ve), vlen(vt)
                if le * lt < 1e-10:
                    continue
                ve = (ve[0] / le, ve[1] / le, ve[2] / le)
                vt = (vt[0] / lt, vt[1] / lt, vt[2] / lt)
                ang = math.acos(max(-1.0, min(1.0, vdot(ve, vt))))
                if ang < 1e-5:
                    continue
                ang = min(ang, ik['limit'])
                axis = vcross(ve, vt)
                la = vlen(axis)
                if la < 1e-9:
                    continue
                axis = (axis[0] / la, axis[1] / la, axis[2] / la)
                if mn is not None:
                    xonly = mn[1] == 0 and mx[1] == 0 and mn[2] == 0 and mx[2] == 0
                    if xonly:
                        axis = (1.0 if axis[0] >= 0 else -1.0, 0.0, 0.0)
                q = qnorm(qmul(self.lrot[lb], qaxis(axis, ang)))
                if mn is not None:
                    ex, ey, ez = q_to_euler_yxz(q)
                    ex = max(mn[0], min(mx[0], ex))
                    ey = max(mn[1], min(mx[1], ey))
                    ez = max(mn[2], min(mx[2], ez))
                    q = euler_yxz_to_q(ex, ey, ez)
                self.lrot[lb] = q
                for bi in self.chain_to(target, self.bones[lb]['parent']):
                    self.update_global(bi)

    def pose(self):
        for i in self.order:
            b = self.bones[i]
            rot = self.anim_rot[i]
            trans = self.anim_trans[i]
            ap = b['append']
            if ap is not None:
                src, ratio, do_rot, do_move = ap
                if src >= 0:
                    if do_rot:
                        sq = self.lrot[src]
                        r = qslerp(IDENT, sq, abs(ratio))
                        if ratio < 0:
                            r = qconj(r)
                        rot = qnorm(qmul(rot, r))
                    if do_move:
                        st = self.ltrans[src]
                        trans = (trans[0] + st[0] * ratio, trans[1] + st[1] * ratio, trans[2] + st[2] * ratio)
            self.lrot[i] = rot
            self.ltrans[i] = trans
            self.update_global(i)
            if b['ik'] is not None:
                self.solve_ik(i)


# ----------------------------------------------------------------------------------------------- images
def decode_tga(data):
    idlen, cmap, itype = data[0], data[1], data[2]
    w, h = struct.unpack_from('<HH', data, 12)
    bpp, desc = data[16], data[17]
    p = 18 + idlen + (struct.unpack_from('<H', data, 5)[0] * ((data[7] + 7) // 8) if cmap else 0)
    if itype not in (2, 10) or bpp not in (24, 32):
        return None
    bytespp = bpp // 8
    n = w * h
    if itype == 2:
        raw = data[p:p + n * bytespp]
    else:
        out = bytearray()
        while len(out) < n * bytespp:
            hdr = data[p]; p += 1
            cnt = (hdr & 0x7F) + 1
            if hdr & 0x80:
                out += data[p:p + bytespp] * cnt
                p += bytespp
            else:
                out += data[p:p + cnt * bytespp]
                p += cnt * bytespp
        raw = bytes(out[:n * bytespp])
    rgba = bytearray(n * 4)
    rgba[0::4] = raw[2::bytespp]
    rgba[1::4] = raw[1::bytespp]
    rgba[2::4] = raw[0::bytespp]
    rgba[3::4] = raw[3::bytespp] if bytespp == 4 else b'\xff' * n
    if not (desc & 0x20):  # bottom-left origin -> flip
        rows = [rgba[y * w * 4:(y + 1) * w * 4] for y in range(h)]
        rows.reverse()
        rgba = bytearray(b''.join(rows))
    return w, h, rgba


def decode_bmp(data):
    if data[:2] != b'BM':
        return None
    off = struct.unpack_from('<I', data, 10)[0]
    hsz = struct.unpack_from('<I', data, 14)[0]
    w, h = struct.unpack_from('<ii', data, 18)
    bpp = struct.unpack_from('<H', data, 28)[0]
    comp = struct.unpack_from('<I', data, 30)[0]
    if comp not in (0, 3) or bpp not in (8, 24, 32):
        return None
    flip = h > 0
    h = abs(h)
    rgba = bytearray(w * h * 4)
    pal = None
    if bpp == 8:
        pal = []
        for i in range(256):
            b, g, r, _ = data[14 + hsz + i * 4:14 + hsz + i * 4 + 4]
            pal.append((r, g, b))
    stride = ((w * bpp + 31) // 32) * 4
    for y in range(h):
        row = data[off + y * stride: off + y * stride + stride]
        dy = (h - 1 - y) if flip else y
        o = dy * w * 4
        for x in range(w):
            if bpp == 24:
                b, g, r = row[x * 3:x * 3 + 3]; a = 255
            elif bpp == 32:
                b, g, r, a = row[x * 4:x * 4 + 4]
            else:
                r, g, b = pal[row[x]]; a = 255
            rgba[o + x * 4:o + x * 4 + 4] = bytes((r, g, b, a))
    return w, h, rgba


def downscale(w, h, rgba, maxsize):
    while w > maxsize or h > maxsize:
        nw, nh = w // 2, h // 2
        out = bytearray(nw * nh * 4)
        for c in range(4):
            ch = rgba[c::4]
            res = bytearray(nw * nh)
            for y in range(nh):
                a = ch[(2 * y) * w:(2 * y) * w + w]
                b = ch[(2 * y + 1) * w:(2 * y + 1) * w + w]
                res[y * nw:(y + 1) * nw] = bytes((a[2 * x] + a[2 * x + 1] + b[2 * x] + b[2 * x + 1]) >> 2 for x in range(nw))
            out[c::4] = res
        w, h, rgba = nw, nh, out
    return w, h, rgba


def encode_png(w, h, rgba, alpha=True):
    raw = bytearray()
    for y in range(h):
        raw.append(0)
        raw += rgba[y * w * 4:(y + 1) * w * 4]

    def chunk(t, d):
        c = struct.pack('>I', len(d)) + t + d
        return c + struct.pack('>I', zlib.crc32(t + d) & 0xFFFFFFFF)

    return (b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', w, h, 8, 6, 0, 0, 0))
            + chunk(b'IDAT', zlib.compress(bytes(raw), 6)) + chunk(b'IEND', b''))


# ----------------------------------------------------------------------------------------------- main conversion
def main():
    args = sys.argv[1:]
    opts = {'--seconds': 0.0, '--start': 0.0, '--fps': 30.0, '--scale': 0.08, '--tex-max': 1024.0}
    pos_args = []
    i = 0
    while i < len(args):
        if args[i] in opts:
            opts[args[i]] = float(args[i + 1]); i += 2
        else:
            pos_args.append(args[i]); i += 1
    if len(pos_args) != 3:
        raise SystemExit(__doc__)
    pmx_path, vmd_path, out_path = pos_args
    scale = opts['--scale']
    pmx = parse_pmx(pmx_path)
    tracks_raw = parse_vmd(vmd_path)
    bones = pmx['bones']
    nb = len(bones)
    print('model:', pmx['name'], 'vertices', len(pmx['verts']), 'faces', len(pmx['faces']) // 3, 'materials', len(pmx['mats']), 'bones', nb)
    by_name = {b['name']: i for i, b in enumerate(bones)}
    tracks = {}
    missing = []
    for name, keys in tracks_raw.items():
        if name in by_name:
            tracks[by_name[name]] = Track(keys)
        else:
            missing.append(name)
    print('motion bones matched', len(tracks), 'unmatched', len(missing), missing[:12])
    last_frame = max(k.keys[-1][0] for k in tracks.values())
    fps = opts['--fps']
    start_f = int(opts['--start'] * 30)
    end_f = last_frame if opts['--seconds'] <= 0 else min(last_frame, start_f + int(opts['--seconds'] * 30))
    print('motion frames', last_frame, '= %.1fs; baking %d..%d at %d fps' % (last_frame / 30.0, start_f, end_f, fps))

    # which bones are deform-relevant (weighted) or ancestors of weighted ones
    used = set()
    for v in pmx['verts']:
        for b, w in zip(v[3], v[4]):
            if w > 0 and b >= 0:
                used.add(b)
    keep = set(used)
    for b in list(used):
        p = bones[b]['parent']
        while p >= 0 and p not in keep:
            keep.add(p)
            p = bones[p]['parent']

    sk = Skeleton(bones)
    nframes = int((end_f - start_f) / 30.0 * fps) + 1
    rot_bytes = {b: bytearray() for b in keep}
    trans_bytes = {b: bytearray() for b in keep}
    rot_first = {}
    trans_first = {}
    rot_var = {b: False for b in keep}
    trans_var = {b: False for b in keep}
    prev_q = {}
    times = []
    for fi in range(nframes):
        f = start_f + fi * 30.0 / fps
        times.append(fi / fps)
        for bi, tr in tracks.items():
            p, q = tr.sample(f)
            sk.anim_trans[bi] = p
            sk.anim_rot[bi] = q
        sk.pose()
        for b in keep:
            q = sk.lrot[b]
            if b in prev_q:
                pq = prev_q[b]
                if pq[0] * q[0] + pq[1] * q[1] + pq[2] * q[2] + pq[3] * q[3] < 0:
                    q = (-q[0], -q[1], -q[2], -q[3])
            prev_q[b] = q
            # left-handed (MMD) -> right-handed (glTF): mirror z
            fq = (-q[0], -q[1], q[2], q[3])
            t = sk.ltrans[b]
            ft = ((sk.offset[b][0] + t[0]) * scale, (sk.offset[b][1] + t[1]) * scale, -(sk.offset[b][2] + t[2]) * scale)
            if b not in rot_first:
                rot_first[b] = fq
                trans_first[b] = ft
            else:
                if max(abs(fq[i] - rot_first[b][i]) for i in range(4)) > 1e-4:
                    rot_var[b] = True
                if max(abs(ft[i] - trans_first[b][i]) for i in range(3)) > 1e-5:
                    trans_var[b] = True
            rot_bytes[b] += struct.pack('<4f', *fq)
            trans_bytes[b] += struct.pack('<3f', *ft)
        if fi % 300 == 0:
            print('  frame', fi, '/', nframes)
            sys.stdout.flush()

    # ---------- geometry per material (vertices compacted per material, z mirrored, winding fixed)
    verts = pmx['verts']
    faces = pmx['faces']
    # decide winding: compare geometric normal with vertex normals after mirroring
    agree = 0
    for t in range(0, min(len(faces) // 3, 4000)):
        a, b, c = faces[t * 3:t * 3 + 3]
        pa, pb, pc = [(verts[k][0][0], verts[k][0][1], -verts[k][0][2]) for k in (a, b, c)]
        gn = vcross(vsub(pb, pa), vsub(pc, pa))
        vn = tuple(sum(verts[k][1][i] for k in (a, b, c)) * (1 if i < 2 else -1) for i in range(3))
        agree += 1 if vdot(gn, vn) > 0 else -1
    reverse = agree < 0
    print('winding: after mirroring', 'reversing' if reverse else 'keeping', '(score %d)' % agree)

    bin_ = bytearray()
    views, accessors = [], []

    def add_view(data, target=None):
        while len(bin_) % 4:
            bin_.append(0)
        v = {'buffer': 0, 'byteOffset': len(bin_), 'byteLength': len(data)}
        if target:
            v['target'] = target
        bin_.extend(data)
        views.append(v)
        return len(views) - 1

    def add_acc(view, ctype, count, typ, mn=None, mx=None):
        a = {'bufferView': view, 'componentType': ctype, 'count': count, 'type': typ}
        if mn is not None:
            a['min'] = mn; a['max'] = mx
        accessors.append(a)
        return len(accessors) - 1

    # textures -> PNG images
    base_dir = os.path.dirname(pmx_path)
    images, tex_cache = [], {}
    glb_materials, prims = [], []

    def load_texture(rel):
        rel = rel.replace('\\', '/')
        if rel in tex_cache:
            return tex_cache[rel]
        path = os.path.join(base_dir, rel)
        res = None
        if os.path.isfile(path):
            data = open(path, 'rb').read()
            dec = decode_tga(data) if path.lower().endswith('.tga') else decode_bmp(data) if path.lower().endswith('.bmp') else None
            if dec is None and data[:8] == b'\x89PNG\r\n\x1a\n':
                res = ('png', data, True)
            elif dec is not None:
                w, h, rgba = dec
                w, h, rgba = downscale(w, h, rgba, int(opts['--tex-max']))
                has_alpha = min(rgba[3::4]) < 250
                res = ('png', encode_png(w, h, rgba), has_alpha)
        tex_cache[rel] = res
        return res

    tex_img_index = {}
    face_pos = 0
    pos_acc_min = [1e30] * 3
    pos_acc_max = [-1e30] * 3
    for mi, m in enumerate(pmx['mats']):
        cnt = m['count']
        idxs = faces[face_pos:face_pos + cnt]
        face_pos += cnt
        if m['diffuse'][3] < 0.01 or cnt == 0:
            continue
        remap, vlist = {}, []
        tri = []
        for k in idxs:
            if k not in remap:
                remap[k] = len(vlist)
                vlist.append(k)
            tri.append(remap[k])
        if reverse:
            for t in range(0, len(tri), 3):
                tri[t + 1], tri[t + 2] = tri[t + 2], tri[t + 1]
        P = bytearray(); N = bytearray(); U = bytearray(); J = bytearray(); W = bytearray()
        mn = [1e30] * 3; mx = [-1e30] * 3
        for k in vlist:
            pos, nrm, uv, vb, vw = verts[k]
            p3 = (pos[0] * scale, pos[1] * scale, -pos[2] * scale)
            for a in range(3):
                mn[a] = min(mn[a], p3[a]); mx[a] = max(mx[a], p3[a])
            P += struct.pack('<3f', *p3)
            N += struct.pack('<3f', nrm[0], nrm[1], -nrm[2])
            U += struct.pack('<2f', uv[0], uv[1])
            bl = [(b, w) for b, w in zip(vb, vw) if b >= 0 and w > 0][:4]
            if not bl:
                bl = [(0, 1.0)]
            tot = sum(w for _, w in bl)
            bl = bl + [(0, 0.0)] * (4 - len(bl))
            J += struct.pack('<4H', *[b for b, _ in bl])
            W += struct.pack('<4f', *[w / tot for _, w in bl])
        prim_attr = {
            'POSITION': add_acc(add_view(bytes(P), 34962), 5126, len(vlist), 'VEC3', mn, mx),
            'NORMAL': add_acc(add_view(bytes(N), 34962), 5126, len(vlist), 'VEC3'),
            'TEXCOORD_0': add_acc(add_view(bytes(U), 34962), 5126, len(vlist), 'VEC2'),
            'JOINTS_0': add_acc(add_view(bytes(J), 34962), 5123, len(vlist), 'VEC4'),
            'WEIGHTS_0': add_acc(add_view(bytes(W), 34962), 5126, len(vlist), 'VEC4'),
        }
        itype = 5125
        ib = add_acc(add_view(struct.pack('<%dI' % len(tri), *tri), 34963), itype, len(tri), 'SCALAR')
        # material
        d = m['diffuse']; amb = m['ambient']
        col = [min(1.0, d[0] + amb[0]), min(1.0, d[1] + amb[1]), min(1.0, d[2] + amb[2]), d[3]]
        gm = {'name': m['name'], 'pbrMetallicRoughness': {'baseColorFactor': col, 'metallicFactor': 0.0, 'roughnessFactor': 1.0},
              'doubleSided': bool(m['flag'] & 1)}
        if m['tex'] >= 0 and m['tex'] < len(pmx['textures']):
            t = load_texture(pmx['textures'][m['tex']])
            if t is not None:
                key = pmx['textures'][m['tex']]
                if key not in tex_img_index:
                    vi = add_view(t[1])
                    images.append({'bufferView': vi, 'mimeType': 'image/png'})
                    tex_img_index[key] = len(images) - 1
                gm['pbrMetallicRoughness']['baseColorTexture'] = {'index': tex_img_index[key]}
                if t[2] or d[3] < 0.999:
                    gm['alphaMode'] = 'MASK'
                    gm['alphaCutoff'] = 0.5
        elif d[3] < 0.999:
            gm['alphaMode'] = 'MASK'
            gm['alphaCutoff'] = 0.5
        glb_materials.append(gm)
        prims.append({'attributes': prim_attr, 'indices': ib, 'material': len(glb_materials) - 1})
    print('primitives', len(prims), 'images', len(images))

    # ---------- skeleton nodes + animation
    nodes = []
    children = {i: [] for i in range(nb)}
    roots = []
    for i, b in enumerate(bones):
        if b['parent'] >= 0:
            children[b['parent']].append(i)
        else:
            roots.append(i)
    for i, b in enumerate(bones):
        off = sk.offset[i]
        node = {'name': b['name'] or ('bone%d' % i), 'translation': [off[0] * scale, off[1] * scale, -off[2] * scale]}
        if children[i]:
            node['children'] = children[i]
        nodes.append(node)
    ibm = bytearray()
    for i in range(nb):
        gx, gy, gz = bones[i]['pos'][0] * scale, bones[i]['pos'][1] * scale, -bones[i]['pos'][2] * scale
        ibm += struct.pack('<16f', 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, -gx, -gy, -gz, 1)
    ibm_acc = add_acc(add_view(bytes(ibm)), 5126, nb, 'MAT4')
    nodes.append({'name': 'MikuMesh', 'mesh': 0, 'skin': 0})

    time_acc = None
    samplers, channels = [], []
    if nframes > 1:
        tb = struct.pack('<%df' % nframes, *times)
        time_acc = add_acc(add_view(tb), 5126, nframes, 'SCALAR', [0.0], [times[-1]])
    n_rot = n_trans = 0
    for b in sorted(keep):
        if rot_var[b] and time_acc is not None:
            acc = add_acc(add_view(bytes(rot_bytes[b])), 5126, nframes, 'VEC4')
            samplers.append({'input': time_acc, 'output': acc, 'interpolation': 'LINEAR'})
            channels.append({'sampler': len(samplers) - 1, 'target': {'node': b, 'path': 'rotation'}})
            n_rot += 1
        else:
            q = rot_first[b]
            nodes[b]['rotation'] = [q[0], q[1], q[2], q[3]]
        if trans_var[b] and time_acc is not None:
            acc = add_acc(add_view(bytes(trans_bytes[b])), 5126, nframes, 'VEC3')
            samplers.append({'input': time_acc, 'output': acc, 'interpolation': 'LINEAR'})
            channels.append({'sampler': len(samplers) - 1, 'target': {'node': b, 'path': 'translation'}})
            n_trans += 1
        else:
            t = trans_first[b]
            nodes[b]['translation'] = [t[0], t[1], t[2]]
    print('animated channels: rotation %d translation %d, duration %.1fs' % (n_rot, n_trans, times[-1] if times else 0))

    root = {
        'asset': {'version': '2.0', 'generator': 'GLBBox mmd2glb'},
        'scene': 0,
        'scenes': [{'nodes': roots + [len(nodes) - 1]}],
        'nodes': nodes,
        'meshes': [{'name': 'Miku', 'primitives': prims}],
        'skins': [{'joints': list(range(nb)), 'inverseBindMatrices': ibm_acc}],
        'materials': glb_materials,
        'accessors': accessors,
        'bufferViews': views,
        'buffers': [{'byteLength': len(bin_)}],
    }
    if images:
        root['images'] = images
        root['textures'] = [{'source': i, 'sampler': 0} for i in range(len(images))]
        root['samplers'] = [{'magFilter': 9729, 'minFilter': 9987, 'wrapS': 10497, 'wrapT': 10497}]
        for gm in glb_materials:
            bt = gm['pbrMetallicRoughness'].get('baseColorTexture')
            if bt is not None:
                bt['index'] = bt['index']  # texture index == image index
    if channels:
        root['animations'] = [{'name': 'dance', 'samplers': samplers, 'channels': channels}]
    js = json.dumps(root, separators=(',', ':')).encode('utf-8')
    jp = (4 - len(js) % 4) % 4
    bp = (4 - len(bin_) % 4) % 4
    total = 12 + 8 + len(js) + jp + 8 + len(bin_) + bp
    with open(out_path, 'wb') as f:
        f.write(struct.pack('<III', 0x46546C67, 2, total))
        f.write(struct.pack('<II', len(js) + jp, 0x4E4F534A)); f.write(js); f.write(b' ' * jp)
        f.write(struct.pack('<II', len(bin_) + bp, 0x004E4942)); f.write(bytes(bin_)); f.write(b'\x00' * bp)
    print('wrote', out_path, '%.1f MB' % (total / 1e6))


if __name__ == '__main__':
    main()
