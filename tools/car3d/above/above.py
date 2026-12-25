"""The car from above for the car card and the door banner (home/CarCard.kt, ui/CarAbove.kt): the shut car, and for each part that opens what to cut out of it and what to lay in, at the card's
size, one sheet a theme.

  1. CarBaker, both themes:  frames=1  yaw0=90  width=560  height=1120  ss=2  elevation=89.5  target=0.0  margin=0.92  fov=10  shadow=0.8  clearcoat=0.8  dirs=144  tile=680
                             night: exposure=0.86; day: exposure=0.66  lamps=0.6        (../light/night.glsl or day.glsl as its env.glsl, ../light/lamps.glsl)
  2. node above.mjs <dir of car-parts.bin> <raw>
  3. python above.py <raw> <night picture of 1> <day picture of 1> <assets/car>
All three once more for the car with its lamps off: lamps=0 in 1, "off" at the end of 2 and of 3 (car-above-<theme>-off.webp; where everything lies in the sheet is the same).
"""
import json, sys, numpy as np, cv2
from PIL import Image

raw, shut, out = sys.argv[1], {'night': sys.argv[2], 'day': sys.argv[3]}, sys.argv[4]
OFF = '-off' if sys.argv[5:] == ['off'] else ''
LONG = 304                 # the car on the card, px
S = LONG / 932.0           # (932 px long in the raw pictures)
CW, CH, CX, CY = 364, 372, 560, 1120
PARTS = ('fl', 'fr', 'bl', 'br', 'lid', 'bonnet')


def read(p):
    a = cv2.imdecode(np.fromfile(p, np.uint8), cv2.IMREAD_UNCHANGED).astype(np.float32) / 255.
    a[..., :3] *= a[..., 3:4]
    return a[..., [2, 1, 0, 3]]     # RGBA, premultiplied


def small(a, n=4):
    m = np.array([[1 / S / n, 0, CX - CW / 2 / S + .5 / S / n - .5], [0, 1 / S / n, CY - CH / 2 / S + .5 / S / n - .5]], np.float32)
    big = cv2.warpAffine(cv2.GaussianBlur(a, (0, 0), .45), m, (CW * n, CH * n), flags=cv2.INTER_LINEAR | cv2.WARP_INVERSE_MAP, borderMode=cv2.BORDER_CONSTANT)
    return cv2.resize(big, (CW, CH), interpolation=cv2.INTER_AREA)


pics = {}
for th, p in shut.items():
    base = read(p)
    a = base[..., 3]
    # the shade on the floor goes on under a mirror that has swung away
    free = cv2.erode(((a < .98) & (base[..., :3].max(2) < .02 + a * .02)).astype(np.uint8), np.ones((9, 9))) > 0
    floor = cv2.GaussianBlur(np.where(free, a, 0).astype(np.float32), (0, 0), 14) / np.maximum(cv2.GaussianBlur(free.astype(np.float32), (0, 0), 14), 1e-4)
    pics[th] = {'shut': small(base)}
    for k in PARTS:
        add, cut = read(f'{raw}/{th}-{k}.png'), read(f'{raw}/{th}-{k}-cut.png')[..., 3]
        add[..., 3] += cut * (1 - add[..., 3]) * np.clip(floor, 0, 1)
        pics[th][k] = (small(np.dstack([cut] * 4))[..., 3], small(add))

# where each stands: the same in both themes
box = {}
for k in PARTS:
    on = np.zeros((CH, CW), bool)
    for th in pics: on |= (pics[th][k][0] > .004) | (pics[th][k][1][..., 3] > .012)
    ys, xs = np.where(on)
    box[k] = (int(xs.min()), int(ys.min()), int(xs.max()) + 1, int(ys.max()) + 1)
tiles = [('shut', None, (0, 0, CW, CH))] + [(k, w, box[k]) for k in PARTS for w in ('cut', 'add')]
W, x, y, row, at = 2 * CW, 0, 0, 0, {}
for name, what, b in tiles:
    w, h = b[2] - b[0], b[3] - b[1]
    if x + w > W: x, y, row = 0, y + row + 1, 0
    at[name if what is None else f'{name}-{what}'] = [x, y, w, h, b[0], b[1]]
    x += w + 1; row = max(row, h)
H = y + row
for th in pics:
    sheet = np.zeros((H, W, 4), np.float32)
    for name, what, b in tiles:
        x, y, w, h, bx, by = at[name if what is None else f'{name}-{what}']
        if what == 'cut': sheet[y:y + h, x:x + w, 3] = pics[th][name][0][by:by + h, bx:bx + w]
        else: sheet[y:y + h, x:x + w] = (pics[th][name] if what is None else pics[th][name][1])[by:by + h, bx:bx + w]
    al = np.clip(sheet[..., 3:4], 0, 1)
    rgb = np.where(al > 0, np.clip(sheet[..., :3] / np.maximum(al, 1e-4), 0, 1), 0)
    Image.fromarray((np.dstack([rgb, al]) * 255 + .5).astype(np.uint8), 'RGBA').save(f'{out}/car-above-{th}{OFF}.webp', quality=93, alpha_quality=100, method=6)
where = {'width': CW, 'height': CH, 'at': at}
if OFF:
    if json.load(open(f'{out}/car-above.json')) != where: raise SystemExit('not where the lit ones are: make those first')
else: json.dump(where, open(f'{out}/car-above.json', 'w'), separators=(',', ':'))
print(W, H, box)
