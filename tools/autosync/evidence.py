"""beta 15's evidence, chance and choice in numpy: the twin of music/AutoSyncEvidence.kt (AutoSyncParityTest checks one
against the other through the fixtures this writes). Here for trying a channel, a weight or a term before the Kotlin.

    ears(pcm)            the four numbers of each frame: voice, its rise, onsets, hiss
    Evidence(lines)      add(block, song_ms, near) / score(): what was heard says for each lag, in nats
    prior(...)           what was likely before: the delay's error (ms, weight, sd) and the lyrics' own
    posterior(s, lp, w)  the chance of every offset
    Chooser(...)         what is shown for now, and what is kept

    python evidence.py --worlds D:\\...\\worlds_h.json --songs case_001:words,case_001:lines --out app/src/test/resources/autosync

The fixtures hold numbers and masked words only ("s" where a letter hisses, "a" elsewhere): no sound, no lyrics.
"""
import argparse
import json
import math
import os
import sys

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import algo_new  # noqa: E402

SR, FRAME, HOP, STEP_MS = algo_new.SR, algo_new.FRAME, algo_new.HOP, algo_new.STEP_MS
VOX, RISE, ONSET, HISS = range(4)
LAG_STEP, LAG_MS, ACF_K = 2, 2 * STEP_MS, 100
EDGES = [100, 300, 450, 700, 1100, 1700, 2500, 3400, 4100, 4800, 5500, 6200, 6900, 7500]
WORDS = dict(lin=(.276, 0, .098, .141), quad=(.275, 0, .442, .249), trust=.85, late=20.0)
LINES = dict(lin=(.221, .277, .524, 0), quad=(.052, 0, 0, 0), trust=.8, late=135.0)
OWN_WORDS, OWN_LINES = (.78, 70.0, .17, 1000.0), (.55, 160.0, .37, 1000.0)
TERMS_WORDS = dict(window=5, move=250.0, show=.65, gain=.35, steps=3, leave_show=.75, leave_gain=.5, leave_steps=4, moves=4,
                   show_after=10.0, keep=.985, keep_after=15.0, keep_steps=3, keep_ms=200.0, again=.5, keep_lines=0)
TERMS_LINES = dict(window=7, move=300.0, show=.75, gain=.65, steps=6, leave_show=.85, leave_gain=.65, leave_steps=7, moves=4,
                   show_after=6.0, keep=.99, keep_after=20.0, keep_steps=5, keep_ms=200.0, again=.5, keep_lines=4)
AROUND_STEP = 100  # (frames: how alike the lyrics are from one moment to the next is taken every 2 s of the places a song may be found at, beta 16)


# ---------------------------------------------------------------------------------------------- the front end
def _series(v, w, k):
    out = np.array(v, float)
    if w:
        out = np.array([math.log1p(v[i] / max(1.0, float(np.median(v[max(0, i - w + 1):i + 1])))) for i in range(len(v))])
    h = k // 2
    return np.array([out[max(0, t - h):t + h + 1].sum() / k for t in range(len(out) - h)])


def ears(pcm, p=algo_new.DEFAULT):
    """int16 samples of one stretch -> (frames, 4), as far as they are final (ht + 2 frames before the end)."""
    x = np.asarray(pcm, float) / 32768.0
    n = (len(x) - FRAME) // HOP + 1
    win = 0.5 - 0.5 * np.cos(2 * np.pi * np.arange(FRAME) / FRAME)
    P = np.abs(np.fft.rfft(x[np.arange(FRAME)[None, :] + HOP * np.arange(n)[:, None]] * win, axis=1)) ** 2
    lo, hi = int(round(p["lo_hz"] / (SR / FRAME))), int(round(p["hi_hz"] / (SR / FRAME)))
    M = 10 * np.log10(P[:, lo:hi + 1] + 1e-10)
    f = np.arange(FRAME // 2 + 1) * SR / FRAME
    B = np.stack([10 * np.log10(P[:, (f >= a) & (f < b)].mean(1) + 1e-10) for a, b in zip(EDGES[:-1], EDGES[1:])], 1)
    ht, hf, nb = p["ht"], p["hf"], M.shape[1]
    T = n - ht
    at = lambda A, t: np.median(A[np.clip(np.arange(t - ht, t + ht + 1), 0, n - 1)], axis=0)  # noqa: E731
    fi = np.clip(np.arange(nb)[:, None] + np.arange(-hf, hf + 1)[None, :], 0, nb - 1)
    E, hiss = np.zeros((T, nb)), np.zeros(T)
    for t in range(T):
        E[t] = np.maximum(0.0, M[t] - np.maximum(at(M, t), np.median(M[t][fi], axis=1)) - p["thr_db"])
        d = B[t] - at(B, t)
        hiss[t] = math.log1p(max(0.0, max(0.0, d[8:13].sum() / 5.0) - max(0.0, d[1:7].sum() / 6.0)))
    A = np.array([E[0]] + [(E[s - 1] + E[s] + E[s + 1]) / 3.0 for s in range(1, T - 1)])
    up = np.zeros(len(A))
    for s in range(2, len(A)):
        w = A[s - 2]
        m = np.maximum(w, np.maximum(np.concatenate([[0.0], w[:-1]]), np.concatenate([w[1:], [0.0]])))
        up[s] = np.maximum(0.0, A[s] - m).sum()
    v, o, h = _series(E.sum(1), p["norm_frames"], p["smooth"]), _series(up, p["norm_frames"], 3), _series(hiss, 0, 5)
    k = min(len(v), len(o), len(h))
    r = np.array([max(0.0, v[t] - v[t - 3]) if t >= 3 else 0.0 for t in range(k)])
    return np.stack([v[:k], r, o[:k], h[:k]], 1)


# ---------------------------------------------------------------------------------------------- what the text says
def words_of(l):
    """How many of the line's word times are words: the one after the last is where that one ends."""
    w = l.get("words")
    return 0 if not w else len(w) - 1 if len(w) == len(l["text"].split()) + 1 else len(w)


def _ends(l):
    w, e = l["words"], l.get("ends")
    k = words_of(l)
    return [e[j] if e and j < len(e) and e[j] > w[j] else w[j + 1] if j + 1 < len(w) and w[j + 1] > w[j] else w[j] + 400 for j in range(k)]


def hiss_at(word):
    ls = [c.lower() for c in word if c.isalpha() and c != "ـ"]
    return [(i + .5) / len(ls) for i, c in enumerate(ls) if c in "سصشزثجszxj" or (c == "c" and i + 1 < len(ls) and ls[i + 1] in "ehiy")]


def hiss_template(lines, t0, n):
    out, g = np.zeros(n), t0 + np.arange(n) * STEP_MS
    for l in lines:
        k = words_of(l)
        if not k or len(l["text"].split()) != k:
            continue
        for word, a, b in zip(l["text"].split(), l["words"], _ends(l)):
            d = max(80.0, b - a)
            for x in hiss_at(word):
                c, s = a + x * d - 50.0, 45.0 + .10 * d
                i0, i1 = max(int(math.floor((c - 3 * s - t0) / STEP_MS)), 0), min(int(math.ceil((c + 3 * s - t0) / STEP_MS)), n - 1)
                out[i0:i1 + 1] += np.exp(-.5 * ((g[i0:i1 + 1] - c) / s) ** 2)
    return out


class Evidence:
    def __init__(self, lines, p=algo_new.DEFAULT):
        self.p, self.lines = p, lines
        sung = [l for l in lines if algo_new.sung(l)]
        self.word_timed = bool(sung) and sum(1 for l in sung if l.get("words")) >= .9 * len(sung)
        self.w = WORDS if self.word_timed else LINES
        self.half = int(round(p["max_lag_ms"] / STEP_MS)) // LAG_STEP
        self.lags = 2 * self.half + 1
        self.t0, self.closed = None, None
        self.starts, self.stretches = np.array([l["ms"] for l in sung], float), []

    def lines_heard(self, ms):
        """How many lines began in what was heard, had the song the offset [ms]."""
        at = self.starts - ms
        return int(np.any([(at >= a) & (at < b) for a, b in self.stretches], axis=0).sum()) if self.stretches else 0

    def _templates(self, song):
        if self.t0 is not None:
            return
        ml = self.p["max_lag_ms"]
        last = max(max(l["ms"] for l in self.lines), song) + 30_000.0
        self.t0 = math.floor((song - ml - 10_000.0) / STEP_MS) * STEP_MS
        n = int(math.ceil((last + ml - self.t0) / STEP_MS)) + 1
        ls = [dict(l, words=l["words"][:words_of(l)], ends=_ends(l)) if l.get("words") else l for l in self.lines]
        self.mask, self.known, self.ons = algo_new.templates(ls, self.t0, n, self.p)
        self.hiss = hiss_template(self.lines, self.t0, n) if self.word_timed else np.zeros(n)

    def sums(self, F, song):
        """The sums of the block's frames F (n, 4), the first heard at song time [song] ms, for every lag."""
        self._templates(song)
        n, ng = len(F), len(self.mask)
        g0, far = int(np.rint((song - self.w["late"] - self.t0) / STEP_MS)), int(round(self.p["max_lag_ms"] / STEP_MS))
        S, af, ag = np.zeros((4, 6, self.lags)), np.zeros((4, ACF_K + 1)), np.zeros((4, ACF_K + 1))
        for c in range(4):
            if not (self.w["lin"][c] or self.w["quad"][c]):
                continue
            g = self.mask if c == VOX else self.hiss if c == HISS else self.ons
            x = F[:, c]
            for k in range(self.lags):
                i = np.arange(n) + g0 + (k - self.half) * LAG_STEP
                ok = (i >= 0) & (i < ng)
                if c == VOX:
                    ok &= self.known[np.clip(i, 0, ng - 1)] != 0
                fv, gv = x[ok], g[i[ok]]
                S[c, :, k] = len(fv), fv.sum(), (fv * fv).sum(), gv.sum(), (gv * gv).sum(), (fv * gv).sum()
            a = x - x.mean()
            for k in range(min(ACF_K, n - 1) + 1):
                af[c, k] = (a[:n - k] * a[k:]).sum()
            for shift in range(-far, far + 1, AROUND_STEP):
                b = g[np.clip(g0 + shift + np.arange(n), 0, ng - 1)]
                b = b - b.mean()
                for k in range(min(ACF_K, n - 1) + 1):
                    ag[c, k] += (b[:n - k] * b[k:]).sum()
        return n, S, af, ag

    def add(self, F, song):
        b = self.sums(F, song)
        self.stretches.append((song, song + len(F) * STEP_MS))
        self.closed = b if self.closed is None else tuple(x + y for x, y in zip(self.closed, b))

    def score(self):
        n, S, af, ag = self.closed
        if n < 100:
            return None
        out = np.zeros(self.lags)
        for c in range(4):
            lin, quad = self.w["lin"][c], self.w["quad"][c]
            if not (lin or quad):
                continue
            q = 1.0
            if af[c, 0] > 1e-12 and ag[c, 0] > 1e-12:
                q = max(1.0, 1.0 + 2.0 * ((af[c, 1:] / af[c, 0]) * (ag[c, 1:] / ag[c, 0])).sum())
            sw, swf, swff, swg, swgg, swfg = S[c]
            with np.errstate(divide="ignore", invalid="ignore"):
                vf, vg = swff - swf * swf / sw, swgg - swg * swg / sw
                r = np.where((sw > 50) & (vf > 1e-9) & (vg > 1e-9), (swfg - swf * swg / sw) / np.sqrt(vf * vg), 0.0)
            out += self.w["trust"] * n / q * (lin * r / 10.0 + quad * np.maximum(r, 0.0) ** 2 / 2.0)
        return out


# ---------------------------------------------------------------------------------------------- the chance and the choice
def own_at(x, sd, own):
    near, near_ms, off, off_ms = own
    s, b = np.hypot(near_ms, sd), np.hypot(off_ms, sd)
    return near * np.exp(-.5 * (x / s) ** 2) / (s * math.sqrt(2 * math.pi)) + off * np.exp(-np.abs(x) / b) / (2 * b) + (1 - near - off) / 16000


def prior(half, own, delay=((0.0, 1.0, 60.0),), cur=0.0, kept=0.0):
    o = (np.arange(2 * half + 1) - half) * LAG_MS
    v = sum(w * own_at(o - ms, sd, own) for ms, w, sd in delay) / sum(w for _, w, _ in delay)
    if kept:
        v = (1 - kept) * v + kept * np.exp(-.5 * ((o - cur) / 110.0) ** 2) / (110.0 * math.sqrt(2 * math.pi))
    return np.log(v)


def posterior(score, lp, window):
    """(best ms, its chance, the chance about each lag)"""
    a = score + lp
    p = np.exp(a - a.max())
    p /= p.sum()
    c = np.concatenate([[0.0], np.cumsum(p)])
    n, half = len(p), len(p) // 2
    k = np.arange(n)
    ch = c[np.minimum(n, k + window + 1)] - c[np.maximum(0, k - window)]
    b = int(np.argmax(ch))
    r = np.arange(max(0, b - window), min(n - 1, b + window) + 1)
    return float((p[r] * (r - half) * LAG_MS).sum() / ch[b]), float(ch[b]), ch


class Chooser:
    def __init__(self, cur, t, lp, shown=None):
        self.cur, self.t, self.shown = cur, t, cur if shown is None else shown
        self.home, self.half, self.moves = posterior(np.zeros(len(lp)), lp, t["window"])[2], len(lp) // 2, 0
        self.better = self.sure = 0
        self.better_ms = self.sure_ms = 0.0

    def _i(self, ms):
        return min(max(int(np.rint(ms / LAG_MS)) + self.half, 0), len(self.home) - 1)

    def step(self, post, heard_s, lines=1 << 30):
        best, p, ch = post
        t = self.t
        if heard_s >= t["keep_after"] and lines >= t["keep_lines"] and p >= t["keep"]:
            if self.sure and abs(best - self.sure_ms) > 200:
                self.sure = 0
            self.sure += 1
            self.sure_ms = best
            if self.sure >= t["keep_steps"]:
                right = abs(best - self.cur) < t["keep_ms"]
                to = self.cur if right else best
                self.moves += to != self.shown
                self.shown = to
                return "right" if right else "lock"
        else:
            self.sure = 0
        if heard_s < t["show_after"]:
            return "none"
        here = self.home[self._i(self.shown)]
        h = min(1.0, here / .5) if here > self.home[self._i(best)] else 0.0
        a = (1 - (t["show"] + (t["leave_show"] - t["show"]) * h)) * t["again"] ** self.moves
        need = int(np.rint(t["steps"] + (t["leave_steps"] - t["steps"]) * h))
        gain = t["gain"] + (t["leave_gain"] - t["gain"]) * h
        if not (p >= 1 - a and p - ch[self._i(self.shown)] >= gain and abs(best - self.shown) >= t["move"]):
            self.better = 0
            return "none"
        if self.moves >= t["moves"]:
            return "none"
        if self.better and abs(best - self.better_ms) > 200:
            self.better = 0
        self.better += 1
        self.better_ms = best
        if self.better < need:
            return "none"
        self.better = 0
        self.shown = best
        self.moves += 1
        return "show"


# ---------------------------------------------------------------------------------------------- the fixtures
def ears_fixture():
    import fixtures
    return {"signal": "synth-v1", "rows": [[round(float(v), 7) for v in r] for r in ears(fixtures.synth())]}


def song_fixture(world, sid, off, delay, blocks):
    """A song of worlds.py with its lyrics off by [off] ms, a decision after each 5 s block (as if each were a step)."""
    import wave
    s = next(x for x in world["songs"] if "%s:%s" % (x["id"], x["kind"]) == sid)
    with wave.open(s["wav"]) as w:
        pcm = np.frombuffer(w.readframes(w.getnframes()), dtype="<i2")
    s0 = s["polls"][0][0]
    F = ears(pcm[s0:s0 + (blocks * algo_new.BLOCK + 40) * HOP + FRAME])
    clk = float(np.median([h - a * 1000.0 / SR for a, h in s["polls"]]))
    lines = [dict(l, ms=l["ms"] + off, endMs=l["endMs"] + off if (l.get("endMs") or -1) >= 0 else -1,
                  words=[w + off for w in l["words"]] if l.get("words") else None,
                  ends=[e + off if e >= 0 else -1 for e in l["ends"]] if l.get("ends") else None) for l in s["lines"]]
    ev = Evidence(lines)
    terms = TERMS_WORDS if ev.word_timed else TERMS_LINES
    lp = prior(ev.half, OWN_WORDS if ev.word_timed else OWN_LINES, delay)
    ch = Chooser(0.0, terms, lp)
    out, expect = [], []
    for k in range(blocks):
        f = np.array([[float("%.7g" % v) for v in r] for r in F[k * algo_new.BLOCK:(k + 1) * algo_new.BLOCK]])
        song = clk + (s0 + k * algo_new.BLOCK * HOP + FRAME / 2) * 1000.0 / SR
        ev.add(f, song)
        sc = ev.score()
        post = posterior(sc, lp, terms["window"])
        kind = ch.step(post, (k + 1) * 5.0, ev.lines_heard(post[0]))
        out.append({"song0": song, "f": [[float(v) for v in f[:, c]] for c in range(4)]})
        expect.append({"kind": kind, "best": post[0], "chance": post[1], "shown": float(ch.shown), "score": [float(v) for v in sc[::20]]})
        if kind in ("lock", "right"):
            break
    return {"kind": s["kind"], "true": off, "delay": [list(d) for d in delay], "lines": lines, "blocks": out, "expect": expect}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--worlds", required=True)
    ap.add_argument("--songs", required=True, help="a word-timed one, then an LRC")
    ap.add_argument("--out", required=True)
    a = ap.parse_args()
    world = json.load(open(a.worlds, encoding="utf-8"))
    json.dump(ears_fixture(), open(os.path.join(a.out, "ears.json"), "w"))
    openly = [(-900.0 + 100.0 * i, 1.0, 45.0) for i in range(12)]
    for i, (sid, off) in enumerate(zip(a.songs.split(","), (-680, -440))):
        fx = song_fixture(world, sid, off, openly, 9 if sid.endswith(":words") else 13)
        json.dump(fx, open(os.path.join(a.out, "evidence-%d.json" % (i + 1)), "w"))
        print(sid, fx["kind"], "true", off, [(e["kind"], round(e["best"]), round(e["chance"], 3)) for e in fx["expect"]])


if __name__ == "__main__":
    main()
