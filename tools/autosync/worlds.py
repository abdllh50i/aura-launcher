"""Worlds over the cabin renderings (beta 15): what decides how far a song's lyrics are off is the Bluetooth delay's error
and the lyrics' own, and neither is in the microphone's sound. So every rendering of corpus.py serves for any of them: this
writes, for each case and for both kinds of lyrics (word-timed, an LRC), its lines as the app gets them with the truth at
offset 0, and draws the songs' own errors and the delays they are heard with:

  singles   one song each: the delay known (its error a few hundredths) or not (as on his car: up to a second);
  drives    six songs one after the other in one car: the delay is wrong at first and the same for all of them.

AutoSyncWorldsTest runs them through the app's own Kotlin, beta 14's rule and beta 15's, and counts the seconds of each
song's first minute with the shown lyrics more than 0.3 s off. No sound, no names and no lyric text go in: a word is
written with as many letters as it has, "s" where it hisses and "a" elsewhere (all that is asked of the text).

    python worlds.py --cases D:\\...\\cases_f --out D:\\...\\worlds_f.json --seed 1
"""
import argparse
import glob
import json
import os
import sys

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import compose  # noqa: E402

VOICES = {"Hamed": "ar-SA-HamedNeural", "Jenny": "en-US-JennyNeural", "Guy": "en-US-GuyNeural"}
HISS_AR, HISS_LATIN = "سصشزثج", "szxj"
# the lyrics' own error: near nothing (share, sd), off on their own (share, Laplace's scale), anywhere within 4 s
OWN = {"words": (0.78, 70.0, 0.17, 1000.0), "lines": (0.55, 160.0, 0.37, 1000.0)}


def masked(word):
    """[word] with nothing left of it but its length and where it hisses."""
    ls = [c.lower() for c in word if c.isalpha() and c != "ـ"]
    out = []
    for i, c in enumerate(ls):
        soft = c == "c" and i + 1 < len(ls) and ls[i + 1] in "ehiy"
        out.append("s" if c in HISS_AR or c in HISS_LATIN or soft else "a")
    return "".join(out) or "a"


def truth(folder, meta, pieces, cache={}):
    key = (folder, meta["song"])
    if key not in cache:
        if meta["src"] == "c":
            j = json.load(open(os.path.join(folder, "songs", meta["song"] + ".json"), encoding="utf-8"))
            pl = pieces[VOICES[meta["song"].split("-")[0]]]
            cache[key] = [dict(start=l["start"], words=l["words"], text=[masked(w[0]) for w in pl[l["piece"]].words]) for l in j["lines"]]
        else:
            pre = {p[0]: p for p in compose.prerendered()}
            cache[key] = [dict(start=l["start"], words=l["words"], text=None) for l in pre[meta["song"]][2]]
    return cache[key]


def lines_of(song, kind, rng, shift):
    """The song's lines as LyricsEngine.toLines gives them (each word's start, and after the last one its end; an end of
    its own only where a word stops before the next), jittered as sources are: a word by 30 ms, an LRC's line by up to 250."""
    out = []
    for ln in song:
        if kind == "lines":
            out.append({"ms": int(round(ln["start"] * 1000 + shift + rng.uniform(-250, 250))), "text": "a a a"})
            continue
        if not ln["words"]:
            return None
        s = np.maximum.accumulate([a * 1000 + shift + rng.normal(0, 30) for a, _ in ln["words"]]).round().astype(int).tolist()
        e = [int(round(b * 1000 + shift + rng.normal(0, 30))) for _, b in ln["words"]]
        e = [max(a + 40, b) for a, b in zip(s, e)]
        last = max(s[-1] + 50, e[-1])
        e = [-1 if j + 1 < len(s) and e[j] >= s[j + 1] - 15 else e[j] for j in range(len(s))]
        out.append({"ms": s[0], "endMs": last, "words": s + [last], "ends": e, "text": " ".join(ln["text"] or ["a"] * len(s))})
    return sorted(out, key=lambda l: l["ms"])


def own_error(kind, rng):
    near, sd, off, scale = OWN[kind]
    u = rng.random()
    if u < near:
        return float(rng.normal(0, sd))
    if u < near + off:
        return float(np.clip(rng.laplace(0, scale), -3900, 3900))
    return float(rng.uniform(-3900, 3900))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--cases", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--seed", type=int, default=1)
    ap.add_argument("--drives", type=int, default=80)
    a = ap.parse_args()
    rng = np.random.default_rng(a.seed)
    pieces = compose.pieces()
    songs = []
    for f in sorted(glob.glob(os.path.join(a.cases, "case_*.json"))):
        meta = json.load(open(f, encoding="utf-8"))
        if len(meta["polls"]) < 30:
            continue
        early = np.mean([h - (meta["p0_ms"] + s * 1000 / 16000) for s, h in meta["polls"][:60]])
        for kind in ("words", "lines"):
            ls = lines_of(truth(a.cases, meta, pieces), kind, rng, early)
            if ls:
                songs.append({"id": os.path.basename(f)[:-5], "wav": f[:-5] + ".wav", "kind": kind, "snr": meta["snr_db"],
                              "clock": meta["clock"], "polls": meta["polls"], "lines": ls})
    singles = []
    for i, s in enumerate(songs):
        for world in ("known", "unknown"):
            d = rng.normal(0, 60) if world == "known" else np.clip(rng.normal(-450, 300), -1000, 300)
            singles.append({"song": i, "world": world, "off": round(float(np.clip(own_error(s["kind"], rng) + d, -3900, 3900)))})
    # drives: most of his songs are timed on their words (his report of 2026-12-15), the rest LRCs
    by = {k: [i for i, s in enumerate(songs) if s["kind"] == k] for k in ("words", "lines")}
    drives = []
    for _ in range(a.drives):
        ks = ["words" if rng.random() < 0.75 else "lines" for _ in range(6)]
        pick = [int(rng.choice(by[k])) for k in ks]
        true = float(np.clip(rng.normal(780, 200), 300, 1500))
        # (the link is a little other at each song)
        drives.append({"true": round(true), "set": 350, "songs": [
            {"song": i, "own": round(own_error(songs[i]["kind"], rng)), "link": round(float(rng.normal(0, 25)))} for i in pick]})
    with open(a.out, "w", encoding="utf-8") as fh:
        json.dump({"songs": songs, "singles": singles, "drives": drives}, fh)
    print(os.path.basename(a.out), len(songs), "songs", len(singles), "singles", len(drives), "drives")


if __name__ == "__main__":
    main()
