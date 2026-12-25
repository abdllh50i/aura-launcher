// node above.mjs <parts dir> <out dir> [off]: the car from above with each part open, drawn by live.js over the camera of CarBaker's picture from above (above.py says which): what each
// part adds (<theme>-<part>.png), and where the shut car goes (<theme>-<part>-cut.png). off: with its lamps off. Chrome, headless; no packages (Node 22).
import { spawn } from 'node:child_process';
import { writeFileSync, readFileSync, mkdirSync, mkdtempSync, existsSync, rmSync } from 'node:fs';
import { resolve, join } from 'node:path';
import { pathToFileURL } from 'node:url';
const CHROME = process.env.CHROME || 'C:/Program Files/Google/Chrome/Application/chrome.exe';
const parts = pathToFileURL(resolve(process.argv[2])).href, out = resolve(process.argv[3]), here = import.meta.dirname, W = 1120, H = 2240;
mkdirSync(out, { recursive: true });
const light = readFileSync(join(here, 'light.json'), 'utf8');
const glsl = t => readFileSync(join(here, '../light', t + '.glsl'), 'utf8').replace(/uniform float uEnvScale;/, '').replace(/ \* uEnvScale/, '').replace(/^\/\/.*$/gm, '');
// (what CarParts.kt says of a theme)
const themes = { night: { exposure: .86, hole: [.016, .018, .024], lamps: 1, dome: [1.25, 1.14, 1], shade: [.008, .012, .024], shadeA: .42, pool: null }, day: { exposure: .66, hole: [.05, .052, .058], lamps: .25, dome: [.35, .32, .28], shade: [.22, .26, .33], shadeA: .26, pool: null } };
if (process.argv[4] === 'off') for (const t of Object.values(themes)) t.lamps = 0;
const page = `<!doctype html><meta charset="utf-8"><script src="${pathToFileURL(join(here, 'live.js')).href}"></script><script>
const load = u => new Promise((r, j) => { const i = new Image(); i.onload = () => r(i); i.onerror = () => j(new Error('no ' + u)); i.src = u; });
(async () => {
  const SH = ${light}, ENV = { night: ${JSON.stringify(glsl('night'))}, day: ${JSON.stringify(glsl('day'))} }, T = ${JSON.stringify(themes)};
  const view = { e: 89.5, fov: 10, ty: 0, W: ${W}, H: ${H}, margin: .92, k: 1, x: 0, y: 0 };
  const bin = await (await fetch('${parts}/car-parts.bin')).arrayBuffer(), atlas = await load('${parts}/car-parts.webp'); window.out = {};
  for (const th of ['night', 'day']) {
    const c = document.createElement('canvas'); c.width = ${W}; c.height = ${H};
    const gl = c.getContext('webgl', { preserveDrawingBuffer: true, antialias: false, alpha: true, premultipliedAlpha: true, stencil: true, depth: true });
    const blank = document.createElement('canvas'); blank.width = blank.height = 2;
    const live = new Live(gl, bin, atlas, blank, ENV[th], SH[th], T[th]);
    for (const k of ['fl', 'fr', 'bl', 'br', 'lid', 'bonnet']) for (const mask of [0, 1]) {
      live.draw(90, { [k]: 1 }, [0, 0, ${W}, ${H}], 0, { view, mask, leak: !!mask, dome: 1 }); gl.finish();
      window.out[th + '-' + k + (mask ? '-cut' : '')] = c.toDataURL('image/png');
    }
  }
  window.done = 'ok';
})().catch(e => { window.done = String(e && e.stack || e); });
</script>`;
writeFileSync(join(out, 'above.html'), page);
const prof = mkdtempSync(join(out, 'chrome-'));
const child = spawn(CHROME, ['--headless=new', '--remote-debugging-port=0', `--user-data-dir=${prof}`, '--no-first-run', '--disable-extensions', '--allow-file-access-from-files', '--disable-web-security', '--use-angle=d3d11', '--ignore-gpu-blocklist', '--enable-webgl', 'about:blank'], { stdio: 'ignore' });
const wait = ms => new Promise(r => setTimeout(r, ms));
try {
  const port = join(prof, 'DevToolsActivePort'); let l = [];
  for (let i = 0; l.length < 2; i++) { if (i > 300) throw new Error('Chrome did not start'); if (existsSync(port)) l = readFileSync(port, 'utf8').trim().split('\n'); if (l.length < 2) await wait(100); }
  const ws = new WebSocket(`ws://127.0.0.1:${l[0].trim()}${l[1].trim()}`); await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
  let id = 0; const open = new Map(); ws.onmessage = e => { const m = JSON.parse(e.data), p = open.get(m.id); if (p) { open.delete(m.id); m.error ? p[1](new Error(m.error.message)) : p[0](m.result); } };
  const send = (method, params, sessionId) => new Promise((r, j) => { open.set(++id, [r, j]); ws.send(JSON.stringify({ id, method, params, sessionId })); });
  const { targetId } = await send('Target.createTarget', { url: 'about:blank' }), { sessionId } = await send('Target.attachToTarget', { targetId, flatten: true });
  const ask = async x => (await send('Runtime.evaluate', { expression: x, returnByValue: true }, sessionId)).result.value;
  await send('Page.navigate', { url: pathToFileURL(join(out, 'above.html')).href }, sessionId);
  let done; for (let i = 0; !(done = await ask('window.done')); i++) { if (i > 600) throw new Error('the page did not finish'); await wait(100); }
  if (done !== 'ok') throw new Error(done);
  const all = JSON.parse(await ask('JSON.stringify(window.out)'));
  for (const [k, u] of Object.entries(all)) writeFileSync(join(out, k + '.png'), Buffer.from(u.split(',')[1], 'base64'));
  console.log(Object.keys(all).length + ' pictures'); await send('Browser.close').catch(() => {});
} finally { child.kill(); await wait(400); try { rmSync(prof, { recursive: true, force: true }); } catch {} }
