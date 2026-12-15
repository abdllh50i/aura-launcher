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

beta.13 (DEFAULT; BETA12 gives the rule above back): a decision at every step of the worker (each poll, each second) on
all that was heard, the unfinished block too (Detector.partial), standing only once the detector gave the same one on a
peak within agree_ms at steady_move (a move) / steady_confirm (a confirmation) steps in a row (run()); word-timed
lyrics' move of at most near_ms (their own error once the Bluetooth delay is right) needs z_near, near_sep and halves
peaking there with z_half_near; a far move and an LRC's keep the terms above; no move before far_frames / near_frames;
the current offset is confirmed on z_confirm / z_confirm_lrc and conf_sep / conf_sep_lrc from confirm_frames on,
word-timed lyrics' when each half supports the peak (its own curve reaches z_sup_confirm within agree_ms of it and has
nothing more than sup_drop above that anywhere) instead of peaking there by itself.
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
    max_lag_ms=8000, max_listen_s=150.0,
    z_lock=6.0, z_sep=2.0, z_gain=3.0, z_half=3.0, agree_ms=200, min_move_ms=250,
    z_far=1.5, far_from_ms=1000.0, far_span_ms=5000.0,
    lrc_z=0.5, lrc_move_ms=400,
    w_onset=0.7, smooth=5, lrc_sigma_ms=150, word_sigma_ms=60, word_weight=0.5,
    # beta.13
    every_step=1, far_frames=1000, near_frames=1000, confirm_frames=750, near_ms=2000.0,
    z_near=4.0, near_sep=0.75, z_half_near=2.5, steady_move=2, steady_confirm=3,
    z_confirm=3.5, z_confirm_lrc=4.0, conf_sep=1.0, conf_sep_lrc=1.5,
    confirm_by_support=1, z_sup_confirm=2.5, sup_drop=0.75,
)
# beta.12's rule (beta.11's): a decision per closed 5 s block from the 4th, z >= 6 for any move, 5 to confirm
BETA12 = dict(DEFAULT, every_step=0, far_frames=4 * BLOCK, near_frames=4 * BLOCK, confirm_frames=4 * BLOCK, near_ms=0.0,
              steady_move=1, steady_confirm=1, z_sep=1.5, z_confirm=5.0, z_confirm_lrc=5.0, conf_sep=1.5, conf_sep_lrc=1.5,
              confirm_by_support=0)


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
        b = self._sums(f_mask, f_on, song_ms)
        self.blocks.append(b)
        z = self.curve([b])
        if z is not None:
            b.peak_ms = float(self.lags[int(np.argmax(z))] * STEP_MS)
        return b

    def partial(self, f_mask, f_on, song_ms):
        """The unfinished block (beta.13): summed like a closed one, not kept; decide() takes it with the closed ones."""
        return self._sums(f_mask, f_on, song_ms)

    def _sums(self, f_mask, f_on, song_ms):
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
        return self._evidence_of(z)

    def _evidence_of(self, z):
        k = int(np.argmax(z))
        best = (refine(z, k) + self.lags[0]) * STEP_MS
        far = np.abs(self.lags - self.lags[k]) * STEP_MS > 400
        cur_l = min(max(int(round(self.cur / STEP_MS)), -self.max_lag), self.max_lag)
        return {"z": z, "k": k, "best_ms": best, "z_best": float(z[k]),
                "z_second": float(np.max(z[far])) if far.any() else -9.0, "z_cur": float(z[cur_l + self.max_lag])}

    def decide(self, open_block=None):
        """('lock', why, ev) | ('right', why, ev) | (None, why, ev): on the closed blocks and, when given, the unfinished
        one (it counts in the half of its index)."""
        p = self.p
        blocks = self.blocks + ([open_block] if open_block is not None and open_block.n > 0 else [])
        n = sum(b.n for b in blocks)
        if n < min(p["far_frames"], p["near_frames"], p["confirm_frames"]):
            return None, "short", None
        z = self.curve(blocks)
        if z is None:
            return None, "short", None
        ev = self._evidence_of(z)
        zh = [self.curve(blocks[0::2]), self.curve(blocks[1::2])]
        halves = [self._evidence_of(h) if h is not None else None for h in zh]
        ev["halves"] = [(h["best_ms"], h["z_best"]) if h else None for h in halves]
        k = ev["k"]

        def peaks(zh):
            # (each half's own peak within agree_ms of the peak and zh high: every move, an LRC's confirmation)
            return all(h is not None and abs(h["best_ms"] - ev["best_ms"]) <= p["agree_ms"] and h["z_best"] >= zh
                       for h in halves)

        def supports(zs):
            # (word-timed lyrics' confirmation: each half's curve reaches zs within agree_ms of the peak, and its own
            # best anywhere is at most sup_drop above that)
            w = int(round(p["agree_ms"] / STEP_MS))
            for h, he in zip(zh, halves):
                if h is None:
                    return False
                m = float(np.max(h[max(0, k - w):min(len(h), k + w + 1)]))
                if m < zs or he["z_best"] - m > p["sup_drop"]:
                    return False
            return True

        sep = ev["z_best"] - ev["z_second"]
        move = abs(ev["best_ms"] - self.cur)
        wt = self.word_timed
        # (an LRC's lines are only good to about a quarter of a second: no smaller move from them, more evidence)
        min_move = p["min_move_ms"] if wt else max(p["min_move_ms"], p["lrc_move_ms"])
        if move < min_move:
            if n < p["confirm_frames"]:
                return None, "short", ev
            zc = p["z_confirm"] if wt else p["z_confirm_lrc"]
            sc = p["conf_sep"] if wt else p["conf_sep_lrc"]
            ok = supports(p["z_sup_confirm"]) if (wt and p["confirm_by_support"]) else peaks(p["z_half"])
            if ev["z_best"] >= zc and sep >= sc and ok:
                return "right", "confirmed", ev
            return None, "near the current", ev
        # a near move of word-timed lyrics (their own error) needs less than a far one or an LRC's, which keep beta.12's
        # terms
        near = wt and move <= p["near_ms"]
        if n < (p["near_frames"] if near else p["far_frames"]):
            return None, "short", ev
        if near:
            need = p["z_near"]
            sep_need = p["near_sep"]
        else:
            need = (p["z_lock"] if wt else p["z_lock"] + p["lrc_z"]) + \
                p["z_far"] * min(max((move - p["far_from_ms"]) / p["far_span_ms"], 0.0), 1.0)
            sep_need = p["z_sep"]
        if ev["z_best"] < need:
            return None, "weak", ev
        if sep < sep_need:
            return None, "second peak", ev
        if ev["z_best"] - ev["z_cur"] < p["z_gain"]:
            return None, "no gain", ev
        if not peaks(p["z_half_near"] if near else p["z_half"]):
            return None, "halves disagree", ev
        return "lock", "ok near" if near else "ok", ev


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


def steady(raw, kind, why, ev, p):
    """A move (a confirmation) stands only once the detector gave it, on a peak within agree_ms of this one, at the last
    steady_move (steady_confirm) steps; until then (None, "steady k/n")."""
    raw.append((kind, ev["best_ms"] if ev is not None else float("nan")))
    del raw[:-max(p["steady_move"], p["steady_confirm"])]
    need = {"lock": p["steady_move"], "right": p["steady_confirm"]}.get(kind, 1)
    if need <= 1:
        return kind, why
    k = 0
    for kd, ms in reversed(raw):
        if kd != kind or not abs(ms - ev["best_ms"]) <= p["agree_ms"]:
            break
        k += 1
    return (kind, why) if k >= need else (None, "steady %d/%d" % (k, need))


def run(meta, pcm, p=None, trace=False):
    """A listening session over a case, as AutoSyncHarnessTest drives the Kotlin Listener: capture from the first poll,
    40 ms chunks, a poll each second and the worker after it; a frame's two values are final once ht + 2 frames have
    come after it; a 5 s block closes (mapped by the median of the polls so far) once its frames are; the decision on
    the closed blocks and the unfinished one at every poll (beta.13), or at each closed block (every_step 0)."""
    p = dict(DEFAULT, **(p or {}))
    cur = meta["cur_offset_ms"]
    polls = meta["polls"]
    if not polls:
        return {"locked": False, "offset_ms": None, "at_s": 0.0, "why": "no clock"}
    s0 = polls[0][0]
    x = pcm[s0:]
    total = len(x)
    fm, fo = features(x, p)
    nfr = len(fm)
    det = Detector(meta["lines"], cur, p)
    rel = [(q[0] - s0, q[1]) for q in polls]
    history = []
    raw = []   # the detector's own decisions (kind, peak ms), for the steadiness
    at = 0.0
    k = 0
    while True:
        k += 1
        if k >= len(rel) or rel[k][0] > total:
            break
        fed = min(total, -(-rel[k][0] // 640) * 640)
        at = fed / SR
        F = min(nfr, (fed - FRAME) // HOP - 1 - p["ht"])
        if F <= 0:
            continue
        bclk = float(np.median([h - s * 1000.0 / SR for s, h in rel[:k + 1]]))
        d = None
        while F >= BLOCK * (len(det.blocks) + 1):
            a = BLOCK * len(det.blocks)
            song_ms = bclk + (np.arange(a, a + BLOCK) * HOP + FRAME / 2) * 1000.0 / SR
            det.add_block(fm[a:a + BLOCK], fo[a:a + BLOCK], song_ms)
            if not p["every_step"]:
                d = det.decide()
        if p["every_step"]:
            a = BLOCK * len(det.blocks)
            opn = None
            if F > a:
                song_ms = bclk + (np.arange(a, F) * HOP + FRAME / 2) * 1000.0 / SR
                opn = det.partial(fm[a:F], fo[a:F], song_ms)
            d = det.decide(opn)
        if d is None:
            continue
        kind, why, ev = d
        if p["every_step"]:
            kind, why = steady(raw, kind, why, ev, p)
        if trace and ev is not None:
            history.append({"at": at, "best": ev["best_ms"], "z": ev["z_best"], "z2": ev["z_second"],
                            "zc": ev["z_cur"], "halves": ev.get("halves"), "why": why})
        if kind == "lock":
            return {"locked": True, "offset_ms": int(round(ev["best_ms"])), "at_s": at, "why": why,
                    "z": ev["z_best"], "history": history, "blocks": len(det.blocks)}
        if kind == "right":
            return {"locked": False, "confirmed": True, "offset_ms": None, "at_s": at, "why": why,
                    "z": ev["z_best"], "history": history, "blocks": len(det.blocks)}
        if F / FPS >= p["max_listen_s"]:
            return {"locked": False, "offset_ms": None, "at_s": at, "why": "listened out", "history": history,
                    "blocks": len(det.blocks)}
    return {"locked": False, "offset_ms": None, "at_s": at, "why": "song over", "history": history,
            "blocks": len(det.blocks)}
