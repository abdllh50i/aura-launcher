"""The glass: what every floating surface of 2.0 is made of, baked (docs/DEV.md, "Liquid glass").

    python -I tools/glass/glass.py [folder]      into the app's res and assets, or into another folder to look at

A surface is a body that lets what is under it through (thinner at the rim, as a lens is), a line of light round it that is bright where it faces the lamp at the top left and
again where it leaves at the bottom right, a soft light just inside, and a shadow that falls outside only: glass has none in it. Where the map is under one, nav/MapGlass.kt blurs and
bends the map there on the GPU; everywhere else the body alone is what shows. The files keep the names, sizes, slices and guides of the plates they took over from (gen_surfaces.py
of the design), so nothing is laid out anew: card, pill, overlay and frost as 9-patches, the row's two capsules and the music widget's frame as pictures of their own size.
"""
import os
import sys

import numpy as np
from PIL import Image
from scipy.ndimage import gaussian_filter

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "app", "src", "main")
N, K = 3, 1.32          # the corner: a superellipse, exponent and extent over the radius it reads as
SS = 4                  # samples a pixel, each way

# body: the colour from top to bottom. thin, thick: how much of it covers what is under, at the rim and from `ramp` px in. rim: the light's line (least, towards the lamp, away from it);
# glow: the light inside (strength, px deep); ring: a dark hair outside, for a light map; shade: the inside of the far edge; drop: the shadow (down, blur, strength)
LOOK = {
    "night": dict(body=((60, 68, 86), (28, 32, 42)), rim=(.07, .46, .20), glow=(.11, 7.), ring=((0, 0, 0), .30), shade=((0, 0, 0), .10), drop=(8, 24, (0, 0, 0), .40)),
    "day": dict(body=((255, 255, 255), (250, 252, 255)), rim=(.50, .50, .40), glow=(.30, 6.), ring=((34, 48, 74), .26), shade=((40, 58, 90), .07), drop=(6, 20, (24, 36, 60), .17)),
}
# (radius, room round it, thin, thick, ramp) by night and by day. Overlays lie over text: they let nothing through, or stand as "frost" on a blurred picture of it (ui/Frost.kt)
KIND = {
    "pill": (18, 16, dict(night=(.34, .56, 12), day=(.42, .66, 12))),
    "card": (26, 36, dict(night=(.40, .58, 16), day=(.50, .74, 16))),
    "cap": (26, 28, dict(night=(.32, .54, 16), day=(.40, .64, 16))),
    "overlay": (26, 44, dict(night=(1., 1., 16), day=(1., 1., 16))),
    "frost": (26, 44, dict(night=(.46, .68, 18), day=(.50, .74, 18))),
    "lens": (22, 10, dict(night=(.13, .20, 10), day=(.05, .085, 10))),
}
# the drop of clearer glass on the row's glass: light on the dark one, a shade on the white one
LENS = {
    "night": dict(LOOK["night"], body=((214, 226, 255), (170, 186, 224)), rim=(.10, .52, .26), ring=((0, 0, 0), .16), drop=(3, 9, (0, 0, 0), .26)),
    "day": dict(LOOK["day"], body=((40, 56, 88), (40, 56, 88)), rim=(.55, .45, .45), glow=(.35, 5.), ring=((34, 48, 74), .20), shade=((40, 58, 90), .05), drop=(2, 7, (24, 36, 60), .14)),
}


def depth(w, h, box, r):
    """Of each sample, how deep in the rect with continuous corners it is (px, negative outside). A formula, as the lens has it (nav/MapGlass.kt): counted in samples, the light on an edge had steps."""
    e = r * K
    ys, xs = np.mgrid[0:h * SS, 0:w * SS].astype(np.float32)
    qx = np.abs((xs + .5) / SS - (box[0] + box[2]) / 2) - (box[2] - box[0]) / 2 + e
    qy = np.abs((ys + .5) / SS - (box[1] + box[3]) / 2) - (box[3] - box[1]) / 2 + e
    ax, ay = np.maximum(qx, 0) / e, np.maximum(qy, 0) / e
    l = (ax ** N + ay ** N) ** (1 / N)
    steep = np.where((ax > 0) & (ay > 0), np.sqrt(ax ** 4 + ay ** 4) / np.maximum(l, 1e-4) ** 2, 1)
    return -(np.minimum(np.maximum(qx, qy), 0) + (l - 1) * e / np.maximum(steep, .5))


def small(a):
    h, w = a.shape[0] // SS, a.shape[1] // SS
    return a.reshape(h, SS, w, SS).mean(axis=(1, 3))


def over(c, a, src, sa):
    """`src` (one colour or a picture) at `sa` over (c, a)."""
    out = sa + a * (1 - sa)
    src = np.broadcast_to(np.asarray(src, np.float32), c.shape)
    k = np.maximum(out, 1e-5)[..., None]
    return np.where(out[..., None] > 1e-5, (src * sa[..., None] + c * (a * (1 - sa))[..., None]) / k, src), out


def glass(kind, theme, w, h, look=None, mid=0):
    """One surface whose visible part is w x h, with its room round it. `mid`: the px in its middle that a 9-patch stretches, or squeezes to nothing: one colour, or a small surface has a step there."""
    r, m, by = KIND[kind]
    thin, thick, ramp = by[theme]
    L = look or LOOK[theme]
    W, H = w + 2 * m, h + 2 * m
    box = (m, m, m + w, m + h)
    deep = depth(W, H, box, r)
    ins = np.clip(deep * SS + .5, 0, 1)
    soft = gaussian_filter(deep, 1.5 * SS)
    gy, gx = np.gradient(soft)
    g = np.maximum(np.hypot(gx, gy), 1e-6)
    nx, ny = -gx / g, -gy / g                             # out of the glass
    lamp = np.clip(-(nx * .45 + ny * .893), 0, 1) ** 2    # how much the edge faces the lamp, and the far side
    away = np.clip(nx * .45 + ny * .893, 0, 1) ** 2
    mask = small(ins)
    y = np.arange(H, dtype=np.float32) + .5 - m
    y = np.minimum(y, (h - mid) / 2) + np.maximum(y - (h + mid) / 2, 0)
    y = np.clip(y / (h - mid), 0, 1)[:, None, None]
    top, low = (np.asarray(c, np.float32) for c in L["body"])
    c = np.broadcast_to(top * (1 - y) + low * y, (H, W, 3)).copy()

    drop, blur, dc, ds = L["drop"]
    outside = 1 - mask
    sh = np.zeros((H, W), np.float32)
    sh[drop:] = mask[:H - drop]
    sh = gaussian_filter(sh, blur / 2.) * ds
    edge = np.minimum.reduce([np.broadcast_to(np.minimum(np.arange(W), np.arange(W)[::-1])[None, :], (H, W)), np.broadcast_to(np.minimum(np.arange(H), np.arange(H)[::-1])[:, None], (H, W))])
    sh = sh * np.clip(edge / 6., 0, 1)                    # (gone before the picture ends)
    out_c, out_a = np.broadcast_to(np.asarray(dc, np.float32), (H, W, 3)).copy(), sh * outside
    rc, rs = L["ring"]
    ring = small((1 - ins) * np.exp(-((-deep - .35) / .75) ** 2)) * rs
    out_c, out_a = over(out_c, out_a, rc, ring)

    t = np.clip(deep / ramp, 0, 1)
    t = t * t * (3 - 2 * t)
    a = small((thin + (thick - thin) * t) * ins)
    a = np.where(mask > 0, a / np.maximum(mask, 1e-5), 0)
    sc, ss = L["shade"]
    c, a = over(c, a, sc, small(np.exp(-np.maximum(deep, 0) / 9.) * away) * ss)
    gs, gd = L["glow"]
    c, a = over(c, a, (255, 255, 255), small(np.exp(-np.maximum(deep, 0) / gd) * (.35 + .65 * lamp)) * gs)
    lo, to, fro = L["rim"]
    line = np.exp(-((deep - .75) / .62) ** 2) * ins
    c, a = over(c, a, (255, 255, 255), np.clip(small(line * (lo + to * lamp + fro * away)), 0, 1))

    # the body in its coverage, over what falls outside it
    al = a * mask + out_a * (1 - a * mask) * np.where(mask >= 1, 0, 1)
    k = np.maximum(al, 1e-5)[..., None]
    rgb = (c * (a * mask)[..., None] + out_c * (out_a * (1 - a * mask) * np.where(mask >= 1, 0, 1))[..., None]) / k
    return np.dstack([np.clip(rgb, 0, 255), np.clip(al, 0, 1) * 255]).round().astype(np.uint8)


def nine(kind, theme):
    """The 9-patch: corners, 10 px between them that stretch, and the guides: what stretches, and the visible part as the padding."""
    r, m, _ = KIND[kind]
    s = m + int(np.ceil(r * K)) + 2
    v = 2 * (s - m) + 10
    p = glass(kind, theme, v, v, mid=10)
    n = p.shape[0]
    big = np.zeros((n + 2, n + 2, 4), np.uint8)
    big[1:-1, 1:-1] = p
    big[0, 1 + s:1 + n - s] = big[1 + s:1 + n - s, 0] = (0, 0, 0, 255)
    big[n + 1, 1 + m:1 + n - m] = big[1 + m:1 + n - m, n + 1] = (0, 0, 0, 255)
    return big


def light(theme, r):
    """The light on the edge of a small plate (a button on glass), as a 9-patch with nothing in it."""
    KIND["light"] = (r, 0, {theme: (0., 0., 1)})
    L = dict(LOOK[theme], ring=((0, 0, 0), 0.), drop=(1, 2, (0, 0, 0), 0.), shade=((0, 0, 0), 0.))
    L.update(dict(rim=(.03, .27, .11), glow=(.05, 5.)) if theme == "night" else dict(rim=(.30, .55, .25), glow=(.22, 5.)))
    s = int(np.ceil(r * K)) + 2
    p = glass("light", theme, 2 * s + 10, 2 * s + 10, L)
    del KIND["light"]
    n = p.shape[0]
    big = np.zeros((n + 2, n + 2, 4), np.uint8)
    big[1:-1, 1:-1] = p
    big[0, 1 + s:1 + n - s] = big[1 + s:1 + n - s, 0] = (0, 0, 0, 255)
    big[n + 1, 1:1 + n] = big[1:1 + n, n + 1] = (0, 0, 0, 255)
    return big


def frame(theme, w=364, h=184, m=30):
    """The music widget's: the light on its edge and its shadow, laid over a picture that fills it (music/Backdrop.kt)."""
    keep = KIND["card"]
    KIND["frame"] = (keep[0], m, {theme: (0., 0., 1)})
    p = glass("frame", theme, w, h)
    del KIND["frame"]
    return p


def main():
    to = sys.argv[1] if len(sys.argv) > 1 else None
    res = to or os.path.join(ROOT, "res", "drawable-nodpi")
    ass = to or os.path.join(ROOT, "assets", "surfaces")
    for d in (res, ass):
        os.makedirs(d, exist_ok=True)
    put = lambda d, n, p: Image.fromarray(p).save(os.path.join(d, n + ".png"), optimize=True)
    for theme in LOOK:
        for kind in ("card", "pill", "overlay", "frost"):
            put(res, "%s_%s.9" % (kind, theme), nine(kind, theme))
        put(ass, "cap-left-" + theme, glass("cap", theme, 264, 72))
        put(ass, "cap-dock-" + theme, glass("cap", theme, 716, 72))
        put(ass, "wash-frame-widget-" + theme, frame(theme))
        put(ass, "lens-" + theme, glass("lens", theme, 104, 64, LENS[theme]))
        put(ass, "lens7-" + theme, glass("lens", theme, 88, 64, LENS[theme]))     # (a row of seven tiles)
        for r in (16, 18, 20):
            put(res, "light_%d_%s.9" % (r, theme), light(theme, r))


if __name__ == "__main__":
    main()
