"""What the lit lamps add to the car's pictures, by itself.

    python lampmap.py <renders with the lamps on> <renders with them off> <assets/car>

The turntable's frames and the crisp copy are the car with its lamps OFF. Its lamps follow the real car's (system/CarLamps.kt), so what they add is a layer of its own that ui/CarGl.kt lays over a frame:
the picture with the lamps on less the one with them off, which is never less than nothing and is nothing outside a few small boxes. Both renders go through stage.py's own steps, so that a frame and its
layer together are the picture as it would be with the lamps on (2.0.0-beta.15 to .17 shipped those).

Written: car-lampmap-<theme>.webp, all the boxes of all the frames in one picture; car-lampmap-rest-<theme>.webp, those of the crisp copy at its own size; car-lampmap.json for both themes:
  "size"/"rest"   the two pictures' sizes
  "frames"        per frame x, y, w, h, u, v for each box: where it lies in the frame (px from the corner of its texture box, car-stage.json) and where in the picture
  "restBoxes"     the same of the crisp copy (px of the screen from the corner of car-place.json's restBox)
Round every box one px is nothing, so a filter that reads over its edge reads nothing.
The renders: DEV.md, "A better look", the same two lines with lamps=0 for the ones that are off.
"""
import json
import os
import sys
from concurrent.futures import ProcessPoolExecutor

import numpy as np
from PIL import Image
from scipy import ndimage

HERE = os.path.dirname(os.path.abspath(__file__))
THEMES = ("night", "day")
WIDE = 2048
MOST = 5          # boxes a frame: the shader has so many
FAINT = 2.0       # of 255: what is less anywhere round it is left out


def graded(stage, masters, theme, i):
    """(colour as sRGB floats, cover) of a render as stage.py makes the frame of it, at the scale it is set to."""
    stage.MASTERS, stage.THEME = masters, theme
    stage.LAST.clear()
    rgb, a = stage.load_car(i)
    t = stage.THEMES[theme]
    ys, xs = np.where(a[..., 0] > 0)
    b = np.s_[ys.min():ys.max() + 1, xs.min():xs.max() + 1]
    c = rgb[b]
    if t["clean"]:
        c = c + (stage.clean_paint(c, a[b]) - c) * t["clean"]
    out = rgb.copy()
    out[b] = stage.grade_car(c, a[b], t["grade"])
    return stage.l2s(out), a[..., 0]


def one(job):
    """The layer of one frame in the texture box, both themes: uint8."""
    on, off, i, scale, origin, box = job
    sys.path.insert(0, HERE)
    import stage
    stage.SCALE = scale
    out = []
    for theme in THEMES:
        lit, a = graded(stage, on, theme, i)
        dark, _ = graded(stage, off, theme, i)
        d = np.clip(lit - dark, 0, 1) * a[..., None] * 255
        x0, y0, x1, y1 = box[0] - origin[0], box[1] - origin[1], box[2] - origin[0], box[3] - origin[1]
        full = np.zeros((y1 - y0, x1 - x0, 3))
        sy0, sx0, sy1, sx1 = max(y0, 0), max(x0, 0), min(y1, d.shape[0]), min(x1, d.shape[1])
        full[sy0 - y0:sy1 - y0, sx0 - x0:sx1 - x0] = d[sy0:sy1, sx0:sx1]
        out.append(np.where(full < .5, 0, full + .5).astype(np.uint8))
    return i, out


def boxes(layers):
    """Where there is anything in either theme: at most [MOST] boxes x0, y0, x1, y1."""
    m = np.max([l.max(-1) for l in layers], axis=0)
    lab, _ = ndimage.label(ndimage.binary_dilation(m > FAINT, iterations=3))
    out = []
    for s in ndimage.find_objects(lab):
        if m[s].max() > 4 * FAINT:
            out.append([s[1].start, s[0].start, s[1].stop, s[0].stop])
    def joined(a, b):
        return [min(a[0], b[0]), min(a[1], b[1]), max(a[2], b[2]), max(a[3], b[3])]
    def area(a):
        return (a[2] - a[0]) * (a[3] - a[1])
    while len(out) > 1:
        cost, p, q = min((area(joined(out[p], out[q])) - area(out[p]) - area(out[q]), p, q) for p in range(len(out)) for q in range(p + 1, len(out)))
        if cost > 0 and len(out) <= MOST:
            break
        j = joined(out[p], out[q])
        out = [b for k, b in enumerate(out) if k not in (p, q)] + [j]
    h, w = m.shape
    return [[max(b[0], 0), max(b[1], 0), min(b[2], w), min(b[3], h)] for b in sorted(out)]


def pack(items, wide):
    """[(w, h)] onto shelves, the tallest first: (their places, the height)."""
    order = sorted(range(len(items)), key=lambda k: (-items[k][1], -items[k][0]))
    at, x, y, shelf = [None] * len(items), 0, 0, 0
    for k in order:
        w, h = items[k][0] + 2, items[k][1] + 2
        if x + w > wide:
            x, y, shelf = 0, y + shelf, 0
        at[k] = (x + 1, y + 1)
        x += w
        shelf = max(shelf, h)
    return at, y + shelf


def write(path, px):
    Image.fromarray(px).save(path, "WEBP", lossless=True, quality=100, method=6)
    return os.path.getsize(path)


if __name__ == "__main__":
    on, off, car = sys.argv[1:4]
    st = json.load(open(os.path.join(car, "car-stage.json"), encoding="utf-8"))
    place = json.load(open(os.path.join(car, "car-place.json"), encoding="utf-8"))
    n = len(st["frames"])
    with ProcessPoolExecutor(max_workers=10) as ex:
        rest = ex.submit(one, (on, off, st["defaultFrame"], place["scale"], place["origin"], place["restBox"]))
        done = dict(ex.map(one, [(on, off, i, st["scale"], st["origin"], st["textureBox"]) for i in range(n)]))
        rest = rest.result()[1]

    def sheet(frames, wide, name):
        """[layers of the two themes] of each frame into one picture a theme; the table's rows."""
        found = [boxes(l) for l in frames]
        flat = [(f, b) for f, bs in enumerate(found) for b in bs]
        at, high = pack([(b[2] - b[0], b[3] - b[1]) for _, b in flat], wide)
        high = (high + 3) // 4 * 4
        rows = [[] for _ in frames]
        for (f, b), (u, v) in zip(flat, at):
            rows[f] += [b[0], b[1], b[2] - b[0], b[3] - b[1], u, v]
        for t, theme in enumerate(THEMES):
            px = np.zeros((high, wide, 3), np.uint8)
            for (f, b), (u, v) in zip(flat, at):
                px[v:v + b[3] - b[1], u:u + b[2] - b[0]] = frames[f][t][b[1]:b[3], b[0]:b[2]]
            size = write(os.path.join(car, name % theme), px)
            print(theme, name % theme, wide, "x", high, "%.0f KB" % (size / 1024), "boxes a frame", min(len(r) for r in rows) // 6, "to", max(len(r) for r in rows) // 6)
        left = max(int(np.max([np.where(inside(l.shape[:2], bs), 0, l.max(-1)).max() for l in ls])) for ls, bs in zip(frames, found))
        print("  the most that is left out:", left, "of 255")
        return rows, [wide, high]

    def inside(shape, bs):
        m = np.zeros(shape, bool)
        for b in bs:
            m[b[1]:b[3], b[0]:b[2]] = True
        return m

    rows, size = sheet([done[i] for i in range(n)], WIDE, "car-lampmap-%s.webp")
    wide = 4 + max(b[2] - b[0] for b in boxes(rest))
    rrows, rsize = sheet([rest], (max(wide, 256) + 3) // 4 * 4, "car-lampmap-rest-%s.webp")
    json.dump({"size": size, "rest": rsize, "restBoxes": rrows[0], "frames": rows}, open(os.path.join(car, "car-lampmap.json"), "w"), separators=(",", ":"))
