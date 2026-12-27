# A stand-in for what the owner's analysis site publishes on GitHub, for trying the music screen on the emulator: site_standin.py <port>
# In the app (debug build): setprop debug.aura.site http://10.0.2.2:<port>, then start it again. Knows a few made-up songs
# (scripts/gen_test_songs.py has them), by their title or their video "vid-<title>": "Corniche Lights" and "Phone Song Two" with the
# letters' times, "Exit 12" and "Phone Song" as published before there were any, "Morning Heat" an error, anything else none.
# More songs: files as the site writes them (by-vid/<id>.json), in a folder given after the port.
import glob
import hashlib
import json
import os
import re
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT = int(sys.argv[1])
WORDS = ['First line of the song', 'Then the second one comes', 'A third with more words in it', 'Short fourth',
         'The fifth goes on and on', 'And a sixth for the road', 'Seven lights on the corniche', 'Eight more miles to go',
         'Nine is where it turns', 'Ten and the sea is near', 'Eleven nearly home', 'Twelve and the song is over']


def stamp(ms):
    return '%02d:%05.2f' % (ms // 60000, ms % 60000 / 1000)


def song(title, letters):
    """Lines 6 s apart, words 0.6 s each and a last one of 2 s, whose first letter is held."""
    lines, lrc = [], []
    for i, text in enumerate(WORDS):
        at = 3000 + i * 6000
        ws = text.split()
        times = [[at + k * 600, at + k * 600 + (600 if k < len(ws) - 1 else 2000)] for k in range(len(ws))]
        lrc.append('[%s]%s <%s>' % (stamp(at), ' '.join('<%s>%s' % (stamp(t[0]), w) for w, t in zip(ws, times)), stamp(times[-1][1])))
        times[-1] += [times[-1][0] + 1400, times[-1][0] + 1700]
        lines.append([at, times[-1][1], text, times])
    o = {'v': 1, 'id': title, 'video_id': 'vid-' + title.lower().replace(' ', '-'), 'title': title, 'artist': 'Test Artist', 'duration': 179.0,
         'word_coverage': 0.95, 'offset_ms': 0, 'enhanced_lrc': '\n'.join(lrc), 'updated_at': 1000}
    return dict(o, lines=lines) if letters else o


def by_title(title):
    # (cloud_sync.title_hash; its Arabic letters are left out here: a song with an Arabic title goes in a file, and is found by its video)
    return hashlib.sha1(re.sub('[^a-z0-9]+', ' ', title.lower()).strip().encode('utf-8')).hexdigest()[:16]


SONGS = [song(t, True) for t in ('Corniche Lights', 'Phone Song Two')] + [song(t, False) for t in ('Exit 12', 'Phone Song')]
for f in glob.glob(os.path.join(sys.argv[2], '*.json')) if len(sys.argv) > 2 else []:
    with open(f, encoding='utf-8') as g:
        SONGS.append(json.load(g))
FILES = {'/by-vid/%s.json' % s['video_id']: s for s in SONGS}
FILES.update({'/by-title/%s.json' % by_title(s['title']): [s] for s in SONGS if s['title'].isascii()})
BROKEN = {'/by-title/%s.json' % by_title('Morning Heat')}


class H(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def do_GET(self):
        code = 500 if self.path in BROKEN else 200 if self.path in FILES else 404
        b = json.dumps(FILES[self.path], ensure_ascii=False, separators=(',', ':')).encode('utf-8') if code == 200 else b'no'
        print(time.strftime('%H:%M:%S'), code, self.path, len(b), flush=True)
        self.send_response(code)
        self.send_header('Content-Length', str(len(b)))
        self.end_headers()
        self.wfile.write(b)


if __name__ == '__main__':
    print('listening', PORT, len(FILES), 'files', flush=True)
    ThreadingHTTPServer(('127.0.0.1', PORT), H).serve_forever()
