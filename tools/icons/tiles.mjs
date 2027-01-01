// node tools/icons/tiles.mjs <out dir>: the icons of the bottom row (tile_*, 60 px), of the Apps grid (app_*, 104 px; apptile_ink and apptile_white are the plates an app's own icon stands on) and of
// the list in Settings (nav_*, 38 px) and of the places music comes from (src_*, 52 and 72 px), drawn 8 times as large. Then python tools/icons/pack.py <out dir> brings them down into res/drawable-nodpi. Chrome, headless; no packages (Node 22). What the glyphs are is read out of
// res/drawable/ic_*.xml, so a changed glyph needs only a new run.
//
// A tile is one body of coloured glass: a deep gradient with its light from the top left, a soft pool of light in the upper half, more colour at the foot, a rim that is bright on top, thin at the
// sides and comes back a little at the bottom, and the glyph in white, a little darker at its foot, with a soft shadow in the tile's own colour. Nothing lies outside the shape: the row's glass has no shadows.
import { spawn } from 'node:child_process';
import { writeFileSync, readFileSync, mkdirSync, mkdtempSync, existsSync, rmSync } from 'node:fs';
import { resolve, join } from 'node:path';
import { pathToFileURL } from 'node:url';
const CHROME = process.env.CHROME || 'C:/Program Files/Google/Chrome/Application/chrome.exe';
const out = resolve(process.argv[2]), here = import.meta.dirname;
mkdirSync(out, { recursive: true });
const xml = n => readFileSync(join(here, '../../app/src/main/res/drawable', `ic_${n}.xml`), 'utf8');
const one = (s, a) => (s.match(new RegExp(`android:${a}="([^"]*)"`)) || [])[1];
const glyph = n => xml(n).split('<path').slice(1).map(p => ({ d: one(p, 'pathData'), even: one(p, 'fillType') === 'evenOdd', line: one(p, 'strokeColor') ? +one(p, 'strokeWidth') : 0 }));
// (from the top to the foot; `deep` is the colour of the glyph's shadow)
const C = {
  home: ['#8E93FF', '#6A6CF0', '#4A47CF', '#2B2791'], music: ['#FF8691', '#FB4A64', '#E01C48', '#8E0A2C'], phone: ['#74EC8B', '#3BCB5D', '#17A043', '#07602A'],
  apps: ['#76A3FF', '#3F77FF', '#1F50EA', '#0C2C94'], settings: ['#BCC1CD', '#8B919F', '#5F6573', '#30343E'], climate: ['#6FE3EE', '#27B7D3', '#0B87AE', '#04465F'],
};
const plates = {
  blue: C.apps, red: C.music, green: C.phone, grey: C.settings, orange: ['#FFC071', '#FB9A37', '#E9740F', '#8E4204'], violet: ['#AE9BFF', '#8265F4', '#5F40DB', '#2F1C8A'],
  teal: ['#5EE0DC', '#26B9BD', '#0C8F9B', '#04505A'], ink: ['#5A6274', '#3D4454', '#262B38', '#0E1119'], white: ['#FFFFFF', '#FBFCFE', '#EDF0F6', '#9AA3B5'],
};
const jobs = [
  ['tile_home', 60, C.home, 'home', 36], ['tile_map', 60, null], ['tile_music', 60, C.music, 'music', 36], ['tile_phone', 60, C.phone, 'phone', 34], ['tile_apps', 60, C.apps, 'apps', 31],
  ['tile_settings', 60, C.settings, 'gear', 37], ['tile_climate', 60, C.climate, 'fan', 39],
  ['tile_climate_bare', 60, C.climate], // (for the degrees, which the app writes on it: chrome/Rows.kt)
  ['apptile_ink', 104, plates.ink], ['apptile_white', 104, plates.white],
  ...[['yt', 'red'], ['radio', 'orange'], ['video', 'violet'], ['car', 'blue'], ['steering', 'grey'], ['tools', 'teal'], ['files', 'orange'], ['globe', 'blue'], ['clock', 'ink'], ['link', 'green'],
    ['camera_app', 'ink'], ['gallery', 'violet'], ['cam360', 'ink'], ['phone', 'green'], ['gear', 'grey']].map(([g, c]) => ['app_' + g.replace('_app', ''), 104, plates[c], g, 56]),
  // (what lies over an app's own picture when it fills the tile: the light of the others, or a hairline round a white one by day)
  ['apptile_rim', 104, 'rim'], ['apptile_line', 104, 'line'],
  ...[52, 72].flatMap(s => [['iphone', 'violet', .58], ['bluetooth', 'blue', .58], ['usb', 'teal', .62], ['yt', 'red', .58]].map(([g, c, z]) => ['src_' + g + '_' + s, s, plates[c], g, Math.round(s * z)])),
  ['nav_map', 38, null], ...[['screen', 'blue'], ['music', 'red'], ['mic', 'violet'], ['iphone', 'green'], ['car', 'grey']].map(([g, c]) => ['nav_' + g, 38, plates[c], g, 23]),
];
const glyphs = Object.fromEntries([...new Set(jobs.map(j => j[3]).filter(Boolean))].map(n => [n, glyph(n)]));
const page = `<!doctype html><meta charset="utf-8"><script>
const SS = 8, jobs = ${JSON.stringify(jobs)}, glyphs = ${JSON.stringify(glyphs)};
const rgba = (h, a) => 'rgba(' + [1, 3, 5].map(i => parseInt(h.slice(i, i + 2), 16)).join(',') + ',' + a + ')';
// the squircle of the app's surfaces: a superellipse, n = 5, inset by i
function shape(S, i) { const p = new Path2D(), r = S / 2 - i, n = 5; for (let k = 0; k <= 720; k++) { const t = k / 720 * 2 * Math.PI, c = Math.cos(t), s = Math.sin(t);
  p[k ? 'lineTo' : 'moveTo'](S / 2 + r * Math.sign(c) * Math.abs(c) ** (2 / n), S / 2 + r * Math.sign(s) * Math.abs(s) ** (2 / n)); } p.closePath(); return p; }
function canvas(S) { const c = document.createElement('canvas'); c.width = c.height = S; return [c, c.getContext('2d')]; }
function body(x, S, k, col) {
  const g = x.createLinearGradient(S * .36, 0, S * .64, S); g.addColorStop(0, col[0]); g.addColorStop(.46, col[1]); g.addColorStop(1, col[2]); x.fillStyle = g; x.fillRect(0, 0, S, S);
  // the light in it, from the top left, and the colour that gathers at the foot
  let r = x.createRadialGradient(S * .3, -S * .12, 0, S * .3, -S * .12, S * .92); r.addColorStop(0, 'rgba(255,255,255,.34)'); r.addColorStop(.45, 'rgba(255,255,255,.10)'); r.addColorStop(1, 'rgba(255,255,255,0)'); x.fillStyle = r; x.fillRect(0, 0, S, S);
  r = x.createRadialGradient(S * .62, S * 1.25, 0, S * .62, S * 1.25, S * .72); r.addColorStop(0, rgba(col[0], .55)); r.addColorStop(1, rgba(col[0], 0)); x.fillStyle = r; x.fillRect(0, 0, S, S);
}
function rim(x, S, k, strong) {
  // a line of light along the edge, inside the shape: bright on top, thin at the sides, back a little at the foot; and under the top one a soft inner glow
  const ring = (i, w) => { const p = new Path2D(); p.addPath(shape(S, i)); p.addPath(shape(S, i + w)); return p; };
  let g = x.createLinearGradient(S * .4, 0, S * .6, S); g.addColorStop(0, 'rgba(255,255,255,' + .78 * strong + ')'); g.addColorStop(.22, 'rgba(255,255,255,' + .30 * strong + ')'); g.addColorStop(.6, 'rgba(255,255,255,' + .10 * strong + ')'); g.addColorStop(1, 'rgba(255,255,255,' + .34 * strong + ')');
  x.fillStyle = g; x.fill(ring(0, 1.15 * k), 'evenodd');
  x.save(); x.clip(shape(S, 0)); x.filter = 'blur(' + 2.2 * k + 'px)'; g = x.createLinearGradient(0, 0, 0, S); g.addColorStop(0, 'rgba(255,255,255,' + .42 * strong + ')'); g.addColorStop(.35, 'rgba(255,255,255,0)'); g.addColorStop(1, 'rgba(255,255,255,' + .10 * strong + ')');
  x.fillStyle = g; x.fill(ring(0, 3.2 * k), 'evenodd'); x.restore();
}
// (white on a light wall: a hairline, heavier at the foot, in place of the light)
function line(x, S, k) { const p = new Path2D(); p.addPath(shape(S, 0)); p.addPath(shape(S, k)); const g = x.createLinearGradient(0, 0, 0, S); g.addColorStop(0, 'rgba(30,42,66,.09)'); g.addColorStop(1, 'rgba(30,42,66,.20)'); x.fillStyle = g; x.fill(p, 'evenodd'); }
function mark(x, S, k, col, g, px) {
  const [c, y] = canvas(S), s = px * k / 24, at = (S - px * k) / 2; y.setTransform(s, 0, 0, s, at, at);
  y.fillStyle = y.strokeStyle = '#fff'; y.lineCap = y.lineJoin = 'round';
  for (const q of g) if (q.line) { y.lineWidth = q.line; y.stroke(new Path2D(q.d)); } else y.fill(new Path2D(q.d), q.even ? 'evenodd' : 'nonzero');
  y.setTransform(1, 0, 0, 1, 0, 0); y.globalCompositeOperation = 'source-atop'; const v = y.createLinearGradient(0, at, 0, at + px * k); v.addColorStop(0, 'rgba(255,255,255,1)'); v.addColorStop(.5, 'rgba(255,255,255,0)'); v.addColorStop(1, rgba(col[0], .30)); y.fillStyle = v; y.fillRect(0, 0, S, S);
  x.save(); x.shadowColor = rgba(col[3], .55); x.shadowBlur = 5 * k; x.shadowOffsetY = 1.8 * k; x.drawImage(c, 0, 0); x.shadowColor = rgba(col[3], .35); x.shadowBlur = 1.2 * k; x.shadowOffsetY = .6 * k; x.drawImage(c, 0, 0); x.restore();
}
function map(x, S, k) {
  const L = (p, w, c) => { x.beginPath(); p.forEach(([a, b], i) => x[i ? 'lineTo' : 'moveTo'](a * k, b * k)); x.lineWidth = w * k; x.strokeStyle = c; x.stroke(); };
  const land = x.createLinearGradient(0, 0, S * .4, S); land.addColorStop(0, '#F5F8EF'); land.addColorStop(1, '#DCE9D3'); x.fillStyle = land; x.fillRect(0, 0, S, S);
  const water = x.createLinearGradient(S * .6, 0, S, S * .5); water.addColorStop(0, '#8ED6FF'); water.addColorStop(1, '#4DB1F3'); x.fillStyle = water; x.beginPath(); x.moveTo(33 * k, -2 * k); x.bezierCurveTo(37 * k, 12 * k, 44 * k, 22 * k, 62 * k, 31 * k); x.lineTo(62 * k, -2 * k); x.fill();
  const park = x.createLinearGradient(0, S * .6, 0, S); park.addColorStop(0, '#BEE5AE'); park.addColorStop(1, '#97D284'); x.fillStyle = park; x.beginPath(); x.moveTo(-2 * k, 40 * k); x.bezierCurveTo(10 * k, 34 * k, 22 * k, 40 * k, 31 * k, 62 * k); x.lineTo(-2 * k, 62 * k); x.fill();
  x.lineCap = 'round'; const roads = [[[[-4, 22], [64, 46]], 7], [[[18, 64], [30, -4]], 5]]; x.save(); x.shadowColor = 'rgba(60,80,70,.28)'; x.shadowBlur = 2 * k; x.shadowOffsetY = .6 * k; for (const [p, w] of roads) L(p, w, '#fff'); x.restore(); for (const [p, w] of roads) L(p, w, '#fff');
  const r = new Path2D('M12 48C20 40 22 34 26 30S38 24 43.5 17'); x.save(); x.scale(k, k); const b = x.createLinearGradient(12, 48, 44, 16); b.addColorStop(0, '#2B62F6'); b.addColorStop(1, '#4C8BFF'); x.shadowColor = 'rgba(16,48,150,.45)'; x.shadowBlur = 3 * k; x.shadowOffsetY = 1 * k; x.lineWidth = 5; x.strokeStyle = b; x.stroke(r); x.restore();
  const dot = (cx, cy, rr, f, sh) => { x.save(); if (sh) { x.shadowColor = 'rgba(12,34,90,.45)'; x.shadowBlur = 4 * k; x.shadowOffsetY = 1.2 * k; } x.fillStyle = f; x.beginPath(); x.arc(cx * k, cy * k, rr * k, 0, 7); x.fill(); x.restore(); };
  dot(44, 16.4, 7, '#fff', true); const d = x.createLinearGradient(0, 12 * k, 0, 21 * k); d.addColorStop(0, '#5B93FF'); d.addColorStop(1, '#2459F2'); dot(44, 16.4, 4.5, d);
  const v = x.createLinearGradient(0, 0, 0, S); v.addColorStop(0, 'rgba(255,255,255,.22)'); v.addColorStop(.4, 'rgba(255,255,255,0)'); v.addColorStop(1, 'rgba(30,60,60,.14)'); x.fillStyle = v; x.fillRect(0, 0, S, S);
}
window.out = {};
try { for (const [name, sz, col, g, px] of jobs) {
  const k = SS, S = sz * k, [c, x] = canvas(S);
  if (col === 'line') { line(x, S, k); window.out[name] = [sz, c.toDataURL('image/png')]; continue; }
  if (col === 'rim') {
    x.save(); x.clip(shape(S, 0)); const r = x.createRadialGradient(S * .3, -S * .12, 0, S * .3, -S * .12, S * .92); r.addColorStop(0, 'rgba(255,255,255,.22)'); r.addColorStop(.45, 'rgba(255,255,255,.06)'); r.addColorStop(1, 'rgba(255,255,255,0)'); x.fillStyle = r; x.fillRect(0, 0, S, S); x.restore();
    rim(x, S, k, .62); window.out[name] = [sz, c.toDataURL('image/png')]; continue;
  }
  x.save(); x.clip(shape(S, 0)); col ? body(x, S, k, col) : map(x, S, S / 60); if (g) mark(x, S, k, col, glyphs[g], px); x.restore(); if (name === 'apptile_white') line(x, S, k); else rim(x, S, k, !col ? .9 : col[1] === '#3D4454' ? .55 : .8);
  window.out[name] = [sz, c.toDataURL('image/png')]; }
window.done = 'ok'; } catch (e) { window.done = String(e.stack || e); }
</script>`;
writeFileSync(join(out, 'tiles.html'), page);
const prof = mkdtempSync(join(out, 'chrome-'));
const child = spawn(CHROME, ['--headless=new', '--remote-debugging-port=0', `--user-data-dir=${prof}`, '--no-first-run', '--disable-extensions', 'about:blank'], { stdio: 'ignore' });
const wait = ms => new Promise(r => setTimeout(r, ms));
try {
  const port = join(prof, 'DevToolsActivePort'); let l = [];
  for (let i = 0; l.length < 2; i++) { if (i > 300) throw new Error('Chrome did not start'); if (existsSync(port)) l = readFileSync(port, 'utf8').trim().split('\n'); if (l.length < 2) await wait(100); }
  const ws = new WebSocket(`ws://127.0.0.1:${l[0].trim()}${l[1].trim()}`); await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
  let id = 0; const open = new Map(); ws.onmessage = e => { const m = JSON.parse(e.data), p = open.get(m.id); if (p) { open.delete(m.id); m.error ? p[1](new Error(m.error.message)) : p[0](m.result); } };
  const send = (method, params, sessionId) => new Promise((r, j) => { open.set(++id, [r, j]); ws.send(JSON.stringify({ id, method, params, sessionId })); });
  const { targetId } = await send('Target.createTarget', { url: 'about:blank' }), { sessionId } = await send('Target.attachToTarget', { targetId, flatten: true });
  const ask = async x => (await send('Runtime.evaluate', { expression: x, returnByValue: true }, sessionId)).result.value;
  await send('Page.navigate', { url: pathToFileURL(join(out, 'tiles.html')).href }, sessionId);
  let done; for (let i = 0; !(done = await ask('window.done')); i++) { if (i > 300) throw new Error('the page did not finish'); await wait(100); }
  if (done !== 'ok') throw new Error(done);
  const all = JSON.parse(await ask('JSON.stringify(window.out)'));
  for (const [k, [, u]] of Object.entries(all)) writeFileSync(join(out, k + '@8.png'), Buffer.from(u.split(',')[1], 'base64'));
  console.log(Object.keys(all).length + ' tiles'); await send('Browser.close').catch(() => {});
} finally { child.kill(); await wait(400); try { rmSync(prof, { recursive: true, force: true }); } catch {} }
