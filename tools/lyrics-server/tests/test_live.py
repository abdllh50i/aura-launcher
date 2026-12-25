#!/usr/bin/env python3
"""The live link (live.py and the server's three routes): what this PC asks for reaches the unit and what came of it comes
back; what the unit never got goes out again, and only once each; what nobody waits for any more is not done; a second poll
sends the first away; what touches is marked so (the unit refuses it while the car moves); and no request can ask the unit for anything. The server's
handler on a port of its own, a temporary folder and a stand-in for the unit.

    python tests/test_live.py            (or: python -m unittest tests.test_live)
"""
import hashlib
import io
import json
import os
import shutil
import sys
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.request
from contextlib import redirect_stdout
from http.server import ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))

import live  # noqa: E402
import server  # noqa: E402

KEY = "testkey234"


class StandIn(threading.Thread):
    """The unit's side: polls, does, answers."""

    def __init__(self, url, **said):
        super().__init__(daemon=True)
        self.url, self.said, self.last, self.did, self.stop = url, said, "", [], False

    def ask(self, path, data=None, key=KEY):
        req = urllib.request.Request(self.url + path, data=data, method="GET" if data is None else "POST")
        if key:
            req.add_header("X-Lyrics-Key", key)
        try:
            with urllib.request.urlopen(req, timeout=30) as r:
                return r.status, r.read()
        except urllib.error.HTTPError as e:
            return e.code, e.read()

    def poll(self, **more):
        code, body = self.ask("/api/live/poll", json.dumps(dict(self.said, last=self.last, **more)).encode())
        return json.loads(body).get("do") if code == 200 else None

    def run(self):
        while not self.stop:
            try:
                c = self.poll()
            except OSError:  # (the test is over)
                return
            if c is None:
                continue
            self.last = c["id"]
            self.did.append(c)
            ok, kind, data = self.do(c)
            self.ask("/api/live/result?id=%s&ok=%d&ms=7&type=%s" % (c["id"], ok, kind), data)

    def do(self, c):
        if c.get("touch") and self.said.get("moving"):  # (as LiveLink.kt does)
            return 0, "text", b"the car is moving: looking only"
        if c["kind"] == "state":
            return 1, "json", json.dumps(self.said).encode()
        if c["kind"] == "report":
            return 1, "json", json.dumps(dict.fromkeys(c["parts"], {})).encode()
        if c["kind"] == "run":
            return 1, "text", ("did: %s\n[exit 0]\n" % c["cmd"].splitlines()[0]).encode()
        if c["kind"] == "shot":
            return 1, "jpg", b"\xff\xd8picture"
        if c["kind"] == "put":
            # (it breaks off once on the way and goes on from there, as LiveLink.kt does)
            data = self.ask("/api/live/file?id=" + c["file"])[1][:c["bytes"] // 3]
            code, rest = self.ask("/api/live/file?id=%s&from=%d" % (c["file"], len(data)))
            data += rest
            same = code == 200 and len(data) == c["bytes"] and hashlib.sha256(data).hexdigest() == c["sha256"]
            return int(same), "text", b"there" if same else b"broken"
        return 0, "text", b"unknown"


class Live(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix="amri-live-")
        self.root = os.path.join(self.tmp, "live")
        os.makedirs(os.path.join(self.tmp, "server"))
        with open(os.path.join(self.tmp, "server", "config.json"), "w") as f:
            json.dump({"key": KEY}, f)
        server.CFG = {"key": KEY, "model": "none", "home": self.tmp}
        server.LIVE = live.Link(self.root)
        self.hold, live.HOLD = live.HOLD, .4
        live.Link.poll.__defaults__ = (.4,)
        self.srv = ThreadingHTTPServer(("127.0.0.1", 0), server.Handler)
        self.srv.daemon_threads = True
        threading.Thread(target=self.srv.serve_forever, daemon=True).start()
        self.url = "http://127.0.0.1:%d" % self.srv.server_address[1]
        self.log, server.log = server.log, lambda m: None


    def tearDown(self):
        server.log = self.log
        live.HOLD = self.hold
        live.Link.poll.__defaults__ = (self.hold,)
        self.srv.shutdown()
        self.srv.server_close()
        server.LIVE = None
        shutil.rmtree(self.tmp, ignore_errors=True)

    def unit(self, **said):
        s = StandIn(self.url, **said)
        s.poll(first=1)
        s.start()
        self.addCleanup(lambda: setattr(s, "stop", True))
        return s

    def cli(self, *a):
        out = io.StringIO()
        with redirect_stdout(out):
            code = live.main(["--cache", self.tmp, *a])
        return code, out.getvalue()

    def test_what_is_asked_comes_back(self):
        self.unit(app="test", kmh=0)
        code, text = self.cli("run", "getprop x")
        self.assertEqual((0, "did: ( getprop x\n"), (code, text))
        code, text = self.cli("shot")
        self.assertEqual(0, code)
        with open(text.split("  (")[0], "rb") as f:
            self.assertEqual(b"\xff\xd8picture", f.read())
        self.assertEqual([], os.listdir(os.path.join(self.root, "out")))
        self.assertEqual([], os.listdir(os.path.join(self.root, "in")))

    def test_a_file_goes_onto_the_unit(self):
        self.unit(kmh=0)
        p = os.path.join(self.tmp, "x.bin")
        with open(p, "wb") as f:
            f.write(os.urandom(700000))
        self.assertEqual((0, "there\n"), self.cli("push", p, "/data/local/tmp/x.bin"))
        self.assertEqual([], os.listdir(os.path.join(self.root, "files")))

    def test_what_never_arrived_goes_out_again_and_once(self):
        s = StandIn(self.url)
        s.poll()
        u = live.Unit(self.root)
        t = threading.Thread(target=lambda: self.assertTrue(u.ask("run", 5, cmd="a")[0]["ok"]), daemon=True)
        t.start()
        time.sleep(.1)
        a = s.poll()          # it goes out, and the connection breaks before the unit has it
        b = s.poll()          # (the unit still says the one before)
        self.assertEqual(a["id"], b["id"])
        s.last = b["id"]
        self.assertIsNone(s.poll())
        s.ask("/api/live/result?id=%s&ok=1&ms=1&type=text" % b["id"], b"[exit 0]")
        t.join(3)
        self.assertFalse(t.is_alive())

    def test_what_nobody_waits_for_is_not_done(self):
        s = StandIn(self.url)
        s.poll()
        os.makedirs(os.path.join(self.root, "in"), exist_ok=True)
        with open(os.path.join(self.root, "in", "1.json"), "w") as f:
            json.dump({"id": "1766680000000-abcdef", "kind": "run", "cmd": "late", "at": time.time() - 60, "ttl": 40}, f)
        self.assertIsNone(s.poll())
        self.assertEqual([], os.listdir(os.path.join(self.root, "in")))

    def test_a_new_poll_sends_the_old_one_away(self):
        live.Link.poll.__defaults__ = (5.0,)
        s = StandIn(self.url)
        t0 = time.time()
        first = threading.Thread(target=s.poll, daemon=True)
        first.start()
        time.sleep(.2)
        threading.Thread(target=s.poll, daemon=True).start()
        first.join(3)
        self.assertFalse(first.is_alive())
        self.assertLess(time.time() - t0, 3)

    def test_nothing_is_touched_while_it_moves(self):
        s = self.unit(kmh=42, moving=True)
        touching = (("tap", "5", "5"), ("key", "3"), ("say", "x"), ("swipe", "1", "1", "2", "2", "100"), ("push", __file__, "/x"), ("install", __file__), ("run", "sleep 1; input tap 3 4"))
        for a in touching:
            code, text = self.cli(*a)
            self.assertEqual((1, True), (code, "moving" in text), a)
        self.assertEqual([True] * len(touching), [c.get("touch") for c in s.did])
        for a in (("shot",), ("run", "getprop input"), ("report", "j_car"), ("state",)):  # (looking goes on)
            self.assertEqual(0, self.cli(*a)[0], a)
            self.assertFalse(s.did[-1].get("touch"), a)

    def test_waiting_for_it(self):
        self.assertEqual(2, self.cli("wait", "--at-most", "0")[0])
        threading.Timer(.5, lambda: self.unit(kmh=0)).start()
        code, text = self.cli("wait", "--at-most", "20")
        self.assertEqual((0, True), (code, '"kmh": 0' in text))

    def test_off_says_so(self):
        s = StandIn(self.url)
        s.poll(bye="switched off in the car")
        code, text = self.cli("run", "x")
        self.assertEqual(2, code)
        self.assertIn("switched off in the car", text)
        self.assertEqual([], os.listdir(os.path.join(self.root, "in")))

    def test_no_request_can_ask_the_unit_for_anything(self):
        s = StandIn(self.url)
        s.poll()
        c = json.dumps({"id": "1766680000000-abcdef", "kind": "run", "cmd": "id", "at": time.time(), "do": {"kind": "run"}}).encode()
        for path in ("/api/live/ask", "/api/live/in", "/api/live/file?id=../in/x.json", "/api/live/", "/api/live"):
            for data in (c, None):
                self.assertIn(s.ask(path, data)[0], (400, 404), path)
        s.ask("/api/live/result?id=../in/1766680000000-abcdef&ok=1", c)
        s.ask("/api/live/poll", c)
        self.assertIsNone(s.poll())
        self.assertEqual([], os.listdir(os.path.join(self.root, "in")))

    def test_the_key_is_asked(self):
        s = StandIn(self.url)
        for key in (None, "wrong"):
            self.assertEqual(401, s.ask("/api/live/poll", b"{}", key)[0])
        self.assertIsNone(live.Folder(self.root).unit())

    def test_the_key_never_shows(self):
        self.unit(kmh=0)
        self.assertEqual("did: ( echo ***\n", self.cli("run", "echo " + KEY)[1])


if __name__ == "__main__":
    unittest.main(verbosity=2)
