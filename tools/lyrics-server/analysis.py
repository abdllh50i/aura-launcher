"""What the owner's own analysis site knows of a song: when each of its words begins and ends, and when the letters inside
it are sung, so the car's screen lights a word as long as his site does (GET /api/analysis; app: music/LyricsSite.kt).

The site is a program of its own on this same PC. It keeps its songs in one SQLite file, which is opened here for reading
only, anew for every question; nothing is ever written there. Without the site, or its file, there is simply no such song.

What it publishes for the phone and the car (a file per song, there also while this PC is off) has the words' beginnings and
the pauses, but not the letters.
"""
import json
import os
import sqlite3
from urllib.request import pathname2url

import textnorm as tn

ENOUGH = 0.6       # the site itself holds a song back whose timing is weaker than this, until the owner publishes it
SAME_LENGTH = 3.0  # by its names alone, a recording this much longer or shorter (s) is another one
COLUMNS = "video_id, title, artist, duration, offset_ms, engine_ver, updated_at, lines_json"


def where(cache):
    """The site's songs: as AMRI_ANALYZER_DB says, else in its folder beside this server's."""
    return os.environ.get("AMRI_ANALYZER_DB") or os.path.join(os.path.dirname(os.path.abspath(cache)), "lyrics-analyzer", "data", "analyzer.db")


def _open(path):
    # (while the site runs its changes are in a second file beside the first, which must be read with it. With none there
    # nobody has it open, and "immutable" keeps SQLite from making one)
    how = "mode=ro" if os.path.exists(path + "-wal") else "mode=ro&immutable=1"
    c = sqlite3.connect("file:%s?%s" % (pathname2url(os.path.abspath(path)).replace("///", "/", 1), how), uri=True, timeout=3)
    c.row_factory = sqlite3.Row
    return c


def find(path, vid, title="", artist="", duration=0.0):
    """The site's song of the video [vid], else the one of these names and this length. None: it has none, or none worth showing."""
    if not os.path.isfile(path):
        return None
    c = _open(path)
    try:
        ready = " FROM songs WHERE status = 'done' AND (word_coverage >= ? OR cloud_synced = 1)"
        if vid:
            r = c.execute("SELECT " + COLUMNS + ready + " AND video_id = ? ORDER BY updated_at DESC LIMIT 1", (ENOUGH, vid)).fetchone()
            if r is not None:
                return r
        want = tn.norm(tn.clean(title))
        if not want or not duration and not artist:
            return None
        near = []
        for r in c.execute("SELECT id, title, artist, duration" + ready, (ENOUGH,)):
            if tn.norm(tn.clean(r["title"])) != want or artist and r["artist"] and not tn.same(artist, r["artist"], words=0.5):
                continue
            off = abs((r["duration"] or 0) - duration) if duration and r["duration"] else None
            if off is None or off <= SAME_LENGTH:
                near.append((0 if tn.norm(artist) == tn.norm(r["artist"]) else 1, off or 0.0, r["id"]))
        near.sort()
        # (two that fit as well as each other, and no length to tell them apart: neither)
        if not near or len(near) > 1 and not duration and near[0][:2] == near[1][:2]:
            return None
        return c.execute("SELECT " + COLUMNS + " FROM songs WHERE id = ?", (near[0][2],)).fetchone()
    finally:
        c.close()


def answer(r):
    """A song as the app reads it, times in ms: "lines": [[start, end, text, [[start, end, when 1/n of the word is sung,
    2/n, ...], ...]], ...]; "at": when it was analysed (s since 1970, as in what the site publishes)."""
    shift = (r["offset_ms"] or 0) / 1000.0

    def ms(s):
        return max(0, int(round((float(s) + shift) * 1000)))

    lines = []
    for ln in json.loads(r["lines_json"] or "[]"):
        text = (ln.get("text") or "").strip()
        words = [w for w in ln.get("words") or [] if str(w.get("w") or "").strip()]
        if not text:
            continue
        # (its words are the line's own, or they are not said)
        fit = [str(w["w"]).strip() for w in words] == text.split()
        lines.append([ms(ln.get("start") or 0), ms(ln.get("end") or 0), text,
                      [[ms(w["s"]), ms(w["e"])] + [ms(k) for k in w.get("k") or []] for w in words] if fit else []])
    return {"vid": r["video_id"] or "", "at": int(r["updated_at"]), "duration": round(float(r["duration"] or 0), 1),
            "engine": r["engine_ver"] or 0, "lines": lines}


def ask(path, vid, title="", artist="", duration=0.0):
    """[answer] of what [find] finds, or None. A file that cannot be read just now is an error, and not "none"."""
    r = find(path, vid, title, artist, duration)
    return answer(r) if r is not None else None
