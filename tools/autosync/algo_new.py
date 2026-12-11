"""The prototype of the new on-device auto-sync (b11) in numpy, as the Kotlin runs it (OnDeviceAudioSync.kt,
LyricsAutoSyncMath): the same front end, blocks, templates, lag curve, noise and decision. The parity fixtures in
app/src/test/resources/autosync come from this file.

Front end: 16 kHz, frames of 512 (periodic Hann) every 320 samples (50 a second); per frame the log power (dB) of the
FFT bins of 300-3400 Hz. The voice feature, "vox": how far each bin stands above both its own median over the
frames 0.24 s before and after (a sustained instrument, the road, the fan: steady in time) and the median of its
neighbours +-125 Hz (a drum, a clap, a door: broad in frequency), summed over the bins where that is more than 2 dB.
A singer's harmonics move from syllable to syllable and stand above the bins between them; the band's notes hold
still, its drums are broad. Then log(1 + vox / its running median), smoothed over 100 ms, and its rise over 60 ms.

Templates on the lyrics' clock (20 ms a step): the sung parts (each word from its start to its end where the lyrics
have word times; else each line from its start, fully for 1.2 s and at half weight to an end guessed from the next
line), and the onsets (line starts, and word starts at half weight).

Blocks of 5 s: each block's frames are mapped to the song's clock (the median of the polls' heard position minus
their sample time, for the stretch of listening it belongs to) and adds, for every lag in +-8 s, its sums for
Pearson's r of the feature with the template moved by that lag (and of the rise with the onsets). Any set of blocks
gives a lag curve in O(lags): all of them, the even ones, the odd ones. The curve's noise comes from Bartlett's
formula (the feature's and the template's own autocorrelation), so every lag reads as a z-score.

The decision: a new offset only when the peak of all blocks is far above the noise (more so for a far move), alone (no
other peak near its height more than 0.4 s away), clearly above the current offset, at least min_move from it, and the
even blocks and the odd blocks, each on their own, peak within agree_ms of it with a z of their own. Lyrics with
line times only (an LRC, good to about a quarter of a second) need lrc_z more and move at least lrc_move_ms. The current offset is confirmed
(and listening stops) when the peak is within min_move of it on the same terms.
"""
import math

import numpy as np

SR = 16000
FRAME = 512
HOP = 320
FPS = SR / HOP           # 50 frames a second
STEP_MS = 1000.0 / FPS   # 20 ms
BLOCK = 250              # frames: 5 s
ACF_K = 100              # lags of the autocorrelations for Bartlett's formula (2 s)

DEFAULT = dict(
    lo_hz=300.0, hi_hz=3400.0, ht=12, hf=4, thr_db=2.0, norm_frames=500,
    max_lag_ms=8000, min_blocks=4, max_listen_s=150.0,
    z_lock=6.0, z_sep=1.5, z_gain=3.0, z_half=3.0, agree_ms=200, min_move_ms=250, z_confirm=5.0,
    z_far=1.5, far_from_ms=1000.0, far_span_ms=5000.0,
    lrc_z=0.5, lrc_move_ms=400,
    w_onset=0.7, smooth=5, lrc_sigma_ms=150, word_sigma_ms=60, word_weight=0.5,
)


# ---------------------------------------------------------------------------------------------- the front end
def bins(p):
    df = SR / FRAME
    return int(round(p["lo_hz"] / df)), int(round(p["hi_hz"] / df))


def frames_logpow(pcm, p):
    """The log power (dB) of the 300-3400 Hz bins of every whole frame of [pcm] (int16 values)."""
    x = np.asarray(pcm, np.float64) / 32768.0
    nf = (len(x) - FRAME) // HOP + 1
    lo, hi = bins(p)
    if nf <= 0:
        return np.zeros((0, hi - lo + 1))
    win = 0.5 - 0.5 * np.cos(2 * np.pi * np.arange(FRAME) / FRAME)   # periodic Hann
    idx = np.arange(FRAME)[None, :] + HOP * np.arange(nf)[:, None]
    X = np.fft.rfft(x[idx] * win, axis=1)
    P = X.real[:, lo:hi + 1] ** 2 + X.imag[:, lo:hi + 1] ** 2
    return 10.0 * np.log10(P + 1e-10)


def vox(M, p):
    """The voice feature of every frame of [M] (frames x bins, dB); the ends replicate the first and last frame and
    bin (the Kotlin uses only frames whose +-ht neighbours have all come)."""
    from numpy.lib.stride_tricks import sliding_window_view
    ht, hf = p["ht"], p["hf"]
    n = M.shape[0]
    if n == 0:
        return np.zeros(0)
    Ht = np.median(sliding_window_view(np.pad(M, ((ht, ht), (0, 0)), mode="edge"), 2 * ht + 1, axis=0), axis=-1)
    Pf = np.median(sliding_window_view(np.pad(M, ((0, 0), (hf, hf)), mode="edge"), 2 * hf + 1, axis=1), axis=-1)
    E = M - np.maximum(Ht, Pf) - p["thr_db"]
    return np.maximum(0.0, E).sum(1)


def normalise(v, p):
    """log(1 + v / m), m the median of v over the last norm_frames frames (at least 1 dB): the cabin's loudness and
    the band's busyness change; the voice's share is what counts."""
    n = len(v)
    out = np.zeros(n)
    w = p["norm_frames"]
    for i in range(n):
        m = max(1.0, float(np.median(v[max(0, i - w + 1):i + 1])))
        out[i] = math.log1p(v[i] / m)
    return out


def smooth(v, k):
    """Centred moving average of k (odd) frames, zeros beyond the ends (numpy's 'same' convolution)."""
    if k <= 1:
        return v.copy()
    return np.convolve(v, np.ones(k) / k, mode="same")


def rise(v):
    d = np.zeros_like(v)
    d[3:] = v[3:] - v[:-3]
    return np.maximum(0.0, d)


# ---------------------------------------------------------------------------------------------- the templates
def sung(line):
    t = (line.get("text") or "x").strip()
    return t not in ("", "♪", "♫", "...", "•••")


def templates(lines, t0_ms, n, p):
    """The templates on the lyrics' clock, [n] steps of 20 ms from [t0_ms]: (mask, known, onsets).
    mask: 1 where the lyrics say a voice sings, 0 where they say none does; known: 1 where they say either (the
    correlation with the mask counts only those steps); onsets: the starts, as bumps.

    Word-timed lyrics (90 % of the sung lines with word times): every word is sung from its start to its end, and
    nothing else in the song is (all known), except around a line without word times, which is treated as below.
    Line-timed lyrics (an LRC: a start each): sung from the start for up to 1.2 s (to 0.4 s before the next line of
    any kind), or to the line's own end when the source gives one (and not sung from 150 ms after that end to the next
    line); not sung before the first line, in the 0.4 s before a start when the line before began 1.5 s earlier or
    more, and after a blank line (an LRC's "end of singing" stamp) until the next sung line; unknown elsewhere."""
    mask = np.zeros(n)
    known = np.zeros(n)
    ons = np.zeros(n)
    alll = sorted(lines, key=lambda l: l["ms"])
    ls = [l for l in alll if sung(l)]
    if not ls:
        return mask, known, ons

    def gauss(c, sigma, w):
        a = max(int(math.floor((c - 3 * sigma - t0_ms) / STEP_MS)), 0)
        b = min(int(math.ceil((c + 3 * sigma - t0_ms) / STEP_MS)), n - 1)
        for i in range(a, b + 1):
            d = (t0_ms + i * STEP_MS - c) / sigma
            ons[i] += w * math.exp(-0.5 * d * d)

    def rng_(a_ms, b_ms):
        return max(int(math.ceil((a_ms - t0_ms) / STEP_MS)), 0), min(int(math.ceil((b_ms - t0_ms) / STEP_MS)), n)

    def span(a_ms, b_ms, v):
        a, b = rng_(a_ms, b_ms)
        for i in range(a, b):
            if v > 0:
                mask[i] = 1.0
                known[i] = 1.0
            elif mask[i] == 0:
                known[i] = 1.0

    def unknown(a_ms, b_ms):
        a, b = rng_(a_ms, b_ms)
        for i in range(a, b):
            if mask[i] == 0:
                known[i] = 0.0

    with_words = sum(1 for l in ls if l.get("words"))
    word_mode = with_words >= 0.9 * len(ls)
    if word_mode:
        known[:] = 1.0
    for i, l in enumerate(ls):
        start = l["ms"]
        nxt = ls[i + 1]["ms"] if i + 1 < len(ls) else start + 6000
        later = [x for x in alll if x["ms"] > start]
        next_any = later[0]["ms"] if later else start + 6000
        blank_next = bool(later) and not sung(later[0])
        earlier = [x for x in alll if x["ms"] < start]
        prev_any = earlier[-1]["ms"] if earlier else None
        words = l.get("words") if word_mode else None
        ends = l.get("ends")
        if words:
            for j, w in enumerate(words):
                if ends is not None and j < len(ends) and ends[j] > w:
                    e = ends[j]
                else:
                    e = words[j + 1] if j + 1 < len(words) else w + 400
                span(w, min(e, nxt), 1)
                if j > 0:
                    gauss(w, p["word_sigma_ms"], p["word_weight"])
            gauss(start, p["word_sigma_ms"], 1.0)
            continue
        if word_mode:
            unknown(start - 400.0, nxt)
        end = l.get("endMs", -1)
        if end is not None and end > start + 200:
            span(start + 60.0, end - 60.0, 1)
            if nxt - end >= 500.0:
                span(end + 150.0, nxt - 150.0, 0)
        else:
            sure = min(1200.0, next_any - start - 400.0)
            if sure >= 200.0:
                span(start + 60.0, start + sure, 1)
            if blank_next and nxt - next_any >= 500.0:
                span(next_any + 150.0, nxt - 150.0, 0)
        if prev_any is None:
            span(start - 60000.0, start - 400.0, 0)
        elif start - prev_any >= 1500.0:
            span(start - 400.0, start - 100.0, 0)
        gauss(start, p["lrc_sigma_ms"], 1.0)
    return mask, known, ons


# ---------------------------------------------------------------------------------------------- blocks
class Block:
    """One block's sums for every lag and each (feature, template) pair: Σw, Σwf, Σwf², Σwg, Σwg², Σwfg with w the
    template's known-ness at that lag (1 everywhere for the onsets), and the autocorrelation sums for Bartlett's
    formula."""

    def __init__(self, idx, n_lags):
        self.idx = idx
        self.n = 0
        self.s = np.zeros((2, 6, n_lags))   # [pair][w, wf, wff, wg, wgg, wfg][lag]
        self.acf_f = np.zeros((2, ACF_K + 1))
        self.acf_g = np.zeros((2, ACF_K + 1))
        self.peak_ms = None
        self.song_ms = None


class Detector:
    """The listening: frames in (feature values with their song time), blocks of 5 s, decisions."""

    def __init__(self, lines, cur_ms, p):
        self.p = p
        self.lines = lines
        self.cur = cur_ms
        self.max_lag = int(round(p["max_lag_ms"] / STEP_MS))
        self.lags = np.arange(-self.max_lag, self.max_lag + 1)
        self.blocks = []
        # (word-timed lyrics as the templates take them: 90 % of the sung lines with word times)
        sl = [l for l in lines if sung(l)]
        self.word_timed = bool(sl) and sum(1 for l in sl if l.get("words")) >= 0.9 * len(sl)
        self.t0 = None
        self.mask = None
        self.known = None
        self.ons = None

    def _templates_for(self, song_ms):
        # one grid for the song: from 10 s before the first frame heard to the lyrics' end + 10 s
        if self.t0 is None:
            last = max([l["ms"] for l in self.lines] + [song_ms]) + 30000.0
            self.t0 = math.floor((song_ms - self.p["max_lag_ms"] - 10000.0) / STEP_MS) * STEP_MS
            n = int(math.ceil((last + self.p["max_lag_ms"] - self.t0) / STEP_MS)) + 1
            self.mask, self.known, self.ons = templates(self.lines, self.t0, n, self.p)

    def add_block(self, f_mask, f_on, song_ms):
        """A block of frames: their two feature series and each frame's song time (ms)."""
        p = self.p
        self._templates_for(float(song_ms[0]))
        b = Block(len(self.blocks), len(self.lags))
        gi = np.round((song_ms - self.t0) / STEP_MS).astype(int)
        G = (self.mask, self.ons)
        W = (self.known, None)
        F = (f_mask, f_on)
        n = len(gi)
        b.n = n
        cur_l = int(round(self.cur / STEP_MS))
        cur_l = min(max(cur_l, -self.max_lag), self.max_lag)
        ng = len(self.mask)
        for c in range(2):
            f = F[c]
            for k, L in enumerate(self.lags):
                ix = gi + L
                ok = (ix >= 0) & (ix < ng)
                ixc = np.clip(ix, 0, ng - 1)
                g = np.where(ok, G[c][ixc], 0.0)
                w = ok.astype(float) if W[c] is None else np.where(ok, W[c][ixc], 0.0)
                wf = w * f
                b.s[c, 0, k] = w.sum()
                b.s[c, 1, k] = wf.sum()
                b.s[c, 2, k] = (wf * f).sum()
                b.s[c, 3, k] = (w * g).sum()
                b.s[c, 4, k] = (w * g * g).sum()
                b.s[c, 5, k] = (wf * g).sum()
            # autocorrelation sums (about the block's own means), the template taken at the current offset
            fz = f - f.mean()
            ix = np.clip(gi + cur_l, 0, ng - 1)
            gz = G[c][ix] - G[c][ix].mean()
            for k in range(ACF_K + 1):
                if k < n:
                    b.acf_f[c, k] = float(np.sum(fz[:n - k] * fz[k:]))
                    b.acf_g[c, k] = float(np.sum(gz[:n - k] * gz[k:]))
        b.song_ms = float(song_ms[0])
        self.blocks.append(b)
        z = self.curve([b])
        if z is not None:
            b.peak_ms = float(self.lags[int(np.argmax(z))] * STEP_MS)
        return b

    def curve(self, blocks, raw=False):
        """z-scores over the lags for a set of blocks (None when they hold too little). [raw]: the combined r too."""
        p = self.p
        if not blocks:
            return None
        n = sum(b.n for b in blocks)
        if n < 100:
            return None
        wts = (1.0, p["w_onset"])
        S = np.zeros(len(self.lags))
        var = 0.0
        for c in range(2):
            s = sum(b.s[c] for b in blocks)
            sw, swf, swff, swg, swgg, swfg = s
            ok = sw > 50
            swq = np.where(ok, sw, 1.0)
            vf = swff - swf * swf / swq
            vg = swgg - swg * swg / swq
            num = swfg - swf * swg / swq
            good = ok & (vf > 1e-9) & (vg > 1e-9)
            r = np.where(good, num / np.sqrt(np.where(good, vf * vg, 1.0)), 0.0)
            S += wts[c] * r
            af = sum(b.acf_f[c] for b in blocks)
            ag = sum(b.acf_g[c] for b in blocks)
            if af[0] > 1e-12 and ag[0] > 1e-12:
                rf = af / af[0]
                rg = ag / ag[0]
                q = 1.0 + 2.0 * float(np.sum(rf[1:] * rg[1:]))
            else:
                q = 1.0
            var += wts[c] * wts[c] * max(q, 1.0) / n
        z = S / math.sqrt(var)
        return (z, S) if raw else z

    def evidence(self, blocks=None):
        blocks = self.blocks if blocks is None else blocks
        z = self.curve(blocks)
        if z is None:
            return None
        k = int(np.argmax(z))
        best = (refine(z, k) + self.lags[0]) * STEP_MS
        far = np.abs(self.lags - self.lags[k]) * STEP_MS > 400
        cur_l = min(max(int(round(self.cur / STEP_MS)), -self.max_lag), self.max_lag)
        return {"z": z, "best_ms": best, "z_best": float(z[k]), "z_second": float(np.max(z[far])) if far.any() else -9.0,
                "z_cur": float(z[cur_l + self.max_lag])}

    def decide(self):
        """('lock', ms) | ('right', ms) | (None, why), with the evidence."""
        p = self.p
        if len(self.blocks) < p["min_blocks"]:
            return None, "short", None
        ev = self.evidence()
        if ev is None:
            return None, "short", None
        halves = [self.evidence(self.blocks[0::2]), self.evidence(self.blocks[1::2])]
        ev["halves"] = [(h["best_ms"], h["z_best"]) if h else None for h in halves]
        agree = all(h is not None and abs(h["best_ms"] - ev["best_ms"]) <= p["agree_ms"] and h["z_best"] >= p["z_half"]
                    for h in halves)
        sep = ev["z_best"] - ev["z_second"]
        move = abs(ev["best_ms"] - self.cur)
        # (an LRC's lines are only good to about a quarter of a second: no smaller move from them, and a little more
        # evidence for any)
        min_move = p["min_move_ms"] if self.word_timed else max(p["min_move_ms"], p["lrc_move_ms"])
        z_lock = p["z_lock"] if self.word_timed else p["z_lock"] + p["lrc_z"]
        if move < min_move:
            if ev["z_best"] >= p["z_confirm"] and agree and sep >= p["z_sep"]:
                return "right", "confirmed", ev
            return None, "near the current", ev
        # (a far move needs more: up to z_far more from far_from_ms to far_from_ms + far_span_ms away)
        need = z_lock + p["z_far"] * min(max((move - p["far_from_ms"]) / p["far_span_ms"], 0.0), 1.0)
        if ev["z_best"] < need:
            return None, "weak", ev
        if sep < p["z_sep"]:
            return None, "second peak", ev
        if ev["z_best"] - ev["z_cur"] < p["z_gain"]:
            return None, "no gain", ev
        if not agree:
            return None, "halves disagree", ev
        return "lock", "ok", ev


def refine(y, k):
    """The peak's position by a parabola through it and its neighbours (in steps from the first lag)."""
    if 0 < k < len(y) - 1:
        y0, y1, y2 = y[k - 1], y[k], y[k + 1]
        d = y0 - 2 * y1 + y2
        if abs(d) > 1e-12:
            return k + max(-0.5, min(0.5, 0.5 * (y0 - y2) / d))
    return float(k)


# ---------------------------------------------------------------------------------------------- a session
def features(pcm, p):
    """The two feature series of every frame of [pcm]: (smoothed normalised vox, its rise)."""
    M = frames_logpow(pcm, p)
    v = normalise(vox(M, p), p)
    s = smooth(v, p["smooth"])
    return s, rise(s)


def run(meta, pcm, p=None, trace=False):
    """A listening session over a case. Capture starts at the first poll (as the app's does); blocks of 5 s close
    once their frames are final (ht frames later); a decision after each block from min_blocks on."""
    p = dict(DEFAULT, **(p or {}))
    cur = meta["cur_offset_ms"]
    polls = meta["polls"]
    if not polls:
        return {"locked": False, "offset_ms": None, "at_s": 0.0, "why": "no clock"}
    s0 = polls[0][0]
    x = pcm[s0:]
    fm, fo = features(x, p)
    nfr = len(fm)
    det = Detector(meta["lines"], cur, p)
    history = []
    k = 0
    while True:
        a, b = k * BLOCK, (k + 1) * BLOCK
        # this block's last frame is final (its smoothing needs 2 frames after it, each their ht after them)
        ready_sample = s0 + (b + 1 + p["ht"]) * HOP + FRAME
        if b + 1 + p["ht"] >= nfr or (ready_sample - s0) / SR > p["max_listen_s"]:
            return {"locked": False, "offset_ms": None, "at_s": (ready_sample - s0) / SR, "why": "listened out",
                    "history": history, "blocks": len(det.blocks)}
        known = [q for q in polls if q[0] <= ready_sample]
        bclk = float(np.median([h - s * 1000.0 / SR for s, h in known]))
        idx = np.arange(a, b)
        song_ms = bclk + (s0 + idx * HOP + FRAME / 2) * 1000.0 / SR
        det.add_block(fm[a:b], fo[a:b], song_ms)
        d, why, ev = det.decide()
        at = (ready_sample - s0) / SR
        if trace and ev is not None:
            history.append({"at": at, "best": ev["best_ms"], "z": ev["z_best"], "z2": ev["z_second"],
                            "zc": ev["z_cur"], "halves": ev.get("halves"), "why": why})
        if d == "lock":
            return {"locked": True, "offset_ms": int(round(ev["best_ms"])), "at_s": at, "why": why,
                    "z": ev["z_best"], "history": history, "blocks": len(det.blocks)}
        if d == "right":
            return {"locked": False, "confirmed": True, "offset_ms": None, "at_s": at, "why": why,
                    "z": ev["z_best"], "history": history, "blocks": len(det.blocks)}
        k += 1
