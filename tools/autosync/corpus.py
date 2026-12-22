"""The auto-sync harness's test set: cabin renderings of test songs, each with the lyrics a source would give, the
position the app would read every second, the true offset and the offset the app holds now.

    python corpus.py --out D:\\k2501-work\\tmp\\v2\\scratch\\autosync\\cases --cases 300 --seed 7

Writes case_NNN.wav (16 kHz mono 16-bit, what the microphone hears from the moment listening starts) and
case_NNN.json. Sign convention as the app's: lyric time = heard song time + offset. Nothing is written into the
repository; no lyric text goes into the JSON (lines are "x").
"""
import argparse
import glob
import json
import math
import os
import sys

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

import cabin  # noqa: E402
import compose  # noqa: E402
import dsp  # noqa: E402
from dsp import SR  # noqa: E402

LISTEN_S = 150.0  # what a case holds at most (the new detector listens up to 150 s)


def _grid_song(args):
    voice, k, seed, intro = args
    plist = compose.pieces()[voice]
    lang = "ar" if voice.startswith("ar") else "en"
    return compose.compose(plist, np.random.default_rng(seed), "%s-%d" % (voice.split("-")[2].replace("Neural", ""), k), lang, True, intro)


def make_songs(rng, per_voice, grid=False, workers=6, intro=None):
    by_voice = compose.pieces()
    songs = []
    if grid:   # (each song from its own seed, several at once: singing to a beat takes the phase vocoder word by word)
        jobs = [(v, k, int(rng.integers(0, 2 ** 31)), intro) for v, pl in sorted(by_voice.items()) if len(pl) >= 8
                for k in range(per_voice.get(v, 0))]
        from concurrent.futures import ProcessPoolExecutor
        with ProcessPoolExecutor(workers) as ex:
            return list(ex.map(_grid_song, jobs)), by_voice
    for voice, plist in sorted(by_voice.items()):
        if len(plist) < 8:
            continue
        lang = "ar" if voice.startswith("ar") else "en"
        for k in range(per_voice.get(voice, 0)):
            s = compose.compose(plist, rng, "%s-%d" % (voice.split("-")[2].replace("Neural", ""), k), lang, grid, intro)
            songs.append(s)
    return songs, by_voice


def talkers(by_voice, rng, singer=None, k=30):
    """Other people's speech for the chatter: pieces of the other voices and test_align's spoken lines."""
    xs = []
    for v, plist in by_voice.items():
        if v == singer:
            continue
        for p in plist[:12]:
            xs.append(p.audio())
    for f in sorted(glob.glob(os.path.join(compose.CACHE, "test", "*.mp3")))[:20]:
        try:
            xs.append(dsp.decode(f))
        except Exception:
            pass
    rng.shuffle(xs)
    return xs[:k]


def clock(rng, kind, seconds, p0_ms):
    """The heard position at every poll (each second from 0.35 s): [(mic sample, heard ms)], and its mean error."""
    polls = []
    errs = []
    e0 = 0.0
    if kind == "module":
        e0 = rng.uniform(-500, 500)       # the module's whole seconds: "somewhere in that second"
    elif kind == "naghm":
        e0 = rng.normal(0, 40)
    w = 0.0
    t = 0.35
    while t < seconds:
        if kind == "naghm":
            w += rng.normal(0, 35)        # Naghm's reports and the link's latency
            if abs(w) > 120:              # BtMusic.adoptPhone sets the clock again past 120 ms
                w = rng.normal(0, 25)
        elif kind == "module":
            w += rng.normal(0, 4)          # the unit's clock against the phone's
        e = e0 + w
        errs.append(e)
        polls.append([int(round(t * SR)), int(round(p0_ms + t * 1000 + e))])
        t += 1.0
    return polls, float(np.mean(errs[:60])) if errs else 0.0


def lyric_lines(lines, shift_ms, kind, rng, err_s=0.25):
    out = []
    for ln in lines:
        if kind == "words" and ln["words"]:
            ws = [int(round(a * 1000 + shift_ms + rng.normal(0, 30))) for a, _ in ln["words"]]
            es = [int(round(b * 1000 + shift_ms + rng.normal(0, 30))) for _, b in ln["words"]]
            ws = [int(v) for v in np.maximum.accumulate(ws)]
            ms = ws[0]
            out.append({"ms": ms, "endMs": max(es[-1], ws[-1] + 100), "words": ws, "ends": es, "text": "x"})
        else:
            ms = int(round(ln["start"] * 1000 + shift_ms + rng.uniform(-err_s, err_s) * 1000))
            out.append({"ms": ms, "endMs": -1, "words": None, "ends": None, "text": "x"})
    out = [l for l in out if l["ms"] >= 0]
    out.sort(key=lambda l: l["ms"])
    return out


_SONGS = {}


def _song(out, name):
    """A composed song saved by main() (each worker keeps the ones it has read)."""
    s = _SONGS.get(name)
    if s is None:
        z = np.load(os.path.join(out, "songs", name + ".npz"))
        with open(os.path.join(out, "songs", name + ".json"), encoding="utf-8") as fh:
            j = json.load(fh)
        s = (z["voice"], z["band"], j)
        _SONGS.clear()  # (one at a time: they are big)
        _SONGS[name] = s
    return s


_TALK = []


def make_case(args):
    out, seed, i, entry = args
    rng = np.random.default_rng([seed, i])
    if not _TALK:
        z = np.load(os.path.join(out, "songs", "talk.npz"))
        _TALK.extend(z[k] for k in sorted(z.files))
    src, name = entry
    if src == "c":
        voice, band_, j = _song(out, name)
        vocal_db = float(rng.uniform(-6.0, 3.0))
        song = compose.Song(name, voice, band_, j["lines"], j["duration"], j["lang"], j["info"])
        mix = song.mix(vocal_db)
        lines, duration, lang, info = song.lines, song.duration, song.lang, song.info
    else:
        pre = {p[0]: p for p in compose.prerendered()}
        _, mix, lines = pre[name]
        duration = len(mix) / SR
        vocal_db, lang, info = None, ("en" if name.endswith("en") else "ar"), {}
    # where listening starts: at the song's start (always with --intro), or anywhere (the screen opened late, a second play)
    if os.environ.get("AUTOSYNC_INTRO") or rng.random() < 0.4 or duration < 80:
        p0 = float(rng.uniform(0.0, 3.0))
    else:
        p0 = float(rng.uniform(8.0, max(9.0, duration - 70.0)))
    listen = float(os.environ.get("AUTOSYNC_LISTEN_S", LISTEN_S))
    seconds = min(listen, duration - p0)
    if seconds < 30:
        p0, seconds = 0.0, min(listen, duration)
    u = rng.random()
    snr = float(rng.uniform(0, 12)) if u < 0.8 else (float(rng.uniform(-3, 0)) if u < 0.9 else float(rng.uniform(12, 16)))
    level = float(rng.uniform(-37, -26))
    road = str(rng.choice(["motorway", "city", "idle"], p=[0.5, 0.35, 0.15]))
    fan_snr = float(rng.uniform(8, 25)) if rng.random() < 0.7 else None
    chatter_db = float(rng.uniform(3, 12)) if rng.random() < 0.2 else None
    clk = str(rng.choice(["naghm", "module", "local"], p=[0.4, 0.3, 0.3]))
    kind = "words" if (lines and lines[0]["words"] and rng.random() < 0.5) else "lines"
    # the offsets: right already (35 %), off (50 %), a little off (15 %)
    c = rng.random()
    if c < 0.35:
        cat = "right"
        true = 0.0 if rng.random() < 0.6 else float(rng.choice([-1, 1]) * rng.uniform(300, 4000))
        cur = true
    elif c < 0.85:
        cat = "off"
        cur = 0.0 if rng.random() < 0.7 else float(rng.choice([-1, 1]) * rng.uniform(300, 3000))
        d = float(rng.choice([-1, 1]) * math.exp(rng.uniform(math.log(300), math.log(6000))))
        true = float(np.clip(cur + d, -7500, 7500))
    else:
        cat = "slight"
        cur = 0.0 if rng.random() < 0.7 else float(rng.choice([-1, 1]) * rng.uniform(300, 3000))
        true = cur + float(rng.choice([-1, 1]) * rng.uniform(100, 300))
    polls, mean_e = clock(rng, clk, seconds, p0 * 1000)
    shift = true + mean_e   # lyric time = true song time + shift; heard = true + e: offset = shift - e
    ly = lyric_lines(lines, shift, kind, rng)
    music = mix[int(p0 * SR):int((p0 + seconds) * SR)]
    mic = cabin.render(music, rng, snr, level, kind=road, fan_snr=fan_snr, chatter_db=chatter_db, talk=_TALK)
    cid = "case_%03d" % i
    dsp.write_wav(os.path.join(out, cid + ".wav"), mic)
    meta = {
        "id": cid, "song": name, "src": src, "lang": lang, "p0_ms": int(p0 * 1000), "seconds": round(seconds, 2),
        "snr_db": round(snr, 2), "vocal_db": None if vocal_db is None else round(vocal_db, 2),
        "level_dbfs": round(level, 2), "road": road, "fan_snr": fan_snr, "chatter_db": chatter_db,
        "clock": clk, "lyrics_kind": kind, "category": cat, "true_offset_ms": int(round(true)),
        "cur_offset_ms": int(round(cur)), "polls": polls, "lines": ly, "song_info": info,
        # (for checks only: where the singing truly is during this case, in the case's mic seconds)
        "sung": [[round(l["start"] - p0, 3), round(l["end"] - p0, 3)] for l in lines
                 if l["end"] > p0 and l["start"] < p0 + seconds],
    }
    with open(os.path.join(out, cid + ".json"), "w", encoding="utf-8") as fh:
        json.dump(meta, fh, default=lambda o: o.item() if hasattr(o, "item") else str(o))
    return "%s %s %s snr %.1f %s %s true %d cur %d" % (cid, name, cat, snr, clk, kind, true, cur)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    ap.add_argument("--cases", type=int, default=300)
    ap.add_argument("--seed", type=int, default=7)
    ap.add_argument("--songs-per-voice", type=int, default=5)
    ap.add_argument("--workers", type=int, default=6)
    ap.add_argument("--grid", action="store_true", help="songs sung to the band's beat (compose.py), none of the prerendered ones")
    ap.add_argument("--listen", type=float, default=LISTEN_S, help="seconds a case holds at most")
    ap.add_argument("--intro", type=float, nargs=2, metavar=("FROM", "TO"), help="songs where nobody sings for so many seconds, heard from their start (none of the prerendered ones)")
    a = ap.parse_args()
    os.environ["AUTOSYNC_LISTEN_S"] = str(a.listen)   # (the workers read it)
    os.environ["AUTOSYNC_INTRO"] = "1" if a.intro else ""
    os.makedirs(os.path.join(a.out, "songs"), exist_ok=True)
    rng = np.random.default_rng(a.seed)
    per_voice = {"ar-SA-HamedNeural": a.songs_per_voice + 2, "en-US-JennyNeural": a.songs_per_voice,
                 "en-US-GuyNeural": a.songs_per_voice}
    songs, by_voice = make_songs(rng, per_voice, a.grid, a.workers, tuple(a.intro) if a.intro else None)
    for s in songs:
        np.savez(os.path.join(a.out, "songs", s.name + ".npz"), voice=s.voice, band=s.band)
        with open(os.path.join(a.out, "songs", s.name + ".json"), "w", encoding="utf-8") as fh:
            json.dump({"lines": s.lines, "duration": s.duration, "lang": s.lang, "info": s.info}, fh,
                      default=lambda o: o.item() if hasattr(o, "item") else str(o))
    pre = [] if a.grid or a.intro else compose.prerendered()
    talk = talkers(by_voice, rng)
    np.savez(os.path.join(a.out, "songs", "talk.npz"), **{"t%02d" % k: x for k, x in enumerate(talk)})
    print("songs: %d composed, %d prerendered" % (len(songs), len(pre)), flush=True)
    pool = [("c", s.name) for s in songs] + [("p", p[0]) for p in pre]
    entries = [pool[i % len(pool)] if i < len(pool) else pool[int(rng.integers(0, len(pool)))] for i in range(a.cases)]
    # (cases of the same song together: a worker reads each song once)
    order = sorted(range(a.cases), key=lambda i: entries[i][1])
    from concurrent.futures import ProcessPoolExecutor
    with ProcessPoolExecutor(a.workers) as ex:
        for line in ex.map(make_case, [(a.out, a.seed, i, entries[i]) for i in order], chunksize=4):
            print(line, flush=True)


if __name__ == "__main__":
    main()
