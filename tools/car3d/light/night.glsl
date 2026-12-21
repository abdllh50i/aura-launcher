// night: a deep blue room; one cool bar behind and above draws the roof, the shoulders and the bonnet's edge, a low soft key from the front left keeps the face, and a wide faint band lies along the doors.
// Everything is soft: the body is a scan, and a sharp light would show its dents
float softRect(vec2 p, vec2 lo, vec2 hi, float s) {
  vec2 a = smoothstep(lo - s, lo + s, p) * (1.0 - smoothstep(hi - s, hi + s, p));
  return a.x * a.y;
}
uniform float uEnvScale;
vec3 env(vec3 d) {
  float y = d.y;
  vec3 c = mix(vec3(0.012, 0.016, 0.026), vec3(0.036, 0.050, 0.082), smoothstep(-0.05, 0.9, y));
  c += vec3(0.024, 0.034, 0.058) * exp(-abs(y) * 5.0);
  c += vec3(0.016, 0.024, 0.042) * smoothstep(0.0, -0.4, y);
  if (y > 0.05) { vec2 p = d.xz / y; c += vec3(1.55, 1.78, 2.25) * softRect(p, vec2(-1.8, -1.35), vec2(1.8, -0.35), 0.62); }
  if (d.z < -0.05) { vec2 p = d.xy / -d.z; c += vec3(2.5, 2.9, 3.8) * softRect(p, vec2(-2.6, 0.12), vec2(2.6, 0.34), 0.16); }
  if (d.z > 0.05) { vec2 p = d.xy / d.z; c += vec3(0.95, 1.04, 1.22) * softRect(p, vec2(-2.2, 0.42), vec2(-0.5, 1.15), 0.55); }
  if (d.z > 0.05) { vec2 p = d.xy / d.z; c += vec3(0.42, 0.48, 0.60) * exp(-pow((p.y - 0.10) / 0.11, 2.0)) * (1.0 - smoothstep(1.6, 3.4, abs(p.x))); }
  return c * uEnvScale;
}
