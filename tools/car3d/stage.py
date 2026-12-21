# AMRI OS 2.0 final: the Home stage.
#
# The product draws the car by GL (ui/CarGl.kt) on an opaque rect. No alpha in the frames, no stage in the frames:
#   frame texture = the graded car on a flat key colour K, cropped to the turntable's union (ETC1, per theme). Its soft edge
#                   pixels are composed at bake time over the real floor under them, so they stay right on any background
#   wall texture  = the crop of the theme's wallpaper under the rect (RGB888, GL_NEAREST), the same pixels the window shows
# and one fragment shader composes them. No second texture: the reflection is the frame itself, read mirrored about the
# ground line with 4 taps whose spread grows with the distance. This script runs that shader's arithmetic in numpy, so the
# mock IS the formula:
#     c  = wall(x,y)
#     d  = y - g(x)                                      g = lower convex hull of the car's silhouette, 4 points per frame
#     c  = gmix(c, shadowColor, shadow(d, x))            analytic, no texture
#     m  = frame(x + o*r(d), 2g - y + o*r(d))            four taps, r(d) = r0 + r1*d, rotated-grid offsets o
#     c  = gmix(c, avg(m*key(m))/avg(key(m))*tint, F(d) * avg(key(m)))   F falls with d; key() is 0 where the mirror shows K
#     a  = key(frame(x,y))                               where the car's pixel equals K the wall shows, and the wall there is K
#     c  = mix(c, frame, a)
# gmix mixes in gamma 2 (c*c ... sqrt), which is what makes shadow and reflection as soft as the linear-light bake he chose.
#
# Since 2.0.0-beta.15 each theme has a render of its own: the light is made on the 3D model (tools/car3d/light/*.glsl through the debug
# build's CarBaker, bake.ps1 -Light), with the lamps lit, and what is done to the picture here is next to nothing. AMRI_CAR3D holds
# <theme>180/frame_NNN.png, 2560 x 1440. Two placings, one per kind of file: the turning frames are made at .358 and shown at the
# rest's scale by the shader (car-place.json), the copy that rests is made at .335 and lies pixel on pixel.
#
#   python stage.py rest night,day          car/rest-<theme>.webp
#   python stage.py frames night,day [108 88 ...]   car/frames-<theme>/frame_NNN.webp, opaque, no alpha (several at once: give each its frames)
#   python stage.py night day               the two walls (needs AMRI_TOKENS, the design's tokens.json)
#   python stage.py table                   the frame table (hull, box, zoom, dx), car-stage.json: only for another camera or car
#   python stage.py proof 108 54 0          ETC1 proof through etc1tool: the frames as the GPU would really see them
# AMRI_OUT: where they go.
import sys, os, json, math, subprocess
import numpy as np
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
MASTERS = os.environ.get('AMRI_CAR3D', '.')
THEME = 'night'           # whose masters load_car reads: they differ in light, never in outline
OUT = os.environ.get('AMRI_OUT', os.path.join(MASTERS, 'out'))
os.makedirs(OUT, exist_ok=True)
W, H = 1024, 600

# ----- placement: one scale for every frame, the master's own camera, so the car turns about its own centre
TURN = '--turn' in sys.argv or 'frames' in sys.argv or 'table' in sys.argv or 'proof' in sys.argv
SCALE = .358 if TURN else .335   # px per master px; frame 108 at rest is 552 px wide
FRAME = 108               # the default frame
OX, OY = None, None       # computed from frame 108: its solid box centred at CX, its lowest solid point at GROUND
CX, GROUND = (697, 476) if TURN else (700, 470)      # centred in the free area x 392..1008
UNION = (358, 352, 2202, 1183)   # solid union over all 180 frames, master px, from _work/car_union.json
HOLE = (16, 48, 380, 312)        # the map card on Home: x0, y0, x1, y1
HOLE_R = 26
RECT = (392, 186, 1024, 516)     # the GL view's rect on screen: x0, y0, x1, y1 (the window's wallpaper continues around it; the clock stays out of it)

# ----- colour
def h2c(h):
    h = h.lstrip('#')
    return np.array([int(h[i:i + 2], 16) / 255 for i in (0, 2, 4)], dtype=np.float64)
def s2l(c):
    c = np.asarray(c, dtype=np.float64)
    return np.where(c <= 0.04045, c / 12.92, ((c + 0.055) / 1.055) ** 2.4)
def l2s(c):
    c = np.clip(c, 0, 1)
    return np.where(c <= 0.0031308, c * 12.92, 1.055 * np.power(c, 1 / 2.4) - 0.055)
M1 = np.array([[0.4122214708, 0.5363325363, 0.0514459929], [0.2119034982, 0.6806995451, 0.1073969566], [0.0883024619, 0.2817188376, 0.6299787005]])
M2 = np.array([[0.2104542553, 0.7936177850, -0.0040720468], [1.9779984951, -2.4285922050, 0.4505937099], [0.0259040371, 0.7827717662, -0.8086757660]])
def lin2oklab(c):
    return np.cbrt(c @ M1.T) @ M2.T
IM1, IM2 = np.linalg.inv(M1), np.linalg.inv(M2)
def oklab2lin(c):
    return ((c @ IM2.T) ** 3) @ IM1.T
def ramp(stops, t):
    ps = np.array([p for p, _ in stops])
    labs = np.array([lin2oklab(s2l(h2c(c))) for _, c in stops])
    t = np.clip(t, ps[0], ps[-1])
    i = np.clip(np.searchsorted(ps, t, side='right') - 1, 0, len(ps) - 2)
    f = (t - ps[i]) / (ps[i + 1] - ps[i])
    f = f * f * (3 - 2 * f) * .55 + f * .45
    return oklab2lin(labs[i] * (1 - f[..., None]) + labs[i + 1] * f[..., None])
def gauss2(xx, yy, cx, cy, sx, sy):
    return np.exp(-(((xx - cx) / sx) ** 2 + ((yy - cy) / sy) ** 2) / 2)
def blur(a, r):
    if r <= 0: return a
    h, w = a.shape
    pad = int(r * 3) + 1
    b = np.pad(a, pad, mode='edge')
    fy = np.fft.fftfreq(b.shape[0])[:, None]
    fx = np.fft.rfftfreq(b.shape[1])[None, :]
    G = np.exp(-2 * (np.pi * r) ** 2 * (fx ** 2 + fy ** 2))
    out = np.fft.irfft2(np.fft.rfft2(b) * G, s=b.shape)
    return out[pad:pad + h, pad:pad + w]
def dither8(img, seed=7, amp=1.15):
    """linear float -> sRGB uint8 with triangular noise: no bands on a 6 or 8 bit panel. Same seed, same pixels."""
    rng = np.random.default_rng(seed)
    n = (rng.random(img.shape[:2] + (1,)) + rng.random(img.shape[:2] + (1,)) - 1) * amp / 255
    return (np.clip(l2s(img) + n, 0, 1) * 255 + .5).astype(np.uint8)

# ----- the themes: the wallpapers, floors and grades of direction 4, as they were chosen
THEMES = {
  'night': dict(
    base=[(0, '#06070A'), (.30, '#0A0C11'), (.56, '#10131A'), (.72, '#12161D'), (.88, '#0C0E13'), (1, '#060709')],
    glows=[((700, 312, 390, 150), '#1E2838', .55), ((700, 486, 410, 62), '#465670', .62), ((706, 209, 285, 80), '#141C2A', .35)],
    K='#101A2C', keyLo=3 / 255, keyHi=9 / 255,
    grade=dict(glassRamp=[(0, '#0A101C'), (.45, '#1D2B42'), (.8, '#3C577D'), (1, '#0E1522')], glassS=.16), clean=.6,
    reflect=dict(tau=34, R=.30, r0=2.2, r1=.17, tint=np.array([.88, .91, 1.0])),
    shadow=dict(sharp=.85, wide=.55, col='#020306'),
  ),
  'day': dict(
    base=[(0, '#BFCEDF'), (.34, '#CDD9E6'), (.56, '#DAE3EC'), (.70, '#E5EBF1'), (.86, '#EDF1F4'), (1, '#E9EDF1')],
    glows=[((700, 499, 380, 60), '#FFFFFF', .22)],
    K='#D6E6FA', keyLo=3 / 255, keyHi=12 / 255, keyC=.094,
    grade=dict(glassRamp=[(0, '#26303F'), (.5, '#5C7188'), (.8, '#A9BCCB'), (1, '#33404F')], glassS=.16), clean=1,
    reflect=dict(tau=38, R=.28, r0=2.2, r1=.17, tint=np.array([.92, .94, .98])),
    shadow=dict(sharp=.74, wide=.40, col='#39435300'[:7]),
  ),
}

# ----- the master, resampled premultiplied, in linear light
LIN8 = s2l(np.arange(256) / 255).astype(np.float32)
LAST = {}

def load_car(frame):
    """(colour, coverage) of one master at SCALE, the last one kept: a frame is asked for three times."""
    if LAST.get('at') == (THEME, frame): return LAST['car']
    im = Image.open(os.path.join(MASTERS, f'{THEME}180', f'frame_{frame:03d}.png')).convert('RGBA')
    a = np.asarray(im)
    alpha = a[..., 3].astype(np.float32) / 255
    # only the solid body: the renderer's soft shadow in the master's alpha is replaced by the analytic one
    solid = np.clip((alpha - .92) / .08, 0, 1)
    w, h = int(round(im.width * SCALE)), int(round(im.height * SCALE))
    ch = [np.asarray(Image.fromarray(c).resize((w, h), Image.LANCZOS), dtype=np.float64) for c in [LIN8[a[..., k]] * solid for k in range(3)] + [solid]]
    out = np.clip(np.stack(ch, axis=2), 0, 1)
    A = out[..., 3:]
    LAST['at'] = (THEME, frame); LAST['graded'] = None
    LAST['car'] = np.clip(np.where(A > 1e-4, out[..., :3] / np.maximum(A, 1e-4), 0), 0, 1), A
    return LAST['car']

def nconv(a, m, r):
    """Normalised convolution: a blur that only listens to the pixels in m, so a dark seam or the floor never bleeds in."""
    return blur(a * m, r) / np.maximum(blur(m, r), 1e-3)

def clean_paint(rgb, A):
    """The model's paint and glass come from a photo's texture: dents, streaks, baked reflections. Everything low in contrast goes,
    only real edges stay: seams, handles, the body line. Automatic, the same for all 180 frames."""
    a = A[..., 0]
    W_ = np.array([.2126, .7152, .0722])
    L = rgb @ W_
    solid = np.clip((a - .9) / .1, 0, 1)
    sat = rgb.max(axis=2) - rgb.min(axis=2)
    # paint: two bands. Below the body's own contrast it is smoothed away, above it stays as it was
    paint = solid * sstep(.26, .40, L) * np.clip(1 - sat / .12, 0, 1)
    Ls = nconv(L, paint, 5.0)
    D = L - Ls
    keep = sstep(.045, .12, np.abs(D))
    Ln = Ls + D * keep
    Ln = L * (1 - paint) + Ln * paint
    out = rgb * (Ln / np.maximum(L, 1e-4))[..., None]
    # glass: dark, above the wheels. Streaks and grain go, the frame lines are dark too, so they are safe
    ys = np.where(solid.any(axis=1))[0]; y0, y1 = ys.min(), ys.max()
    vy = np.clip((np.arange(A.shape[0], dtype=np.float64) - y0) / max(y1 - y0, 1), 0, 1)[:, None]
    glass = solid * (1 - sstep(.10, .20, L)) * (1 - sstep(.40, .52, vy)) * (sat < .05)
    glass = np.clip(blur(glass, .8) * 1.3, 0, 1) * solid
    gL = rgb @ W_
    gLs = nconv(gL, glass, 6.0)
    gD = gL - gLs
    gKeep = sstep(.012, .035, np.abs(gD))         # the pillars and frames are darker than the glass by more than this: they stay
    gs = np.dstack([nconv(rgb[..., k], glass, 6.0) for k in range(3)])
    gs = gs + (rgb - gs) * gKeep[..., None]
    out = out * (1 - glass[..., None]) + gs * glass[..., None]
    return np.clip(out, 0, 1)

def shift(a, dx, dy):
    return np.roll(np.roll(a, dy, axis=0), dx, axis=1)

def grade_car(rgb, A, g):
    """The light is the render's. Only the glass gets a sky of its theme, which the render's room has not."""
    h, w = A.shape[:2]
    solid = (A[..., 0] > .92).astype(np.float64)
    L = (rgb @ np.array([.2126, .7152, .0722])) * solid
    ys, xs = np.where(solid > 0)
    yy, xx = np.mgrid[0:h, 0:w].astype(np.float64)
    vy = np.clip((yy - ys.min()) / max(ys.max() - ys.min(), 1), 0, 1)
    ux = np.clip((xx - xs.min()) / max(xs.max() - xs.min(), 1), 0, 1)
    sat = rgb.max(axis=2) - rgb.min(axis=2)
    glass = np.clip((.10 - L) / .06, 0, 1) * np.clip((.03 - sat) / .015, 0, 1) * solid * np.clip((.46 - vy) / .06, 0, 1)
    gl = ramp(g['glassRamp'], np.clip(vy * 1.6 - (ux - .5) * .25, 0, 1))
    return np.clip(rgb + gl * glass[..., None] * g['glassS'], 0, 1)

# ----- hull: the line the car stands on, four points per frame in car.json
def hull_points(A, n=4):
    a = A[..., 0] > .92
    cols = np.where(a.any(axis=0))[0]
    low = np.array([np.where(a[:, c])[0].max() for c in cols])
    pts = list(zip(cols.tolist(), low.tolist()))
    hull = []
    for p in pts:
        while len(hull) >= 2:
            (x1, y1), (x2, y2) = hull[-2], hull[-1]
            # keep the lower chain in image space (y grows down): drop the middle point when it lies above the line
            if (y2 - y1) * (p[0] - x1) <= (p[1] - y1) * (x2 - x1):
                hull.pop()
            else:
                break
        hull.append(p)
    hull = np.array(hull, dtype=np.float64)
    # reduce to n points: the end points and the n-2 points that matter most (Douglas-Peucker by farthest point)
    keep = [0, len(hull) - 1]
    while len(keep) < n and len(hull) > len(keep):
        best, bd = None, -1
        ks = sorted(keep)
        for i in range(len(hull)):
            if i in ks: continue
            j = np.searchsorted(ks, i)
            a0, b0 = hull[ks[j - 1]], hull[ks[j]]
            t = (hull[i][0] - a0[0]) / max(b0[0] - a0[0], 1)
            d = abs(hull[i][1] - (a0[1] + (b0[1] - a0[1]) * t))
            if d > bd: bd, best = d, i
        if best is None: break
        keep.append(best)
    ks = sorted(keep)
    out = hull[ks]
    while len(out) < n:      # always n points, x ascending: the shader has four uniforms
        i = int(np.argmax(np.diff(out[:, 0])))
        out = np.insert(out, i + 1, (out[i] + out[i + 1]) / 2, axis=0)
    return out

def set_origin():
    global OX, OY
    rgb, A = load_car(FRAME)
    a = A[..., 0]
    ys, xs = np.where(a > .92)
    OX = int(CX - (xs.min() + xs.max()) / 2)
    OY = int(GROUND - ys.max())
    return rgb, A

def union_rect():
    u = [int(np.floor(UNION[0] * SCALE)) + OX - 2, int(np.floor(UNION[1] * SCALE)) + OY - 2, int(np.ceil(UNION[2] * SCALE)) + OX + 2, int(np.ceil(UNION[3] * SCALE)) + OY + 2]
    # ETC1 needs whole 4 x 4 blocks
    u[2] = u[0] + ((u[2] - u[0] + 3) // 4) * 4
    u[3] = u[1] + ((u[3] - u[1] + 3) // 4) * 4
    return u

# ----- wall
def bake_wall(T):
    yy, xx = np.mgrid[0:H, 0:W].astype(np.float64)
    img = ramp(T['base'], yy / (H - 1))
    for (cx, cy, sx, sy), col, s in T['glows']:
        img = img + gauss2(xx, yy, cx, cy, sx, sy)[..., None] * s2l(h2c(col)) * s
    return img

# ----- the fragment shader, in numpy. Works in sRGB bytes, as GL does without an sRGB framebuffer; gmix is its gamma 2 mix
def sstep(e0, e1, x):
    k = np.clip((x - e0) / (e1 - e0), 0, 1)
    return k * k * (3 - 2 * k)
def gmix(c, col, s):
    return np.sqrt(np.clip(c * c * (1 - s) + col * col * s, 0, 1))

def bilinear(img, sx, sy):
    """img H x W x 3 float, sample at float pixel coordinates, as GL_LINEAR does"""
    h, w = img.shape[:2]
    sx = np.clip(sx - .5, 0, w - 1.001); sy = np.clip(sy - .5, 0, h - 1.001)
    x0 = sx.astype(int); y0 = sy.astype(int); fx = (sx - x0)[..., None]; fy = (sy - y0)[..., None]
    return (img[y0, x0] * (1 - fx) + img[y0, x0 + 1] * fx) * (1 - fy) + (img[y0 + 1, x0] * (1 - fx) + img[y0 + 1, x0 + 1] * fx) * fy

def ground(hull):
    return np.interp(np.arange(W, dtype=np.float64) + .5, hull[:, 0], hull[:, 1])

def floor_shadow(wall, hull, T, yy, xx, gy):
    """wall (float sRGB) with the analytic shadow: two soft bands along the ground line, two soft spots under the lowest points"""
    d = yy - gy
    x0, x1 = hull[0, 0], hull[-1, 0]
    span = np.clip((xx - x0 + 2) / 24, 0, 1) * np.clip((x1 - 8 - xx) / 24, 0, 1)
    S = T['shadow']
    s = ((1 - sstep(-6, 12, d)) * S['sharp'] + (1 - sstep(-22, 36, d)) * S['wide']) * span
    # only under the car: the band stops above the ground line by the car's own underside
    s = s * sstep(-58, -40, d)
    low = hull[np.argsort(-hull[:, 1])[:2]]
    for (wx, wy), k, sx, sy in zip(low, (.85, .75), (42, 28), (7, 5)):
        s = s + np.exp(-((xx - wx) / sx) ** 2 / 2 - ((yy - wy - 2) / sy) ** 2 / 2) * k
    s = np.clip(s, 0, 1)[..., None]
    return gmix(wall, h2c(S['col']), s), d, span

def floor_full(wall8, frame8, hull, T):
    """wall + shadow + mirror: everything under the car, worked out only where the shader's numbers are not nothing. frame8: the frame on K, placed on the screen."""
    y0, y1 = max(0, int(hull[:, 1].min()) - 60), min(H, 514)
    x0, x1 = max(0, int(hull[0, 0]) - 70), min(W, int(hull[-1, 0]) + 70)
    out = wall8.astype(np.float64) / 255
    out[y0:y1, x0:x1] = floor_band(wall8, frame8, hull, T, x0, y0, x1, y1)
    return out

def floor_band(wall8, frame8, hull, T, X0, Y0, X1, Y1):
    K = h2c(T['K'])
    wall = wall8[Y0:Y1, X0:X1].astype(np.float64) / 255
    yy, xx = np.mgrid[Y0:Y1, X0:X1].astype(np.float64); yy += .5; xx += .5
    gy = np.interp(xx[0], hull[:, 0], hull[:, 1])[None, :]
    c, d, span = floor_shadow(wall, hull, T, yy, xx, gy)
    f = frame8.astype(np.float32) / 255
    R = T['reflect']
    fade = np.clip((512 - yy) / 26, 0, 1)        # gone before the rect's bottom edge: the rim stays the wallpaper's own pixels
    F = R['R'] * np.exp(-np.clip(d, 0, None) / R['tau']) * (d > 0) * span * fade * fade * (3 - 2 * fade)
    r = R['r0'] + R['r1'] * np.clip(d, 0, None)
    # four taps, each keyed by itself, so the mirror's edge is a true coverage and not a hard step
    mp = 0; ka = 0
    for ox, oy in ((-.75, -.25), (.25, -.75), (.75, .25), (-.25, .75)):
        mi = bilinear(f, xx + ox * r, 2 * gy - yy + oy * r)
        ki = sstep(2 / 255, 14 / 255, np.abs(mi - K).max(axis=2))[..., None]
        mp = mp + mi * ki; ka = ka + ki
    mp = mp / np.maximum(ka, 1e-3); ka = ka / 4
    return gmix(c, mp * R['tint'], F[..., None] * ka)

def compose(floor, frame8, T, frame_box):
    """floor: float sRGB from floor_full. The car, keyed."""
    K = h2c(T['K'])
    yy, xx = np.mgrid[0:H, 0:W].astype(np.float64); yy += .5; xx += .5
    f = frame8.astype(np.float64) / 255
    a = sstep(T['keyLo'], T['keyHi'], np.abs(f - K).max(axis=2) - T.get('keyC', 0) * sstep(.04, .063, f[..., 2] - f[..., 0]))
    x0b, y0b, x1b, y1b = frame_box
    a = (a * ((xx >= x0b) & (xx < x1b) & (yy >= y0b) & (yy < y1b)))[..., None]
    return np.clip(floor * (1 - a) + f * a, 0, 1)

def bake_frame(f, wall8, T, box):
    """The frame as the unit's first-run bake makes it: plain on K, the floor from that, then the soft edges over that floor."""
    Kb = (h2c(T['K']) * 255 + .5).astype(np.uint8)
    _, A0 = load_car(f)
    hull = hull_points(A0); hull[:, 0] += OX; hull[:, 1] += OY
    plain, _ = frame_on_key(f, T)
    fl = floor_full(wall8, place_screen(plain, Kb, box), hull, T)
    fr8, A = frame_on_key(f, T, fl)
    return place_screen(fr8, Kb, box), hull, fl

def rrect_alpha(w, h, x0, y0, x1, y1, r, n=3.0, k=1.32, ss=4):
    """Coverage of a continuous-cornered rect, supersampled: the same corner as every card (tokens: surface.corner)."""
    r = r * k
    ys, xs = np.mgrid[0:h * ss, 0:w * ss].astype(np.float64)
    xs = (xs + .5) / ss; ys = (ys + .5) / ss
    dx = np.maximum(np.maximum(x0 + r - xs, xs - (x1 - r)), 0)
    dy = np.maximum(np.maximum(y0 + r - ys, ys - (y1 - r)), 0)
    inside = ((dx / r) ** n + (dy / r) ** n <= 1) & (xs >= x0) & (xs <= x1) & (ys >= y0) & (ys <= y1)
    a = inside.astype(np.float32).reshape(h, ss, w, ss).mean(axis=(1, 3))
    return a

def frame_on_key(frame, T, floor=None):
    """The graded car on K. Soft edge pixels are composed over `floor` (float sRGB H x W x 3 on the screen), so they need no alpha."""
    rgb, A = load_car(frame)
    if LAST['graded'] is None:
        ys, xs = np.where(A[..., 0] > 0)
        b = np.s_[ys.min():ys.max() + 1, xs.min():xs.max() + 1]
        c = rgb[b]
        if T['clean']: c = c + (clean_paint(c, A[b]) - c) * T['clean']
        LAST['graded'] = rgb.copy(); LAST['graded'][b] = grade_car(c, A[b], T['grade'])
    graded = LAST['graded']
    K = s2l(h2c(T['K']))
    bg = np.broadcast_to(K, A.shape[:2] + (3,)).copy()
    if floor is not None:
        h, w = A.shape[:2]
        x0, y0 = max(0, OX), max(0, OY); x1, y1 = min(W, OX + w), min(H, OY + h)
        edge = (A[y0 - OY:y1 - OY, x0 - OX:x1 - OX, 0] > 0)
        sub = bg[y0 - OY:y1 - OY, x0 - OX:x1 - OX]
        sub[edge] = s2l(floor[y0:y1, x0:x1])[edge]
    out = graded * A + bg * (1 - A)
    return (l2s(out) * 255 + .5).astype(np.uint8), A

def place_screen(img8, Kbyte, box):
    """Put a master-sized frame (already scaled) on a full screen of K, offset OX, OY, keeping only the texture box."""
    scr = np.tile(Kbyte, (H, W, 1)).astype(np.uint8)
    h, w = img8.shape[:2]
    x0, y0 = max(0, OX), max(0, OY); x1, y1 = min(W, OX + w), min(H, OY + h)
    scr[y0:y1, x0:x1] = img8[y0 - OY:y1 - OY, x0 - OX:x1 - OX]
    b = np.tile(Kbyte, (H, W, 1)).astype(np.uint8)
    xb0, yb0, xb1, yb1 = box
    xb0c, yb0c, xb1c, yb1c = max(xb0, 0), max(yb0, 0), min(xb1, W), min(yb1, H)
    b[yb0c:yb1c, xb0c:xb1c] = scr[yb0c:yb1c, xb0c:xb1c]
    return b

def card_shadow(img8, name):
    """The map card's soft shadow, baked into the wallpaper round the hole: the live map has no shadow of its own to pay for."""
    tok = json.load(open(os.environ.get('AMRI_TOKENS', os.path.join(ROOT, '..', 'design', 'tokens', 'tokens.json')), encoding='utf-8'))
    sy, sb, sc = tok['surface']['mapCardShadow'][name]
    v = sc[sc.index('(') + 1:sc.index(')')].split(',')
    col = np.array([float(v[0]), float(v[1]), float(v[2])]) / 255; al = float(v[3])
    m = rrect_alpha(W, H, HOLE[0], HOLE[1] + sy, HOLE[2], HOLE[3] + sy, HOLE_R)
    s = blur(m.astype(np.float64), sb / 2) * al
    out = img8.astype(np.float64) / 255
    out = out * (1 - s[..., None]) + col * s[..., None]
    return (np.clip(out, 0, 1) * 255 + .5).astype(np.uint8)

def bake(name):
    global THEME
    THEME = name
    T = THEMES[name]
    set_origin()
    box = union_rect()
    print(name, 'origin', OX, OY, 'union on screen', box, 'size', box[2] - box[0], box[3] - box[1])
    wall = bake_wall(T)
    wall8 = dither8(wall, seed=7)
    Image.fromarray(wall8).save(os.path.join(OUT, f'wall-{name}.png'), optimize=True)
    # the window's own wallpaper with the map card's hole, continuous corners: what StageView draws
    a = 1 - rrect_alpha(W, H, HOLE[0], HOLE[1], HOLE[2], HOLE[3], HOLE_R, n=3.0, k=1.32)
    # and a second hole where the GL view lies, so the two never overlap: a fade of both is a true group fade, and no overdraw
    a2 = a.copy(); a2[RECT[1]:RECT[3], RECT[0]:RECT[2]] = 0
    hole = np.dstack([card_shadow(wall8, name), (a2 * 255 + .5).astype(np.uint8)])
    Image.fromarray(hole).save(os.path.join(OUT, f'wall-hole-{name}.png'), optimize=True)
    Image.fromarray(np.dstack([card_shadow(wall8, name), (a * 255 + .5).astype(np.uint8)])).save(os.path.join(OUT, f'wall-cardhole-{name}.png'), optimize=True)   # mock only: the car fading inside the GL view
    scr, hull, fl = bake_frame(FRAME, wall8, T, box)
    print(' hull', hull.round(1).tolist())
    out = compose(fl, scr, T, box)
    out8 = (out * 255 + .5).astype(np.uint8)
    # outside the GL rect the window shows its own wallpaper
    x0, y0, x1, y1 = RECT
    stage = wall8.copy()
    stage[y0:y1, x0:x1] = out8[y0:y1, x0:x1]
    # the view's rim is the wallpaper's own pixels: prove there is no seam
    seam = np.abs(out8[y0:y1, x0].astype(int) - wall8[y0:y1, x0].astype(int)).max()
    print(' seam at the rim, left column max diff', int(seam), ' top row', int(np.abs(out8[y0, x0:x1].astype(int) - wall8[y0, x0:x1].astype(int)).max()), ' bottom row', int(np.abs(out8[y1 - 1, x0:x1].astype(int) - wall8[y1 - 1, x0:x1].astype(int)).max()))
    Image.fromarray(stage).save(os.path.join(OUT, f'stage-{name}.png'), optimize=True)
    Image.fromarray(out8[y0:y1, x0:x1]).save(os.path.join(OUT, f'carrect-{name}.png'), optimize=True)
    Image.fromarray(wall8[y0:y1, x0:x1]).save(os.path.join(OUT, f'wall-gl-{name}.png'), optimize=True)
    st = np.dstack([card_shadow(stage, name), (a * 255 + .5).astype(np.uint8)])
    Image.fromarray(st).save(os.path.join(OUT, f'stage-hole-{name}.png'), optimize=True)
    json.dump(dict(box=box, hull=hull.round(1).tolist(), origin=[OX, OY], rect=RECT, K=T['K']), open(os.path.join(OUT, f'stage-{name}.json'), 'w'))

def table():
    """Frame table for all 180 frames. zoom and dx keep every angle inside the free area (x 388..1020) with no
    jump: a broadside car is 660 px long and the free area 640, so the camera eases back by up to 4 % while it passes."""
    set_origin()
    box = union_rect()
    frames = []
    for f in range(0, 180):
        rgb, A = load_car(f)
        hp = hull_points(A)
        ys, xs = np.where(A[..., 0] > .92)
        frames.append(dict(f=f, deg=f * 2, hull=[[round(float(x + OX), 1), round(float(y + OY), 1)] for x, y in hp],
                           box=[int(xs.min() + OX), int(ys.min() + OY), int(xs.max() + OX + 1), int(ys.max() + OY + 1)]))
    L, Rr = 396, 1016
    n = len(frames)
    x0 = np.array([q['box'][0] for q in frames], dtype=np.float64); x1 = np.array([q['box'][2] for q in frames], dtype=np.float64)
    wd = x1 - x0; c = (x0 + x1) / 2
    circ = lambda a, i: a[i % n]
    def erode(a, k): return np.array([min(circ(a, i + j) for j in range(-k, k + 1)) for i in range(n)])
    def avg(a, k): return np.array([sum(circ(a, i + j) for j in range(-k, k + 1)) / (2 * k + 1) for i in range(n)])
    z = avg(erode(np.minimum(1, (Rr - L) / wd), 6), 6)      # never above what each frame needs, and no kink
    lo = L + z * wd / 2 - c; hi = Rr - z * wd / 2 - c       # the dx each frame may have
    dx = np.clip(np.zeros(n), lo, hi)
    for _ in range(6):
        dx = np.clip(avg(dx, 4), lo, hi)
    z = z / z[FRAME]; dx = dx - dx[FRAME]        # the default frame stays exactly where he chose it
    for q, zi, dxi, ci in zip(frames, z, dx, c):
        q['zoom'] = round(float(zi), 4); q['dx'] = round(float(dxi), 1); q['pivotX'] = round(float(ci), 1)
    print('zoom min', z.min(), 'dx', dx.min(), dx.max(), 'default frame zoom', z[FRAME], 'dx', dx[FRAME])
    print('after zoom and dx: x from', (c + (x0 - c) * z + dx).min(), 'to', (c + (x1 - c) * z + dx).max())
    json.dump(dict(scale=SCALE, origin=[OX, OY], textureBox=box, textureSize=[box[2] - box[0], box[3] - box[1]],
                   etc1BytesPerFrame=(box[2] - box[0]) * (box[3] - box[1]) // 2, defaultFrame=FRAME, pivotY=GROUND, frames=frames), open(os.path.join(OUT, 'car-stage.json'), 'w'))

def proof(frames, name='night'):
    """Real ETC1: encode a frame on K with the SDK's etc1tool and compose from the decoded result, to see what the key does to edges and paint."""
    global W, THEME
    W = 1056                 # frame space, as frames() does: the decoded picture keeps the texture box's 668 px
    tool = None
    for p in [os.path.expandvars(r"%LOCALAPPDATA%\Android\Sdk\platform-tools\etc1tool.exe"), r"E:\Android\Sdk\platform-tools\etc1tool.exe"]:
        if os.path.exists(p): tool = p; break
    print('etc1tool', tool)
    tmp = os.path.join(ROOT, '_work', 'etc1'); os.makedirs(tmp, exist_ok=True)
    for name in ('night', 'day'):
        THEME = name
        T = THEMES[name]
        set_origin()
        box = union_rect()
        wall8 = dither8(bake_wall(T), seed=7)
        Kb = (h2c(T['K']) * 255 + .5).astype(np.uint8)
        for f in frames:
            scr, hull, fl = bake_frame(f, wall8, T, box)
            x0, y0, x1, y1 = max(box[0], 0), max(box[1], 0), min(box[2], W), min(box[3], H)
            crop = scr[y0:y1, x0:x1]
            cw = (crop.shape[1] // 4) * 4; ch = (crop.shape[0] // 4) * 4
            crop = crop[:ch, :cw]
            pin = os.path.join(tmp, f'{name}-{f}.png'); pkm = os.path.join(tmp, f'{name}-{f}.pkm'); pout = os.path.join(tmp, f'{name}-{f}-dec.png')
            # as on the unit: the APK's WebP decoded, then ETC1
            import io
            wb = io.BytesIO(); to_webp(crop, Kb, fl[y0:y0 + ch, x0:x0 + cw], wb)
            print(name, f, 'webp bytes', wb.tell())
            wb.seek(0); crop = from_webp(wb, Kb); Image.fromarray(crop).save(pin)
            subprocess.run([tool, pin, '--encode', '-o', pkm], check=True)
            subprocess.run([tool, pkm, '--decode', '-o', pout], check=True)
            dec = np.asarray(Image.open(pout).convert('RGB'), dtype=np.uint8)
            scr2 = scr.copy(); scr2[y0:y0 + ch, x0:x0 + cw] = dec
            out = compose(fl, scr2, T, box)
            Image.fromarray((out * 255 + .5).astype(np.uint8)).save(os.path.join(tmp, f'proof-{name}-{f}.png'))
            print(name, f, 'pkm bytes', os.path.getsize(pkm))

def to_webp(crop, Kb, under, dest, quality=90):
    """Lossy RGB plus a 1 bit alpha that marks K. Under the alpha the picture goes on as the real floor, so the encoder never sees a hard edge
    against K: no ringing, no halo. exact keeps those pixels. On the unit they are thrown away: alpha 0 means K."""
    mask = np.any(crop != Kb, axis=2)
    u = (np.clip(under, 0, 1) * 255 + .5).astype(np.uint8)
    rgb = np.where(mask[..., None], crop, u)
    rgba = np.dstack([rgb, (mask * 255).astype(np.uint8)])
    if quality >= 100:
        Image.fromarray(rgba).save(dest, 'WEBP', lossless=True, method=6, exact=True)
    else:
        Image.fromarray(rgba).save(dest, 'WEBP', quality=quality, method=6, alpha_quality=100, exact=True)

def from_webp(src, Kb):
    """What the unit's first run does: decode, K where alpha is 0."""
    a = np.asarray(Image.open(src).convert('RGBA'), dtype=np.uint8)
    out = a[..., :3].copy(); out[a[..., 3] < 128] = Kb
    return out

def frames(themes, only=None, rest=False):
    """What ships: each frame's car with its soft edges already over the floor, cropped to the texture box, K marked by alpha. The first run
    on the unit only composes K and encodes ETC1. [rest]: the one copy that lies still, frame 108 at the size it is shown, without loss."""
    global W, THEME
    W = 1056                 # frame space runs past the screen's edge: the dolly brings those angles back in
    for name in themes:
        THEME = name
        set_origin()
        box = union_rect()
        T = THEMES[name]
        Kb = (h2c(T['K']) * 255 + .5).astype(np.uint8)
        wall8 = dither8(bake_wall(T), seed=7)
        d = OUT if rest else os.path.join(OUT, f'frames-{name}'); os.makedirs(d, exist_ok=True)
        tot = 0; n = 0
        for f in ([FRAME] if rest else only or range(180)):
            scr, hull, fl = bake_frame(f, wall8, T, box)
            q = os.path.join(d, f'rest-{name}.webp' if rest else f'frame_{f:03d}.webp')
            to_webp(scr[box[1]:box[3], box[0]:box[2]], Kb, fl[box[1]:box[3], box[0]:box[2]], q, 100 if rest else 90)
            tot += os.path.getsize(q); n += 1
        print(name, 'rest' if rest else 'frames', n, 'mean bytes', tot // max(n, 1), 'size', box[2] - box[0], box[3] - box[1], 'origin', OX, OY, 'box', box, flush=True)

if __name__ == '__main__':
    a = sys.argv[1:] or ['night', 'day']
    if a[0] == 'table': table()
    elif a[0] == 'frames': frames(a[1].split(','), [int(x) for x in a[2:]] or None)
    elif a[0] == 'rest': frames(a[1].split(','), rest=True)
    elif a[0] == 'proof': proof([int(x) for x in a[1:]] or [108])
    else:
        for n in a: bake(n)
