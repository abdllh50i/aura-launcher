"""Runs the old (beta.10) detector, beta.12's rule and the new (beta.13) one over a folder of cases and prints the
tables the report gives.

    python evaluate.py --cases D:\\k2501-work\\tmp\\v2\\scratch\\autosync\\cases [--algo old,b12,new] [--limit N]
                       [--json out.json] [--set key=value ...]

Per case: locked or not, the offset applied, its error against the truth, and the seconds heard to the decision. Per
SNR band: lock rate (of the cases that needed a change), median and p90 error of locks, wrong locks (error > 300 ms, of
all cases), and changes made to songs that were already right; then how long the decisions took (median / p75 / p90
of the locks and of the confirmations, and how many cases had a good outcome by 20, 30, 45 and 60 s).
"""
import argparse
import glob
import json
import os
import sys
import time
import wave
from concurrent.futures import ProcessPoolExecutor

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

BANDS = [("< 0 dB", -99, 0), ("0-4 dB", 0, 4), ("4-8 dB", 4, 8), ("8-12 dB", 8, 12), ("> 12 dB", 12, 99)]


def load(c):
    with open(c + ".json", encoding="utf-8") as fh:
        meta = json.load(fh)
    with wave.open(c + ".wav") as w:
        pcm = np.frombuffer(w.readframes(w.getnframes()), dtype="<i2").astype(np.int32)
    return meta, pcm


def one(args):
    c, algo, params = args
    meta, pcm = load(c)
    t = time.time()
    if algo == "old":
        import algo_old
        r = algo_old.run(meta, pcm, gate_offset=True)
    elif algo == "old-ungated":
        import algo_old
        r = algo_old.run(meta, pcm, gate_offset=False)
    elif algo == "b12":
        import algo_new
        r = algo_new.run(meta, pcm, dict(algo_new.BETA12, **params))
        r.pop("history", None)
    else:
        import algo_new
        r = algo_new.run(meta, pcm, params)
        r.pop("history", None)
    r["took"] = time.time() - t
    r["z"] = float(r.get("z", 0.0) or 0.0)
    r.pop("conf", None)
    keep = {k: meta[k] for k in ("id", "song", "category", "snr_db", "vocal_db", "clock", "lyrics_kind",
                                 "true_offset_ms", "cur_offset_ms", "chatter_db", "fan_snr", "road", "p0_ms")}
    keep["result"] = r
    return keep


def table(rows, title):
    out = ["### " + title, "",
           "| SNR band | cases | need a change | locked | lock rate | median err | p90 err | within 150 ms | wrong locks | already right | right changed |",
           "|---|---|---|---|---|---|---|---|---|---|---|"]
    for name, lo, hi in BANDS + [("all 0-12 dB", 0, 12), ("all", -99, 99)]:
        rs = [r for r in rows if lo <= r["snr_db"] < hi]
        if not rs:
            continue
        need = [r for r in rs if abs(r["true_offset_ms"] - r["cur_offset_ms"]) >= 300]
        locked = [r for r in rs if r["result"]["locked"]]
        errs = [abs(r["result"]["offset_ms"] - r["true_offset_ms"]) for r in locked]
        wrong = [e for e in errs if e > 300]
        right = [r for r in rs if r["category"] == "right"]
        right_changed = [r for r in right if r["result"]["locked"]]
        need_locked = [r for r in need if r["result"]["locked"]]
        within = [e for e in errs if e <= 150]
        out.append("| %s | %d | %d | %d | %s | %s | %s | %s | %d (%.1f %%) | %d | %d |" % (
            name, len(rs), len(need), len(locked),
            "%d %%" % round(100.0 * len(need_locked) / len(need)) if need else "-",
            "%d ms" % np.median(errs) if errs else "-",
            "%d ms" % np.percentile(errs, 90) if errs else "-",
            "%d" % len(within),
            len(wrong), 100.0 * len(wrong) / len(rs), len(right), len(right_changed)))
    return "\n".join(out)


def good(r):
    res = r["result"]
    if res["locked"]:
        return abs(res["offset_ms"] - r["true_offset_ms"]) <= 300
    return bool(res.get("confirmed")) and abs(r["true_offset_ms"] - r["cur_offset_ms"]) < 300


def times(rows, title):
    """Seconds heard to a lock and to a confirmation (median / p75 / p90), good outcomes by 20/30/45/60 s."""
    def q3(a):
        return " / ".join("%.0f" % np.percentile(a, q) for q in (50, 75, 90)) if a else "- / - / -"
    out = ["### " + title, "",
           "| SNR band | cases | locks | s to a lock (median / p75 / p90) | confirmations | s to a confirmation | good by 20 s | by 30 s | by 45 s | by 60 s | not decided |",
           "|---|---|---|---|---|---|---|---|---|---|---|"]
    for name, lo, hi in BANDS + [("all 0-12 dB", 0, 12), ("all", -99, 99)]:
        rs = [r for r in rows if lo <= r["snr_db"] < hi]
        if not rs:
            continue
        lk = [r["result"]["at_s"] for r in rs if r["result"]["locked"]]
        cf = [r["result"]["at_s"] for r in rs if r["result"].get("confirmed")]
        by = [sum(1 for r in rs if good(r) and r["result"]["at_s"] <= t) for t in (20, 30, 45, 60)]
        nd = sum(1 for r in rs if not r["result"]["locked"] and not r["result"].get("confirmed"))
        out.append("| %s | %d | %d | %s | %d | %s | %s | %d |" % (name, len(rs), len(lk), q3(lk), len(cf), q3(cf),
                                                              " | ".join(str(b) for b in by), nd))
    return "\n".join(out)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--cases", required=True)
    ap.add_argument("--algo", default="old,b12,new")
    ap.add_argument("--limit", type=int, default=0)
    ap.add_argument("--json", default="")
    ap.add_argument("--workers", type=int, default=6)
    ap.add_argument("--set", nargs="*", default=[])
    a = ap.parse_args()
    params = {}
    for kv in a.set:
        k, v = kv.split("=", 1)
        params[k] = float(v) if any(ch in v for ch in ".e") else int(v)
    cases = sorted(c[:-5] for c in glob.glob(os.path.join(a.cases, "case_*.json")))
    if a.limit:
        cases = cases[:a.limit]
    report = {}
    for algo in a.algo.split(","):
        t = time.time()
        with ProcessPoolExecutor(a.workers) as ex:
            rows = list(ex.map(one, [(c, algo, params) for c in cases]))
        report[algo] = rows
        print(table(rows, "%s (%d cases, %.0f s)" % (algo, len(rows), time.time() - t)))
        print()
        if algo in ("b12", "new"):
            print(times(rows, "%s: seconds heard to a decision" % algo))
            print()
    if a.json:
        with open(a.json, "w", encoding="utf-8") as fh:
            json.dump({"params": params, "report": report}, fh, indent=1, default=float)


if __name__ == "__main__":
    main()
