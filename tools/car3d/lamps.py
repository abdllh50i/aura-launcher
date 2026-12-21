# Where each lamp and each tyre of the car is on the stage, and how much of it the camera sees, for all 180 frames: assets/car/car-lamps.json,
# for the soft light round a lit lamp and the dark spot under a tyre, which the shader adds (ui/CarGl.kt). The picture of the lamps themselves
# is in the frames (light/lamps.glsl).
#   python lamps.py <mesh.bin> <car-stage.json> <car-lamps.json>
# Per frame 24 numbers: four lamps, the front pair and the rear pair, then the four tyres where they touch the floor, each x, y (the frame's
# stage px, as the hull) and strength 0..1. (Until 2.0.0-beta.14 the spots stood at the outline's two lowest points, which from half of the
# angles is a corner of the bumper: a dark line in the air beside the nose.)
import json, struct, sys
import numpy as np

def load(p):
    b = open(p, 'rb').read(); nv, ni = struct.unpack('<ii', b[8:16]); o = 16
    return np.frombuffer(b, np.float32, nv * 3, o).reshape(-1, 3)

def camera(P, W=2560, H=1440, fov=24., elev=14., target=.42, margin=.86):
    """CarBaker's own framing: the whole car at every angle."""
    mn, mx = P.min(0), P.max(0); rad = .5 * np.sqrt(((mx - mn) ** 2).sum()) * 1.02; ty = mn[1] + (mx[1] - mn[1]) * target; e = np.radians(elev); d = rad * 3
    f = 1 / np.tan(np.radians(fov) / 2); asp = W / H
    cor = np.array([[mn[0] if c & 1 == 0 else mx[0], mn[1] if c & 2 == 0 else mx[1], mn[2] if c & 4 == 0 else mx[2]] for c in range(8)])
    def view(X, yaw, d):
        y = np.radians(yaw); R = np.array([[np.cos(y), 0, np.sin(y)], [0, 1, 0], [-np.sin(y), 0, np.cos(y)]]); w = X @ R.T
        c = np.array([0, ty + d * np.sin(e), d * np.cos(e)]); z = c - np.array([0, ty, 0]); z = z / np.linalg.norm(z)
        x = np.cross([0, 1, 0], z); x /= np.linalg.norm(x); u = np.cross(z, x); q = w - c
        return np.stack([f / asp * (q @ x) / -(q @ z), f * (q @ u) / -(q @ z), -(q @ z)], -1)
    for _ in range(8):
        d *= max(np.abs(view(cor, a, d)[:, :2]).max() for a in range(0, 360, 5)) / margin
    def px(X, yaw):
        q = view(X, yaw, d); return np.stack([(q[:, 0] * .5 + .5) * W, (.5 - q[:, 1] * .5) * H, q[:, 2]], -1)
    return px

# the lens of a front lamp and the red of a rear one, on the side of -z (the other by mirroring); its middle is where the light sits
FRONT = np.array([(86.3, 26.75, -21.4), (83.8, 26.75, -24.4), (80.65, 27.2, -27.8), (77.3, 27.45, -31.4), (75.7, 27.9, -32.75), (72.3, 29.9, -33.6), (78.4, 29.5, -28.6), (81.3, 28.9, -25.7)])
REAR = np.array([(-85.86, 33.9, -28.3), (-88.15, 33.6, -24.75), (-89.99, 33.8, -20.1), (-90.9, 34.9, -14.8), (-85.15, 38.8, -25.7), (-88.5, 37.8, -23.25)])
MIRROR = np.array([1, 1, -1])
FACES = [np.array(v) / np.linalg.norm(v) for v in ((.75, .10, -.65), (.75, .10, .65), (-.80, .15, -.58), (-.80, .15, .58))]
CELL = 6                       # master px: the depth picture's grid

def tyres(P):
    """The four places where the car stands: the middle of what is within a finger's breadth of the floor, on each side of each end."""
    low = P[P[:, 1] < P[:, 1].min() + 2.5]; mid = .5 * (P.min(0) + P.max(0)); out = []
    for ex in (1, -1):
        for ez in (-1, 1):
            q = low[(np.sign(low[:, 0] - mid[0]) == ex) & (np.sign(low[:, 2] - mid[2]) == ez)]; out.append((q[:, 0].mean(), P[:, 1].min(), q[:, 2].mean(), ex, ez))
    return np.array(out)

if __name__ == '__main__':
    P = load(sys.argv[1]); stage = json.load(open(sys.argv[2])); px = camera(P)
    k, (ox, oy) = stage['scale'], stage['origin']
    lamps = [FRONT, FRONT * MIRROR, REAR, REAR * MIRROR]; T = tyres(P); print('tyres', T.round(1).tolist())
    step = lambda a, b, v: (lambda t: t * t * (3 - 2 * t))(np.clip((v - a) / (b - a), 0, 1))
    out = []
    for f in range(len(stage['frames'])):
        q = px(P, f * 2.)
        gx = (q[:, 0] / CELL).astype(int); gy = (q[:, 1] / CELL).astype(int); w = 2560 // CELL + 2
        depth = np.full(w * (1440 // CELL + 2), 1e9); np.minimum.at(depth, gy * w + gx, q[:, 2])
        depth = depth.reshape(-1, w)                                     # the nearest of a cell and those round it: the mesh is thin on flat parts
        depth = np.min([np.roll(np.roll(depth, i, 0), j, 1) for i in range(-2, 3) for j in range(-2, 3)], axis=0).reshape(-1)
        y = np.radians(f * 2.); eye = np.array([-np.sin(y) * np.cos(np.radians(14.)), np.sin(np.radians(14.)), np.cos(y) * np.cos(np.radians(14.))])   # to the camera, in the car's space
        row = []
        for L, face in zip(lamps, FACES):
            p = px(L.astype(np.float64), f * 2.)
            near = depth[(p[:, 1] / CELL).astype(int) * w + (p[:, 0] / CELL).astype(int)]
            seen = np.clip(1 - (p[:, 2] - near - 5.) / 4., 0, 1)        # units of the model: nothing in front of it
            t = np.clip((face @ eye + .05) / .5, 0, 1)                  # and it looks this way
            s = seen.mean() * t * t * (3 - 2 * t)
            at = (p[:, :2] * np.maximum(seen, 1e-3)[:, None]).sum(0) / np.maximum(seen, 1e-3).sum()
            row.append((at[0] * k + ox, at[1] * k + oy, s))
        flat = eye[[0, 2]] / np.hypot(eye[0], eye[2]); t = px(T[:, :3].astype(np.float64), f * 2.)
        for (x, yy, _), ex, ez in zip(t, T[:, 3], T[:, 4]):               # seen from its own side, or between the others from its own end
            row.append((x * k + ox, yy * k + oy, max(step(-.05, .25, ez * flat[1]), .7 * step(0, .5, ex * flat[0]))))
        out.append(row)
    a = np.array(out)                                                    # frame, lamp or tyre, (x, y, strength)
    s = a[..., 2]; a[..., 2] = sum(np.roll(s, j, 0) for j in (-2, -1, 0, 1, 2)) / 5    # no lamp comes on in one step
    json.dump([[round(float(v), 1 if i % 3 < 2 else 2) for i, v in enumerate(r.reshape(-1))] for r in a], open(sys.argv[3], 'w'), separators=(',', ':'))
    for f in (108, 60, 90, 135, 0, 150): print(f, a[f].round(2).tolist())
