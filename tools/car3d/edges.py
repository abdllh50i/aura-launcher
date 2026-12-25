"""The turntable's frames with their real edges.

    python -I edges.py <folder of the renders, frame_000.png ... 2560 x 1440 with alpha> <assets/car> [<out>] [--only 60,108] [--rest]

Up to 2.0.0-beta.16 a frame was the car with its soft edge already laid over the floor of its theme, and one bit of alpha that said where the car ends; on the unit what lay outside became a key
colour and the shader cut the car out along it. A car at rest looked right. A turning one stood in a seam of light by day: between two frames, and between a frame's pixels, the key was mixed into the
edge, and ETC1 cannot hold a tyre and a light key in one block of 4 x 4.

This makes of each `frames-<theme>/frame_NNN.webp` the same car with
 * alpha: how much of each pixel the car covers, out of the large render (the same body and camera in both themes),
 * under it only the car's own colour: the floor is taken out of the edge again, and the colours go on past the edge for as far as a filter or a block may reach. What lies farther out is smooth, for
   the encoder's sake, and nobody sees it.
`--rest` does the same for rest-<theme>.webp only, the crisp picture of the showroom angle at the size it is drawn at (car-place.json).
The large renders are not in the repository (D:/k2501-work/car3d/final180 on the owner's PC); any render of the same body with the camera of car-stage.json will do, since only its alpha is read.
"""
import json
import os
import sys
from concurrent.futures import ProcessPoolExecutor

import cv2
import numpy as np
from PIL import Image
from scipy import ndimage


def areas(m, x0, y0, step, w, h):
    """The mean of [m] over each of w x h squares of [step] px, from (x0, y0): exact, also with a step that is no whole number."""
    def along(a, at, n):  # over the last axis
        c = np.concatenate([np.zeros(a.shape[:-1] + (1,)), np.cumsum(a, axis=-1)], axis=-1)
        t = np.clip(at + np.arange(n + 1) * step, 0, a.shape[-1])
        i = np.minimum(t.astype(int), a.shape[-1] - 1)
        v = c[..., i] + (c[..., i + 1] - c[..., i]) * (t - i)
        return np.diff(v, axis=-1) / step
    return along(along(m.astype(np.float64), x0, w).T, y0, h).T


def smooth_fill(rgb, known):
    """[rgb] where it is known, and from there on into the rest ever more smoothly (down a pyramid and up again)."""
    k = known.astype(np.float32)
    c = rgb * k[..., None]
    if min(k.shape) <= 2 or known.all():
        s = max(float(k.sum()), 1e-6)
        return np.where(known[..., None], rgb, c.sum((0, 1)) / s)
    h, w = k.shape
    size = ((w + 1) // 2, (h + 1) // 2)
    k2 = cv2.resize(k, size, interpolation=cv2.INTER_AREA)
    c2 = cv2.resize(c, size, interpolation=cv2.INTER_AREA) / np.maximum(k2, 1e-6)[..., None]
    up = cv2.resize(smooth_fill(c2.astype(np.float32), k2 > 1e-3), (w, h), interpolation=cv2.INTER_LINEAR)
    return np.where(known[..., None], rgb, up)


def clean(rgb, old, cover):
    """The car's own colour in every pixel. [rgb] is the car over the floor where [old] is set, and the floor alone elsewhere."""
    outside = ndimage.binary_erosion(~old, iterations=1)
    floor = smooth_fill(rgb.astype(np.float32), outside)
    inside = cover > .995
    # what the pixel had of the car, where it had most of it
    c = np.clip(cover, .05, 1)[..., None]
    own = np.clip((rgb - (1 - c) * floor) / c, 0, 1)
    most = (cover > .55) & old
    d, (iy, ix) = ndimage.distance_transform_edt(~inside, return_indices=True)
    near = rgb[iy, ix]
    k = np.clip((cover - .55) / .4, 0, 1)[..., None] * np.clip(d / 1.5, 0, 1)[..., None] + np.clip((d - 2.2) / 1.2, 0, 1)[..., None]
    k = np.clip(k, 0, 1) * most[..., None]  # (an aerial or a mirror's rim, where nothing is whole near by, keeps what it had)
    body = np.where(inside[..., None], rgb, own * k + near * (1 - k))
    # and on past the edge
    good = inside | most
    d, (iy, ix) = ndimage.distance_transform_edt(~good, return_indices=True)
    on = body[iy, ix]
    on = np.where(good[..., None], body, cv2.GaussianBlur(on.astype(np.float32), (3, 3), .8))
    far = smooth_fill(on.astype(np.float32), d <= 8)
    return np.where((d <= 8)[..., None], on, far)


def one(args):
    renders, car, out, i, stage, name = args
    j = stage
    s = j["scale"]
    x0, y0, x1, y1 = j["textureBox"]
    ox, oy = j["origin"]
    w, h = x1 - x0, y1 - y0
    a = np.asarray(Image.open(os.path.join(renders, "frame_%03d.png" % i)))[..., 3] / 255.0
    solid = np.clip((a - .92) / .08, 0, 1)  # (under .92 it is the soft shadow of the render)
    cover = np.clip(areas(solid, (x0 - ox) / s, (y0 - oy) / s, 1 / s, w, h), 0, 1)
    said = []
    for theme in ("day", "night"):
        p = os.path.join(car, name % (theme, i) if name.count("%") == 2 else name % theme)
        im = np.asarray(Image.open(p).convert("RGBA"))
        old = im[..., 3] > 127
        if len(np.unique(im[..., 3])) > 2:
            raise SystemExit("%s has its edges already" % p)
        rgb = clean(im[..., :3] / 255.0, old, cover)
        al = np.where(cover < 1 / 255.0, 0, cover)
        px = (np.dstack([np.clip(rgb, 0, 1), al]) * 255 + .5).astype(np.uint8)
        q = os.path.join(out, os.path.relpath(p, car))
        os.makedirs(os.path.dirname(q), exist_ok=True)
        if "frame" in name:
            Image.fromarray(px).save(q, "WEBP", quality=90, method=6, alpha_quality=100, exact=True)
        else:
            Image.fromarray(px).save(q, "WEBP", lossless=True, quality=100, method=6, exact=True)
        said.append((int((old != (cover > .5)).sum()), int((old & (cover <= 0)).sum()), int((~old & (cover > .5)).sum()), os.path.getsize(p), os.path.getsize(q)))
    return i, said


if __name__ == "__main__":
    a = [x for x in sys.argv[1:] if not x.startswith("--")]
    only = [int(x) for x in sys.argv[sys.argv.index("--only") + 1].split(",")] if "--only" in sys.argv else None
    if only is not None:
        a.remove(sys.argv[sys.argv.index("--only") + 1])
    renders, car, out = a[0], a[1], a[2] if len(a) > 2 else a[1]
    stage = json.load(open(os.path.join(car, "car-stage.json"), encoding="utf-8"))
    n = len(stage["frames"])
    if "--rest" in sys.argv:
        place = json.load(open(os.path.join(car, "car-place.json"), encoding="utf-8"))
        only = [stage["defaultFrame"]]
        jobs = [(renders, car, out, only[0], {"scale": place["scale"], "origin": place["origin"], "textureBox": place["restBox"]}, "rest-%s.webp")]
    else:
        jobs = [(renders, car, out, i, {k: stage[k] for k in ("scale", "origin", "textureBox")}, "frames-%s/frame_%03d.webp") for i in (only or range(n))]
    was = now = 0
    with ProcessPoolExecutor(max_workers=8) as ex:
        for i, said in ex.map(one, jobs):
            was += sum(s[3] for s in said)
            now += sum(s[4] for s in said)
            if only or i % 30 == 0:
                print(i, "px that changed sides, old ones with no car, car outside the old, bytes before and after:", said)
    print("%.2f MB, before %.2f MB" % (now / 1048576, was / 1048576))
