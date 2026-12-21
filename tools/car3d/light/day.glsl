// day: a bright soft room. White from above and in front, a darker horizon that draws the doors and the bumper, the pale floor's light on the sills: a white car has to stand out of a white room
float softRect(vec2 p, vec2 lo, vec2 hi, float s) {
  vec2 a = smoothstep(lo - s, lo + s, p) * (1.0 - smoothstep(hi - s, hi + s, p));
  return a.x * a.y;
}
uniform float uEnvScale;
vec3 env(vec3 d) {
  float y = d.y;
  vec3 c = mix(vec3(0.20, 0.225, 0.265), vec3(0.80, 0.85, 0.93), smoothstep(-0.05, 0.85, y));
  c = mix(c, vec3(0.40, 0.42, 0.455), smoothstep(-0.12, -0.60, y));
  if (y > 0.05) { vec2 p = d.xz / y; c += vec3(1.75, 1.76, 1.76) * softRect(p, vec2(-1.8, -1.2), vec2(1.8, 0.15), 0.60); }
  if (d.z > 0.05) { vec2 p = d.xy / d.z; c += vec3(1.35, 1.33, 1.28) * softRect(p, vec2(-2.2, 0.45), vec2(-0.4, 1.20), 0.50); }
  if (d.z > 0.05) { vec2 p = d.xy / d.z; c += vec3(0.34) * exp(-pow((p.y - 0.10) / 0.09, 2.0)); }
  if (d.z < -0.05) { vec2 p = d.xy / -d.z; c += vec3(1.0, 1.04, 1.10) * softRect(p, vec2(-2.6, 0.12), vec2(2.6, 0.38), 0.16); }
  return c * uEnvScale;
}
