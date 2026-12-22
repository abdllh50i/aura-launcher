"""Test songs for the auto-sync harness, made from the spoken pieces songmaker.py already cached (edge-tts lines with
their word times, in lyrics-cache/test/words, outside the repository) over a generated band.

Nothing here is a recording of a song, and no lyric text lives in this file: the pieces' texts are read from the cache
at run time and never written into the repository.

A song: a singer (one cached voice), verses and a chorus that comes back (sung the same way each time, as a chorus is),
lines sung a little legato with the last word held and a wobble, instrumental breaks, and a band that is busier than
songmaker's (plucked arpeggios, hand claps, a string line that answers the singer in the gaps between lines, as Gulf
songs do, and songmaker's wordless "ooh" lead). The truth is every word's (start, end) in the song.
"""
import glob
import json
import math
import os

import numpy as np

import dsp
from dsp import SR

CACHE = os.environ.get("AMRI_LYRICS_CACHE") or r"D:\k2501-work\lyrics-cache"
WORDS = os.path.join(CACHE, "test", "words")


class Piece:
    def __init__(self, path, voice, text, words):
        self.path = path
        self.voice = voice
        self.text = text
        self.words = words  # [(word, start, end)] as the voice said them
        self._audio = None

    def audio(self):
        if self._audio is None:
            self._audio = dsp.decode(self.path)
        return self._audio


def pieces():
    """The cached spoken pieces by voice: {voice: [Piece]} (only those with at least one timed word)."""
    out = {}
    for f in sorted(glob.glob(os.path.join(WORDS, "*.json"))):
        mp3 = f[:-5] + ".mp3"
        if not os.path.isfile(mp3):
            continue
        with open(f, encoding="utf-8") as fh:
            j = json.load(fh)
        words = [tuple(w) for w in j.get("words", []) if w and len(w) == 3 and w[2] > w[1]]
        if not words:
            continue
        out.setdefault(j["voice"], []).append(Piece(mp3, j["voice"], j["text"], words))
    return out


# ---------------------------------------------------------------------------------------------- singing
def onset(x, t, look=0.3):
    """Where the sound starts near [t] s: the first 5 ms above (its peak - 35 dB) from t - look on."""
    a = int(max(0.0, t - look) * SR)
    seg = x[a:int((t + look) * SR)]
    fr = len(seg) // 80
    if fr == 0:
        return None
    e = 20 * np.log10(np.sqrt((seg[:fr * 80].reshape(fr, 80) ** 2).mean(1)) + 1e-9)
    pk = 20 * np.log10(np.abs(x).max() + 1e-9)
    for i, v in enumerate(e):
        if v > pk - 35:
            return (a + i * 80) / SR
    return None


def sing(piece, rng, legato, hold):
    """One line sung from a piece: (audio, [(start, end)] per word from the audio's start). The piece's own silence
    is cut, the whole line stretched by [legato] (1 = as spoken), the last word held 2-3.2 times with a wobble when
    [hold]."""
    x = piece.audio()
    words = piece.words
    head = max(0.0, words[0][1] - 0.05)
    tail = words[-1][2] + 0.08
    x = x[int(head * SR):int(tail * SR)].copy()
    tt = [(w[1] - head, w[2] - head) for w in words]
    if legato > 1.02:
        x = dsp.stretch(x, legato)
        tt = [(a * legato, b * legato) for a, b in tt]
    # the voice's word times are early against its sound (the MP3's delay, where the voice puts a word's start: about
    # 120 ms for these voices): moved by where the line's sound truly starts, as songmaker's calibrate() does
    on = onset(x, tt[0][0])
    if on is not None:
        d = on - tt[0][0]
        tt = [(a + d, b + d) for a, b in tt]
    if hold:
        f = rng.uniform(2.0, 3.2)
        w0, w1 = tt[-1]
        s0 = int((w0 + 0.3 * (w1 - w0)) * SR)
        if s0 < len(x) - 512:
            held = dsp.vibrato(dsp.stretch(x[s0:], f), rate_hz=rng.uniform(4.8, 6.2), depth=rng.uniform(0.003, 0.007))
            x = np.concatenate([x[:s0], held])
            tt[-1] = (w0, s0 / SR + (w1 - s0 / SR) * f)
    fade = min(len(x), int(0.03 * SR))
    x[-fade:] *= np.linspace(1, 0, fade)
    return x.astype(np.float32), tt


def _warp(x, target):
    """[x] played to last [target] seconds at the same pitch (longer or shorter)."""
    f = target * SR / max(len(x), 1)
    n = int(target * SR)
    if len(x) < 2048 or abs(f - 1) < 0.02:
        y = np.asarray(x, np.float32)
    else:
        import torch
        import torchaudio
        n_fft, hop = 1024, 256
        win = torch.hann_window(n_fft)
        spec = torch.stft(torch.from_numpy(np.ascontiguousarray(x, dtype=np.float32)), n_fft, hop, window=win, return_complex=True)
        adv = torch.linspace(0, np.pi * hop, spec.shape[0])[..., None]
        y = torch.istft(torchaudio.functional.phase_vocoder(spec, 1.0 / f, adv), n_fft, hop, window=win, length=n).numpy()
    return np.pad(y, (0, max(0, n - len(y))))[:n].astype(np.float32)


def _note(x, target, semitones):
    """[x] at another pitch ([semitones]) and lasting [target] seconds."""
    r = 2.0 ** (semitones / 12.0)
    y = _warp(x, target * r)          # longer by r, then played r times as fast: the pitch goes up by r
    n = int(target * SR)
    return np.interp(np.arange(n) * r, np.arange(len(y)), y, right=0.0).astype(np.float32)


def sing_on_grid(piece, rng, beat, hold):
    """One line sung to the beat: every word starts on a half beat (as pop and Gulf songs mostly do), each on its own
    note (up to 3 semitones from the voice's own), the last one held for some of them. (audio, word times), the first
    word at 0."""
    x, tt = sing(piece, rng, 1.0, False)
    step = beat / 2
    rate = rng.uniform(1.0, 1.35)
    out, times = [], []
    at = 0.0
    for j, (a, b) in enumerate(tt):
        e = tt[j + 1][0] if j + 1 < len(tt) else b + 0.06
        seg = x[int(a * SR):int(e * SR)]
        d = len(seg) / SR
        if d < 0.03:
            times.append((at, at + 0.05))
            continue
        k = max(1, int(round(d * rate / step)))
        if j == len(tt) - 1 and hold:
            k += int(rng.integers(1, 4))
        y = _note(seg, k * step, float(rng.choice([-3, -2, 0, 0, 2, 3])))
        if j == len(tt) - 1 and hold:
            y = dsp.vibrato(y, rate_hz=rng.uniform(4.8, 6.2), depth=rng.uniform(0.003, 0.007))
        fade = min(len(y) // 4, int(0.008 * SR))
        y[:fade] *= np.linspace(0, 1, fade)
        y[-fade:] *= np.linspace(1, 0, fade)
        out.append(y)
        share = min(1.0, (b - a) / max(e - a, 1e-3))
        times.append((at, at + k * step * share))
        at += len(y) / SR
    return np.concatenate(out), times


# ---------------------------------------------------------------------------------------------- the band
def _saw(f, t):
    return 2.0 * ((f * t) % 1.0) - 1.0


def _pluck(f, dur, rng, bright=0.5):
    """A plucked string (decaying harmonics, the higher ones faster): an oud's or a guitar's note."""
    n = int(dur * SR)
    u = np.arange(n) / SR
    out = np.zeros(n)
    for h in range(1, 12):
        if f * h > 5000:
            break
        a = (bright ** (h - 1)) / h ** 0.5
        out += a * np.sin(2 * np.pi * f * h * u + rng.uniform(0, 6.28)) * np.exp(-u * (3.0 + 2.2 * h))
    att = np.minimum(1, u / 0.003)
    return out * att


def _string_line(f0, dur, rng):
    """A bowed string section's note: harmonics with vibrato, a violin-like body (400-3000 Hz), soft attack."""
    n = int(dur * SR)
    u = np.arange(n) / SR
    fv = f0 * (1 + 0.006 * np.sin(2 * np.pi * rng.uniform(5.0, 6.5) * u + rng.uniform(0, 6.28)))
    ph = 2 * np.pi * np.cumsum(fv) / SR
    v = sum(np.sin(h * ph) / h for h in range(1, 12))
    env = np.minimum(1, u / 0.12) * np.minimum(1, (dur - u) / 0.25)
    return v * env


def _lead(n, a, b, rng, root, beat, kind):
    """The tune an intro plays from [a] to [b] s, before anybody sings: phrases of a melody on bowed or plucked strings, or
    hummed ("ooh"). To the ear of the listener it is a voice the lyrics say nothing of."""
    y = np.zeros(n)
    scale = [0, 2, 3, 5, 7, 8, 10, 12]
    at, t = int(rng.integers(0, len(scale))), a
    while t < b - 0.4:
        end = min(b - rng.uniform(0.0, 0.6), t + rng.uniform(2.0, 6.0))
        while t < end - 0.15:
            d = min(beat * float(rng.choice([0.5, 0.5, 1.0, 1.0, 2.0])), end - t)
            at = int(np.clip(at + rng.integers(-2, 3), 0, len(scale) - 1))
            f = root * (2 if kind == "ooh" else 4) * 2 ** (scale[at] / 12)
            if kind == "pluck":
                x = _pluck(f, max(0.35, d), rng, bright=rng.uniform(0.4, 0.75))
            else:
                x = _string_line(f, max(0.2, d + 0.05), rng)
                if kind == "ooh":
                    x = dsp.bandpass(x, 450, 800, 2) + 0.6 * dsp.bandpass(x, 900, 1300, 2)
            s = int(t * SR)
            y[s:s + len(x)] += x[:n - s]
            t += d
        t += beat * float(rng.choice([0.5, 1.0, 2.0]))
    return dsp.bandpass(y, 300, 3500, 2)


def band(seconds, rng, style, gaps, sections, bpm=None):
    """A backing of [seconds]: style flags, the sung lines' gaps [(a, b)] (a string line answers in some of them),
    sections [(a, b, gain_db)]. [bpm]: the beat the singing keeps (None: its own, unrelated to the singing). Returns
    float32 at unit RMS."""
    n = int(seconds * SR)
    t = np.arange(n) / SR
    y = np.zeros(n)
    bpm = rng.uniform(72, 128) if bpm is None else bpm
    beat = 60.0 / bpm
    root = rng.uniform(98, 147)
    prog = [[0, 5, 7, 3], [0, 3, 5, 7], [0, 7, 5, 5], [0, 5, 3, 7]][rng.integers(0, 4)]
    bar = beat * 4
    # bass and chords
    for i in range(int(seconds / bar) + 1):
        s = int(i * bar * SR)
        L = min(int(bar * SR), n - s)
        if L <= 0:
            break
        f = root * 2 ** (prog[i % 4] / 12)
        tt = t[:L]
        y[s:s + L] += 0.30 * _saw(f / 2, tt) * np.exp(-tt * 0.6)
        y[s:s + L] += sum(0.07 * _saw(f * 2 ** (iv / 12) * 2, tt) for iv in (0, 4, 7)) * (0.6 + 0.4 * np.exp(-tt * 0.8))
    y = dsp.lowpass(y, 2500.0, 2)
    drums = np.zeros(n)
    for k in range(int(seconds / beat)):
        s = int(k * beat * SR)
        if s >= n:
            break
        L = min(int(0.25 * SR), n - s)
        kk = np.arange(L) / SR
        drums[s:s + L] += 0.9 * np.sin(2 * np.pi * (55 + 60 * np.exp(-kk * 30)) * kk) * np.exp(-kk * 18)
        if k % 2 == 1:
            L2 = min(int(0.15 * SR), n - s)
            drums[s:s + L2] += 0.35 * rng.standard_normal(L2) * np.exp(-np.arange(L2) / SR * 30)
        h = s + int(beat / 2 * SR)
        if h + 600 < n:
            drums[h:h + 600] += 0.12 * rng.standard_normal(600) * np.exp(-np.arange(600) / 120)
    y += drums
    if style.get("claps"):
        cl = np.zeros(n)
        pattern = [1, 3] if rng.random() < 0.6 else [1, 2.5, 3]
        for k in range(int(seconds / bar) + 1):
            for p in pattern:
                s = int((k * bar + p * beat) * SR)
                if s + 2400 >= n:
                    continue
                burst = rng.standard_normal(2400) * np.exp(-np.arange(2400) / SR * 40)
                for e in (0, int(0.008 * SR), int(0.017 * SR)):   # a clap is a few hands
                    cl[s + e:s + e + 2400 - e] += burst[:2400 - e] * 0.6
        y += (dsp.bandpass(cl, 700, 7000, 2) if style.get("grid") else dsp.bandpass(cl, 700, 3200, 2)) * 0.8
    if style.get("riq"):
        # a riq or a shaker: hiss on every half or quarter beat, some louder than others, the same pattern every bar
        rq = np.zeros(n)
        div = int(rng.choice([2, 4]))
        acc = rng.uniform(0.25, 1.0, 4 * div)
        L = int(0.07 * SR)
        env = np.exp(-np.arange(L) / SR * rng.uniform(35, 70)) * np.minimum(1, np.arange(L) / (0.003 * SR))
        k = 0
        while k * beat / div < seconds - 0.2:
            s = int((k * beat / div + rng.normal(0, 0.004)) * SR)
            if s >= 0:
                rq[s:s + L] += rng.standard_normal(L) * env * acc[k % (4 * div)]
            k += 1
        y += dsp.highpass(rq, rng.uniform(2500, 4500), 2) * rng.uniform(0.25, 0.7)
    if style.get("pluck"):
        pl = np.zeros(n)
        scale = [0, 3, 5, 7, 10, 12]
        step = beat / 2
        k = 0
        while k * step < seconds - 1:
            if rng.random() < 0.8:
                f = root * 2 * 2 ** (scale[rng.integers(0, len(scale))] / 12)
                s = int(k * step * SR)
                note = _pluck(f, min(0.6, seconds - k * step), rng, bright=rng.uniform(0.3, 0.7))
                pl[s:s + len(note)] += note[:n - s]
            k += 1
        y += dsp.bandpass(pl, 150, 4000, 1) * 0.5
    if style.get("strings", 0) > 0:
        st = np.zeros(n)
        for (a, b) in gaps:
            if b - a < 0.5 or rng.random() > style["strings"]:
                continue
            f0 = root * 4 * 2 ** (rng.integers(0, 8) / 12)
            d = b - a + rng.uniform(0.0, 0.6)  # (a fill often runs a little into the next line)
            s = int(max(0, a - rng.uniform(0.0, 0.3)) * SR)
            note = _string_line(f0, min(d, seconds - s / SR - 0.01), rng)
            st[s:s + len(note)] += note[:n - s]
        if style.get("strings_under"):
            # and a soft sustained line under some of the singing
            for i in range(int(seconds / bar)):
                if rng.random() < 0.3:
                    s = int(i * bar * SR)
                    note = _string_line(root * 2 * 2 ** (prog[i % 4] / 12), min(bar, seconds - i * bar - 0.01), rng) * 0.5
                    st[s:s + len(note)] += note[:n - s]
        st = dsp.bandpass(st, 400, 3000, 2)
        y += st / (dsp.rms(st) + 1e-9) * dsp.rms(y) * rng.uniform(0.35, 0.6)
    if style.get("ooh"):
        ld = np.zeros(n)
        stt = rng.uniform(2, 6)
        while stt < seconds - 2:
            d = rng.uniform(1.0, 3.0)
            s = int(stt * SR)
            L = min(int(d * SR), n - s)
            u = np.arange(L) / SR
            f = root * 2 * 2 ** (rng.integers(0, 8) / 12)
            fv = f * (1 + 0.012 * np.sin(2 * np.pi * 5.5 * u))
            ph = 2 * np.pi * np.cumsum(fv) / SR
            v = sum(np.sin(h * ph) / h ** 1.2 for h in range(1, 14))
            v = dsp.bandpass(v, 450, 800, 2) + 0.6 * dsp.bandpass(v, 900, 1300, 2)
            env = np.minimum(1, u / 0.08) * np.minimum(1, (d - u) / 0.2)
            ld[s:s + L] += v * env
            stt += d + rng.uniform(2.0, 8.0)
        y += ld / (np.std(ld) + 1e-9) * np.std(y) * 0.35
    if style.get("lead"):
        kind, a, b, g = style["lead"]
        ld = _lead(n, a, b, rng, root, beat, kind)
        on = ld[int(a * SR):int(b * SR)]
        y += ld / (dsp.rms(on) + 1e-9) * dsp.rms(y) * g
    for (a, b, g) in sections:
        s, e = int(a * SR), int(min(b, seconds) * SR)
        y[s:e] *= 10 ** (g / 20)
    return (y / (dsp.rms(y) + 1e-9)).astype(np.float32)


def room(x, rng, tail=0.35, wet=0.25):
    """A vocal's reverb: decaying noise as the room's answer."""
    L = int(tail * SR)
    ir = rng.standard_normal(L) * np.exp(-np.arange(L) / (tail * SR / 5))
    ir = ir / np.sqrt(np.sum(ir ** 2)) * wet
    ir[0] += 1.0
    return dsp.fftconv(x, ir).astype(np.float32)


# ---------------------------------------------------------------------------------------------- the song
class Song:
    def __init__(self, name, voice, band_, lines, duration, lang, info):
        self.name = name
        self.voice = voice      # the singing alone (float32, 16 kHz)
        self.band = band_       # the band alone, unit RMS
        self.lines = lines      # [{"start", "end", "words": [(s, e)], "piece": index}] in song time (s)
        self.duration = duration
        self.lang = lang
        self.info = info

    def mix(self, vocal_db):
        """The voice [vocal_db] dB over the band (the voice's RMS where it sings against the band's)."""
        v = self.voice
        act = np.abs(v) > 1e-3
        v_rms = np.sqrt(np.mean(v[act] ** 2)) + 1e-9 if act.any() else 1e-3
        m = v + self.band * v_rms / (10 ** (vocal_db / 20.0))
        return (m / (np.abs(m).max() + 1e-9) * 0.89).astype(np.float32)


def compose(voice_pieces, rng, name, lang, grid=False, intro=None):
    """A song from one voice's pieces: intro, verse, chorus, break, verse, chorus, (bridge), chorus. [grid] (beta 15):
    sung to the band's beat, as real songs are: every line starts on a beat, one or two bars after the one before, every
    word on a half beat. What beats together repeats together, so the lyrics fit the sound almost as well a beat, a bar or
    a line away: the hard case that the free singing of the other sets does not have. [intro] (beta 16): how long nobody
    sings at first (s, from and to), with a tune playing most of the time and the band growing: Arabic songs often begin so,
    and up to beta 15 no set had more than 16 s of it."""
    pool = list(range(len(voice_pieces)))
    rng.shuffle(pool)
    n_chorus = int(rng.integers(2, 4))
    n_verse = int(rng.integers(3, 5))
    chorus = pool[:n_chorus]
    verses = [pool[n_chorus + i * n_verse:n_chorus + (i + 1) * n_verse] for i in range(2)]
    verses = [v for v in verses if v] or [pool[:n_verse]]
    plan = [("intro", None)]
    plan += [("line", p) for p in verses[0]]
    plan += [("line", p) for p in chorus] * 2 if rng.random() < 0.5 else [("line", p) for p in chorus]
    plan += [("break", None)]
    if len(verses) > 1:
        plan += [("line", p) for p in verses[1]]
    plan += [("line", p) for p in chorus]
    if rng.random() < 0.5:
        plan += [("break", None)] + [("line", p) for p in chorus]
    legato = rng.uniform(1.0, 1.45)
    bpm = float(rng.uniform(72, 128)) if grid else None
    beat = 60.0 / bpm if grid else None
    sung = {}
    pieces_at = []
    lines = []
    gaps = []
    t = rng.uniform(6.0, 16.0) if intro is None else rng.uniform(*intro)  # intro
    sections = []
    prev_end = None
    for kind, p in plan:
        if kind == "intro":
            continue
        if kind == "break":
            t += rng.uniform(4.0, 10.0)
            continue
        if p not in sung:
            if grid:
                sung[p] = sing_on_grid(voice_pieces[p], rng, beat, hold=rng.random() < 0.6) + (float(rng.choice([0.0, 0.0, 0.5, 1.0])) * beat,)
            else:
                sung[p] = sing(voice_pieces[p], rng, legato * rng.uniform(0.95, 1.08), hold=rng.random() < 0.7)
        x, tt = sung[p][:2]
        if grid:
            # the next half bar that leaves a breath after the line before, and the line's own place in it
            half = 2 * beat
            t = math.ceil(t / half) * half + sung[p][2] + float(rng.normal(0, 0.012))
        if prev_end is not None and t - prev_end > 0.2:
            gaps.append((prev_end, t))
        pieces_at.append((t, x, rng.uniform(-2.0, 2.0)))
        words = [(round(t + a, 3), round(t + b, 3)) for a, b in tt]
        lines.append({"start": words[0][0], "end": words[-1][1], "words": words, "piece": int(p),
                      "chorus": p in chorus})
        prev_end = t + len(x) / SR
        t = prev_end + (rng.uniform(0.12, 0.3) if rng.random() < 0.2 else rng.uniform(0.35, 1.6))
    duration = t + rng.uniform(4.0, 10.0)
    n = int(duration * SR)
    vox = np.zeros(n + SR, dtype=np.float32)
    for at, x, g in pieces_at:
        s = int(at * SR)
        vox[s:s + len(x)] += x * 10 ** (g / 20)
    vox = room(vox, rng, tail=rng.uniform(0.25, 0.6), wet=rng.uniform(0.15, 0.35))[:n]
    # louder band in the choruses
    for ln in lines:
        if ln["chorus"]:
            sections.append((ln["start"] - 0.3, ln["end"] + 0.5, rng.uniform(0.5, 2.5)))
    style = {
        "claps": rng.random() < 0.6,
        "pluck": rng.random() < 0.6,
        "strings": float(rng.choice([0.0, 0.3, 0.6, 0.85])),
        "strings_under": rng.random() < 0.4,
        "ooh": rng.random() < 0.5,
    }
    if grid:
        style["grid"] = True
        style["riq"] = rng.random() < 0.65
    if intro is not None:
        first = lines[0]["start"]
        if rng.random() < 0.85:
            style["lead"] = (str(rng.choice(["strings", "pluck", "ooh"], p=[0.45, 0.35, 0.2])), float(rng.uniform(0.5, 6.0)),
                             first - float(rng.uniform(0.0, 1.5)), float(rng.uniform(0.4, 1.0)))
        if rng.random() < 0.6:
            sections.append((0.0, first * float(rng.uniform(0.3, 0.9)), -float(rng.uniform(2.0, 8.0))))
    bd = band(duration, rng, style, gaps, sections, bpm)[:n]
    info = {"style": style, "legato": round(legato, 2), "lines": len(lines), "bpm": None if bpm is None else round(bpm, 1)}
    return Song(name, vox, bd, lines, duration, lang, info)


def prerendered():
    """The songs songmaker already rendered (a mix only, with their truth): (name, mix, lines)."""
    out = []
    for name, wav, truth in [
        ("e2e-ar", r"D:\k2501-work\tmp\e2e16\song-ar.wav", r"D:\k2501-work\tmp\e2e16\song-ar.truth.json"),
        ("e2e-en", r"D:\k2501-work\tmp\e2e16\song-en.wav", r"D:\k2501-work\tmp\e2e16\song-en.truth.json"),
    ]:
        if not (os.path.isfile(wav) and os.path.isfile(truth)):
            continue
        with open(truth, encoding="utf-8") as fh:
            j = json.load(fh)
        lines = []
        for tr in j["truth"]:
            if not tr:
                continue
            ws = [tuple(w) for w in tr if w]
            if not ws:
                continue
            lines.append({"start": ws[0][0], "end": ws[-1][1], "words": [(round(a, 3), round(b, 3)) for a, b in ws],
                          "piece": -1, "chorus": False})
        out.append((name, dsp.read_wav(wav), lines))
    amaken = os.path.join(CACHE, "test", "amaken82.wav")
    if os.path.isfile(amaken) and os.path.isfile(amaken + ".truth.json"):
        with open(amaken + ".truth.json", encoding="utf-8") as fh:
            j = json.load(fh)
        starts = [s for s in j["truth"] if s is not None]
        x = dsp.read_wav(amaken) if amaken.endswith(".wav") else dsp.decode(amaken)
        lines = []
        for i, s in enumerate(starts):
            nxt = starts[i + 1] if i + 1 < len(starts) else s + 4.0
            lines.append({"start": float(s), "end": float(min(nxt - 0.3, s + 6.0)), "words": None, "piece": -1,
                          "chorus": False})
        out.append(("amaken", x, lines))
    return out
