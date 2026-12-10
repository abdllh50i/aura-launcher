"""The same cases as heard from the system's own output instead of the cabin microphone: each cabin case's song
segment, clean (no speakers, no cabin, no road, no microphone), at the level the mix has — as a privileged playback
capture gets it (before the volume and the effects). The JSON is the cabin case's (the same lyrics, clock and offsets),
so the two paths are compared case by case.

    python clean.py --cases <cabin cases dir> --out <clean cases dir>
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
import dsp  # noqa: E402
from dsp import SR  # noqa: E402


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--cases", required=True)
    ap.add_argument("--out", required=True)
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    pre = {p[0]: p for p in compose.prerendered()}
    songs = {}
    for j in sorted(glob.glob(os.path.join(a.cases, "case_*.json"))):
        meta = json.load(open(j, encoding="utf-8"))
        name = meta["song"]
        if meta["src"] == "c":
            if name not in songs:
                z = np.load(os.path.join(a.cases, "songs", name + ".npz"))
                with open(os.path.join(a.cases, "songs", name + ".json"), encoding="utf-8") as fh:
                    sj = json.load(fh)
                songs.clear()
                songs[name] = compose.Song(name, z["voice"], z["band"], sj["lines"], sj["duration"], sj["lang"], sj["info"])
            mix = songs[name].mix(meta["vocal_db"])
        else:
            mix = pre[name][1]
        p0 = meta["p0_ms"] / 1000.0
        seg = mix[int(round(p0 * SR)):int(round((p0 + meta["seconds"]) * SR))]
        out = os.path.join(a.out, os.path.basename(j)[:-5])
        dsp.write_wav(out + ".wav", seg)
        meta["clean"] = True
        with open(out + ".json", "w", encoding="utf-8") as fh:
            json.dump(meta, fh)
        print(os.path.basename(out), name, flush=True)


if __name__ == "__main__":
    main()
