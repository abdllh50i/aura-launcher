"""Small signal helpers for the auto-sync harness (numpy only: the lyrics venv has no scipy).

Filters are zero-phase FFT masks over the whole signal (the harness renders a minute or two at a time), noise is shaped
in the frequency domain. Nothing here is a recording: every sound is generated.
"""
import numpy as np

SR = 16000


def fft_filter(x, gain_fn):
    """[x] through a zero-phase filter whose magnitude at f Hz is gain_fn(f) (an array function)."""
    x = np.asarray(x, np.float64)
    n = len(x)
    if n == 0:
        return x
    m = 1 << int(np.ceil(np.log2(n + 1)))
    X = np.fft.rfft(x, m)
    f = np.fft.rfftfreq(m, 1.0 / SR)
    X *= gain_fn(f)
    return np.fft.irfft(X, m)[:n]


def butter_mag(f, fc, order, kind):
    """The magnitude of a Butterworth response (low or high) at f."""
    f = np.maximum(f, 1e-6)
    r = (f / fc) if kind == "low" else (fc / f)
    return 1.0 / np.sqrt(1.0 + r ** (2 * order))


def lowpass(x, fc, order=4):
    return fft_filter(x, lambda f: butter_mag(f, fc, order, "low"))


def highpass(x, fc, order=4):
    return fft_filter(x, lambda f: butter_mag(f, fc, order, "high"))


def bandpass(x, lo, hi, order=2):
    return fft_filter(x, lambda f: butter_mag(f, hi, order, "low") * butter_mag(f, lo, order, "high"))


def peak_eq(f, fc, gain_db, q):
    """A resonance (or dip) of gain_db at fc, about fc/q wide (magnitude only)."""
    g = 10 ** (gain_db / 20.0)
    bw = fc / q
    w = 1.0 / (1.0 + ((f - fc) / (bw / 2.0)) ** 2)
    return 1.0 + (g - 1.0) * w


def pink(n, rng):
    w = rng.standard_normal(n)
    f = np.fft.rfftfreq(n, 1.0 / SR)
    s = np.fft.rfft(w)
    s[1:] /= np.sqrt(f[1:])
    s[0] = 0
    y = np.fft.irfft(s, n)
    return y / (np.std(y) + 1e-12)


def brown(n, rng):
    y = np.cumsum(rng.standard_normal(n))
    y = highpass(y, 15, 2)
    return y / (np.std(y) + 1e-12)


def slow_mod(n, rng, rate=0.5, depth_db=3.0):
    """A slow random gain (road surface, wind gusts)."""
    k = max(4, int(n / SR * rate) + 4)
    pts = rng.standard_normal(k) * depth_db
    g = np.interp(np.linspace(0, k - 1, n), np.arange(k), pts)
    return 10 ** (g / 20)


def engine(n, rng, rpm=(1800, 2400), cyl=4, harmonics=10, jitter=0.01):
    """Engine orders: the firing frequency and its harmonics, the rpm drifting slowly."""
    k = max(4, int(n / SR / 3) + 4)
    r = np.interp(np.linspace(0, k - 1, n), np.arange(k), rng.uniform(rpm[0], rpm[1], k))
    f0 = r / 60 * cyl / 2
    f0 = f0 * (1 + jitter * lowpass(rng.standard_normal(n), 20, 2) * 5)
    ph = 2 * np.pi * np.cumsum(f0) / SR
    y = np.zeros(n)
    for h in range(1, harmonics + 1):
        y += np.sin(h * ph + rng.uniform(0, 2 * np.pi)) / h ** 1.2
    return y / (np.std(y) + 1e-12)


def rms(x):
    return float(np.sqrt(np.mean(np.asarray(x, np.float64) ** 2)) + 1e-12)


def db(x):
    return 20 * np.log10(rms(x))


def fftconv(x, h):
    n = len(x) + len(h) - 1
    m = 1 << int(np.ceil(np.log2(n)))
    y = np.fft.irfft(np.fft.rfft(x, m) * np.fft.rfft(h, m), m)[:len(x)]
    return y


def stretch(x, factor):
    """[x] played [factor] times as long at the same pitch (a phase vocoder, torchaudio's)."""
    import torch
    import torchaudio
    if factor <= 1.01 or len(x) < 2048:
        return np.asarray(x, np.float32)
    n_fft, hop = 1024, 256
    t = torch.from_numpy(np.ascontiguousarray(x, dtype=np.float32))
    win = torch.hann_window(n_fft)
    spec = torch.stft(t, n_fft, hop, window=win, return_complex=True)
    phase_adv = torch.linspace(0, np.pi * hop, spec.shape[0])[..., None]
    out = torchaudio.functional.phase_vocoder(spec, 1.0 / factor, phase_adv)
    y = torch.istft(out, n_fft, hop, window=win, length=int(len(x) * factor))
    return y.numpy().astype(np.float32)


def vibrato(x, rate_hz=5.5, depth=0.004):
    n = len(x)
    t = np.arange(n) / SR
    pos = np.arange(n) + depth * SR / (2 * np.pi * rate_hz) * np.sin(2 * np.pi * rate_hz * t)
    return np.interp(np.clip(pos, 0, n - 1), np.arange(n), x).astype(np.float32)


def read_wav(path):
    import wave
    with wave.open(path, "rb") as w:
        assert w.getsampwidth() == 2 and w.getnchannels() == 1, path
        sr = w.getframerate()
        a = np.frombuffer(w.readframes(w.getnframes()), dtype="<i2").astype(np.float32) / 32768.0
    if sr != SR:
        raise ValueError("%s: %d Hz" % (path, sr))
    return a


def write_wav(path, x):
    import wave
    y = np.clip(np.round(np.asarray(x, np.float64) * 32767.0), -32768, 32767).astype("<i2")
    with wave.open(path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes(y.tobytes())


def decode(path):
    """An mp3 (or any file ffmpeg reads) at 16 kHz mono, as faster_whisper decodes it."""
    from faster_whisper import decode_audio
    return decode_audio(path, sampling_rate=SR).astype(np.float32)
