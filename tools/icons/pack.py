"""python -I tools/icons/pack.py <the folder tiles.mjs wrote>: the icons at the size they are drawn at, into res/drawable-nodpi. The mean of 8 x 8, premultiplied: straight on the pixel grid, no ringing."""
import glob
import os
import sys

import numpy as np
from PIL import Image

RES = os.path.join(os.path.dirname(os.path.abspath(__file__)), "../../app/src/main/res/drawable-nodpi")
total = 0
for p in sorted(glob.glob(os.path.join(sys.argv[1], "*@8.png"))):
    a = np.asarray(Image.open(p).convert("RGBA")).astype(np.float64) / 255
    h, w = a.shape[0] // 8, a.shape[1] // 8
    al = a[..., 3:]
    m = np.concatenate([a[..., :3] * al, al], axis=-1).reshape(h, 8, w, 8, 4).mean((1, 3))
    rgb = m[..., :3] / np.maximum(m[..., 3:], 1e-6)
    out = (np.concatenate([np.clip(rgb, 0, 1), m[..., 3:]], axis=-1) * 255 + .5).astype(np.uint8)
    q = os.path.join(RES, os.path.basename(p).replace("@8", ""))
    Image.fromarray(out).save(q, optimize=True)
    total += os.path.getsize(q)
print("%d KB" % (total // 1024))
