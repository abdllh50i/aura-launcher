// The live pass over the car's frames as ui/CarParts.kt draws it, in a browser (WebGL 1 = ES 2). above.mjs draws the car from above with it.
const VS = `
attribute vec3 a_p; attribute vec2 a_l; attribute vec3 a_n; attribute vec2 a_t;
uniform mat4 u_m; uniform mat4 u_part; uniform vec2 u_rot;
varying vec3 v_n; varying vec3 v_w; varying vec2 v_t; varying vec2 v_l;
void main() {
  vec4 q = u_part * vec4(a_p / 256.0, 1.0);
  vec3 n = mat3(u_part[0].xyz, u_part[1].xyz, u_part[2].xyz) * a_n;
  v_w = vec3(u_rot.x * q.x + u_rot.y * q.z, q.y, u_rot.x * q.z - u_rot.y * q.x);
  v_n = vec3(u_rot.x * n.x + u_rot.y * n.z, n.y, u_rot.x * n.z - u_rot.y * n.x);
  v_t = a_t; v_l = a_l;
  gl_Position = u_m * vec4(v_w, 1.0);
}`;
const FS = env => `
precision highp float;
varying vec3 v_n; varying vec3 v_w; varying vec2 v_t; varying vec2 v_l;
uniform sampler2D u_tex; uniform vec3 u_cam; uniform vec3 u_sh[9]; uniform vec3 u_dome; uniform float u_exp; uniform float u_dim; uniform float u_tail; uniform float u_back;
${env}
vec3 sh(vec3 n) { return max(vec3(0.), u_sh[0] + u_sh[1] * n.y + u_sh[2] * n.z + u_sh[3] * n.x + u_sh[4] * (n.x * n.y) + u_sh[5] * (n.y * n.z) + u_sh[6] * (3. * n.z * n.z - 1.) + u_sh[7] * (n.x * n.z) + u_sh[8] * (n.x * n.x - n.y * n.y)); }
vec3 aces(vec3 x) { return clamp((x * (2.51 * x + .03)) / (x * (2.43 * x + .59) + .14), 0., 1.); }
void main() {
  vec4 t = texture2D(u_tex, v_t);
  vec3 b = pow(t.rgb, vec3(2.2)), N = normalize(v_n), V = normalize(u_cam - v_w);
  float g = t.a, nv = max(dot(N, V), .02), f = pow(1. - nv, 5.);
  vec3 R = reflect(-V, N);
  float ao = v_l.x;
  if (u_back > .5 && !gl_FrontFacing) { b = vec3(.012); g = 0.; N = -N; ao = .4; }
  vec3 c = b * sh(N) * ao;
  vec3 room = mix(sh(R), env(R), smoothstep(.35, .95, g));
  float paint = clamp(dot(b, vec3(.3333)) * 1.6, 0., 1.) * .8;
  c += room * (.04 + .96 * f * g) * (1. + paint) * ao;
  c += b * u_dome * v_l.y;
  if (v_l.y > .97) c += b * 1.4;
  c += vec3(1., .035, .025) * smoothstep(.03, .16, b.r - 1.8 * max(b.g, b.b)) * .75 * u_tail;
  gl_FragColor = vec4(pow(aces(c * u_exp), vec3(1. / 2.2)) * u_dim, 1.);
}`;
const VS0 = `
attribute vec3 a_p; attribute vec3 a_n; uniform mat4 u_m; uniform mat4 u_part; uniform vec2 u_rot; uniform float u_grow;
void main() { vec4 q = u_part * vec4(a_p / 256.0 + a_n * u_grow, 1.0); gl_Position = u_m * vec4(u_rot.x * q.x + u_rot.y * q.z, q.y, u_rot.x * q.z - u_rot.y * q.x, 1.0); }`;
const FS0 = `precision mediump float; uniform sampler2D u_wall; uniform vec4 u_c; uniform vec2 u_px; void main() { gl_FragColor = u_c.a > .5 ? u_c : vec4(0.); }`;
// a soft dark patch, or a pool of light, on the floor: how far a point is from a line under the door
const VSF = `attribute vec2 a_p; uniform mat4 u_m; uniform vec2 u_rot; varying vec2 v_p; void main() { v_p = a_p; gl_Position = u_m * vec4(u_rot.x * a_p.x + u_rot.y * a_p.y, 0.05, u_rot.x * a_p.y - u_rot.y * a_p.x, 1.0); }`;
const FSF = `precision highp float; varying vec2 v_p; uniform vec4 u_seg; uniform vec4 u_col; uniform vec2 u_soft; void main() { vec2 a = u_seg.xy, b = u_seg.zw - a; float t = clamp(dot(v_p - a, b) / max(dot(b, b), .01), 0., 1.); float d = length(v_p - a - b * t); float k = exp(-d * d / u_soft.x) * smoothstep(0., u_soft.y, t + .001) ; gl_FragColor = vec4(u_col.rgb * k, u_col.a * k); }`;

const M4 = { id: () => new Float32Array([1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1]),
  mul: (a, b) => { const o = new Float32Array(16); for (let c = 0; c < 4; c++) for (let r = 0; r < 4; r++) { let s = 0; for (let k = 0; k < 4; k++) s += a[k * 4 + r] * b[c * 4 + k]; o[c * 4 + r] = s; } return o; },
  hinge: (h, deg) => { const [px, py, pz, ax, ay, az] = h, a = deg * Math.PI / 180, c = Math.cos(a), s = Math.sin(a), t = 1 - c; const r = [c + ax * ax * t, ax * ay * t + az * s, ax * az * t - ay * s, 0, ax * ay * t - az * s, c + ay * ay * t, ay * az * t + ax * s, 0, ax * az * t + ay * s, ay * az * t - ax * s, c + az * az * t, 0];
    const q = [px, py, pz]; const tr = [0, 1, 2].map(i => q[i] - (r[i] * px + r[4 + i] * py + r[8 + i] * pz)); return new Float32Array([...r, ...tr, 1]); } };
// the camera of the frames (CarBaker): 24 degrees, 14 up, the whole car at every angle
function camera(rect, dx, P = { e: 14, fov: 24, ty: 58.651 * .42, W: 2560, H: 1440, margin: .86, k: .335, x: 291, y: 88 }) {
  const mn = [-95.0432, 0, -40.6863], mx = [95.0432, 58.651, 40.6863], rad = .5 * Math.hypot(mx[0] - mn[0], mx[1] - mn[1], mx[2] - mn[2]) * 1.02, ty = P.ty, e = P.e * Math.PI / 180, W = P.W, H = P.H, asp = W / H, f = 1 / Math.tan(P.fov / 2 * Math.PI / 180);
  let d = rad * 3; const proj = (p, yaw, d) => { const y = yaw * Math.PI / 180, c = Math.cos(y), s = Math.sin(y), x = c * p[0] + s * p[2], z = -s * p[0] + c * p[2], qy = p[1] - ty - d * Math.sin(e), qz = z - d * Math.cos(e); const vy = Math.cos(e) * qy - Math.sin(e) * qz, vz = Math.sin(e) * qy + Math.cos(e) * qz; return [f / asp * x / -vz, f * vy / -vz]; };
  for (let n = 0; n < 8; n++) { let w = 0; for (let a = 0; a < 360; a += 5) for (let c = 0; c < 8; c++) { const q = proj([c & 1 ? mx[0] : mn[0], c & 2 ? mx[1] : mn[1], c & 4 ? mx[2] : mn[2]], a, d); w = Math.max(w, Math.abs(q[0]), Math.abs(q[1])); } d *= w / P.margin; }
  // ndc of the master -> px of the screen -> ndc of the rect
  const k = P.k, sx = k * W / 2, ox = P.x + dx + k * W / 2, sy = k * H / 2, oy = P.y + k * H / 2; const [rx, ry, rw, rh] = rect; const ax = 2 * sx / rw, bx = 2 * (ox - rx) / rw - 1, ay = 2 * sy / rh, by = 1 - 2 * (oy - ry) / rh;
  const near = d - 125, far = d + 125, A = -(far + near) / (far - near), B = -2 * far * near / (far - near), ce = Math.cos(e), se = Math.sin(e);
  // view rows
  const vx = [1, 0, 0, 0], vy = [0, ce, -se, -(ce * (ty + d * se) - se * d * ce)], vz = [0, se, ce, -(se * (ty + d * se) + ce * d * ce)];
  const wv = vz.map(v => -v); const rowx = vx.map((v, i) => f / asp * v * ax + bx * wv[i]), rowy = vy.map((v, i) => f * v * ay + by * wv[i]), rowz = vz.map((v, i) => A * v + (i === 3 ? B : 0)); const m = new Float32Array(16); [rowx, rowy, rowz, wv].forEach((r, i) => r.forEach((v, j) => { m[j * 4 + i] = v; }));
  return { m, cam: [0, ty + d * se, d * ce], d };
}
class Live {
  constructor(gl, bin, atlas, wall, env, sh, theme) {
    this.gl = gl; const n = new DataView(bin).getUint32(0, true); const head = JSON.parse(new TextDecoder().decode(new Uint8Array(bin, 4, n))); this.meshes = Object.fromEntries(head.meshes.map(m => [m.name, m])); const o = 4 + n;
    this.vbo = gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER, this.vbo); gl.bufferData(gl.ARRAY_BUFFER, new Uint8Array(bin, o, head.vertices * 16), gl.STATIC_DRAW);
    this.ibo = gl.createBuffer(); gl.bindBuffer(gl.ELEMENT_ARRAY_BUFFER, this.ibo); gl.bufferData(gl.ELEMENT_ARRAY_BUFFER, new Uint8Array(bin, o + head.vertices * 16, head.indices * 2), gl.STATIC_DRAW);
    this.quad = gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER, this.quad); gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-160, -120, 160, -120, -160, 120, 160, 120]), gl.STATIC_DRAW);
    const prog = (v, f, at) => { const p = gl.createProgram(); for (const [t, s] of [[gl.VERTEX_SHADER, v], [gl.FRAGMENT_SHADER, f]]) { const x = gl.createShader(t); gl.shaderSource(x, s); gl.compileShader(x); if (!gl.getShaderParameter(x, gl.COMPILE_STATUS)) throw new Error(gl.getShaderInfoLog(x)); gl.attachShader(p, x); } at.forEach((a, i) => gl.bindAttribLocation(p, i, a)); gl.linkProgram(p); if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw new Error(gl.getProgramInfoLog(p)); const u = {}; return { p, u: k => u[k] ?? (u[k] = gl.getUniformLocation(p, k)) }; };
    this.lit = prog(VS, FS(env), ['a_p', 'a_l', 'a_n', 'a_t']); this.flat = prog(VS0, FS0, ['a_p', 'a_l', 'a_n']); this.floor = prog(VSF, FSF, ['a_p']); this.sh = sh; this.theme = theme;
    const tex = (im, unit, fl) => { const t = gl.createTexture(); gl.activeTexture(gl.TEXTURE0 + unit); gl.bindTexture(gl.TEXTURE_2D, t); gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, fl); gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, im); gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE); return t; };
    this.atlas = tex(atlas, 0, false); gl.activeTexture(gl.TEXTURE0); gl.generateMipmap(gl.TEXTURE_2D); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR_MIPMAP_LINEAR); this.wall = tex(wall, 1, true);
  }
  geo(p, m, all) { const gl = this.gl, b = m.v * 16; gl.bindBuffer(gl.ARRAY_BUFFER, this.vbo); gl.enableVertexAttribArray(0); gl.vertexAttribPointer(0, 3, gl.SHORT, false, 16, b); for (let i = 1; i < 4; i++) all ? gl.enableVertexAttribArray(i) : gl.disableVertexAttribArray(i); if (all) { gl.vertexAttribPointer(1, 2, gl.UNSIGNED_BYTE, true, 16, b + 6); gl.vertexAttribPointer(2, 3, gl.BYTE, true, 16, b + 8); gl.vertexAttribPointer(3, 2, gl.UNSIGNED_SHORT, true, 16, b + 12); } gl.bindBuffer(gl.ELEMENT_ARRAY_BUFFER, this.ibo); }
  tri(m, from = 0, n = m.n) { this.gl.drawElements(this.gl.TRIANGLES, n, this.gl.UNSIGNED_SHORT, (m.i + from) * 2); }
  // open: {fl: 0..1, ...}
  draw(yaw, open, rect, dx, o = {}) {
    const gl = this.gl, T = this.theme, cam = camera(rect, dx, o.view), y = yaw * Math.PI / 180, rot = [Math.cos(y), Math.sin(y)], I = M4.id(), M = this.meshes, PARTS = ['fl', 'fr', 'bl', 'br', 'lid', 'bonnet'], on = PARTS.filter(k => (open[k] ?? 0) > 0), at = k => (open[k] ?? 0) > 0 ? M4.hinge(M[k].hinge, M[k].hinge[6] * open[k]) : I;
    const W = gl.drawingBufferWidth, H = gl.drawingBufferHeight; gl.viewport(0, 0, W, H); gl.clearColor(0, 0, 0, 0); gl.clearStencil(0); gl.depthMask(true); gl.colorMask(true, true, true, true); gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT | gl.STENCIL_BUFFER_BIT); if (!on.length) return;
    gl.disable(gl.CULL_FACE); gl.enable(gl.DEPTH_TEST); gl.depthFunc(gl.LEQUAL); gl.disable(gl.BLEND);
    const use = (P) => { gl.useProgram(P.p); gl.uniformMatrix4fv(P.u('u_m'), false, cam.m); gl.uniform2f(P.u('u_rot'), rot[0], rot[1]); };
    // 1. what is shut, as depth only
    use(this.flat); gl.uniform1i(this.flat.u('u_wall'), 1); gl.uniform2f(this.flat.u('u_px'), 1 / W, 1 / H); gl.uniform4f(this.flat.u('u_c'), 0, 0, 0, 1); gl.uniformMatrix4fv(this.flat.u('u_part'), false, I); gl.uniform1f(this.flat.u('u_grow'), 0); gl.colorMask(false, false, false, false); this.geo(this.flat, M.body, true); this.tri(M.body); for (const k of PARTS) { this.geo(this.flat, M['hole-' + k], true); this.tri(M['hole-' + k]); } for (const k of PARTS) if (!on.includes(k)) { this.geo(this.flat, M[k], true); this.tri(M[k], 0, M[k].skin + M[k].horn); }
    // 2. where the car changes: the part's old place. Dark behind a skin, the wall behind a mirror
    gl.colorMask(true, true, true, true); gl.depthMask(false); gl.enable(gl.STENCIL_TEST); gl.stencilFunc(gl.ALWAYS, 1, 255); gl.stencilOp(gl.KEEP, gl.KEEP, gl.REPLACE); gl.enable(gl.POLYGON_OFFSET_FILL); gl.polygonOffset(-1, -4); gl.uniform1f(this.flat.u('u_grow'), .45);
    for (const k of on) { this.geo(this.flat, M[k], true); gl.uniform4f(this.flat.u('u_c'), ...(o.leak ? [1, 0, 1, 1] : [0, 0, 0, 0])); if (M[k].horn) this.tri(M[k], M[k].skin, M[k].horn); }
    gl.enable(gl.CULL_FACE); gl.cullFace(gl.BACK); for (const k of on) { this.geo(this.flat, M[k], true); this.tri(M[k], 0, M[k].skin); } gl.disable(gl.CULL_FACE);
    gl.disable(gl.POLYGON_OFFSET_FILL); gl.clear(gl.DEPTH_BUFFER_BIT * 0); gl.depthMask(true); gl.stencilFunc(gl.EQUAL, 1, 255); gl.stencilOp(gl.KEEP, gl.KEEP, gl.KEEP);
    if (o.mask) { gl.disable(gl.STENCIL_TEST); return; }
    // 3. in there: the body, the frame of the hole, what is inside, the shut parts' own inner sides
    use(this.lit); gl.uniform1i(this.lit.u('u_tex'), 0); gl.uniform3f(this.lit.u('u_cam'), ...cam.cam); gl.uniform3fv(this.lit.u('u_sh'), this.sh); gl.uniform1f(this.lit.u('u_exp'), T.exposure); gl.uniform1f(this.lit.u('u_dim'), 1); gl.uniform1f(this.lit.u('u_tail'), T.lamps); const dome = o.dome ?? 1; gl.uniform3f(this.lit.u('u_dome'), ...T.dome.map(v => v * dome)); gl.uniformMatrix4fv(this.lit.u('u_part'), false, I);
    const put = k => { this.geo(this.lit, M[k], true); this.tri(M[k]); }; gl.uniform1f(this.lit.u('u_back'), 1); put('body'); gl.uniform1f(this.lit.u('u_back'), 0); for (const k of on) put('hole-' + k); const L = on.includes('fl') || on.includes('bl'), Rr = on.includes('fr') || on.includes('br'); if (L) put('post-left'); if (Rr) put('post-right'); if (L || Rr) put('cabin'); if (on.includes('lid')) put('boot'); if (on.includes('bonnet')) put('bay'); for (const k of PARTS) if (!on.includes(k)) put(k);
    gl.disable(gl.STENCIL_TEST);
    // 4. on the floor
    use(this.floor); gl.bindBuffer(gl.ARRAY_BUFFER, this.quad); gl.enableVertexAttribArray(0); gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0); for (let i = 1; i < 4; i++) gl.disableVertexAttribArray(i); gl.enable(gl.BLEND); gl.blendFunc(gl.ONE, gl.ONE_MINUS_SRC_ALPHA); gl.depthMask(false);
    for (const k of on) if (k.length === 2) { const h = M[k].hinge, a = h[6] * open[k] * Math.PI / 180, len = k[0] === 'f' ? 44 : 40, s = k[1] === 'l' ? -1 : 1, ex = h[0] - len * Math.cos(a), ez = h[2] + len * Math.sin(a); const g = open[k];
      if (T.pool) { gl.uniform4f(this.floor.u('u_seg'), h[0] - 8, s * 46, h[0] - len + 8, s * 46); gl.uniform4f(this.floor.u('u_col'), ...T.pool.map(v => v * g * dome), 0); gl.uniform2f(this.floor.u('u_soft'), 200, .001); gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4); }
      gl.uniform4f(this.floor.u('u_seg'), h[0], h[2], ex, ez); gl.uniform4f(this.floor.u('u_col'), ...T.shade.map(v => v * T.shadeA * g), T.shadeA * g); gl.uniform2f(this.floor.u('u_soft'), 110, .5); gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4); }
    gl.disable(gl.BLEND); gl.depthMask(true);
    // 5. what stands open
    use(this.lit); for (const k of on) { gl.uniformMatrix4fv(this.lit.u('u_part'), false, at(k)); put(k); }
  }
}
