#!/usr/bin/env python3
"""GET /api/analysis, a song as the owner's own analysis site has it: every word with its beginning, its end and its
letters' times, in ms; by the video first, else by its names and length; what the site holds back is not told; the
site's own shift of a song counts; and its file is only ever read. Made-up songs in a file of the test's own.

    python tests/test_analysis.py            (or: python -m unittest tests.test_analysis)
"""
import json
import os
import shutil
import sqlite3
import sys
import tempfile
import threading
import unittest
import urllib.error
import urllib.parse
import urllib.request
from http.server import ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))

import analysis  # noqa: E402
import server  # noqa: E402

KEY = "testkey234"
LINE = {"start": 1.0, "end": 4.5, "text": "one  looong three", "real": True, "q": 1, "words": [
    {"w": "one", "s": 1.0, "e": 1.4}, {"w": "looong", "s": 1.4, "e": 4.0, "k": [1.5, 1.9, 2.6, 3.2, 3.8]}, {"w": "three", "s": 4.0, "e": 4.5}]}


class Analysis(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix="amri-analysis-")
        self.db = os.path.join(self.tmp, "a folder", "analyzer.db")
        os.makedirs(os.path.dirname(self.db))
        c = sqlite3.connect(self.db)
        c.execute("PRAGMA journal_mode=WAL")
        c.execute("CREATE TABLE songs (id TEXT PRIMARY KEY, video_id TEXT, title TEXT, artist TEXT, duration REAL, status TEXT, "
                  "word_coverage REAL, cloud_synced INTEGER, offset_ms INTEGER, engine_ver INTEGER, updated_at REAL, lines_json TEXT)")
        c.commit()
        c.close()
        self.add("a", "vid-aaaaaaa", "أغنية التجربة (Official Video)", "مغني أول", 200)
        os.environ["AMRI_ANALYZER_DB"] = self.db
        server.CFG = {"key": KEY, "model": "none", "home": self.tmp}
        self.srv = ThreadingHTTPServer(("127.0.0.1", 0), server.Handler)
        self.srv.daemon_threads = True
        threading.Thread(target=self.srv.serve_forever, daemon=True).start()
        self.url = "http://127.0.0.1:%d/api/analysis" % self.srv.server_address[1]
        self.log, server.log = server.log, lambda m: None

    def tearDown(self):
        server.log = self.log
        self.srv.shutdown()
        self.srv.server_close()
        os.environ.pop("AMRI_ANALYZER_DB", None)
        shutil.rmtree(self.tmp, ignore_errors=True)

    def add(self, i, vid, title, artist, sec, status="done", coverage=.9, published=0, offset=0, at=1000.5, lines=(LINE,)):
        c = sqlite3.connect(self.db)
        c.execute("INSERT OR REPLACE INTO songs VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                  (i, vid, title, artist, sec, status, coverage, published, offset, 4, at, json.dumps(list(lines))))
        c.commit()
        c.close()

    def ask(self, key=KEY, **q):
        req = urllib.request.Request(self.url + "?" + urllib.parse.urlencode(q))
        if key:
            req.add_header("X-Lyrics-Key", key)
        try:
            with urllib.request.urlopen(req, timeout=20) as r:
                return r.status, json.loads(r.read())
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read())

    def test_a_song_by_its_video(self):
        code, d = self.ask(vid="vid-aaaaaaa")
        self.assertEqual((200, True, "vid-aaaaaaa", 1000, 200.0), (code, d["ok"], d["vid"], d["at"], d["duration"]))
        self.assertEqual([[1000, 4500, "one  looong three", [[1000, 1400], [1400, 4000, 1500, 1900, 2600, 3200, 3800], [4000, 4500]]]], d["lines"])

    def test_the_key_and_a_question(self):
        self.assertEqual(401, self.ask(key=None, vid="vid-aaaaaaa")[0])
        self.assertEqual(400, self.ask()[0])

    def test_none(self):
        self.assertEqual((200, {"ok": True}), self.ask(vid="another-one"))
        os.environ["AMRI_ANALYZER_DB"] = os.path.join(self.tmp, "no such.db")
        self.assertEqual((200, {"ok": True}), self.ask(vid="vid-aaaaaaa"))
        self.assertFalse(os.path.exists(os.environ["AMRI_ANALYZER_DB"]))

    def test_by_its_names_and_length(self):
        for sec, there in ((201, True), (198, True), (209, False), (0, True)):
            d = self.ask(vid="another-one", title="اغنيه التجربه", artist="مغني أول", duration=sec)[1]
            self.assertEqual(there, "lines" in d, sec)
        self.assertNotIn("lines", self.ask(title="اغنيه التجربه", artist="شخص ثاني", duration=200)[1])
        self.assertNotIn("lines", self.ask(title="اغنيه التجربه")[1])  # (a name alone is nobody's)
        self.assertNotIn("lines", self.ask(title="اغنيه", artist="مغني أول", duration=200)[1])

    def test_two_recordings_and_no_length(self):
        self.add("b", "vid-bbbbbbb", "أغنية التجربة", "مغني أول", 260)
        self.assertNotIn("lines", self.ask(title="أغنية التجربة", artist="مغني أول")[1])
        self.assertEqual("vid-bbbbbbb", self.ask(title="أغنية التجربة", artist="مغني أول", duration=259)[1]["vid"])

    def test_what_the_site_holds_back(self):
        self.add("a", "vid-aaaaaaa", "x", "y", 200, coverage=.4)
        self.assertNotIn("lines", self.ask(vid="vid-aaaaaaa")[1])
        self.add("a", "vid-aaaaaaa", "x", "y", 200, coverage=.4, published=1)
        self.assertIn("lines", self.ask(vid="vid-aaaaaaa")[1])
        self.add("a", "vid-aaaaaaa", "x", "y", 200, status="queued")
        self.assertNotIn("lines", self.ask(vid="vid-aaaaaaa")[1])

    def test_the_sites_own_shift(self):
        self.add("a", "vid-aaaaaaa", "x", "y", 200, offset=-1200)
        d = self.ask(vid="vid-aaaaaaa")[1]
        self.assertEqual([0, 3300], d["lines"][0][:2])
        self.assertEqual([200, 2800, 300, 700, 1400, 2000, 2600], d["lines"][0][3][1])

    def test_words_that_are_not_the_lines(self):
        self.add("a", "vid-aaaaaaa", "x", "y", 200, lines=[dict(LINE, text="one looong"), LINE])
        self.assertEqual([0, 3], [len(l[3]) for l in self.ask(vid="vid-aaaaaaa")[1]["lines"]])

    def test_it_only_reads(self):
        with open(self.db, "rb") as f:
            before = f.read()
        self.ask(vid="vid-aaaaaaa")
        self.assertEqual(["analyzer.db"], os.listdir(os.path.dirname(self.db)))  # (nobody has it open: nothing beside it either)
        with open(self.db, "rb") as f:
            self.assertEqual(before, f.read())
        c = analysis._open(self.db)
        with self.assertRaises(sqlite3.OperationalError):
            c.execute("UPDATE songs SET title = 'z'")
        c.close()
        # while the site has it open, what it has just written is read too
        site = sqlite3.connect(self.db)
        site.execute("UPDATE songs SET updated_at = 2000.7")
        site.commit()
        self.assertTrue(os.path.exists(self.db + "-wal"))
        self.assertEqual(2000, self.ask(vid="vid-aaaaaaa")[1]["at"])
        c = analysis._open(self.db)
        with self.assertRaises(sqlite3.OperationalError):
            c.execute("UPDATE songs SET title = 'z'")
        c.close()
        site.close()


if __name__ == "__main__":
    unittest.main()
