"""Parity fixtures for the Kotlin (app/src/test/resources/autosync): what algo_new.py makes of
  - a synthetic signal both languages generate the same way (front end: the raw voice feature per frame), and
  - the feature arrays of a few cabin renderings (detector: the decision after each block).
No sound and no lyric text goes in: features are numbers per 20 ms frame, lines are times only.

    python fixtures.py --cases D:\\k2501-work\\tmp\\v2\\scratch\\autosync\\cases_b --ids case_012,case_101 --out <dir>
"""
import argparse
import json
import math
import os
import sys
import wave

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import algo_new  # noqa: E402


def synth(seconds=4.0):
    """The front end's test signal (the Kotlin builds it the same way): a steady chord, a voice-like tone whose pitch
    glides and wobbles from 1.0 to 2.6 s, a click every 0.5 s, and noise from a 32-bit LCG; int16."""
    n = int(seconds * 16000)
    out = np.zeros(n, dtype=np.int64)
    seed = 12345
    for i in range(n):
        t = i / 16000.0
        v = 0.04 * math.sin(2 * math.pi * 220.0 * t) + 0.03 * math.sin(2 * math.pi * 330.0 * t) + 0.02 * math.sin(2 * math.pi * 440.0 * t)
        if 1.0 <= t < 2.6:
            u = t - 1.0
            # (the pitch 180 + 50 u + 6 sin(2 pi 5.5 u) Hz, integrated)
            ph = 2 * math.pi * (180.0 * u + 25.0 * u * u - 6.0 / (2 * math.pi * 5.5) * math.cos(2 * math.pi * 5.5 * u))
            for h in range(1, 9):
                v += 0.05 / h * math.sin(h * ph)
        if (i % 8000) < 40:
            v += 0.3 * (1.0 - (i % 8000) / 40.0) * (1 if (i // 8000) % 2 == 0 else -1)
        seed = (seed * 1103515245 + 12345) & 0x7FFFFFFF
        v += 0.004 * ((seed / 0x7FFFFFFF) * 2.0 - 1.0)
        s = int(round(v * 32767.0))   # (half to even, as Math.rint)
        out[i] = max(-32768, min(32767, s))
    return out


def front_fixture():
    p = dict(algo_new.DEFAULT)
    pcm = synth()
    M = algo_new.frames_logpow(pcm, p)
    v = algo_new.vox(M, p)
    nf = len(v)
    usable = nf - p["ht"]   # (the Kotlin gives a frame out once ht frames after it are in)
    feats = algo_new.features(pcm, p)
    return {"signal": "synth-v1", "frames": nf, "vox": [round(float(x), 6) for x in v[:usable]],
            "smoothed": [round(float(x), 6) for x in feats[0][:usable - 2]],
            "rise": [round(float(x), 6) for x in feats[1][:usable - 2]]}


def case_fixture(c, max_blocks=12):
    meta = json.load(open(c + ".json", encoding="utf-8"))
    with wave.open(c + ".wav") as w:
        pcm = np.frombuffer(w.readframes(w.getnframes()), dtype="<i2").astype(np.int32)
    p = dict(algo_new.DEFAULT)
    polls = meta["polls"]
    s0 = polls[0][0]
    fm, fo = algo_new.features(pcm[s0:], p)
    nfr = len(fm)
    det = algo_new.Detector(meta["lines"], meta["cur_offset_ms"], p)
    blocks, expect = [], []
    for k in range(max_blocks):
        a, b = k * algo_new.BLOCK, (k + 1) * algo_new.BLOCK
        ready = s0 + (b + 1 + p["ht"]) * algo_new.HOP + algo_new.FRAME
        if b + 1 + p["ht"] >= nfr:
            break
        known = [q for q in polls if q[0] <= ready]
        bclk = float(np.median([h - s * 1000.0 / algo_new.SR for s, h in known]))
        song0 = bclk + (s0 + a * algo_new.HOP + algo_new.FRAME / 2) * 1000.0 / algo_new.SR
        song = song0 + np.arange(b - a) * algo_new.STEP_MS
        det.add_block(fm[a:b], fo[a:b], song)
        d, why, ev = det.decide()
        blocks.append({"song0": song0, "f": [float("%.9g" % x) for x in fm[a:b]], "r": [float("%.9g" % x) for x in fo[a:b]]})
        e = {"kind": d or "none", "why": why}
        if ev is not None:
            e.update(best=ev["best_ms"], z=ev["z_best"], z2=ev["z_second"], zc=ev["z_cur"])
        expect.append(e)
    lines = [{"ms": l["ms"], "endMs": l.get("endMs", -1), "words": l.get("words"), "ends": l.get("ends")} for l in meta["lines"]]
    return {"case": os.path.basename(c), "kind": meta["lyrics_kind"], "cur": meta["cur_offset_ms"],
            "true": meta["true_offset_ms"], "lines": lines, "blocks": blocks, "expect": expect}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--cases", required=True)
    ap.add_argument("--ids", required=True)
    ap.add_argument("--out", required=True)
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    with open(os.path.join(a.out, "front.json"), "w") as fh:
        json.dump(front_fixture(), fh)
    for i, cid in enumerate(a.ids.split(",")):
        fx = case_fixture(os.path.join(a.cases, cid))
        with open(os.path.join(a.out, "detector-%d.json" % (i + 1)), "w") as fh:
            json.dump(fx, fh)
        print(cid, fx["kind"], "true", fx["true"], "cur", fx["cur"], [(e["kind"], round(e.get("best", 0))) for e in fx["expect"]])


if __name__ == "__main__":
    main()
