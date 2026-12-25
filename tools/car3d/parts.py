# The car's opening parts, for the stage to draw live over its frames (ui/CarParts.kt): the four doors, the boot's lid and the bonnet cut out of
# the model along its own seams, each with an inner side, a rim and a hinge; the frame round each hole; the cabin, the boot and the engine's room
# behind them; and the rest of the body as a thin mesh for depth only, so that what opens goes behind the body where it should.
#   python -I parts.py <mesh.bin> <basecolor.jpg> <rm.png> <out dir>      writes car-parts.bin and car-parts.webp (assets/car)
# The model is one closed skin with no doors in it. Its seams are grooves in that skin: seen in relief on a flat picture of each side (`relief`),
# and the outlines below follow them, in those pictures' px (8 to a unit of the model; 1 unit is about 25 mm of the car).
import json, struct, sys, os
import numpy as np, numba as nb
from concurrent.futures import ThreadPoolExecutor
from scipy.ndimage import gaussian_filter, map_coordinates, distance_transform_edt
from scipy.spatial import Delaunay
from PIL import Image, ImageDraw, ImageFilter
Image.MAX_IMAGE_PIXELS = None
S = 8

# ---------------------------------------------------------------------------------------------------------------- the model and its flat pictures
def load(p):
    b = open(p, 'rb').read(); v, n, i = struct.unpack('<III', b[4:16]); o = 16
    pos = np.frombuffer(b, np.float32, n * 3, o).reshape(-1, 3); o += n * 12
    nrm = np.frombuffer(b, np.float32, n * 3, o).reshape(-1, 3); o += n * 12
    uv = np.frombuffer(b, np.float32, n * 2, o).reshape(-1, 2); o += n * 8
    return pos.astype(np.float64), nrm.astype(np.float64), uv.astype(np.float64), np.frombuffer(b, np.uint32, i, o).reshape(-1, 3).astype(np.int64)

@nb.njit(cache=True, nogil=True)
def raster(P, T, w, h):
    Z = np.full((h, w), -1e9, np.float32); I = np.full((h, w), -1, np.int32); B = np.zeros((h, w, 2), np.float32)
    for t in range(T.shape[0]):
        x0, y0, z0 = P[T[t, 0]]; x1, y1, z1 = P[T[t, 1]]; x2, y2, z2 = P[T[t, 2]]
        d = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0)
        if abs(d) < 1e-9: continue
        for y in range(max(0, int(np.ceil(min(y0, y1, y2) - .5))), min(h - 1, int(np.floor(max(y0, y1, y2) - .5))) + 1):
            for x in range(max(0, int(np.ceil(min(x0, x1, x2) - .5))), min(w - 1, int(np.floor(max(x0, x1, x2) - .5))) + 1):
                l1 = ((x + .5 - x0) * (y2 - y0) - (x2 - x0) * (y + .5 - y0)) / d; l2 = ((x1 - x0) * (y + .5 - y0) - (x + .5 - x0) * (y1 - y0)) / d; l0 = 1 - l1 - l2
                if l0 < -1e-5 or l1 < -1e-5 or l2 < -1e-5: continue
                z = l0 * z0 + l1 * z1 + l2 * z2
                if z > Z[y, x]: Z[y, x] = z; I[y, x] = t; B[y, x, 0] = l1; B[y, x, 1] = l2
    return Z, I, B

X, Y, K = np.eye(3); Q = np.sqrt(.5)
class View:
    """A flat picture of the car: `u` to the right, `v` up, `d` towards whoever looks."""
    def __init__(s, u, v, d, lo, size): s.u, s.v, s.d, s.lo, (s.w, s.h) = np.array(u, float), np.array(v, float), np.array(d, float), lo, size
    def px(s, p): return np.stack([(p @ s.u - s.lo[0]) * S, s.h - (p @ s.v - s.lo[1]) * S, p @ s.d], -1)
    def at(s, x, y, depth): return np.outer(x / S + s.lo[0], s.u) + np.outer((s.h - y) / S + s.lo[1], s.v) + np.outer(depth, s.d)
VIEWS = {'right': View(X, Y, K, (-97, -1), (1552, 488)), 'left': View(-X, Y, -K, (-97, -1), (1552, 488)), 'top': View(X, -K, Y, (-97, -42), (1552, 672)), 'lid': View(K, (Q, Q, 0), (-Q, Q, 0), (-42, -60), (672, 1000))}

def bilinear(img, u):
    h, w = img.shape[:2]; x = np.clip(u[:, 0] * w - .5, 0, w - 1.001); y = np.clip(u[:, 1] * h - .5, 0, h - 1.001); i = x.astype(int); j = y.astype(int); f = (x - i)[:, None]; g = (y - j)[:, None]; I = img.astype(np.float32)
    return (I[j, i] * (1 - f) + I[j, i + 1] * f) * (1 - g) + (I[j + 1, i] * (1 - f) + I[j + 1, i + 1] * f) * g

def ironed(n):
    a = np.stack([gaussian_filter(n[..., k], 1.) for k in range(3)], -1); b = np.stack([gaussian_filter(n[..., k], 6.) for k in range(3)], -1); a /= np.linalg.norm(a, axis=-1, keepdims=True) + 1e-9; b /= np.linalg.norm(b, axis=-1, keepdims=True) + 1e-9
    w = gaussian_filter(np.linalg.norm(a - b, axis=-1), 1.5); w = np.clip((w - .05) / .09, 0, 1)[..., None]; r = a * w + b * (1 - w); return r / (np.linalg.norm(r, axis=-1, keepdims=True) + 1e-9)

class Flat:
    """What a view sees: depth, normal, colour (sRGB) and roughness."""
    def __init__(s, view, mesh, base, rm):
        pos, nrm, uv, idx = mesh; s.view = view
        Z, I, B = raster(view.px(pos), idx, view.w, view.h); hit = I >= 0; t = idx[I[hit]]; l1 = B[hit][:, :1]; l2 = B[hit][:, 1:]; l0 = 1 - l1 - l2
        n = nrm[t[:, 0]] * l0 + nrm[t[:, 1]] * l1 + nrm[t[:, 2]] * l2; n /= np.linalg.norm(n, axis=1, keepdims=True) + 1e-9
        q = uv[t[:, 0]] * l0 + uv[t[:, 1]] * l1 + uv[t[:, 2]] * l2
        s.hit = hit; s.z = np.where(hit, Z, np.nan).astype(np.float64)
        s.n = np.zeros((view.h, view.w, 3)); s.n[hit] = n
        s.c = np.zeros((view.h, view.w, 3), np.float32); s.c[hit] = bilinear(base, q)
        s.r = np.ones((view.h, view.w), np.float32) * 255; s.r[hit] = bilinear(rm, q)[:, 0]
        i = tuple(distance_transform_edt(~hit, return_distances=False, return_indices=True)); s.c = s.c[i]; s.r = s.r[i]

# ---------------------------------------------------------------------------------------------------------------- the outlines, px of the flat pictures (a third number 1: a corner, which stays sharp)
SPLIT = [(867.5, 39.5, 1), (857.5, 95), (849, 140), (840, 175), (832.5, 220), (830, 270), (830, 320), (827.5, 383.5, 1)]
FRONT = [(487.5, 151, 1), (505, 141), (540, 121), (580, 102.5), (640, 71), (690, 56), (740, 47.5), (790, 42.5)] + SPLIT + [(640, 386.5), (482.5, 390, 1), (476, 365), (470, 310), (467.5, 255), (469, 210), (475, 180), (487, 163)]
REAR = [(867.5, 39.5, 1), (940, 43.5), (990, 49.5), (1040, 57), (1107.5, 67, 1), (1120, 85), (1140, 110), (1157.5, 135), (1180, 161.5, 1), (1179, 175), (1170, 200), (1155, 222.5), (1130, 247.5), (1105, 275), (1085, 300), (1060, 332.5), (1035, 355), (1005, 371.5), (970, 380), (915, 383)] + SPLIT[:0:-1]
LID_HALF = [(336, 712.5), (293, 711), (250, 707.8), (220, 703.2), (200, 697.8), (176.7, 687.2), (160, 672.5), (150, 654, 1), (141, 668), (130, 697), (121.7, 723), (113, 749.5, 1), (126.7, 773), (149, 797, 1), (148.3, 813), (156.7, 836.7), (163.3, 856.7), (175, 876.7), (190, 889.5), (206.7, 895), (250, 898.3), (336, 900.7)]
BONNET_HALF = [(1187.5, 336), (1183, 273), (1175, 200), (1163, 157), (1146, 117), (1140, 101, 1), (1153, 90.5, 1), (1200, 95.5), (1250, 102), (1300, 110.5), (1350, 122), (1393, 135.5), (1433, 148), (1453, 162), (1473, 183.5), (1493, 213.5), (1510, 247), (1516.7, 277), (1518, 327), (1518, 336)]
mirror = lambda half, c=336: half + [((p[0], 2 * c - p[1]) if half is BONNET_HALF else (2 * c - p[0], p[1])) + tuple(p[2:]) for p in half[-2:0:-1]]

belt = lambda x: 155 - (x - 560) * .0315                                                    # where the paint begins under the windows, left picture
def belt_points(poly):
    x = np.arange(poly[:, 0].min() + 14, poly[:, 0].max() - 10, 9.); q = np.vstack([np.stack([x, belt(x) + o], 1) for o in (-7., -2., 2.5)]); q = q[inside(poly, q)]; return q[dist(poly, q) > 7]

def smooth(poly, rounds=3):
    """Corner cutting between the corners that are to stay."""
    p = [(a[0], a[1], len(a) > 2) for a in poly]
    for _ in range(rounds):
        q = []
        for i, a in enumerate(p):
            b = p[(i + 1) % len(p)]
            if a[2]: q.append(a)
            if not a[2] or b[2] or True:
                q += [(a[0] * .75 + b[0] * .25, a[1] * .75 + b[1] * .25, False), (a[0] * .25 + b[0] * .75, a[1] * .25 + b[1] * .75, False)]
        p = q
    return np.array([(a[0], a[1]) for a in p])

def resample(poly, step):
    """Points every `step` px along the closed outline, its sharp corners among them."""
    d = np.linalg.norm(np.roll(poly, -1, 0) - poly, axis=1); s = np.r_[0, np.cumsum(d)]; n = max(8, int(round(s[-1] / step))); t = np.linspace(0, s[-1], n, endpoint=False)
    a = np.roll(poly, 1, 0) - poly; b = np.roll(poly, -1, 0) - poly; turn = np.abs(np.arctan2(a[:, 0] * b[:, 1] - a[:, 1] * b[:, 0], (a * b).sum(1)))
    for i in np.where(turn < np.radians(150))[0]: t[np.argmin(np.abs(t - s[i]))] = s[i]
    q = np.vstack([poly, poly[:1]]); t = np.unique(t)
    return np.stack([np.interp(t, s, q[:, 0]), np.interp(t, s, q[:, 1])], 1)

def inside(poly, p):
    x, y = p[:, 0], p[:, 1]; r = np.zeros(len(p), bool); a = poly; b = np.roll(poly, -1, 0)
    for (x0, y0), (x1, y1) in zip(a, b):
        c = (y0 > y) != (y1 > y); r ^= c & (x < (x1 - x0) * (y - y0) / np.where(y1 == y0, 1e-9, y1 - y0) + x0)
    return r

def dist(poly, p):
    a = poly; b = np.roll(poly, -1, 0); best = np.full(len(p), 1e9)
    for q0, q1 in zip(a, b):
        e = q1 - q0; t = np.clip(((p - q0) @ e) / max(e @ e, 1e-9), 0, 1); best = np.minimum(best, np.linalg.norm(p - q0 - t[:, None] * e, axis=1))
    return best

# ---------------------------------------------------------------------------------------------------------------- the picture the parts wear: 1024 x 1024, colour and gloss
ATLAS = 1024
class Atlas:
    def __init__(s): s.rgb = np.zeros((ATLAS, ATLAS, 3), np.float32); s.a = np.zeros((ATLAS, ATLAS), np.float32); s.sw = {}; s.reg = {}
    def put(s, name, box, rgb, gloss, at, scale):
        """A cut of a flat picture (box: x0, y0, x1, y1 of it) at `at`, `scale` atlas px to its px."""
        x0, y0, x1, y1 = box; w, h = int(round((x1 - x0) * scale)), int(round((y1 - y0) * scale))
        im = Image.fromarray(np.clip(rgb[y0:y1, x0:x1], 0, 255).astype(np.uint8)).resize((w, h), Image.BOX); g = Image.fromarray(np.clip(gloss[y0:y1, x0:x1], 0, 255).astype(np.uint8)).resize((w, h), Image.BOX)
        s.rgb[at[1]:at[1] + h, at[0]:at[0] + w] = np.asarray(im); s.a[at[1]:at[1] + h, at[0]:at[0] + w] = np.asarray(g); s.reg[name] = (box, at, scale)
    def uv(s, name, p):
        box, at, k = s.reg[name]; return np.stack([(at[0] + (p[:, 0] - box[0]) * k) / ATLAS, (at[1] + (p[:, 1] - box[1]) * k) / ATLAS], 1)
    def swatch(s, name, rgb, gloss):
        i = len(s.sw); x, y = 8 + (i % 24) * 40, 992 + (i // 24) * 32; s.rgb[y - 6:y + 22, x - 6:x + 32] = rgb; s.a[y - 6:y + 22, x - 6:x + 32] = gloss; s.sw[name] = ((x + 12) / ATLAS, (y + 8) / ATLAS)

# ---------------------------------------------------------------------------------------------------------------- meshes
class Mesh:
    def __init__(s, p, n, uv, idx, ao=None, lamp=None):
        s.p = np.asarray(p, float); s.n = np.asarray(n, float); s.uv = np.asarray(uv, float); s.i = np.asarray(idx, np.int64).reshape(-1, 3)
        s.ao = np.ones(len(s.p)) if ao is None else np.broadcast_to(np.asarray(ao, float), len(s.p)).copy(); s.lamp = np.zeros(len(s.p)) if lamp is None else np.broadcast_to(np.asarray(lamp, float), len(s.p)).copy()
def join(ms):
    o = np.cumsum([0] + [len(m.p) for m in ms]); return Mesh(np.vstack([m.p for m in ms]), np.vstack([m.n for m in ms]), np.vstack([m.uv for m in ms]), np.vstack([m.i + k for m, k in zip(ms, o)]), np.concatenate([m.ao for m in ms]), np.concatenate([m.lamp for m in ms]))
def normals(p, idx):
    f = np.cross(p[idx[:, 1]] - p[idx[:, 0]], p[idx[:, 2]] - p[idx[:, 0]]); n = np.zeros_like(p)
    for k in range(3): np.add.at(n, idx[:, k], f)
    return n / (np.linalg.norm(n, axis=1, keepdims=True) + 1e-12)
def rot(axis, deg):
    a = np.radians(deg); c, s = np.cos(a), np.sin(a)
    return {'x': np.array([[1, 0, 0], [0, c, -s], [0, s, c]]), 'y': np.array([[c, 0, s], [0, 1, 0], [-s, 0, c]]), 'z': np.array([[c, -s, 0], [s, c, 0], [0, 0, 1]])}[axis]

def rbox(at, half, r, uv, R=np.eye(3), n=5, ao=1.):
    """A box with round edges."""
    half = np.array(half, float); r = min(r, half.min() * .98); P, I = [], []; g = np.linspace(-1, 1, n + 1)
    g = np.sign(g) * np.abs(g) ** .75
    for ax in range(3):
        for sg in (-1, 1):
            a, b = np.meshgrid(g, g, indexing='ij'); q = np.zeros((n + 1, n + 1, 3)); q[..., ax] = sg; q[..., (ax + 1) % 3] = a; q[..., (ax + 2) % 3] = b
            o = sum(len(k) for k in P); P.append(q.reshape(-1, 3)); k = np.arange((n + 1) ** 2).reshape(n + 1, n + 1) + o; f = np.stack([k[:-1, :-1], k[1:, :-1], k[1:, 1:], k[:-1, :-1], k[1:, 1:], k[:-1, 1:]], -1).reshape(-1, 3); I.append(f if sg > 0 else f[:, ::-1])
    q = np.vstack(P) * half; core = np.clip(q, -(half - r), half - r); d = q - core; d /= np.linalg.norm(d, axis=1, keepdims=True) + 1e-12
    return Mesh((core + d * r) @ R.T + np.array(at, float), d @ R.T, np.tile(uv, (len(q), 1)), np.vstack(I), ao)
def torus(at, R0, r, uv, R, n=36, m=8, arc=360):
    a = np.radians(np.linspace(0, arc, n + 1)); b = np.radians(np.linspace(0, 360, m + 1)); A, B = np.meshgrid(a, b, indexing='ij')
    c = np.stack([np.zeros_like(A), np.cos(A), np.sin(A)], -1); d = c * np.cos(B)[..., None] + np.array([1., 0, 0]) * np.sin(B)[..., None]; k = np.arange((n + 1) * (m + 1)).reshape(n + 1, m + 1)
    return Mesh((c * R0 + d * r).reshape(-1, 3) @ R.T + np.array(at, float), d.reshape(-1, 3) @ R.T, np.tile(uv, (k.size, 1)), np.stack([k[:-1, :-1], k[1:, :-1], k[1:, 1:], k[:-1, :-1], k[1:, 1:], k[:-1, 1:]], -1).reshape(-1, 3))
def sheet(corners, uv, n=8, ao=1., flip=False):
    """A flat four-cornered piece."""
    a, b, c, d = [np.array(q, float) for q in corners]; s, t = np.meshgrid(np.linspace(0, 1, n + 1), np.linspace(0, 1, n + 1), indexing='ij'); s = s[..., None]; t = t[..., None]
    p = ((a * (1 - s) + b * s) * (1 - t) + (d * (1 - s) + c * s) * t).reshape(-1, 3); k = np.arange((n + 1) ** 2).reshape(n + 1, n + 1); i = np.stack([k[:-1, :-1], k[1:, :-1], k[1:, 1:], k[:-1, :-1], k[1:, 1:], k[:-1, 1:]], -1).reshape(-1, 3)
    m = np.cross(b - a, d - a); m /= np.linalg.norm(m); m = -m if flip else m
    return Mesh(p, np.tile(m, (len(p), 1)), np.tile(uv, (len(p), 1)), i, ao)

def cluster(p, idx, cell):
    """The mesh with one point for each cell of space, at the place that keeps the faces round it where they are (Lindstrom)."""
    lo = p.min(0) - 1e-3; g = np.floor((p - lo) / cell).astype(np.int64); dim = g.max(0) + 1; key = (g[:, 0] * dim[1] + g[:, 1]) * dim[2] + g[:, 2]; u, c = np.unique(key, return_inverse=True); c = c.reshape(-1); m = len(u)
    a, b, d = p[idx[:, 0]], p[idx[:, 1]], p[idx[:, 2]]; n = np.cross(b - a, d - a); w = np.linalg.norm(n, axis=1) + 1e-12; n = n / w[:, None]; off = -(n * a).sum(1)
    A = np.zeros((m, 3, 3)); B = np.zeros((m, 3)); mean = np.zeros((m, 3)); cnt = np.bincount(c, minlength=m)
    for k in range(3): mean[:, k] = np.bincount(c, p[:, k], m) / cnt
    nn = n[:, :, None] * n[:, None, :] * w[:, None, None]; nb_ = n * (off * w)[:, None]
    for k in range(3): np.add.at(A, c[idx[:, k]], nn); np.add.at(B, c[idx[:, k]], nb_)
    tr = np.trace(A, axis1=1, axis2=2)[:, None, None]; E = np.eye(3) * (tr * .02 + 1e-9)
    x = np.linalg.solve(A + E, (-B + (E @ mean[:, :, None])[:, :, 0])[:, :, None])[:, :, 0]; x = np.where(np.abs(x - mean) < cell, x, mean)
    t = c[idx]; t = t[(t[:, 0] != t[:, 1]) & (t[:, 1] != t[:, 2]) & (t[:, 0] != t[:, 2])]; r = np.sort(t, 1); _, f = np.unique(r, axis=0, return_index=True); t = t[np.sort(f)]
    used, back = np.unique(t, return_inverse=True); return x[used], back.reshape(-1, 3)

# ---------------------------------------------------------------------------------------------------------------- cutting a part out
def fill(z, hole, bend=0):
    """The depth under what is cut away, carried over from round it; `bend`: smoothed so many times over."""
    z = z.copy(); z[hole] = np.nan; i = distance_transform_edt(np.isnan(z), return_distances=False, return_indices=True); z = z[tuple(i)]
    if bend:
        y, x = np.where(hole); b = np.s_[max(y.min() - 2, 0):y.max() + 3, max(x.min() - 2, 0):x.max() + 3]; q, h = z[b], hole[b]
        for _ in range(bend): r = (np.roll(q, 1, 0) + np.roll(q, -1, 0) + np.roll(q, 1, 1) + np.roll(q, -1, 1)) / 4; q[h] = r[h]
    return z

def sample(img, x, y): return np.stack([map_coordinates(img[..., k], [y - .5, x - .5], order=1, mode='nearest') for k in range(img.shape[-1])], -1) if img.ndim == 3 else map_coordinates(img, [y - .5, x - .5], order=1, mode='nearest')

def skin(flat, poly, most, extra=None, like=None, err=.045, inset=3.5):
    """The part's outer side as a mesh over the flat picture: its outline, and points where the surface bends. Points (px), depth, triangles; the outline's points are the first `m`, in order. `like`: the same part of the other side, whose points these are, mirrored."""
    z = gaussian_filter(fill(flat.z, ~np.isfinite(flat.z)), 1.); edge = resample(poly, 7.); m = len(edge)
    t = np.roll(edge, -1, 0) - np.roll(edge, 1, 0); nrm = np.stack([-t[:, 1], t[:, 0]], 1); nrm /= np.linalg.norm(nrm, axis=1, keepdims=True); area = (edge[:, 0] * np.roll(edge[:, 1], -1) - np.roll(edge[:, 0], -1) * edge[:, 1]).sum(); nrm = nrm if area > 0 else -nrm
    zi = lambda p: sample(z, p[:, 0], p[:, 1]); ze = zi(edge + nrm * inset)                  # (the groove itself is not the part's surface)
    if like is not None:
        P, _, t, m, nrm = like; W = flat.view.w; f = lambda q: np.stack([W - q[:, 0], q[:, 1]], 1); P = f(P); nrm = nrm * (-1, 1); return P, np.r_[zi(P[:m] + nrm * inset), zi(P[m:])], t[:, ::-1], m, nrm
    x0, y0 = poly.min(0); x1, y1 = poly.max(0); gx, gy = np.meshgrid(np.arange(x0, x1, 2.), np.arange(y0, y1, 2.)); G = np.stack([gx.ravel(), gy.ravel()], 1); G = G[inside(poly, G)]; G = G[dist(poly, G) > 4.]; zg = zi(G)
    q = np.stack(np.meshgrid(np.arange(x0 + 6, x1, 22.), np.arange(y0 + 6, y1, 22.)), -1).reshape(-1, 2); q = q[inside(poly, q)]; q = q[dist(poly, q) > 7]
    if extra is not None: q = np.vstack([q[np.abs(q[:, 1] - belt(q[:, 0])) > 9], extra])
    for _ in range(9):
        P = np.vstack([edge, q]); D = Delaunay(P); s = D.find_simplex(G); T = D.transform[s]; b = np.einsum('ijk,ik->ij', T[:, :2], G - T[:, 2]); w = np.c_[b, 1 - b.sum(1)]; zp = np.r_[ze, zi(q)]
        e = np.abs((zp[D.simplices[s]] * w).sum(1) - zg); e[s < 0] = 0; o = np.argsort(-e)[:4000]; o = o[e[o] > err]
        if not len(o) or len(P) >= most: break
        new = []; grid = {}                                                                # (the worst places, none beside another)
        for i in o:
            c = (int(G[i, 0] // 5), int(G[i, 1] // 5))
            if any((c[0] + a, c[1] + b) in grid for a in (-1, 0, 1) for b in (-1, 0, 1)): continue
            grid[c] = 1; new.append(G[i])
            if len(new) >= (most - len(P)) // 2 + 20: break
        q = np.vstack([q, new])
    P = np.vstack([edge, q]); D = Delaunay(P); t = D.simplices; t = t[inside(poly, P[t].mean(1))]; a = P[t[:, 1]] - P[t[:, 0]]; b = P[t[:, 2]] - P[t[:, 0]]; c = a[:, 0] * b[:, 1] - a[:, 1] * b[:, 0]; t = t[np.abs(c) > 1e-6]; c = c[np.abs(c) > 1e-6]
    t[c > 0] = t[c > 0][:, ::-1]                                                            # counter-clockwise for who looks (y goes down in a picture)
    return P, np.r_[ze, zi(q)], t, m, nrm

def dress(m, on, uv):
    """The faces of `on` in another colour."""
    if not on.any(): return m
    a, b = np.unique(m.i[on], return_inverse=True); o = Mesh(m.p[a], m.n[a], np.tile(uv, (len(a), 1)), b.reshape(-1, 3), m.ao[a], m.lamp[a]); m.i = m.i[~on]; return join([m, o])

def part(flat, poly, atlas, region, thick, inner_uv, rim_uv, most, extra=None, like=None, dark=None):
    """Outer side, inner side and rim, closed. thick(px): how deep the inner side lies."""
    v = flat.view; got = skin(flat, poly, most, extra, like); P, z, t, m, nrm = got; p = v.at(P[:, 0], P[:, 1], z); n = sample(ironed(flat.n), *np.vstack([P[:m] + nrm * 4, P[m:]]).T); n /= np.linalg.norm(n, axis=1, keepdims=True) + 1e-9
    wear = P.copy(); wear[:m] += nrm * 4.5; outer = Mesh(p, n, atlas.uv(region, wear), t)
    zz = fill(flat.z, ~np.isfinite(flat.z)); soft = np.minimum(z, sample(gaussian_filter(zz, 7.), P[:, 0], P[:, 1])); soft[:m] = z[:m]            # (the handle does not show inside)
    q = P.copy(); q[:m] += nrm * 4.; th = thick(P); pi = v.at(q[:, 0], q[:, 1], soft - th); ti = t[:, ::-1]; ni = normals(pi, ti); inner = Mesh(pi, ni, inner_uv(P), ti, .62)
    k = np.arange(m); j = (k + 1) % m; out = np.outer(-nrm[:, 0], v.u) + np.outer(nrm[:, 1], v.v); mid = v.at(P[:m, 0], P[:m, 1], z[:m] - .35)
    ring = [p[:m], mid, pi[:m]]; rn = [out * .7 + n[:m] * .7, out, out * .8 - np.tile(v.d, (m, 1)) * .4]; R = np.vstack(ring); N = np.vstack(rn); N /= np.linalg.norm(N, axis=1, keepdims=True); I = []
    for a in (0, 1): I += [np.stack([a * m + k, a * m + j, (a + 1) * m + j], 1), np.stack([a * m + k, (a + 1) * m + j, (a + 1) * m + k], 1)]
    rim = Mesh(R, N, np.tile(rim_uv, (len(R), 1)), np.vstack(I), np.r_[np.full(m, .72), np.full(m, .72), np.full(m, .6)]); f = np.cross(R[rim.i[:, 1]] - R[rim.i[:, 0]], R[rim.i[:, 2]] - R[rim.i[:, 0]]); fl = (f * N[rim.i].sum(1)).sum(1) < 0; rim.i[fl] = rim.i[fl][:, ::-1]
    if dark is not None: rim = dress(rim, dark(np.tile(P[:m], (3, 1))[rim.i].mean(1)), dark.uv)
    return got, (outer, inner, rim)

def cutout(mesh, flat, poly, deep, cell):
    """The model's own faces inside the outline, down to `deep` under what the picture sees, fewer of them; the outline's edge as clean as the outline."""
    pos, nrm, uv, idx = mesh; v = flat.view; q = v.px(pos); inn = np.zeros(len(pos), bool); b = (q[:, 0] > poly[:, 0].min()) & (q[:, 0] < poly[:, 0].max()) & (q[:, 1] > poly[:, 1].min()) & (q[:, 1] < poly[:, 1].max()); i = np.where(b)[0]; i = i[q[i, 2] > sample(fill(flat.z, ~np.isfinite(flat.z)), q[i, 0], q[i, 1]) - deep]; inn[i] = inside(poly, q[i, :2])
    t = idx[inn[idx].any(1)]; w, bk = np.unique(t, return_inverse=True); alone = (pos[w], nrm[w], uv[w], bk.reshape(-1, 3)); p, t = cluster(pos[w], bk.reshape(-1, 3), cell); q = v.px(p); r = inside(poly, q[:, :2]); t = t[r[t].any(1)]; used = np.unique(t); out = used[~r[used]]
    e = np.roll(poly, -1, 0) - poly; d = q[out][:, None, :2] - poly[None]; k = np.clip((d * e).sum(-1) / np.maximum((e * e).sum(-1), 1e-9), 0, 1); f = poly[None] + k[..., None] * e; a = np.linalg.norm(q[out][:, None, :2] - f, axis=-1).argmin(1); f = f[np.arange(len(out)), a]; p[out] = v.at(f[:, 0], f[:, 1], q[out, 2])
    u, bk = np.unique(t, return_inverse=True); return p[u], bk.reshape(-1, 3), alone

def hole(flat, poly, atlas, region, uv_paint, uv_seal, deep, keep=None, dark=None):
    """What stays round a hole: a lip of the body outside its outline, the painted frame going in and the seal on it. keep(px): where there is a frame at all (not along the line two doors share)."""
    v = flat.view; z = gaussian_filter(fill(flat.z, ~np.isfinite(flat.z)), 1.); e = resample(poly, 7.); m = len(e); t = np.roll(e, -1, 0) - np.roll(e, 1, 0); nr = np.stack([-t[:, 1], t[:, 0]], 1); nr /= np.linalg.norm(nr, axis=1, keepdims=True)
    if (e[:, 0] * np.roll(e[:, 1], -1) - np.roll(e[:, 0], -1) * e[:, 1]).sum() < 0: nr = -nr
    ze = sample(z, *(e - nr * 4).T); nn = np.stack([gaussian_filter(flat.n[..., k], 1.) for k in range(3)], -1); k = np.arange(m); j = (k + 1) % m; ok = np.ones(m, bool) if keep is None else keep(e) & keep(e[j])
    def band(rows, uvs, aos, ns):
        R = np.vstack(rows); I = []
        for a in range(len(rows) - 1): I += [np.stack([a * m + k, a * m + j, (a + 1) * m + j], 1)[ok], np.stack([a * m + k, (a + 1) * m + j, (a + 1) * m + k], 1)[ok]]
        N = np.vstack(ns); N /= np.linalg.norm(N, axis=1, keepdims=True) + 1e-9; M = Mesh(R, N, np.vstack(uvs), np.vstack(I), np.concatenate(aos)); f = np.cross(R[M.i[:, 1]] - R[M.i[:, 0]], R[M.i[:, 2]] - R[M.i[:, 0]]); fl = (f * N[M.i].sum(1)).sum(1) < 0; M.i[fl] = M.i[fl][:, ::-1]; return M
    lip = [e - nr * o for o in (0, 8., 20.)]; Lz = [np.minimum(ze, sample(z, *q.T)) if i else ze for i, q in enumerate(lip)]; Ln = [sample(nn, *(e - nr * 5).T), sample(nn, *lip[1].T), sample(nn, *lip[2].T)]
    L = band([v.at(q[:, 0], q[:, 1], d) for q, d in zip(lip, Lz)], [atlas.uv(region, q) for q in lip], [np.full(m, .95)] * 3, Ln)
    face = np.outer(nr[:, 0], v.u) - np.outer(nr[:, 1], v.v); d = np.tile(v.d, (m, 1)); u = lambda w: np.tile(w, (m, 1))
    a = [v.at(*(e + nr * o).T, ze - h) for o, h in ((0, 0.), (2., .5), (5., deep * .8), (13., deep))]; F = band(a, [u(uv_paint)] * 4, [np.full(m, q) for q in (.85, .66, .42, .5)], [face + d, face * 1. + d * .25, face * .5 + d, d])
    if dark is not None: F = dress(F, dark(np.tile(e, (4, 1))[F.i].mean(1)), dark.uv)
    s = [v.at(*(e + nr * o).T, ze - h) for o, h in ((12.5, deep - .1), (14., deep - .9), (17., deep - .5), (19., deep + .6))]; W = band(s, [u(uv_seal)] * 4, [np.full(m, q) for q in (.4, .6, .5, .3)], [d - face, d, d + face * .5, face])
    return join([L, F, W])

def wear(p, t, views, atlas, ao=None):
    w = np.cross(p[t[:, 1]] - p[t[:, 0]], p[t[:, 2]] - p[t[:, 0]]); w /= np.linalg.norm(w, axis=1, keepdims=True) + 1e-9; n = normals(p, t); s = (w @ np.stack([v.d for v in views.values()]).T).argmax(1); ms = []
    for i, (k, v) in enumerate(views.items()):
        if not (s == i).any(): continue
        q, b = np.unique(t[s == i], return_inverse=True); ms.append(Mesh(p[q], n[q], atlas.uv(k, v.px(p[q])), b.reshape(-1, 3), ao))
    return join(ms)

# ---------------------------------------------------------------------------------------------------------------- the light that reaches a point: from the room (ao)
def directions(n):
    i = np.arange(n); y = 1 - 2 * (i + .5) / n; r = np.sqrt(1 - y * y); a = np.pi * (3 - np.sqrt(5)) * i; return np.stack([np.cos(a) * r, y, np.sin(a) * r], 1)
def occlusion(P, N, occ, n=128, res=420, off=.7, bias=.55):
    pos, idx = occ; c = (pos.min(0) + pos.max(0)) / 2; R = np.linalg.norm(pos - c, axis=1).max() * 1.02; q = P + N * off
    def one(d):
        up = X if abs(d[1]) > .97 else Y; a = np.cross(up, d); a /= np.linalg.norm(a); b = np.cross(d, a); f = lambda p: np.stack([((p - c) @ a / R * .5 + .5) * res, ((p - c) @ b / R * .5 + .5) * res, (p - c) @ d], 1)
        Z, _, _ = raster(f(pos), idx, res, res); k = f(q); x = np.clip(k[:, 0].astype(int), 0, res - 1); y = np.clip(k[:, 1].astype(int), 0, res - 1); cn = np.maximum(N @ d, 0); return cn * (Z[y, x] < k[:, 2] + bias), cn
    with ThreadPoolExecutor(6) as ex: r = list(ex.map(one, directions(n)))
    return sum(a for a, _ in r) / np.maximum(sum(b for _, b in r), 1e-6)

# ---------------------------------------------------------------------------------------------------------------- what the inside of a door looks like, over the left picture's px
CARD = (456, 30, 1190, 398)
def card(glass):
    """The two left doors' inner sides (the right ones are these, mirrored): dark panels under the window line, a light insert, an armrest, a grip, a speaker, one thin line of metal."""
    z = 3; x0, y0, x1, y1 = CARD; im = Image.new('RGB', ((x1 - x0) * z, (y1 - y0) * z), (12, 12, 13)); d = ImageDraw.Draw(im); q = lambda pts: [((x - x0) * z, (y - y0) * z) for x, y in pts]
    line = lambda x: 152 - (x - 590) * .030                                                  # the window line
    for a, b, m0, m1 in ((478, 842, 512, 812), (838, 1172, 872, 1128)):
        d.polygon(q([(a - 30, line(a)), (b + 30, line(b)), (b + 30, 398), (a - 30, 398)]), fill=(43, 42, 42))
        d.polygon(q([(a - 30, line(a)), (b + 30, line(b)), (b + 30, line(b) + 26), (a - 30, line(a) + 26)]), fill=(26, 26, 27))
        d.line(q([(a - 30, line(a) + 30), (b + 30, line(b) + 30)]), fill=(168, 170, 174), width=2 * z)
        d.rounded_rectangle([*q([(m0, 196)])[0], *q([(m1, 262)])[0]], 22 * z, fill=(96, 88, 80))
        for i in range(1, 5): d.line(q([(m0 + (m1 - m0) * i / 5, 200), (m0 + (m1 - m0) * i / 5 - 10, 258)]), fill=(80, 73, 66), width=z)
        d.rounded_rectangle([*q([(m0 + 26, 262)])[0], *q([(m1 - 16, 292)])[0]], 14 * z, fill=(60, 57, 54)); d.rounded_rectangle([*q([(m0 + 60, 246)])[0], *q([(m0 + 128, 258)])[0]], 5 * z, fill=(28, 28, 29))
        d.rounded_rectangle([*q([(m0 + 4, 206)])[0], *q([(m0 + 52, 216)])[0]], 4 * z, fill=(196, 198, 202))
        c = (m0 + 34, 338); d.ellipse([*q([(c[0] - 27, c[1] - 27)])[0], *q([(c[0] + 27, c[1] + 27)])[0]], fill=(24, 24, 25)); d.ellipse([*q([(c[0] - 27, c[1] - 27)])[0], *q([(c[0] + 27, c[1] + 27)])[0]], outline=(120, 121, 124), width=z)
        d.rounded_rectangle([*q([(m0 + 84, 330)])[0], *q([(m1 - 10, 368)])[0]], 12 * z, fill=(26, 26, 27))
    im = im.resize((x1 - x0, y1 - y0), Image.LANCZOS); a = np.asarray(im).astype(np.float32); g = np.full(a.shape[:2], 40, np.float32); dark = glass.max(-1); w = (dark > 45) & (dark < 110); yy, xx = np.mgrid[y0:y1, x0:x1]; w &= yy < 152 - (xx - 590) * .030
    a[w] = (30, 33, 37); g[w] = 235; g[(a.min(-1) > 150)] = 200; return a, g

def lining(poly, box, scale, wide, ribs):
    """The inner side of the lid or the bonnet: painted metal round a dark pad."""
    z = 4; x0, y0, x1, y1 = box; w, h = int((x1 - x0) * scale), int((y1 - y0) * scale); im = Image.new('L', (w * z, h * z), 0); d = ImageDraw.Draw(im); q = [((x - x0) * scale * z, (y - y0) * scale * z) for x, y in poly]; d.polygon(q, fill=255); yy, xx = np.mgrid[0:h, 0:w]
    k = distance_transform_edt(np.asarray(im.resize((w, h), Image.BOX)) > 127) / scale; pad = np.clip((gaussian_filter(k, 3) - wide) / 1.5, 0, 1); seam = np.exp(-((k - wide + 5) / 2.2) ** 2); a = np.full((h, w), 196.) - 46 * seam; a = a * (1 - pad) + 25 * pad; c = np.dstack([a, a, a * 1.01]); g = 150 * (1 - pad) + 8 * pad
    for (rx0, ry0, rx1, ry1), v in ribs: m = (xx / scale + x0 > rx0) & (xx / scale + x0 < rx1) & (yy / scale + y0 > ry0) & (yy / scale + y0 < ry1) & (pad > .9); c[m] = v
    return c.astype(np.float32), g.astype(np.float32)

SEAT, SEAT2, PLASTIC, CARPET = (74, 70, 67), (122, 112, 101), (34, 34, 36), (40, 40, 43)
def cabin(u):
    """Two seats, a bench, the dash, the wheel, the console and the floor: soft boxes. The doors' own inner sides close it at the sides."""
    m = []; b = lambda *a, **k: m.append(rbox(*a, **k))
    for z in (-17.3, 17.3):
        R = rot('z', 5); b((12.5, 19.6, z), (10.8, 3.5, 9.6), 2.6, u['seat'], R); b((12.8, 22.6, z), (9.0, 1.2, 6.2), 1.1, u['seat2'], R)
        for s in (-1, 1): b((11.5, 22.4, z + s * 8.2), (9.6, 2.0, 1.9), 1.7, u['seat'], R)
        R = rot('z', 17); b((-3.2, 35.0, z), (2.7, 13.4, 9.2), 2.4, u['seat'], R); b((-1.0, 34.4, z), (1.5, 11.6, 5.9), 1.3, u['seat2'], R)
        for s in (-1, 1): b((-1.2, 33.4, z + s * 8.0), (3.1, 11.4, 1.8), 1.7, u['seat'], R)
        b((-8.0, 50.6, z), (1.9, 3.3, 5.0), 1.7, u['seat'], R)
        b((3.0, 14.6, z), (13., 2., 8.4), 1.2, u['plastic'])
    R = rot('z', 5); b((-27.5, 19.0, 0), (9.8, 3.9, 29), 2.8, u['seat'], R)
    for z in (-15.5, 15.5): b((-27.0, 22.6, z), (8.2, 1.2, 9.8), 1.1, u['seat2'], R)
    R = rot('z', 24); b((-42.0, 33.0, 0), (2.8, 14.2, 29), 2.6, u['seat'], R)
    for z in (-15.5, 15.5): b((-39.6, 32.4, z), (1.6, 11.4, 9.6), 1.3, u['seat2'], R); b((-48.2, 48.4, z), (1.7, 2.7, 5.0), 1.5, u['seat'], R)
    b((42.5, 34.0, 0), (8.4, 6.0, 33.5), 3.4, u['plastic']); b((34.9, 33.2, 0), (1.1, 1.0, 31.5), .7, u['metal']); b((38.0, 41.0, -17.3), (4.2, 2.1, 8.6), 1.9, u['plastic'])
    b((33.4, 39.8, 0), (.8, 3.9, 7.6), .6, u['plastic'], rot('z', 8)); b((32.9, 39.8, 0), (.5, 3.2, 6.8), .3, u['screen'], rot('z', 8)); b((14.0, 18.8, 0), (21., 4.8, 4.0), 1.6, u['plastic']); b((-1.0, 24.6, 0), (6.4, 1.5, 3.9), 1.3, u['seat'])
    b((18.5, 26.2, 0), (1.3, 2.4, 1.3), 1.2, u['metal'])
    R = rot('z', 24); m.append(torus((28.2, 37.6, -17.3), 7.1, .85, u['plastic'], R)); b((28.6, 37.4, -17.3), (.9, 2.0, 2.6), .8, u['plastic'], R)
    for a in (90, 210, 330): c = R @ np.array([0, np.sin(np.radians(a)) * 4.2, np.cos(np.radians(a)) * 4.2]) if a != 90 else R @ np.array([0, -4.2, 0]); b(np.array((28.4, 37.5, -17.3)) + c, (.55, .8 if a != 90 else 2.8, 2.6 if a != 90 else .8), .5, u['metal'], R)
    m.append(sheet([(-46, 12.4, -34), (46, 12.4, -34), (46, 12.4, 34), (-46, 12.4, 34)], u['carpet'], 14, flip=True)); m.append(sheet([(47, 12.4, -34), (47, 40, -34), (47, 40, 34), (47, 12.4, 34)], u['plastic'], 6))
    m.append(sheet([(-52, 12.4, -32), (-52, 54, -26), (-52, 54, 26), (-52, 12.4, 32)], u['carpet'], 6)); return join(m)

def boot(u):
    m = []; f = 19.5; a, b, z = -88.5, -51, 27.5
    m.append(sheet([(a, f, -z), (b, f, -z), (b, f, z), (a, f, z)], u['carpet'], 12, flip=True)); m.append(sheet([(b, f, -z), (b, 45, -z), (b, 45, z), (b, f, z)], u['carpet'], 8)); m.append(sheet([(a, f, -z), (a, 22, -z), (a, 22, z), (a, f, z)], u['carpet'], 8, flip=True))
    for s in (-1, 1): m.append(sheet([(a, f, s * z), (b, f, s * z), (b, 46, s * z), (a, 30, s * z)], u['carpet'], 8, flip=s < 0)); m.append(rbox((-70, 25, s * 26.5), (13, 6.5, 4.5), 3, u['plastic']))
    return join(m)

def bay(u):
    m = [sheet([(50, 22, -33), (92, 22, -33), (92, 22, 33), (50, 22, 33)], u['plastic'], 10, flip=True)]
    b = lambda *a, **k: m.append(rbox(*a, **k)); b((69, 34.5, -3), (9.5, 3.4, 12.5), 1.8, u['engine']); b((69, 38.0, -3), (7.0, .5, 1.2), .4, u['metal']); b((69, 38.0, -9.), (7.0, .4, .5), .3, u['plastic']); b((69, 38.0, 3.), (7.0, .4, .5), .3, u['plastic'])
    b((62, 34, 20), (6.0, 4.2, 5.2), .8, u['plastic']); b((62, 38.4, 20), (5.2, .5, 4.4), .3, u['seat']); b((74, 33, 20.5), (4.6, 3.6, 5.4), 1, u['engine']); b((60, 34.5, -22), (3.2, 3.4, 3.4), 1.5, u['light']); b((60, 38.4, -22), (1.3, .8, 1.3), .7, u['blue']); b((70, 33, -23), (3.4, 3.0, 4.0), 1.2, u['light'])
    b((80.5, 33.0, 0), (1.6, 1.5, 26), 1, u['paint']); b((88.0, 29.6, 0), (6.4, 1.6, 26), 1.2, u['plastic'], rot('z', -12)); b((53.5, 36.5, 0), (1.6, 3.2, 30), 1.2, u['plastic'])
    for s in (-1, 1): b((68, 34.2, s * 30.), (15, 2.2, 1.6), 1, u['paint'])
    return join(m)

def lamps(m, at, reach, near=None):
    """The light of the small lamps inside, at each point: on when something is open."""
    for q, k in at:
        d = np.array(q) - m.p; r = np.linalg.norm(d, axis=1); m.lamp += k * np.maximum((m.n * d).sum(1) / r * .8 + .2, 0) / (1 + (r / reach) ** 2)
    m.lamp *= .35 + .65 * m.ao; return m

# ----------------------------------------------------------------------------------------------------------------
MIRROR = [(489, 156), (494, 146), (505, 132), (520, 116), (548, 103), (576, 102), (597, 111), (604, 130), (601, 153), (585, 163), (540, 165), (500, 163)]
def main(src, out):
    mesh = load(src[0]); pos, nrm, uv, idx = mesh; base = np.asarray(Image.open(src[1]).convert('RGB').resize((2048, 2048), Image.BOX)); rm = np.asarray(Image.open(src[2]).convert('RGB'))
    flat = {k: Flat(v, mesh, base, rm) for k, v in VIEWS.items()}; W = VIEWS['left'].w; flip = lambda p: np.stack([W - p[:, 0], p[:, 1]], 1)[::-1]
    # under the mirror: the door goes on there. Its own shape becomes a piece of the front door
    yy, xx = np.mgrid[0:488, 0:W] + .5; grid = np.stack([xx.ravel(), yy.ravel()], 1); horn = {}
    for k in ('left', 'right'):
        f = flat[k]; M = np.array(MIRROR, float); M = M if k == 'left' else flip(M); h = inside(M, grid).reshape(488, W); seen = f.z.copy(); f.z = fill(f.z, h & np.isfinite(f.z), 1500); lx = xx if k == 'left' else W - xx; glass = yy < belt(lx) - 1.5
        f.c[h & glass] = 11; f.r[h & glass] = 200; f.c[h & ~glass] = 221; f.r[h & ~glass] = 3; g = gaussian_filter(f.z, 2.); gx, gy = np.gradient(g, axis=1) * S, -np.gradient(g, axis=0) * S; n = -gx[..., None] * f.view.u - gy[..., None] * f.view.v + f.view.d; n /= np.linalg.norm(n, axis=-1, keepdims=True); f.n[h] = n[h]
        c = pos[idx].mean(1); q = f.view.px(c); i = np.clip(q[:, 0].astype(int), 0, W - 1); j = np.clip(q[:, 1].astype(int), 0, 487); horn[k] = h[j, i] & (q[:, 2] > f.z[j, i] + .3)
    A = Atlas(); g = lambda f: 255 - f.r
    for k, at in (('left', (0, 0)), ('right', (462, 0))): b = CARD if k == 'left' else (W - CARD[2], CARD[1], W - CARD[0], CARD[3]); A.put(k, b, flat[k].c, g(flat[k]), at, .625)
    a, gl = card(flat['left'].c[CARD[1]:CARD[3], CARD[0]:CARD[2]]); full = np.zeros((488, W, 3), np.float32); full[CARD[1]:CARD[3], CARD[0]:CARD[2]] = a; fg = np.zeros((488, W), np.float32); fg[CARD[1]:CARD[3], CARD[0]:CARD[2]] = gl; A.put('card', CARD, full, fg, (0, 234), .625)
    A.put('lid', (100, 640, 572, 912), flat['lid'].c, g(flat['lid']), (462, 234), .625); A.put('bonnet', (1130, 78, 1530, 594), flat['top'].c, g(flat['top']), (762, 234), .5)
    lid_line, bonnet_line = smooth(mirror(LID_HALF)), smooth(mirror(BONNET_HALF))
    for n, line, b, w, ribs, at in (('lid-in', lid_line, (100, 640, 572, 912), 26, [((300, 872, 372, 884), 70)], (462, 408)), ('bonnet-in', bonnet_line, (1130, 78, 1530, 594), 30, [((1216, 150, 1222, 522), 38), ((1290, 170, 1296, 502), 38), ((1364, 196, 1370, 476), 38)], (884, 622))): k = .35; a, q = lining(line, b, k, w, ribs); A.rgb[at[1]:at[1] + a.shape[0], at[0]:at[0] + a.shape[1]] = a; A.a[at[1]:at[1] + a.shape[0], at[0]:at[0] + a.shape[1]] = q; A.reg[n] = (b, at, k)
    # the body itself, for the few px of it that come to light: from five sides, 2 px to a unit
    front = Flat(View(-K, Y, X, (-42, -1), (672, 488)), mesh, base, rm); back = Flat(View(K, Y, -X, (-42, -1), (672, 488)), mesh, base, rm); sides = {'bl': flat['left'], 'br': flat['right'], 'bt': flat['top'], 'bf': front, 'bb': back}
    for (k, f), at in zip(sides.items(), ((0, 496), (392, 496), (0, 622), (392, 622), (564, 622))): A.put(k, (0, 0, f.view.w, f.view.h), f.c, g(f), at, .25)
    for n, c, gg in (('paint', (221, 221, 221), 250), ('seal', (12, 12, 13), 40), ('seat', SEAT, 70), ('seat2', SEAT2, 60), ('plastic', PLASTIC, 50), ('carpet', CARPET, 0), ('metal', (178, 180, 184), 200), ('engine', (58, 60, 64), 120), ('light', (150, 152, 150), 90), ('blue', (40, 78, 190), 120), ('screen', (27, 41, 66), 200), ('pad', (30, 30, 32), 20), ('black', (13, 13, 14), 200), ('glass', (52, 55, 58), 240)): A.swatch(n, c, gg)
    u = A.sw; solid = lambda w: (lambda P: np.tile(u[w], (len(P), 1)))
    out_m = {}; parts = {}; cut = np.zeros(len(idx), bool); near = np.zeros(len(idx), bool); cen = pos[idx].mean(1)
    def claim(f, poly, side, deep=3.):                                                                # whose triangles of the model these are, and those close round the hole
        q = f.view.px(cen); on = side & (q[:, 2] > sample(np.nan_to_num(f.z, nan=-1e9), q[:, 0], q[:, 1]) - deep) & (q[:, 0] > poly[:, 0].min() - 20) & (q[:, 0] < poly[:, 0].max() + 20) & (q[:, 1] > poly[:, 1].min() - 20) & (q[:, 1] < poly[:, 1].max() + 20); i = np.where(on)[0]; s = inside(poly, q[i, :2]); cut[i[s]] = True; near[i[s | (dist(poly, q[i, :2]) < 11.)]] = True
    class over:                                                                              # over the window line, black
        def __init__(s, left): s.left = left; s.uv = u['black']
        def __call__(s, P): P = s.left(P); return P[:, 1] < belt(P[:, 0]) - 1
    door = lambda P: 1.5 + 1.5 * np.clip((P[:, 1] - belt(P[:, 0]) + 5) / 14, 0, 1) + 1.7 * np.clip(1 - np.abs(P[:, 1] - 276) / 17, 0, 1) ** .7; split = np.vstack([np.linspace(a[:2], b[:2], 12) for a, b in zip(SPLIT, SPLIT[1:])]); twin = {}
    for name, line, k in (('fl', FRONT, 'left'), ('fr', FRONT, 'right'), ('bl', REAR, 'left'), ('br', REAR, 'right')):
        P0 = smooth(line); f = flat[k]; poly = P0 if k == 'left' else flip(P0); left = (lambda P: P) if k == 'left' else (lambda P: np.stack([W - P[:, 0], P[:, 1]], 1)); dark = over(left)
        got, parts[name] = part(f, poly, A, k, lambda P: door(left(P)), lambda P: A.uv('card', left(P)), u['paint'], 1500, belt_points(P0) if k == 'left' else None, twin.get(name[0]), dark); twin[name[0]] = got; parts[name] = list(parts[name])
        keep = lambda e: np.sqrt(((left(e)[:, None] - split[None]) ** 2).sum(-1)).min(1) > 5
        out_m['hole-' + name] = hole(f, poly, A, k, u['paint'], u['seal'], 4.2, keep, dark if name[0] == 'b' else None); claim(f, poly, (cen[:, 2] < -15) if k == 'left' else (cen[:, 2] > 15))
    for k, name, at in (('left', 'fl', 772), ('right', 'fr', 896)):                          # the mirror goes with its door
        t = idx[horn[k]]; w, b = np.unique(t, return_inverse=True); q = b.reshape(-1, 3); alone = (pos[w], nrm[w], uv[w], q); lo, hi = pos[w].min(0) - .5, pos[w].max(0) + .5; V = {}
        for i, (r, a, d) in enumerate((((-1, 0, 0), Y, (0, 0, -1)) if k == 'left' else (X, Y, K), (-K, Y, X), (K, Y, -X), (X, -K, Y), (X, K, -Y))):
            r, a = np.array(r, float), np.array(a, float); u0 = min(lo @ r, hi @ r); v0 = min(lo @ a, hi @ a); v = View(r, a, d, (u0, v0), (int(np.ceil(abs((hi - lo) @ r) * S)), int(np.ceil(abs((hi - lo) @ a) * S)))); f = Flat(v, alone, base, rm)
            V['%s-%d' % (name, i)] = v; A.put('%s-%d' % (name, i), (0, 0, v.w, v.h), f.c, g(f), (at, 500 + i * 78), 1.)
        p, t = cluster(pos[w], q, .48); parts[name].append(wear(p, t, V, A)); near |= horn[k]
    for k in ('left', 'right'):                                                              # the post between the two doors of a side
        f = flat[k]; L = np.array([s[:2] for s in SPLIT]); yv = np.linspace(41, 383, 30); xv = np.interp(yv, L[:, 1], L[:, 0]); rows = []; z = gaussian_filter(f.z, 2.)
        for o, h in ((-31, 7.), (-28, 3.6), (0, 3.1), (28, 3.6), (31, 7.)): x = xv + o if k == 'left' else W - xv - o; zz = sample(z, W - xv if k == 'right' else xv, yv); rows.append(f.view.at(x, yv, gaussian_filter(zz, 2.) - h))
        P = np.array(rows); a, b = P.shape[:2]; q = np.arange(a * b).reshape(a, b); t = np.stack([q[:-1, :-1], q[1:, :-1], q[1:, 1:], q[:-1, :-1], q[1:, 1:], q[:-1, 1:]], -1).reshape(-1, 3); p = P.reshape(-1, 3); n = normals(p, t)
        if (n @ f.view.d).mean() < 0: n = -n; t = t[:, ::-1]
        M = Mesh(p, n, np.tile(u['paint'], (len(p), 1)), t, .5); out_m['post-' + k] = dress(M, np.tile(yv, a)[t].mean(1) < 144, u['seal'])
    for name, k, P0, f, th, w, deep, most, side in (('lid', 'lid', lid_line, flat['lid'], .9, 1.6, 3.4, 900, cen[:, 0] < -50), ('bonnet', 'bonnet', bonnet_line, flat['top'], .8, 1.2, 3.0, 1500, cen[:, 0] > 40)):
        parts[name] = list(part(f, P0, A, k, lambda P: w + th * np.clip(dist(P0, P) / 20, 0, 1), lambda P: A.uv(k + '-in', P), u['paint'], most)[1]); out_m['hole-' + name] = hole(f, P0, A, k, u['paint'], u['seal'], deep); claim(f, P0, side, 8.)
    p, t, alone = cutout(mesh, flat['lid'], lid_line, 8., .85); V = {}; lo = pos[:, 2].min() - 1                                     # the lid from behind and from below too: that is where it is seen from, open
    for n, r, a, d, at in (('lid-a', K, (Q, Q, 0), (-Q, Q, 0), (0, 792)), ('lid-b', K, Y, -X, (430, 792)), ('lid-c', K, (-Q, Q, 0), (-Q, -Q, 0), (430, 900))):
        a = np.array(a, float); h = p @ a; v = View(r, a, d, (-42, h.min() - .5), (672, int(np.ceil((h.max() - h.min() + 1) * S)))); g3 = Flat(v, alone, base, rm); A.put(n, (0, 0, v.w, v.h), g3.c, g(g3), at, .625 if n == 'lid-a' else .6); V[n] = v
    o = wear(p, t, V, A); parts['lid'][0] = o
    out_m['cabin'], out_m['boot'], out_m['bay'] = cabin(u), boot(u), bay(u)
    # the rest of the body
    p, t = cluster(pos, idx[~near], 1.9); out_m['body'] = wear(p, t, {k: f.view for k, f in sides.items()}, A)
    whole = (pos, idx); openc = np.vstack([pos, *[out_m[k].p for k in ('cabin', 'boot', 'bay')]]); off = len(pos); I = [idx[~cut]]
    for k in ('cabin', 'boot', 'bay'): I.append(out_m[k].i + off); off += len(out_m[k].p)
    openc = (openc, np.vstack(I)); shut = [out_m['body']] + [q for v in parts.values() for q in (v[0], *v[3:])]; ao = occlusion(np.vstack([m.p for m in shut]), np.vstack([m.n for m in shut]), whole); o = 0
    for m in shut: m.ao = ao[o:o + len(m.p)]; o += len(m.p)
    inn = [out_m[k] for k in ('cabin', 'boot', 'bay')]; ao = occlusion(np.vstack([m.p for m in inn]), np.vstack([m.n for m in inn]), openc); o = 0
    for m in inn: m.ao = ao[o:o + len(m.p)]; o += len(m.p)
    lamps(out_m['cabin'], (((6, 53, -8), .8), ((6, 53, 8), .8), ((-26, 53, 0), .9)), 24); lamps(out_m['boot'], (((-60, 40, 0), 1.0),), 22); lamps(out_m['bay'], (((60, 50, 0), .5),), 26)
    for k in ('fl', 'fr', 'bl', 'br'): lamps(out_m['hole-' + k], (((4 if k[0] == 'f' else -26, 50, 0), .7),), 26)
    for k in ('left', 'right'): lamps(out_m['post-' + k], (((4, 50, 0), .5), ((-26, 50, 0), .5)), 26)
    lamps(out_m['hole-lid'], (((-62, 38, 0), .7),), 22); m = out_m['cabin']; m.lamp[np.abs(m.uv - np.array(u['screen'])).sum(1) < 1e-9] = 1.6      # (the screen lights by itself: 255)
    # the hinges: a point, an axis and the whole way (degrees, right-hand rule)
    def edge(k, y): f = flat[k]; x = np.interp(y, [q[1] for q in (SPLIT if y > 0 else SPLIT)], [q[0] for q in SPLIT]); return x
    H = {}
    for k, s in (('left', -1), ('right', 1)):
        f = flat[k]; fx = 471.; fz = sample(f.z, np.array([fx + 6 if s < 0 else W - fx - 6]), np.array([250.]))[0]; bx = 832.; bz = sample(f.z, np.array([bx + 6 if s < 0 else W - bx - 6]), np.array([250.]))[0]
        H['fl' if s < 0 else 'fr'] = [97 - fx / 8 - 1.0, 0, s * (fz - 1.6), 0, 1, 0, s * 62.]; H['bl' if s < 0 else 'br'] = [97 - bx / 8 - 1.0, 0, s * (bz - 1.6), 0, 1, 0, s * 66.]
    c = flat['lid'].view.at(np.array([150.]), np.array([654.]), sample(flat['lid'].z, np.array([152.]), np.array([662.])))[0]; H['lid'] = [c[0] + .8, c[1] - 1.8, 0, 0, 0, 1, -68.]
    c = flat['top'].view.at(np.array([1146.]), np.array([117.]), sample(flat['top'].z, np.array([1152.]), np.array([117.])))[0]; H['bonnet'] = [c[0] + 1., c[1] - 2.2, 0, 0, 0, 1, 40.]
    write(out, A, out_m, parts, H); return A, out_m, parts, H

def write(out, A, rest, parts, H):
    blob_v, blob_i, head = [], [], []; nv = ni = 0
    def add(name, m, **k):
        nonlocal nv, ni; assert len(m.p) < 65536, (name, len(m.p)); v = np.zeros(len(m.p), [('p', '<i2', 3), ('ao', 'u1'), ('lamp', 'u1'), ('n', 'i1', 3), ('x', 'i1'), ('uv', '<u2', 2)]); v['p'] = np.round(m.p * 256); v['ao'] = np.clip(m.ao * 255, 0, 255); v['lamp'] = np.where(m.lamp > 1.5, 255, np.clip(m.lamp * 160, 0, 240)); v['n'] = np.round(m.n * 127); v['uv'] = np.round(m.uv * 65535)
        blob_v.append(v.tobytes()); blob_i.append(m.i.astype('<u2').tobytes()); head.append(dict(name=name, v=nv, i=ni, n=int(m.i.size), **k)); nv += len(m.p); ni += int(m.i.size)
    for k, v in rest.items(): add(k, v)
    for k, v in parts.items(): m = join([v[0], *v[3:], *v[1:3]]); add(k, m, skin=int(v[0].i.size), horn=int(sum(q.i.size for q in v[3:])), hinge=[round(float(x), 3) for x in H[k]])
    j = json.dumps(dict(vertices=nv, indices=ni, meshes=head), separators=(',', ':')).encode(); j += b' ' * (-len(j) % 4); os.makedirs(out, exist_ok=True)
    open(os.path.join(out, 'car-parts.bin'), 'wb').write(struct.pack('<I', len(j)) + j + b''.join(blob_v) + b''.join(blob_i))
    im = Image.fromarray(np.dstack([np.clip(A.rgb, 0, 255), np.clip(A.a, 0, 255)]).astype(np.uint8)); im.save(os.path.join(out, 'car-parts.webp'), quality=90, method=6, exact=True, alpha_quality=80); im.convert('RGB').save(os.path.join(out, 'car-parts-look.png'))
    print('vertices', nv, 'triangles', ni // 3, 'bin %.0f KB' % (os.path.getsize(os.path.join(out, 'car-parts.bin')) / 1024), 'picture %.0f KB' % (os.path.getsize(os.path.join(out, 'car-parts.webp')) / 1024)); [print('  %-12s %6d' % (h['name'], h['n'] // 3)) for h in head]

if __name__ == '__main__': main(sys.argv[1:4], sys.argv[4])
