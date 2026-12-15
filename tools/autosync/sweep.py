"""How fast it can decide without deciding wrong: the evidence of every case at every poll, collected once, and
decision rules tried on it in milliseconds (how beta.13's rule was found: docs/DEV.md).

    python sweep.py collect --cases <cases dir> --out <polls.npz> [--workers 8]
    python sweep.py run --polls <polls.npz> [--rule b13|b12] [--set key=value ...]

collect: each case as AutoSyncHarnessTest drives the app's Listener (40 ms chunks, a poll each second, the worker after
it): at every poll, on all that was heard (the closed 5 s blocks and the unfinished one), the peak of the lag curve,
its z, the second peak more than 400 ms away, z at the current offset, and for each half (the even blocks, the odd
ones) its own peak and z and its best within agree_ms of the peak; and the same on the closed blocks alone at the
polls where a block closed (beta.12's decision points).
run: a rule (algo_new's names; --rule picks DEFAULT or BETA12, --set changes any of them) over those, vectorised: each
case's decision is its first poll that passes; evaluate.py's tables (accuracy, and the seconds heard to a decision).
"""
import argparse
import glob
import json
import os
import sys
import wave
from concurrent.futures import ProcessPoolExecutor

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import algo_new as A  # noqa: E402
import evaluate  # noqa: E402

COLS = ["case", "at", "frames", "best", "zb", "z2", "zc", "eb", "ez", "ob", "oz", "es", "os"]


class FastDetector(A.Detector):
    """algo_new's Detector with each block's sums for all lags at once (the same numbers, summed in another order)."""

    def _sums(self, f_mask, f_on, song_ms):
        self._templates_for(float(song_ms[0]))
        b = A.Block(len(self.blocks), len(self.lags))
        gi = np.round((np.asarray(song_ms) - self.t0) / A.STEP_MS).astype(int)
        n = len(gi)
        b.n = n
        ng = len(self.mask)
        ix = gi[:, None] + self.lags[None, :]
        ok = (ix >= 0) & (ix < ng)
        ixc = np.clip(ix, 0, ng - 1)
        cur_l = min(max(int(round(self.cur / A.STEP_MS)), -self.max_lag), self.max_lag)
        for c, (f, G, W) in enumerate(((np.asarray(f_mask), self.mask, self.known), (np.asarray(f_on), self.ons, None))):
            g = np.where(ok, G[ixc], 0.0)
            w = ok.astype(float) if W is None else np.where(ok, W[ixc], 0.0)
            wf = w * f[:, None]
            b.s[c, 0] = w.sum(0)
            b.s[c, 1] = wf.sum(0)
            b.s[c, 2] = (wf * f[:, None]).sum(0)
            b.s[c, 3] = (w * g).sum(0)
            b.s[c, 4] = (w * g * g).sum(0)
            b.s[c, 5] = (wf * g).sum(0)
            fz = f - f.mean()
            gg = G[np.clip(gi + cur_l, 0, ng - 1)]
            gz = gg - gg.mean()
            for k in range(min(A.ACF_K + 1, n)):
                b.acf_f[c, k] = float(np.dot(fz[:n - k], fz[k:]))
                b.acf_g[c, k] = float(np.dot(gz[:n - k], gz[k:]))
        b.song_ms = float(song_ms[0])
        return b


def evidence_row(det, blocks, w):
    z = det.curve(blocks)
    if z is None:
        return None
    ev = det._evidence_of(z)
    k = ev["k"]
    out = [ev["best_ms"], ev["z_best"], ev["z_second"], ev["z_cur"]]
    sup = []
    for h in (det.curve(blocks[0::2]), det.curve(blocks[1::2])):
        if h is None:
            out += [np.nan, np.nan]
            sup.append(np.nan)
        else:
            he = det._evidence_of(h)
            out += [he["best_ms"], he["z_best"]]
            sup.append(float(np.max(h[max(0, k - w):k + w + 1])))
    return out + sup


def collect_one(args):
    path, ci = args
    p = dict(A.DEFAULT)
    w = int(round(p["agree_ms"] / A.STEP_MS))
    with open(path + ".json", encoding="utf-8") as fh:
        meta = json.load(fh)
    with wave.open(path + ".wav") as wv:
        pcm = np.frombuffer(wv.readframes(wv.getnframes()), dtype="<i2").astype(np.int32)
    keep = {k: meta[k] for k in ("id", "category", "snr_db", "lyrics_kind", "true_offset_ms", "cur_offset_ms")}
    polls = meta["polls"]
    step_rows, block_rows = [], []
    if polls:
        s0 = polls[0][0]
        x = pcm[s0:]
        total = len(x)
        fm, fo = A.features(x, p)
        nfr = len(fm)
        det = FastDetector(meta["lines"], meta["cur_offset_ms"], p)
        keep["word_timed"] = det.word_timed
        rel = [(q[0] - s0, q[1]) for q in polls]
        k = 0
        while True:
            k += 1
            if k >= len(rel) or rel[k][0] > total:
                break
            fed = min(total, -(-rel[k][0] // 640) * 640)
            at = fed / A.SR
            F = min(nfr, (fed - A.FRAME) // A.HOP - 1 - p["ht"])
            if F <= 0:
                continue
            bclk = float(np.median([h - s * 1000.0 / A.SR for s, h in rel[:k + 1]]))
            closed = False
            while F >= A.BLOCK * (len(det.blocks) + 1):
                a = A.BLOCK * len(det.blocks)
                det.add_block(fm[a:a + A.BLOCK], fo[a:a + A.BLOCK], bclk + (np.arange(a, a + A.BLOCK) * A.HOP + A.FRAME / 2) * 1000.0 / A.SR)
                closed = True
            if closed:
                r = evidence_row(det, det.blocks, w)
                if r is not None:
                    block_rows.append([ci, at, A.BLOCK * len(det.blocks)] + r)
            a = A.BLOCK * len(det.blocks)
            blocks = det.blocks
            if F > a:
                blocks = det.blocks + [det.partial(fm[a:F], fo[a:F], bclk + (np.arange(a, F) * A.HOP + A.FRAME / 2) * 1000.0 / A.SR)]
            r = evidence_row(det, blocks, w)
            if r is not None:
                step_rows.append([ci, at, F] + r)
            if F >= nfr or at >= p["max_listen_s"]:
                break
    return keep, np.array(step_rows, float).reshape(-1, len(COLS)), np.array(block_rows, float).reshape(-1, len(COLS))


def collect(a):
    cases = sorted(c[:-5] for c in glob.glob(os.path.join(a.cases, "case_*.json")))
    if a.limit:
        cases = cases[:a.limit]
    metas, steps, blocks = [], [], []
    with ProcessPoolExecutor(a.workers) as ex:
        for keep, s, b in ex.map(collect_one, [(c, i) for i, c in enumerate(cases)]):
            metas.append(keep)
            steps.append(s)
            blocks.append(b)
            print(keep["id"], len(s), flush=True)
    np.savez(a.out, step=np.concatenate(steps), block=np.concatenate(blocks), meta=json.dumps(metas))


# ---------------------------------------------------------------------------------------------- the rules
def decisions(P, meta, p):
    """Each case's first poll that passes the rule [p]: kind (0 none, 1 lock, 2 right), the seconds heard, the offset."""
    T = P["step"] if p["every_step"] else P["block"]
    c = {name: T[:, i] for i, name in enumerate(COLS)}
    ci = c["case"].astype(int)
    wt = np.array([bool(m.get("word_timed")) for m in meta])[ci]
    cur = np.array([m["cur_offset_ms"] for m in meta], float)[ci]
    move = np.abs(c["best"] - cur)
    sep = c["zb"] - c["z2"]
    gain = c["zb"] - c["zc"]

    def peaks(zh):
        ok = np.ones(len(ci), bool)
        for b, z in (("eb", "ez"), ("ob", "oz")):
            ok &= (np.nan_to_num(np.abs(c[b] - c["best"]), nan=1e9) <= p["agree_ms"]) & (np.nan_to_num(c[z], nan=-9) >= zh)
        return ok

    def supports(zs):
        ok = np.ones(len(ci), bool)
        for own, s in (("ez", "es"), ("oz", "os")):
            sv = np.nan_to_num(c[s], nan=-9)
            ok &= (sv >= zs) & (np.nan_to_num(c[own], nan=9) - sv <= p["sup_drop"])
        return ok

    min_move = np.where(wt, p["min_move_ms"], max(p["min_move_ms"], p["lrc_move_ms"]))
    small = move < min_move
    frames = c["frames"]
    conf_halves = np.where(wt & bool(p["confirm_by_support"]), supports(p["z_sup_confirm"]), peaks(p["z_half"]))
    right = small & (frames >= p["confirm_frames"]) & (c["zb"] >= np.where(wt, p["z_confirm"], p["z_confirm_lrc"])) & \
        (sep >= np.where(wt, p["conf_sep"], p["conf_sep_lrc"])) & conf_halves
    near = ~small & wt & (move <= p["near_ms"])
    far_need = np.where(wt, p["z_lock"], p["z_lock"] + p["lrc_z"]) + \
        p["z_far"] * np.clip((move - p["far_from_ms"]) / p["far_span_ms"], 0.0, 1.0)
    need = np.where(near, p["z_near"], far_need)
    sep_need = np.where(near, p["near_sep"], p["z_sep"])
    lock = ~small & (frames >= np.where(near, p["near_frames"], p["far_frames"])) & (c["zb"] >= need) & \
        (sep >= sep_need) & (gain >= p["z_gain"]) & np.where(near, peaks(p["z_half_near"]), peaks(p["z_half"]))
    lock &= frames >= min(p["far_frames"], p["near_frames"], p["confirm_frames"])
    right &= frames >= min(p["far_frames"], p["near_frames"], p["confirm_frames"])
    if p["every_step"]:
        # (the decision stands once it came at steady_move / steady_confirm steps in a row on the same peak)
        def steady(mask, k):
            out = mask.copy()
            for j in range(1, int(k)):
                prev = np.zeros(len(mask), bool)
                prev[j:] = mask[:-j] & (ci[j:] == ci[:-j]) & (np.abs(c["best"][j:] - c["best"][:-j]) <= p["agree_ms"])
                out &= prev
            return out
        lock = steady(lock, p["steady_move"])
        right = steady(right, p["steady_confirm"])
    n = len(meta)
    kind = np.zeros(n, int)
    at = np.full(n, np.nan)
    off = np.full(n, np.nan)
    idx = np.nonzero(lock | right)[0]
    _, first = np.unique(ci[idx], return_index=True)
    sel = idx[first]
    kind[ci[sel]] = np.where(lock[sel], 1, 2)
    at[ci[sel]] = c["at"][sel]
    off[ci[sel]] = c["best"][sel]
    last = np.zeros(n)
    np.maximum.at(last, ci, c["at"])
    return kind, np.where(kind == 0, last, at), off


def run(a):
    P = np.load(a.polls)
    meta = json.loads(str(P["meta"]))
    p = dict(A.BETA12 if a.rule == "b12" else A.DEFAULT)
    for kv in a.set:
        key, v = kv.split("=", 1)
        p[key] = float(v)
    kind, at, off = decisions(P, meta, p)
    rows = []
    for m, k, t, o in zip(meta, kind, at, off):
        rows.append(dict(m, result={"locked": bool(k == 1), "confirmed": bool(k == 2), "at_s": float(t),
                                    "offset_ms": int(round(o)) if k == 1 else None}))
    print(evaluate.table(rows, "%s %s" % (a.rule, " ".join(a.set))))
    print()
    print(evaluate.times(rows, "%s: seconds heard to a decision" % a.rule))


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    c = sub.add_parser("collect")
    c.add_argument("--cases", required=True)
    c.add_argument("--out", required=True)
    c.add_argument("--workers", type=int, default=8)
    c.add_argument("--limit", type=int, default=0)
    r = sub.add_parser("run")
    r.add_argument("--polls", required=True)
    r.add_argument("--rule", default="b13", choices=("b13", "b12"))
    r.add_argument("--set", nargs="*", default=[])
    a = ap.parse_args()
    collect(a) if a.cmd == "collect" else run(a)


if __name__ == "__main__":
    main()
