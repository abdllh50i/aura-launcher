"""python -I tools/icons/plates.py: the plate under what is chosen, in the list of Settings (nav_on_58) and in a row of choices (seg_on_52), as 9-patches into res/drawable-nodpi.

Not the accent: a piece of clearer glass, as the bottom row's lens is. By night a lighter pane with its light on the top edge; by day a white one with a hairline and a soft shade under it. The accent stays
for what can be pressed or moved: buttons, switches, sliders. One bitmap per height, they stretch sideways only (a gradient cannot stretch downwards without a kink).
"""
import os

import numpy as np
from PIL import Image

RES = os.path.join(os.path.dirname(os.path.abspath(__file__)), "../../app/src/main/res/drawable-nodpi")
N, K, SS = 3.0, 1.32, 6  # the corner of every surface: a superellipse that reads as its radius


def mask(w, h, x0, y0, x1, y1, r):
    e = r * K
    y, x = (np.mgrid[0:h * SS, 0:w * SS] + .5) / SS
    dx = np.maximum(np.maximum(x0 + e - x, x - (x1 - e)), 0)
    dy = np.maximum(np.maximum(y0 + e - y, y - (y1 - e)), 0)
    ok = ((dx / e) ** N + (dy / e) ** N <= 1) & (x >= x0) & (x <= x1) & (y >= y0) & (y <= y1)
    return ok.reshape(h, SS, w, SS).mean((1, 3))


def over(d, s, a):
    """[s] (three numbers) over the premultiplied picture [d] by [a]."""
    a = a[..., None]
    return d * (1 - a) + np.concatenate([np.broadcast_to(np.array(s, float), a.shape[:2] + (3,)) * a, a], -1)


def plate(name, h, r, night):
    s = int(np.ceil(r * K)) + 2
    w = s * 2 + 10
    t = (np.arange(h) + .5)[:, None] / h * np.ones((1, w))
    foot = 0 if night else 2  # (by day the shade has its room inside the same height)
    m = mask(w, h, 0, 0, w, h - foot, r)
    ring = np.clip(m - mask(w, h, 1, 1, w - 1, h - foot - 1, r - 1), 0, 1)
    d = np.zeros((h, w, 4))
    if night:
        d = over(d, (.88, .93, 1), m * (.215 - .075 * t))
        d = over(d, (1, 1, 1), ring * (.40 * (1 - t) ** 2.2 + .07 + .05 * t ** 3))
    else:
        d = over(d, (.10, .15, .26), np.clip(mask(w, h, 0, 1, w, h - 1, r) - m, 0, 1) * .16)
        d = over(d, (.10, .15, .26), np.clip(mask(w, h, 0, 2, w, h, r) - m, 0, 1) * .10)
        d = over(d, (1, 1, 1), m)
        d = over(d, (.12, .17, .28), ring * (.07 + .09 * t))
    rgb = d[..., :3] / np.maximum(d[..., 3:], 1e-6)
    px = (np.concatenate([np.clip(rgb, 0, 1), d[..., 3:]], -1) * 255 + .5).astype(np.uint8)
    big = np.zeros((h + 2, w + 2, 4), np.uint8)
    big[1:-1, 1:-1] = px
    black = (0, 0, 0, 255)
    big[0, 1 + s:1 + w - s] = black
    big[1 + h // 2 - 2:1 + h // 2 + 2, 0] = black
    big[h + 1, 1:1 + w] = black
    big[1:1 + h, w + 1] = black
    Image.fromarray(big).save(os.path.join(RES, "%s_%s.9.png" % (name, "night" if night else "day")), optimize=True)


for night in (True, False):
    plate("nav_on_58", 58, 18, night)
    plate("seg_on_52", 52, 14, night)
