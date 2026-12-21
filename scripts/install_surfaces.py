"""Puts the design's baked surfaces where the app reads them (SPEC.md section 4, "Where the files go").

    python -I scripts/install_surfaces.py <the design's folder, simple now>

What the design no longer has is not taken away here: delete it by hand (cap-chip-*, for one).

Glass (card, pill, overlay, the capsules and the widget's frame) is not the design's any more: tools/glass/glass.py makes it, and this leaves it alone.

Nothing is drawn here but apptile_white ([light_tile]): gen_surfaces.py (in the design folder) bakes them. res/drawable-nodpi: every 9-patch as generated, and the
small plain bitmaps with "-" as "_"; aapt2 keeps the guides. assets/surfaces: what a software Canvas reads (the wash's masks and
frames) and what must not go through aapt2's recompression (the room, the cover's shadow, the car's glow).
The finished samples (wash-widget-*, wash-mini-*) are for the mockups and never ship: Backdrop makes the real ones, per song.
The car's walls, frames and stage (assets/car of the design) belong to the car, section 10, and are not touched here.
"""
import fnmatch
import os
import shutil
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(HERE, "..", "app", "src", "main", "res", "drawable-nodpi")
ASSETS = os.path.join(HERE, "..", "app", "src", "main", "assets", "surfaces")

# plain bitmaps that go to res (those with a 9-patch come from drawable-nodpi, the same pixels with the guides)
TO_RES = ["knob-33", "thumb-32", "tile-home", "tile-music", "tile-phone", "tile-apps", "tile-settings", "tile-map", "apptile-*",
          "fade-overlay-*", "scrim-top-*", "turn-glow-*"]
TO_ASSETS = ["wash-mask-*", "room-*", "cover-shadow-*", "car-glow-*"]
GLASS = ["card_*", "pill_*", "overlay_*"]


def light_tile():
    """apptile_white, under another app's own icon by day: the dark tile's outline, the day card's white and its hair of an edge."""
    import numpy as np
    from PIL import Image
    from scipy.ndimage import distance_transform_edt
    alpha = np.asarray(Image.open(os.path.join(RES, "apptile_ink.png")).convert("RGBA"))[..., 3].astype(float) / 255
    h = alpha.shape[0]
    deep = distance_transform_edt(np.pad(alpha > .5, 2))[2:-2, 2:-2]
    k = ((np.arange(h) + .5) / h)[:, None, None]
    body = np.array([255, 255, 255.]) * (1 - k) + np.array([243, 245, 249.]) * k
    edge = (np.clip(1.9 - deep, 0, 1) * .85)[..., None]
    rgb = body * (1 - edge) + np.array([198, 205, 216.]) * edge
    Image.fromarray(np.dstack([rgb, alpha * 255]).round().astype("uint8")).save(os.path.join(RES, "apptile_white.png"), optimize=True)


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    root = sys.argv[1]
    surf = os.path.join(root, "assets", "surfaces")
    nine = os.path.join(root, "assets", "android", "drawable-nodpi")
    os.makedirs(RES, exist_ok=True)
    os.makedirs(ASSETS, exist_ok=True)
    count = [0, 0, 0]
    for n in sorted(os.listdir(nine)):
        if n.endswith(".9.png") and not any(fnmatch.fnmatch(n, p) for p in GLASS):
            shutil.copyfile(os.path.join(nine, n), os.path.join(RES, n))
            count[0] += 1
    for n in sorted(os.listdir(surf)):
        if not n.endswith(".png"):
            continue
        stem = n[:-4]
        if any(fnmatch.fnmatch(stem, p) for p in TO_RES):
            shutil.copyfile(os.path.join(surf, n), os.path.join(RES, stem.replace("-", "_") + ".png"))
            count[1] += 1
        elif any(fnmatch.fnmatch(stem, p) for p in TO_ASSETS):
            shutil.copyfile(os.path.join(surf, n), os.path.join(ASSETS, n))
            count[2] += 1
    light_tile()
    print("%d 9-patches and %d bitmaps in res/drawable-nodpi, %d in assets/surfaces" % tuple(count))


if __name__ == "__main__":
    main()
