"""The room the car stands in on Home, in six lights: night, dusk, dawn under the dark look; day, morning, evening under the light one (ui/RoomLight.kt says when).
  python tools/car3d/room.py [<out>]      writes app/src/main/assets/surfaces/wall-hole[-<light>]-<theme>.png, wall-gl[-<light>]-<theme>.png and wall-<theme>.png (the plain wall, for the start)
A sky over a horizon, its light strongest where the sun went or will come, and a floor that shines: the sky again, darker. All of it in linear light, colours mixed in OKLab, dithered (one seed, the same pixels
in the wall and under the GL view). The hole for the map card, its shadow and the GL view's rect are stage.py's."""
import json, os, sys
import numpy as np
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = sys.argv[1] if len(sys.argv) > 1 else os.path.join(HERE, "..", "..", "app", "src", "main", "assets", "surfaces")
W, H = 1024, 600
HOLE, HOLE_R = (16, 48, 380, 312), 26            # the map card
RECT = (392, 186, 1024, 516)                     # the GL view
SHADOW = {}                                      # the map card's: down, blur, colour, alpha
for _k, (_y, _b, _c) in json.load(open(os.path.join(HERE, "..", "..", "design", "tokens", "tokens.json"), encoding="utf-8"))["surface"]["mapCardShadow"].items():
    _v = [float(q) for q in _c[_c.index("(") + 1:_c.index(")")].split(",")]
    SHADOW[_k] = (_y, _b, tuple(_v[:3]), _v[3])


def s2l(c):
    c = np.asarray(c, float)
    return np.where(c <= .04045, c / 12.92, ((c + .055) / 1.055) ** 2.4)


def l2s(c):
    c = np.clip(c, 0, 1)
    return np.where(c <= .0031308, c * 12.92, 1.055 * c ** (1 / 2.4) - .055)


def lin(h):
    return s2l(np.array([int(h[i:i + 2], 16) / 255 for i in (1, 3, 5)]))


M1 = np.array([[.4122214708, .5363325363, .0514459929], [.2119034982, .6806995451, .1073969566], [.0883024619, .2817188376, .6299787005]])
M2 = np.array([[.2104542553, .7936177850, -.0040720468], [1.9779984951, -2.4285922050, .4505937099], [.0259040371, .7827717662, -.8086757660]])


def ramp(stops, t):
    p = np.array([s[0] for s in stops])
    c = np.array([np.cbrt(M1 @ lin(s[1])) @ M2.T for s in stops])
    l = np.stack([np.interp(t, p, c[:, k]) for k in range(3)], -1)
    return np.maximum(((l @ np.linalg.inv(M2).T) ** 3) @ np.linalg.inv(M1).T, 0)


yy, xx = np.mgrid[0:H, 0:W].astype(float)
yy += .5
xx += .5
HORIZON = 318


def smooth(a, b, x):
    k = np.clip((x - a) / (b - a), 0, 1)
    return k * k * (3 - 2 * k)


# sky: from the horizon (0) up (1); floor: from the horizon (0) down (1); far: the same where the sun is not; sun: where it is, and how wide; lights: x, y, and their sizes, a colour, how strong; soft: how
# far sky and floor run into each other; sides: how much quieter it is at the far sides
LIGHTS = {
    ("night", ""): dict(soft=26, sides=.25, sky=[(0, "#31476B"), (.10, "#22324F"), (.30, "#131C2E"), (.62, "#0A0E17"), (1, "#05070B")], floor=[(0, "#263750"), (.22, "#1B273A"), (.60, "#111826"), (1, "#080B11")],
        lights=[((720, 322, 280, 30), "#6F93D6", .30), ((700, 420, 330, 60), "#3E5A8C", .20)]),
    ("night", "dusk"): dict(soft=24, sides=.25, sun=(760, 360), sky=[(0, "#C0704A"), (.07, "#95505A"), (.20, "#4E3558"), (.42, "#201E39"), (.70, "#0D1020"), (1, "#06070D")],
        far=[(0, "#4A3A58"), (.10, "#35304F"), (.28, "#1C1F36"), (.60, "#0D1020"), (1, "#06070D")], floor=[(0, "#74505A"), (.18, "#3E304A"), (.55, "#1A1B2C"), (1, "#090A11")],
        floorFar=[(0, "#35304A"), (.25, "#1F2036"), (.60, "#121524"), (1, "#080A11")], lights=[((770, 320, 190, 18), "#FFB074", .34), ((700, 420, 300, 60), "#6A4B74", .20)]),
    ("night", "dawn"): dict(soft=24, sides=.25, sun=(760, 380), sky=[(0, "#A59DBE"), (.08, "#7F7FAE"), (.24, "#43507F"), (.50, "#1B2747"), (.78, "#0D1428"), (1, "#070B16")],
        far=[(0, "#4B5C86"), (.14, "#34446C"), (.34, "#1D2A4A"), (.62, "#101931"), (1, "#070B16")], floor=[(0, "#63698F"), (.20, "#363F63"), (.55, "#182136"), (1, "#090D15")],
        floorFar=[(0, "#36446A"), (.25, "#222D49"), (.60, "#141B2D"), (1, "#090D15")], lights=[((770, 320, 200, 20), "#FFC7B0", .32), ((700, 420, 300, 60), "#56689C", .18)]),
    ("day", ""): dict(soft=34, sides=0, sky=[(0, "#F7FAFD"), (.14, "#E4EDF7"), (.42, "#C6D8EC"), (1, "#A6C0DF")], floor=[(0, "#E4EBF3"), (.28, "#D8E1EB"), (.70, "#DEE6EE"), (1, "#E9EEF3")],
        lights=[((720, 330, 330, 34), "#FFFFFF", .22)]),
    ("day", "morning"): dict(soft=30, sides=0, sun=(780, 400), sky=[(0, "#FFEBD4"), (.12, "#F8E2D4"), (.34, "#D9DEEA"), (.64, "#C0D1E7"), (1, "#A9C1DF")],
        far=[(0, "#EAEFF6"), (.16, "#DCE5F1"), (.45, "#C7D6E9"), (1, "#A9C1DF")], floor=[(0, "#F0E5DB"), (.30, "#E2E0E1"), (.70, "#E0E6ED"), (1, "#E9EEF3")],
        floorFar=[(0, "#E0E7F0"), (.30, "#D8E0EA"), (.70, "#DEE6EE"), (1, "#E9EEF3")], lights=[((790, 322, 200, 22), "#FFF0DC", .32)]),
    ("day", "evening"): dict(soft=30, sides=0, sun=(780, 400), sky=[(0, "#FFD6A0"), (.08, "#FBCBA9"), (.24, "#E6C4C4"), (.48, "#C8C4D9"), (.76, "#B4C2DC"), (1, "#A8BBD9")],
        far=[(0, "#E4D6D8"), (.16, "#D7D1DC"), (.45, "#C3CADD"), (1, "#A8BBD9")], floor=[(0, "#EFD3BA"), (.30, "#E2D4D0"), (.70, "#DFDEE5"), (1, "#E9EBF0")],
        floorFar=[(0, "#DED7DD"), (.30, "#D9D8E2"), (.70, "#DDE0E8"), (1, "#E9EBF0")], lights=[((790, 322, 190, 20), "#FFE2B8", .38)]),
}


def room(t):
    up, dn = np.clip((HORIZON - yy) / HORIZON, 0, 1), np.clip((yy - HORIZON) / (H - HORIZON), 0, 1)
    sky, floor = ramp(t["sky"], up), ramp(t["floor"], dn)
    if "sun" in t:
        sun = np.exp(-np.abs((xx - t["sun"][0]) / t["sun"][1]) ** 2.2)[..., None]
        sky, floor = ramp(t["far"], up) * (1 - sun) + sky * sun, ramp(t["floorFar"], dn) * (1 - sun) + floor * sun
    k = smooth(-t["soft"], t["soft"], yy - HORIZON)[..., None]
    img = sky * (1 - k) + floor * k
    for (cx, cy, sx, sy), c, s in t["lights"]:
        img = img + np.exp(-((xx - cx) / sx) ** 2 / 2 - ((yy - cy) / sy) ** 2 / 2)[..., None] * lin(c) * s
    return img * (1 - t["sides"] * smooth(.55, 1.15, np.abs(xx - 700) / 700))[..., None]


def dither(img, seed=7, amp=1.15):
    r = np.random.default_rng(seed)
    n = (r.random(img.shape[:2] + (1,)) + r.random(img.shape[:2] + (1,)) - 1) * amp / 255
    return (np.clip(l2s(img) + n, 0, 1) * 255 + .5).astype(np.uint8)


def corners(x0, y0, x1, y1, r, n=3.0, ss=4):
    """How much of each pixel a rect with continuous corners covers (stage.py's rrect_alpha)."""
    r *= 1.32
    ys, xs = (np.mgrid[0:H * ss, 0:W * ss].astype(np.float32) + .5) / ss
    dx = np.maximum(np.maximum(x0 + r - xs, xs - (x1 - r)), 0)
    dy = np.maximum(np.maximum(y0 + r - ys, ys - (y1 - r)), 0)
    i = ((dx / r) ** n + (dy / r) ** n <= 1) & (xs >= x0) & (xs <= x1) & (ys >= y0) & (ys <= y1)
    return i.astype(np.float32).reshape(H, ss, W, ss).mean(axis=(1, 3))


def blur(a, s):
    k = np.exp(-np.arange(-int(3 * s) - 1, int(3 * s) + 2) ** 2 / (2 * s * s))
    k /= k.sum()
    p = len(k) // 2
    for ax in (0, 1):
        a = np.apply_along_axis(lambda v: np.convolve(np.pad(v, p, mode="edge"), k, "valid"), ax, a)
    return a


if __name__ == "__main__":
    hole = 1 - corners(*HOLE, HOLE_R)
    hole[RECT[1]:RECT[3], RECT[0]:RECT[2]] = 0
    shade = {}
    for th, (dy, b, c, a) in SHADOW.items():
        shade[th] = (blur(corners(HOLE[0], HOLE[1] + dy, HOLE[2], HOLE[3] + dy, HOLE_R).astype(float), b / 2) * a)[..., None], np.array(c) / 255
    for (th, name), t in LIGHTS.items():
        part = ("-" + name if name else "") + "-" + th + ".png"
        wall = dither(room(t))
        s, c = shade[th]
        rgb = (np.clip(wall / 255. * (1 - s) + c * s, 0, 1) * 255 + .5).astype(np.uint8)
        gl = rgb[RECT[1]:RECT[3], RECT[0]:RECT[2]].copy()          # (the card's shadow goes on under the GL view: no step at its rim)
        rgb[hole == 0] = 0                       # (nothing under the holes: it would only make the file bigger)
        save = lambda a, n: Image.fromarray(a).save(os.path.join(OUT, n + part), optimize=True)
        save(np.dstack([rgb, (hole * 255 + .5).astype(np.uint8)]), "wall-hole")
        save(gl, "wall-gl")
        if not name:
            save(wall, "wall")
        print(part, {n: os.path.getsize(os.path.join(OUT, n + part)) // 1024 for n in ("wall-hole", "wall-gl")}, flush=True)
