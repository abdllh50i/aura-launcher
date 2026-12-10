"""beta.10's on-device auto-sync, ported line by line from OnDeviceAudioSync.kt at 531bffc (LyricsAutoSyncMath and the
session's timing), so the harness can measure what is on the owner's unit. Float32 where the Kotlin uses Float,
integer division that truncates toward zero where it divides Longs, Math.round's half-up rounding.

    run(case_meta, pcm_int16, chunk=1600) -> {"locked": bool, "offset_ms": int|None, "at_s": float, "why": str}
"""
import math

import numpy as np

STEP_MS = 100
MAX_WINDOW_BINS = 320
RATE = 16000
F = np.float32


def kdiv(a, b):
    """Kotlin's Long division (truncates toward zero)."""
    q = abs(a) // abs(b)
    return q if (a >= 0) == (b > 0) else -q


def kround(x):
    """Math.round: half up."""
    return int(math.floor(x + 0.5))


class Tracker:
    def __init__(self, sample_rate=RATE):
        self.sr = sample_rate
        self.bins = np.full(MAX_WINDOW_BINS, -1.0, dtype=F)
        self.window_start = -1
        self.max_filled = -1
        self.last_chunk_end = -1
        dt = F(1.0) / F(max(8000, sample_rate))
        pi = F(math.pi)
        rc_hp = F(1.0) / (F(2.0) * pi * F(350.0))
        self.a_hp = F(rc_hp / (rc_hp + dt))
        rc_lp = F(1.0) / (F(2.0) * pi * F(2800.0))
        self.a_lp = F(dt / (rc_lp + dt))
        self.hp_x = F(0)
        self.hp_y = F(0)
        self.lp_y = F(0)

    def reset(self):
        self.bins[:] = -1.0
        self.window_start = -1
        self.max_filled = -1
        self.last_chunk_end = -1
        self.hp_x = F(0)
        self.hp_y = F(0)
        self.lp_y = F(0)

    def feed(self, pcm, count, chunk_start_ms, filt=None, at=0):
        """[filt]: (x, bp) of the whole stream from the last reset, precomputed (float64); [at]: this chunk's index
        in it. Without it the filters run here sample by sample in float32, exactly as the Kotlin does."""
        if count <= 0 or chunk_start_ms < 0:
            return False
        sr = max(8000, self.sr)
        chunk_dur = kdiv(count * 1000, sr)
        reset = False
        if self.window_start < 0 or (self.last_chunk_end >= 0 and abs(chunk_start_ms - self.last_chunk_end) > 1300):
            self.reset()
            self.window_start = kdiv(chunk_start_ms, STEP_MS) * STEP_MS
            reset = True
        self.last_chunk_end = chunk_start_ms + chunk_dur
        if reset and filt is not None and at != 0:
            self.window_start = -1   # (undone: the call again with the filters from here does the reset)
            return True   # (the filters start again here: the caller runs them from this chunk and calls again)
        spb = max(1, int(self.sr * STEP_MS / 1000))
        off = 0
        a_hp, a_lp = self.a_hp, self.a_lp
        while off < count:
            end = min(count, off + spb)
            n = end - off
            if filt is not None:
                xx = filt[0][at + off:at + end]
                bb = filt[1][at + off:at + end]
                full = float(np.sum(xx * xx))
                voc = float(np.sum(bb * bb))
            else:
                x = (pcm[off:end].astype(F) / F(32768.0)).astype(F)
                hp_x, hp_y, lp_y = self.hp_x, self.hp_y, self.lp_y
                full = 0.0
                voc = 0.0
                for v in x:
                    full += float(F(v * v))
                    hp = F(a_hp * F(F(hp_y + v) - hp_x))
                    hp_x = v
                    hp_y = hp
                    bp = F(lp_y + F(a_lp * F(hp - lp_y)))
                    lp_y = bp
                    voc += float(F(bp * bp))
                self.hp_x, self.hp_y, self.lp_y = hp_x, hp_y, lp_y
            full_rms = F(math.sqrt(full / n))
            voc_rms = F(math.sqrt(voc / n))
            rum_rms = F(math.sqrt(max(0.0, full / n - voc / n)))
            prom = F(voc_rms / max(F(0.008), F(F(rum_rms * F(0.70)) + F(0.004))))
            score = F(0) if full_rms < F(0.0012) else F(min(F(voc_rms * F(8.0)), F(2.0)) * min(prom, F(1.8)))
            sample_ms = chunk_start_ms + kdiv(off * 1000, sr)
            b = kdiv(sample_ms - self.window_start, STEP_MS)
            if 0 <= b < MAX_WINDOW_BINS:
                self.bins[b] = score if self.bins[b] < 0 else F(F(self.bins[b] + score) * F(0.5))
                if b > self.max_filled:
                    self.max_filled = b
            off = end
        return False

    def filters(self, pcm):
        """The two one-pole filters over [pcm] from rest, in float64: (x, band-passed)."""
        import torch
        import torchaudio
        x = torch.from_numpy(pcm.astype(np.float64) / 32768.0)
        a_hp = float(self.a_hp)
        a_lp = float(self.a_lp)
        hp = torchaudio.functional.lfilter(x.unsqueeze(0), torch.tensor([1.0, -a_hp], dtype=torch.float64),
                                           torch.tensor([a_hp, -a_hp], dtype=torch.float64), clamp=False)
        bp = torchaudio.functional.lfilter(hp, torch.tensor([1.0, -(1.0 - a_lp)], dtype=torch.float64),
                                           torch.tensor([a_lp, 0.0], dtype=torch.float64), clamp=False)
        return x.numpy(), bp.squeeze(0).numpy()

    @property
    def collected_ms(self):
        return 0 if (self.window_start < 0 or self.max_filled < 0) else (self.max_filled + 1) * STEP_MS

    def snapshot(self):
        if self.window_start < 0 or self.max_filled < 0:
            return -1, np.zeros(0, dtype=F)
        out = np.zeros(self.max_filled + 1, dtype=F)
        last = F(0)
        for i in range(self.max_filled + 1):
            v = self.bins[i]
            if v >= 0:
                last = v
                out[i] = v
            else:
                out[i] = last
        return self.window_start, out


def denoise_and_smooth(raw):
    n = len(raw)
    if n < 40:
        return None
    s = np.sort(raw)
    floor = s[min(max(int(n * 0.20), 0), n - 1)]
    p92 = s[min(max(int(n * 0.92), 0), n - 1)]
    span = F(p92 - floor)
    if p92 < F(0.015) or span < max(F(0.012), F(floor * F(0.45))):
        return None
    clean = (np.maximum(F(0), (raw - floor).astype(F)) / span).astype(F)
    smooth = np.zeros(n, dtype=F)
    for i in range(n):
        lo, hi = max(0, i - 1), min(n - 1, i + 1)
        acc = F(0)
        for j in range(lo, hi + 1):
            acc = F(acc + clean[j])
        smooth[i] = min(F(acc / F(hi - lo + 1)), F(1.8))
    return smooth


def _sung(t):
    t = t.strip()
    return not (t == "" or t in ("♪", "♫", "...", "•••"))


def lyrics_mask(lines, mask_start, frames):
    mask = np.zeros(frames, dtype=F)
    if frames <= 0 or not lines:
        return mask
    sung = []
    for l in lines:
        if not _sung(l.get("text", "x")):
            continue
        start = l["ms"]
        words = l.get("words")
        word_end = words[-1] if words else None   # (the last word's START, as the Kotlin reads l.words)
        if word_end is not None and not word_end > start:
            word_end = None
        end_ms = l.get("endMs", -1)
        if end_ms > start:
            end = end_ms
        elif word_end is not None:
            end = word_end
        else:
            end = start + 3200
        sung.append((start, max(start + 350, end)))
    for idx, (start, raw_end) in enumerate(sung):
        nxt = sung[idx + 1][0] if idx + 1 < len(sung) else start + 4000
        end = min(raw_end, max(start + 350, nxt - 50))
        a = min(max(kdiv(start - mask_start, STEP_MS), 0), frames - 1)
        b = min(max(kdiv(end - mask_start + STEP_MS - 1, STEP_MS), 0), frames - 1)
        if end >= mask_start and start <= mask_start + frames * STEP_MS and a <= b:
            mask[a:b + 1] = 1.0
    return mask


def estimate(window_start, env, lines, cur, max_lag_ms=8000, min_clean_ms=11000, curve=False):
    n = len(env)
    if window_start < 0 or n * STEP_MS < min_clean_ms or len(lines) < 2:
        return None, "short"
    smooth = denoise_and_smooth(env)
    if smooth is None:
        return None, "flat"
    max_lag = max_lag_ms // STEP_MS
    mask_start = window_start - max_lag * STEP_MS
    mask_len = n + 2 * max_lag + 4
    mask = lyrics_mask(lines, mask_start, mask_len)
    active = float(np.sum(mask[max_lag:max_lag + n].astype(np.float64))) / n
    if active < 0.12 or active > 0.88:
        return None, "mask %.2f" % active
    min_overlap = max(int(min_clean_ms * 0.72 / STEP_MS), 60)
    a = smooth.astype(np.float64)
    total = 2 * max_lag + 1
    scores = np.zeros(total)
    for k in range(total):
        lag = k - max_lag
        base = max_lag + lag
        idx = np.arange(n) + base
        ok = (idx >= 0) & (idx < mask_len)
        cnt = int(ok.sum())
        if cnt < min_overlap:
            scores[k] = -1.0
            continue
        aa = a[ok]
        bb = mask[idx[ok]].astype(np.float64)
        da = aa - aa.mean()
        dbb = bb - bb.mean()
        den = math.sqrt(float(np.sum(da * da)) * float(np.sum(dbb * dbb)))
        scores[k] = float(np.sum(da * dbb)) / den if den > 1e-6 else 0.0
    best_idx = int(np.argmax(scores))   # (the first of equal maxima, as `c > bestScore` keeps)
    best = scores[best_idx]
    cur_bins = min(max(kround(cur / STEP_MS), -max_lag), max_lag)
    cur_score = scores[cur_bins + max_lag]
    info = {"best": best, "cur": cur_score, "lag": (best_idx - max_lag) * STEP_MS}
    if curve:
        info["scores"] = scores
    if best < 0.40:
        return None, "weak %.2f" % best
    if best - cur_score < 0.14:
        return None, "no gain %.2f" % (best - cur_score)
    excl = 1000 // STEP_MS
    second = max([scores[k] for k in range(total) if abs(k - best_idx) > excl] or [-2.0])
    if best - second < 0.06:
        return None, "two peaks %.2f" % (best - second)
    refined = float(best_idx - max_lag)
    if 1 <= best_idx < total - 1:
        y0, y1, y2 = scores[best_idx - 1], scores[best_idx], scores[best_idx + 1]
        den = y0 - 2.0 * y1 + y2
        if abs(den) > 1e-6:
            refined += min(max(0.5 * (y0 - y2) / den, -0.5), 0.5)
    raw_ms = refined * STEP_MS
    rounded = min(max(kround(raw_ms / 50.0) * 50, -max_lag_ms), max_lag_ms)
    if abs(rounded - cur) < 450:
        return None, "small %d" % rounded
    return (rounded, best), "ok"


def run(meta, pcm, chunk=1600, gate_offset=True, exact=False):
    """The session as beta.10 runs it: polls each second from 0.35 s, a fast check at 12 s collected, the full one at
    22 s, the first estimate that passes is applied. [gate_offset]: beta.10 does not listen to a song whose offset is
    not 0 (MusicPanel.startAutoAudioSync)."""
    cur = meta["cur_offset_ms"]
    if gate_offset and cur != 0:
        return {"locked": False, "offset_ms": None, "at_s": 0.0, "why": "skipped: the song has an offset"}
    polls = meta["polls"]
    lines = meta["lines"]
    tr = Tracker(RATE)
    total = len(pcm)
    filt = None
    filt_from = 0
    fast_done = full_done = False
    poll_i = 0
    clock_pos, clock_at = -1, 0
    j = 0
    why = "listened out"
    # walk in chunks; polls happen at their sample index
    while j + chunk <= total:
        # every poll that comes before this chunk's arrival
        while poll_i < len(polls) and polls[poll_i][0] <= j + chunk:
            ps, ph = polls[poll_i]
            clock_pos, clock_at = ph, int(ps * 1000 // RATE)
            poll_i += 1
            collected = tr.collected_ms
            if not fast_done and collected >= 12000:
                fast_done = True
                ws, env = tr.snapshot()
                est, why = estimate(ws, env, lines, cur, min_clean_ms=11000)
                if est is not None:
                    return {"locked": True, "offset_ms": est[0], "at_s": ps / RATE, "why": "fast", "conf": est[1]}
            elif not full_done and collected >= 22000:
                full_done = True
                ws, env = tr.snapshot()
                est, why = estimate(ws, env, lines, cur, min_clean_ms=19000)
                if est is not None:
                    return {"locked": True, "offset_ms": est[0], "at_s": ps / RATE, "why": "full", "conf": est[1]}
                return {"locked": False, "offset_ms": None, "at_s": ps / RATE, "why": "full: " + why}
            elif collected >= 30000:
                return {"locked": False, "offset_ms": None, "at_s": ps / RATE, "why": "gave up"}
        if clock_pos >= 0:
            arrive_ms = int((j + chunk) * 1000 // RATE)
            elapsed = min(max(arrive_ms - clock_at, 0), 2500)
            dur = kdiv(chunk * 1000, RATE)
            start = max(clock_pos + elapsed - dur, 0)
            if exact:
                tr.feed(pcm[j:j + chunk], chunk, start)
            else:
                if filt is None or tr.feed(None, chunk, start, filt, j - filt_from):
                    filt = tr.filters(pcm[j:])
                    filt_from = j
                    tr.feed(None, chunk, start, filt, 0)
        j += chunk
    return {"locked": False, "offset_ms": None, "at_s": total / RATE, "why": why}
