#!/usr/bin/env python3
"""The live link with the unit (AMRI 2.0.0-beta.18): while its owner has it switched on in the car (Settings > Car and
system > Live link), this PC sees the unit's screen, reads what it says and tries things on it, at once.

The car is behind a phone's network and nothing can reach it from outside, so the unit asks and the server answers
(server.py; the shared key as on every other route):

  POST /api/live/poll                   body: what the unit says of itself (JSON). The answer waits up to HOLD seconds
                                        for something to do: {"ok": true, "do": {...} or null}
  POST /api/live/result?id=&ok=&ms=&type=      body: what came of it
  GET  /api/live/file?id=&from=         a file on its way onto the unit, from that byte on (a phone's network breaks off)

What is to be done comes from THIS PC'S DISK and from nowhere else: a file in <cache>/live/in, which only a program on
this PC can put there (the commands below). No request can, whoever has the key: there is no route for it, and there
must never be one, since what is asked for runs in the unit's root shell.

    python live.py state                          is the unit there, and what does it say of itself
    python live.py wait [--at-most 3600]          until it is there
    python live.py shot [--png]                   its screen, into <cache>/live/shots
    python live.py film 8 [--every 0.3]           so many in a row
    python live.py run "getprop ro.build.id"      a shell command (root), its output and its exit code
    python live.py report [j_car q_phone ...]     parts of the Screen check, as they are now
    python live.py pull /sdcard/x.txt [here]      a file from the unit
    python live.py push here.txt /sdcard/x.txt    a file onto it
    python live.py tap 512 560 | swipe x y x y ms | key 3
    python live.py say "open the driver's door"   words on its screen, until its button is tapped (or --wait seconds)
    python live.py install build.apk              an AMRI build of the same signature

While the car moves nothing is touched: the unit refuses tap, swipe, key, say, push and install (and a run that calls
"input"), looking goes on.
AMRI_LYRICS_CACHE says where the cache is when this does not run from the main checkout.
"""
import argparse
import hashlib
import json
import os
import re
import secrets
import shutil
import sys
import threading
import time

HERE = os.path.dirname(os.path.abspath(__file__))
HOLD = 22.0           # a poll is held this long: under the tunnel's own limit (100 s) and the unit's
TTL = 40.0            # what nobody came for in this time is not done any more: whoever asked has gone
THERE = 40.0          # a unit not heard from for longer is not there
MAX_SAID = 16 * 1024
MAX_RESULT = 64 * 1024 * 1024
ID = re.compile(r"^[0-9]{10,16}-[0-9a-f]{6}$")
TOUCH = re.compile(r"\binput\s+(\w+\s+)?(tap|swipe|draganddrop|keyevent|text|press|motionevent)\b")


def cache():
    return os.environ.get("AMRI_LYRICS_CACHE") or os.path.join(os.path.dirname(os.path.dirname(os.path.dirname(HERE))), "lyrics-cache")


class Folder:
    """<cache>/live: in (to be done), out (what came of it), files (on their way onto the unit), unit.json (what the unit last said)."""

    def __init__(self, root):
        self.root = root
        self.todo = os.path.join(root, "in")
        self.out = os.path.join(root, "out")
        self.files = os.path.join(root, "files")
        self.said = os.path.join(root, "unit.json")

    def make(self):
        for d in (self.todo, self.out, self.files):
            os.makedirs(d, exist_ok=True)
        return self

    @staticmethod
    def write(path, data):
        """Whole or not at all: the other side looks at these folders all the time."""
        part = "%s.%s.part" % (path, secrets.token_hex(3))
        with open(part, "wb") as f:
            f.write(data)
        for n in range(20):
            try:
                os.replace(part, path)
                return
            except PermissionError:  # (Windows: somebody reads it this very moment)
                time.sleep(.02)
        os.remove(part)

    def unit(self):
        try:
            with open(self.said, encoding="utf-8") as f:
                return json.load(f)
        except (OSError, ValueError):
            return None


def old(c, now=None):
    return (now or time.time()) - float(c.get("at") or 0) > float(c.get("ttl") or TTL)


# ---------------------------------------------------------------------------------------------- the server's side
class Link:
    def __init__(self, root):
        self.f = Folder(root)
        self.lock = threading.Lock()
        self.turn = 0
        self.given = None

    def poll(self, said, hold=HOLD):
        """What the unit is to do next, or None after [hold] seconds (at once when it says hello: it shows its owner that this PC
        is there). One waits at a time: a new one sends the one before it away (its connection is dead, or it would take what
        is to be done and tell nobody)."""
        self.f.make()
        with self.lock:
            self.turn += 1
            turn = self.turn
        said = dict(said, seen=time.time())
        self.f.write(self.f.said, json.dumps(said, ensure_ascii=False).encode("utf-8"))
        if said.get("bye"):
            return None
        g = self.given
        if g is not None and said.get("last") != g["id"] and not old(g):
            return g  # (it went out and never came there)
        end = time.monotonic() + (0 if said.get("hello") else hold)
        while True:
            with self.lock:
                if turn != self.turn:
                    return None
                c = self.take()
                if c is not None:
                    self.given = c
                    return c
            if time.monotonic() >= end:
                return None
            time.sleep(.04)

    def take(self):
        for name in sorted(os.listdir(self.f.todo)):
            if not name.endswith(".json"):
                continue
            path = os.path.join(self.f.todo, name)
            try:
                with open(path, encoding="utf-8") as f:
                    c = json.load(f)
                os.remove(path)
            except (OSError, ValueError):
                continue
            if isinstance(c, dict) and ID.match(str(c.get("id"))) and not old(c):
                return c
        return None

    def result(self, i, ok, ms, kind, data):
        if not ID.match(i):
            return False
        self.f.make()
        self.f.write(os.path.join(self.f.out, i + ".bin"), data)
        head = {"id": i, "ok": ok, "ms": ms, "type": kind, "bytes": len(data), "at": time.time()}
        self.f.write(os.path.join(self.f.out, i + ".json"), json.dumps(head).encode("utf-8"))
        return True

    def file(self, i):
        path = os.path.join(self.f.files, i)
        return path if ID.match(i) and os.path.isfile(path) else None

    def tidy(self, age=86400.0):
        """What was never fetched, a day later."""
        now = time.time()
        for d in (self.f.todo, self.f.out, self.f.files):
            if os.path.isdir(d):
                for name in os.listdir(d):
                    p = os.path.join(d, name)
                    try:
                        if now - os.path.getmtime(p) > age:
                            os.remove(p)
                    except OSError:
                        pass


# ---------------------------------------------------------------------------------------------- this PC's side
class Gone(Exception):
    pass


class Unit:
    def __init__(self, root):
        self.f = Folder(root).make()

    def there(self):
        u = self.f.unit()
        if not u:
            raise Gone("the unit has never been on the live link")
        ago = time.time() - u.get("seen", 0)
        if u.get("bye"):
            raise Gone("the live link is off: %s, %s ago" % (u.get("bye"), span(ago)))
        if ago > THERE:
            raise Gone("the unit is not on the line: last heard %s ago" % span(ago))
        return u

    def ask(self, kind, timeout=20.0, **more):
        """(head, bytes) of what came of it. With touch=True the unit does it only while the car stands."""
        self.there()
        i = "%d-%s" % (int(time.time() * 1000), secrets.token_hex(3))
        c = dict(more, id=i, kind=kind, at=time.time(), ttl=TTL, timeout=int(timeout * 1000))
        todo = os.path.join(self.f.todo, i + ".json")
        self.f.write(todo, json.dumps(c, ensure_ascii=False).encode("utf-8"))
        head, body = os.path.join(self.f.out, i + ".json"), os.path.join(self.f.out, i + ".bin")
        end = time.monotonic() + TTL + timeout + 15
        while time.monotonic() < end:
            if os.path.isfile(head):
                try:
                    with open(head, encoding="utf-8") as f:
                        h = json.load(f)
                    with open(body, "rb") as f:
                        data = f.read()
                except (OSError, ValueError):
                    time.sleep(.03)
                    continue
                for p in (head, body):
                    try:
                        os.remove(p)
                    except OSError:
                        pass
                return h, data
            if os.path.isfile(todo) and old(c):
                try:
                    os.remove(todo)
                except OSError:
                    pass
                raise Gone("the unit did not come for it")
            time.sleep(.03)
        raise Gone("no answer (the unit took it, and nothing came back)")

    def keep(self, folder, ext, data):
        d = os.path.join(self.f.root, folder)
        os.makedirs(d, exist_ok=True)
        t = time.time()
        p = os.path.join(d, time.strftime("%Y-%m-%dT%H-%M-%S", time.localtime(t)) + "-%03d.%s" % (int(t * 1000) % 1000, ext))
        with open(p, "wb") as f:
            f.write(data)
        return p

    def shell(self, cmd, timeout=20.0, touch=False):
        """(exit code or None, the output) of [cmd], its errors with it."""
        h, data = self.ask("run", timeout, cmd="( %s\n) 2>&1; echo \"[exit $?]\"" % cmd, touch=touch or bool(TOUCH.search(cmd)))
        text = data.decode("utf-8", "replace").replace("\r\n", "\n").rstrip("\n")
        m = re.search(r"\[exit (\d+)\]$", text)
        return (int(m.group(1)) if m else None), (text[:m.start()].rstrip("\n") if m else text), h


def span(s):
    return "%d s" % s if s < 120 else "%d min" % (s / 60) if s < 7200 else "%.1f h" % (s / 3600)


def masked(text, root):
    """The server's own key never shows, wherever it stood."""
    try:
        with open(os.path.join(os.path.dirname(root), "server", "config.json"), encoding="utf-8") as f:
            key = str(json.load(f).get("key") or "")
    except (OSError, ValueError):
        key = ""
    return text.replace(key, "***") if len(key) >= 4 else text


def main(argv=None):
    for s in (sys.stdout, sys.stderr):
        try:
            s.reconfigure(encoding="utf-8")
        except Exception:
            pass
    ap = argparse.ArgumentParser(description="AMRI's live link: the unit's screen and shell, from this PC")
    ap.add_argument("--cache", default=cache())
    sub = ap.add_subparsers(dest="do", required=True)
    sub.add_parser("state")
    p = sub.add_parser("wait")
    p.add_argument("--at-most", type=float, default=3600.0)
    p = sub.add_parser("shot")
    p.add_argument("--png", action="store_true", help="every pixel as it is")
    p = sub.add_parser("film")
    p.add_argument("count", type=int)
    p.add_argument("--every", type=float, default=0.0)
    p = sub.add_parser("run")
    p.add_argument("cmd")
    p.add_argument("--timeout", type=float, default=20.0)
    p = sub.add_parser("report")
    p.add_argument("parts", nargs="*")
    p.add_argument("--timeout", type=float, default=60.0)
    p = sub.add_parser("pull")
    p.add_argument("there")
    p.add_argument("here", nargs="?")
    p.add_argument("--timeout", type=float, default=120.0)
    p = sub.add_parser("push")
    p.add_argument("here")
    p.add_argument("there")
    p = sub.add_parser("tap")
    p.add_argument("at", type=int, nargs=2)
    p = sub.add_parser("swipe")
    p.add_argument("at", type=int, nargs=5)
    p = sub.add_parser("key")
    p.add_argument("code")
    p = sub.add_parser("say")
    p.add_argument("words")
    p.add_argument("--wait", type=float, default=90.0)
    p = sub.add_parser("install")
    p.add_argument("apk")
    a = ap.parse_args(argv)
    root = os.path.join(a.cache, "live")
    u = Unit(root)

    def out(text):
        print(masked(text, root))

    def ran(cmd, timeout=20.0, touch=False):
        code, text, h = u.shell(cmd, timeout, touch)
        if text:
            out(text)
        if h["ok"] and code:
            out("[exit %s]" % code)
        return 0 if h["ok"] and code == 0 else 1

    try:
        if a.do in ("state", "wait"):
            end = time.monotonic() + (a.at_most if a.do == "wait" else 0)
            while True:
                try:
                    u.there()
                    break
                except Gone:
                    if time.monotonic() >= end:
                        raise
                    time.sleep(1)
            h, data = u.ask("state", 5.0)
            out(json.dumps(json.loads(data), ensure_ascii=False) if h["ok"] else data.decode("utf-8", "replace"))
            return 0 if h["ok"] else 1
        elif a.do in ("shot", "film"):
            for n in range(a.count if a.do == "film" else 1):
                t0 = time.monotonic()
                h, data = u.ask("shot", 20.0, png=bool(getattr(a, "png", False)))
                if not h["ok"]:
                    raise Gone("no picture: %s" % data.decode("utf-8", "replace")[:300])
                out("%s  (%d KB, %d ms on the unit, %d ms in all)" % (u.keep("shots", h["type"], data), len(data) // 1024, h["ms"], (time.monotonic() - t0) * 1000))
                if a.do == "film" and n + 1 < a.count:
                    time.sleep(max(0.0, a.every - (time.monotonic() - t0)))
        elif a.do == "run":
            return ran(a.cmd, a.timeout)
        elif a.do == "report":
            h, data = u.ask("report", a.timeout, parts=a.parts)
            text = masked(data.decode("utf-8", "replace"), root)
            if a.parts and len(text) < 20000:
                print(text)
            else:
                print(u.keep("reports", "json", text.encode("utf-8")))
            return 0 if h["ok"] else 1
        elif a.do == "pull":
            h, data = u.ask("run", a.timeout, cmd="cat '%s'" % a.there.replace("'", "'\\''"))
            here = a.here or os.path.join(root, "pulled", os.path.basename(a.there.rstrip("/")) or "file")
            os.makedirs(os.path.dirname(os.path.abspath(here)), exist_ok=True)
            with open(here, "wb") as f:
                f.write(data)
            print("%s  (%d bytes)" % (here, len(data)))
            return 0 if h["ok"] and data else 1
        elif a.do in ("push", "install"):
            here, there = (a.here, a.there) if a.do == "push" else (a.apk, "/data/local/tmp/amri-live.apk")
            i = "%d-%s" % (int(time.time() * 1000), secrets.token_hex(3))
            box = os.path.join(u.f.files, i)
            shutil.copyfile(here, box)
            try:
                with open(box, "rb") as f:
                    data = f.read()
                h, said = u.ask("put", 300.0, touch=True, file=i, path=there, bytes=len(data), sha256=hashlib.sha256(data).hexdigest())
            finally:
                try:
                    os.remove(box)
                except OSError:
                    pass
            out(said.decode("utf-8", "replace"))
            if not h["ok"]:
                return 1
            if a.do == "install":
                # (AMRI's own process goes with it: the shell does it behind its back, and what came of it stands in a file.
                # adbd hangs up on a shell's whole group when the shell ends: the one behind must not hear that)
                return ran("rm -f %s.log; trap '' HUP; setsid sh -c 'sleep 1; pm install -r -d %s > %s.log 2>&1; am start -a android.intent.action.MAIN -c android.intent.category.HOME >/dev/null 2>&1' </dev/null >/dev/null 2>&1 & sleep .5; echo 'installing: wait, then read %s.log'" % ((there,) * 4), touch=True)
        elif a.do == "say":
            h, said = u.ask("say", a.wait + 5, touch=True, text=a.words, wait=int(a.wait * 1000))
            out(said.decode("utf-8", "replace"))
            return 0 if h["ok"] else 1
        else:
            return ran({"tap": "input tap %d %d", "swipe": "input swipe %d %d %d %d %d"}[a.do] % tuple(a.at) if a.do != "key" else "input keyevent %s" % re.sub(r"\W", "", a.code), touch=True)
    except Gone as e:
        out(str(e))
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
