"""How far the shader's parallax correction can be trusted when the eye is close to a face (focus mode puts the picture on frames of
other faces, relocated by header). A picture is drawn for the eye at distance h0 from the display plane; the camera then moves by
`move` blocks; the table gives the worst distance (blocks) between where the shader shows a model point and where it should be.
Uses the shader port in simulate_mapctl.py.   Run:  python -I simulate_parallax_range.py"""
import ast, math, random, os
src = open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "simulate_mapctl.py"), encoding="utf-8").read()
tree = ast.parse(src)
keep = [n for n in tree.body if isinstance(n, (ast.FunctionDef, ast.Import, ast.Assign)) and n.lineno <= 330]
mod = ast.Module(body=keep, type_ignores=[])
g = {}
exec(compile(mod, "sim", "exec"), g)
globals().update(g)

def trial(h0, move_len, reloc, rng):
    """face S (disp 1), frame of the opposite face (phys 0): the eye is h0 from the plane, then the camera moves by move_len."""
    disp, phys = 1, rng.choice([1, 0, 2, 3])
    cell = [0, 0, 5]                                  # frame's cell: z = 5 is the south face layer
    centre = [cell[i] + 0.5 for i in range(3)]
    du, dv, dn = reloc
    target_centre = [centre[i] + U[disp][i] * du + V[disp][i] * dv + DIR[disp][i] * dn for i in range(3)]
    axis = 2
    plane = target_centre[axis] - DIR[disp][axis] * MAP_REACH
    depth_q = 6                                       # 1.5 blocks, as for a 3-block box
    h = depth_q * 0.25
    eye0 = [target_centre[0] + rng.uniform(-0.4, 0.4), target_centre[1] + rng.uniform(-0.4, 0.4), plane + h0]
    dirv = [rng.uniform(-1, 1) for _ in range(3)]
    nrm = math.sqrt(sum(x * x for x in dirv))
    eye1 = [eye0[i] + dirv[i] / nrm * move_len for i in range(3)]
    if eye1[2] - plane < 0.0: return None             # the camera would be behind the plane
    tgt0 = [target_centre[0] + rng.uniform(-0.5, 0.5), target_centre[1] + rng.uniform(-0.5, 0.5), plane]
    t = (h0 + h) / h0
    X = [eye0[i] + (tgt0[i] - eye0[i]) * t for i in range(3)]
    p0 = ray_window(eye0, X, target_centre, disp)
    p1 = ray_window(eye1, X, target_centre, disp)
    cam = list(eye1)
    cam_off = [f32(math.floor(cam[i]) - cam[i]) for i in range(3)]
    texels = control_texels(disp, 1, 0, 0, 0, eye=eye0, depth=depth_q, reloc=reloc if reloc != (0, 0, 0) else None)
    base = control_texels(disp, 1, 0, 0, 0, reloc=reloc if reloc != (0, 0, 0) else None)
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
    got = [quad[0][i] + ss * (quad[1][i] - quad[0][i]) + tt * (quad[3][i] - quad[0][i]) for i in range(3)]
    err_par = math.dist(got, p1)
    err_none = math.dist(p0, p1)                      # no correction at all: the old picture stays where it was
    return err_par, err_none, math.dist(got, p0)

rng = random.Random(5)
print("eye h0 | move  | reloc          | worst err with parallax | worst err without | worst shift applied   (blocks)")
for h0 in (0.05, 0.15, 0.4, 1.0, 3.0):
    for mv in (0.05, 0.15, 0.3):
        for reloc in ((0, 0, 0), (3, -2, 0), (2, 1, -4)):
            ep = en = sh = 0.0
            n = 0
            for _ in range(400):
                r = trial(h0, mv, reloc, rng)
                if r is None: continue
                ep, en, sh = max(ep, r[0]), max(en, r[1]), max(sh, r[2]); n += 1
            print("%5.2f  | %4.2f  | %-14s | %8.4f%s | %8.4f | %8.4f   n=%d" % (h0, mv, reloc, ep, "  <-- worse" if ep > en * 1.5 and ep > 0.02 else "", en, sh, n))
