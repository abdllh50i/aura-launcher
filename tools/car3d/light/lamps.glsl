// the lamps, in the car's own space (both sides by |z|): a day running line along the lens's lower edge and up its outer end, the low beam's lens inside it, and the tail lamps' red with a line of its own
float seg(vec3 p, vec3 a, vec3 b) { vec3 ab = b - a; return length(p - a - ab * clamp(dot(p - a, ab) / dot(ab, ab), 0.0, 1.0)); }
vec3 lampLight(vec3 p, vec3 n, vec3 base) {
  vec3 q = vec3(p.x, p.y, -abs(p.z));
  vec3 e = vec3(0.0);
  if (q.x > 60.0 && q.y > 22.0 && q.y < 37.0) {
    float d = seg(q, vec3(86.3, 26.75, -21.4), vec3(83.8, 26.75, -24.4));
    d = min(d, seg(q, vec3(83.8, 26.75, -24.4), vec3(80.65, 27.2, -27.8)));
    d = min(d, seg(q, vec3(80.65, 27.2, -27.8), vec3(77.3, 27.45, -31.4)));
    d = min(d, seg(q, vec3(77.3, 27.45, -31.4), vec3(75.7, 27.9, -32.75)));
    d = min(d, seg(q, vec3(75.7, 27.9, -32.75), vec3(72.3, 29.9, -33.6)));
    d = min(d, seg(q, vec3(72.3, 29.9, -33.6), vec3(67.6, 32.85, -33.7)));
    float line = 1.0 - smoothstep(0.34, 0.62, d);
    float pr = exp(-dot(q - vec3(78.4, 29.5, -28.6), q - vec3(78.4, 29.5, -28.6)) / 4.5);
    float pr2 = exp(-dot(q - vec3(81.3, 28.9, -25.7), q - vec3(81.3, 28.9, -25.7)) / 2.6);
    e += vec3(0.88, 0.95, 1.0) * (line * 7.0 + exp(-d * d / 3.2) * 0.35 + pr * 2.6 + pr2 * 1.5);
  }
  if (q.x < -62.0 && q.y > 27.0) {
    float red = smoothstep(0.03, 0.16, base.r - 1.8 * max(base.g, base.b));
    float d = seg(q, vec3(-80.5, 34.6, -31.5), vec3(-85.86, 33.9, -28.3));
    d = min(d, seg(q, vec3(-85.86, 33.9, -28.3), vec3(-88.15, 33.6, -24.75)));
    d = min(d, seg(q, vec3(-88.15, 33.6, -24.75), vec3(-89.99, 33.8, -20.1)));
    d = min(d, seg(q, vec3(-89.99, 33.8, -20.1), vec3(-90.9, 34.9, -14.8)));
    e += vec3(1.0, 0.035, 0.025) * (red * 0.75 + (1.0 - smoothstep(0.35, 0.75, d)) * 6.0 + exp(-d * d / 5.0) * 0.5 * red);
  }
  return e;
}
// the two plates: the scan's scratches go, a plain blank plate with a thin edge stays
void surfaceFix(vec3 p, mat3 rot, inout vec3 base, inout vec2 rm, inout vec3 N) {
  vec2 lo = vec2(0.0); vec2 hi = vec2(0.0); float s = 0.0;
  if (p.x > 91.2) { lo = vec2(-9.75, 14.45); hi = vec2(9.35, 19.55); s = 1.0; }
  if (p.x < -88.6) { lo = vec2(-11.6, 29.9); hi = vec2(10.0, 35.2); s = -1.0; }
  if (s == 0.0) return;
  vec2 q = p.zy;
  if (s < 0.0) { float t = (q.x - lo.x) / (hi.x - lo.x); lo.y = 29.85; hi.y = 34.75; }
  vec2 a = min(q - lo, hi - q); float d = min(a.x, a.y);
  if (d < 0.0) return;
  base = mix(vec3(0.16), vec3(0.60, 0.61, 0.63), smoothstep(0.18, 0.42, d));
  rm = vec2(0.62, 0.0);
  N = normalize(rot * vec3(s, 0.10, 0.0));
}
