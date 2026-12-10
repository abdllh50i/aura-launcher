"""What the head unit's microphone hears in the cabin: the song from the car's speakers (their bass boost, the cabin's
short echo), road noise (rumble, tyre roar, wind, the engine), the air conditioning's fan, sometimes people talking,
the small microphone's band, a quiet capture level and 16-bit samples. All synthesised (after voice-test's sounds.py).
"""
import numpy as np

import dsp
from dsp import SR


def road(n, rng, kind):
    if kind == "idle":
        eng = dsp.engine(n, rng, rpm=(700, 850), harmonics=14) * 0.6
        hum = dsp.bandpass(dsp.pink(n, rng), 60, 400, 2) * 0.4
        return eng + hum
    fast = kind == "motorway"
    rumble = dsp.lowpass(dsp.brown(n, rng), 160 if fast else 120, 4) * (1.0 if fast else 0.7) * dsp.slow_mod(n, rng, 0.4, 3)
    # (the tyres' roar: the 100-300 Hz hump and some of it above)
    hump = dsp.bandpass(dsp.pink(n, rng), 100, 300, 2) * (0.6 if fast else 0.35) * dsp.slow_mod(n, rng, 0.5, 2)
    roar = dsp.bandpass(dsp.pink(n, rng), 300, 1600, 2) * (0.35 if fast else 0.18) * dsp.slow_mod(n, rng, 0.8, 3)
    wind = dsp.highpass(dsp.pink(n, rng), 1200, 2) * (0.10 if fast else 0.03) * dsp.slow_mod(n, rng, 0.3, 4)
    eng = dsp.engine(n, rng, rpm=(2000, 2600) if fast else (1200, 2200), harmonics=12) * (0.25 if fast else 0.3)
    y = rumble + hump + roar + wind + eng
    if not fast:  # traffic passing by
        for _ in range(int(n / SR / 8)):
            L = int(rng.uniform(2, 5) * SR)
            if L >= n:
                continue
            s = int(rng.uniform(0, n - L))
            y[s:s + L] += dsp.bandpass(dsp.pink(L, rng), 80, 3000, 2) * np.hanning(L) * rng.uniform(0.2, 0.6)
    return y


def fan(n, rng):
    """The air conditioning: a broad hiss, a little blade tone."""
    hiss = dsp.bandpass(dsp.pink(n, rng), 150, 5000, 2) * dsp.slow_mod(n, rng, 0.2, 1.0)
    blade = np.sin(2 * np.pi * rng.uniform(150, 220) * np.arange(n) / SR) * 0.05
    return hiss + blade


def cabin_ir(rng):
    """A small car's impulse response: direct sound, a few early reflections, a short tail."""
    rt60 = rng.uniform(0.06, 0.15)
    n = int(rt60 * SR)
    t = np.arange(n) / SR
    ir = rng.standard_normal(n) * np.exp(-6.9 * t / rt60) * 0.25
    ir = dsp.lowpass(ir, 6000, 2)
    ir[0] = 1.0
    for _ in range(4):
        d = int(rng.uniform(0.001, 0.006) * SR)
        ir[d] += rng.uniform(0.2, 0.5) * rng.choice([-1, 1])
    return ir / np.sqrt(np.sum(ir ** 2))


def speakers(x, rng):
    """The car's speakers and their settings: a bass boost, a resonance or a dip in the middle, softer highs."""
    boost = rng.uniform(3, 9)
    f1 = rng.uniform(300, 2500)
    g1 = rng.uniform(-5, 4)
    hi = rng.uniform(5000, 9000)

    def gain(f):
        return (1 + (10 ** (boost / 20) - 1) * dsp.butter_mag(f, 120, 2, "low")) * dsp.peak_eq(f, f1, g1, 1.5) * \
            dsp.butter_mag(f, hi, 2, "low") * dsp.butter_mag(f, 45, 2, "high")
    return dsp.fft_filter(x, gain)


def chatter(n, rng, talk, active_rms):
    """People talking: other voices' pieces at random times, [active_rms] while they talk. [talk]: [audio]."""
    y = np.zeros(n)
    t = rng.uniform(0.5, 6.0)
    while t < n / SR - 1.0 and talk:
        x = talk[int(rng.integers(0, len(talk)))]
        x = x[:min(len(x), n - int(t * SR))]
        s = int(t * SR)
        g = active_rms / (dsp.rms(x[np.abs(x) > 1e-3]) if np.any(np.abs(x) > 1e-3) else 1.0)
        y[s:s + len(x)] += x * g
        t += len(x) / SR + rng.uniform(0.3, 1.2) if rng.random() < 0.6 else len(x) / SR + rng.uniform(3.0, 12.0)
    return y


def render(music, rng, snr_db, level_dbfs, kind="motorway", fan_snr=None, chatter_db=None, talk=None, mic_lp=None):
    """The microphone's signal for [music] (float, 16 kHz, as the song plays): road noise [snr_db] under the music
    (broadband RMS), the fan [fan_snr] dB under it (None: off), people talking [chatter_db] dB under it (None: none),
    then the microphone's band and a capture at [level_dbfs]. Returns float in [-1, 1] (16-bit when written)."""
    n = len(music)
    x = speakers(music, rng)
    x = dsp.fftconv(x, cabin_ir(rng))
    m = dsp.rms(x)
    noise = road(n, rng, kind)
    y = x + noise / dsp.rms(noise) * m / 10 ** (snr_db / 20.0)
    if fan_snr is not None:
        f = fan(n, rng)
        y += f / dsp.rms(f) * m / 10 ** (fan_snr / 20.0)
    if chatter_db is not None and talk:
        y += dsp.fftconv(chatter(n, rng, talk, m / 10 ** (chatter_db / 20.0)), cabin_ir(rng))
    lp = mic_lp or rng.uniform(3800, 7200)
    y = dsp.fft_filter(y, lambda f: dsp.butter_mag(f, lp, 2, "low") * dsp.butter_mag(f, 90, 2, "high"))
    y = y / dsp.rms(y) * 10 ** (level_dbfs / 20.0)
    y += rng.standard_normal(n) * 10 ** (-90 / 20.0)  # (the converter's own floor)
    return np.clip(y, -1, 1)
