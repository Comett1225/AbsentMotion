#!/usr/bin/env python3
import argparse
import hashlib
import json
import math
import random
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PACK = ROOT / "shared/assets/effects"
PREFIXES = ("sapphire_", "ae_", "cycore_")


def family(params):
    ids = {p["id"] for p in params}
    if {"hue", "saturation", "brightness", "style"} <= ids:
        return "color"
    if {"progress", "softness", "style", "color"} <= ids:
        return "transition"
    if {"scale", "speed", "coverage", "color1", "color2", "style"} <= ids:
        return "paint"
    if {"color", "threshold", "radius", "intensity", "style", "amount"} <= ids:
        return "glow"
    if {"amount", "radius", "angle", "threshold"} <= ids:
        return "blur"
    if {"amount", "angle", "center", "frequency", "style"} <= ids:
        return "distort"
    if {"amount", "scale", "speed", "color", "style"} <= ids:
        return "damage"
    return None


def fill(text, values):
    for key, value in values.items():
        text = text.replace(key, value)
    return text


def f(value):
    return f"{value:.6f}"


def color_shader(rng):
    m = [rng.uniform(0.55, 1.45) for _ in range(9)]
    m[1] *= rng.uniform(0.4, 0.9)
    m[3] *= rng.uniform(0.4, 0.9)
    m[5] *= rng.uniform(0.4, 0.9)
    m[6] *= rng.uniform(0.4, 0.9)
    g = [rng.uniform(0.75, 1.35) for _ in range(3)]
    s1, s2 = sorted(rng.uniform(0.15, 0.75) for _ in range(2))
    levels = rng.randint(3, 7)
    text = """
uniform shader image;
uniform float2 size;
uniform float4 screen;
uniform float time;
uniform float amount;
uniform float hue;
uniform float saturation;
uniform float brightness;
uniform float style;
half4 main(float2 coord) {
    half4 src = image.eval(coord);
    if (src.a <= 0.0) return src;
    float a = max(float(src.a), 0.0001);
    float3 v = float3(src.rgb) / a;
    float3 r = float3(
        dot(v, float3(@M0, @M1, @M2)),
        dot(v, float3(@M3, @M4, @M5)),
        dot(v, float3(@M6, @M7, @M8)));
    r = pow(clamp(r, 0.0, 1.0), float3(@G0, @G1, @G2));
    float cs = cos(radians(hue));
    float sn = sin(radians(hue));
    r = float3(
        (0.299 + 0.701 * cs + 0.168 * sn) * r.r + (0.587 - 0.587 * cs + 0.330 * sn) * r.g + (0.114 - 0.114 * cs - 0.497 * sn) * r.b,
        (0.299 - 0.299 * cs - 0.328 * sn) * r.r + (0.587 + 0.413 * cs + 0.035 * sn) * r.g + (0.114 - 0.114 * cs + 0.292 * sn) * r.b,
        (0.299 - 0.299 * cs + 1.250 * sn) * r.r + (0.587 - 0.587 * cs - 1.050 * sn) * r.g + (0.114 + 0.886 * cs - 0.203 * sn) * r.b);
    float l = dot(r, float3(0.2126, 0.7152, 0.0722));
    r = mix(float3(l), r, max(saturation, 0.0));
    r += brightness;
    if (style > 3.5) r = 1.0 - r;
    else if (style > 2.5) r = smoothstep(@S1, @S2, r);
    else if (style > 1.5) r = floor(r * @L + 0.5) / @L;
    else if (style > 0.5) r = abs(r * 2.0 - 1.0);
    r = mix(v, clamp(r, 0.0, 1.0), clamp(amount, 0.0, 1.0));
    return half4(half3(r * a), src.a);
}
"""
    values = {f"@M{i}": f(m[i]) for i in range(9)}
    values.update({"@G0": f(g[0]), "@G1": f(g[1]), "@G2": f(g[2]), "@S1": f(s1), "@S2": f(s2), f"@L": str(levels)})
    return fill(text, values)


def blur_shader(rng):
    taps = []
    for i in range(8):
        along = rng.uniform(0.08, 1.0)
        side = rng.uniform(-0.6, 0.6)
        weight = rng.uniform(0.35, 1.0)
        taps.append((along, side, weight))
    lines = []
    for i, (along, side, weight) in enumerate(taps):
        lines.append(f"    half4 s{i} = image.eval(clamp(coord + dir * radius * {f(along)} + perp * radius * {f(side)}, lo, hi));")
        lines.append(f"    float w{i} = {f(weight)} * (1.0 - smoothstep(threshold, threshold + 0.1, abs(luma(float3(s{i}.rgb)) - base)));")
        lines.append(f"    sum += float4(s{i}) * w{i};")
        lines.append(f"    wsum += w{i};")
    samples = "\n".join(lines)
    text = """
uniform shader image;
uniform float2 size;
uniform float4 screen;
uniform float time;
uniform float amount;
uniform float radius;
uniform float angle;
uniform float threshold;
float luma(float3 c) { return dot(c, float3(0.2126, 0.7152, 0.0722)); }
half4 main(float2 coord) {
    half4 src = image.eval(coord);
    float2 lo = screen.xy + 0.5;
    float2 hi = screen.xy + screen.zw - 0.5;
    float a = radians(angle);
    float2 dir = float2(cos(a), sin(a));
    float2 perp = float2(-dir.y, dir.x);
    float r = max(radius, 0.5) * clamp(amount, 0.0, 2.0);
    float base = luma(float3(src.rgb));
    float4 sum = float4(src);
    float wsum = 1.0;
@samples
    return half4(sum / max(wsum, 1.0));
}
"""
    return fill(text.replace("@samples", samples), {})


def glow_shader(rng):
    count = rng.randint(6, 12)
    phase = rng.uniform(0.0, 6.2831853)
    spread = rng.uniform(0.35, 1.0)
    freq = rng.uniform(5.0, 18.0)
    color_bias = rng.uniform(0.6, 1.4)
    lines = []
    for i in range(count):
        k = math.sqrt((i + 0.5) / count) * spread
        ang = i * 2.3999632 + phase
        weight = rng.uniform(0.45, 1.0)
        lines.append(f"    glow += smoothstep(threshold, threshold + 0.2, luma(float3(image.eval(clamp(coord + float2(cos({f(ang)}), sin({f(ang)})) * radius * {f(k)}, lo, hi)).rgb))) * {f(weight)};")
    samples = "\n".join(lines)
    text = """
uniform shader image;
uniform float2 size;
uniform float4 screen;
uniform float time;
uniform float amount;
uniform float threshold;
uniform float radius;
uniform float intensity;
uniform float style;
layout(color) uniform half4 color;
float luma(float3 c) { return dot(c, float3(0.2126, 0.7152, 0.0722)); }
half4 main(float2 coord) {
    half4 src = image.eval(coord);
    float2 lo = screen.xy + 0.5;
    float2 hi = screen.xy + screen.zw - 0.5;
    float a = max(float(src.a), 0.0001);
    float hot = smoothstep(threshold, threshold + 0.2, luma(float3(src.rgb) / a));
    float glow = 0.0;
@samples
    glow = max(glow / @N, hot * 0.5);
    float3 tint = float3(color.rgb) * @B;
    if (style > 3.5) tint = 0.5 + 0.5 * cos(6.2831853 * (float3(0.0, 0.33, 0.67) + glow * @F + time * 0.1));
    else if (style > 2.5) tint *= 0.6 + 0.4 * sin(glow * @F + @P);
    else if (style > 1.5) tint *= 0.5 + 0.5 * sin(length(coord - screen.xy - screen.zw * 0.5) * 0.05 + @P);
    else if (style > 0.5) tint *= 0.7 + 0.3 * sin(atan(coord.y - screen.y - screen.w * 0.5, coord.x - screen.x - screen.z * 0.5) * @F + @P);
    float k = glow * intensity * clamp(amount, 0.0, 1.0);
    float3 rgb = float3(src.rgb) + tint * k;
    return half4(half3(clamp(rgb, 0.0, 1.0)), min(1.0, float(src.a) + k * 0.6));
}
"""
    values = {"@samples": samples, "@N": f(count * 0.6), "@B": f(color_bias), "@F": f(freq), "@P": f(phase)}
    return fill(text, values)


def paint_shader(rng):
    h1, h2, h3 = rng.uniform(8.0, 31.0), rng.uniform(41.0, 97.0), rng.uniform(120.0, 429.0)
    o1, o2 = rng.uniform(1.7, 2.6), rng.uniform(1.8, 2.8)
    t1, t2 = sorted(rng.uniform(0.35, 0.85) for _ in range(2))
    phase = rng.uniform(0.0, 6.2831853)
    text = """
uniform shader image;
uniform float2 size;
uniform float4 screen;
uniform float time;
uniform float scale;
uniform float speed;
uniform float coverage;
layout(color) uniform half4 color1;
layout(color) uniform half4 color2;
uniform float style;
float hash(float2 p) { return fract(sin(dot(p, float2(@H1, @H2))) * @H3); }
float noise(float2 p) {
    float2 i = floor(p);
    float2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + float2(1.0, 0.0)), f.x), mix(hash(i + float2(0.0, 1.0)), hash(i + float2(1.0, 1.0)), f.x), f.y);
}
float fbm(float2 p) {
    float v = 0.0;
    v += noise(p) * 0.5;
    p = p * @O1 + @P;
    v += noise(p + time * speed) * 0.3;
    p = p * @O2 - @P;
    v += noise(p - time * speed * 0.7) * 0.2;
    return v;
}
half4 main(float2 coord) {
    float2 q = (coord - screen.xy) / max(screen.zw, float2(1.0)) * max(scale, 0.1);
    float n = fbm(q);
    float v = smoothstep(coverage, min(coverage + 0.3, 1.0), n);
    if (style > 3.5) v = abs(sin(n * @F + @P));
    else if (style > 2.5) v = smoothstep(@T1, @T2, 1.0 - abs(n - 0.5) * 2.0);
    else if (style > 1.5) v = step(@T1, n);
    else if (style > 0.5) v = fbm(q + fbm(q + 3.0)) * 0.7 + 0.15;
    float3 rgb = mix(float3(color2.rgb), float3(color1.rgb), v);
    half4 src = image.eval(coord);
    return half4(half3(mix(float3(src.rgb), rgb, v)), max(src.a, half(v)));
}
"""
    values = {"@H1": f(h1), "@H2": f(h2), "@H3": f(h3), "@O1": f(o1), "@O2": f(o2),
              "@T1": f(t1), "@T2": f(t2), "@F": f(rng.uniform(6.0, 20.0)), "@P": f(phase)}
    return fill(text, values)


def transition_shader(rng):
    mode = rng.randrange(8)
    k1 = rng.uniform(0.2, 0.8)
    k2 = rng.uniform(0.3, 1.4)
    k3 = rng.uniform(0.5, 4.0)
    h1, h2 = rng.uniform(8.0, 30.0), rng.uniform(40.0, 90.0)
    masks = [
        f"float m = smoothstep(t - f, t + f, q.x + sin(q.y * {f(k3)} + {f(k1)}) * {f(k2 * 0.12)});",
        f"float m = smoothstep(t - f, t + f, 1.0 - q.x + cos(q.y * {f(k3)} + {f(k2)}) * {f(k1 * 0.12)});",
        f"float m = smoothstep(t - f, t + f, length((q - 0.5) * float2({f(k2)}, {f(k1)})) * {f(k3 * 0.35)});",
        f"float m = smoothstep(t - f, t + f, fract((q.x * {f(k1)} + q.y * {f(k2)}) * {f(k3)}));",
        f"float m = smoothstep(t - f, t + f, hash(floor(q * {f(3.0 + k3)}) + {f(k1)}) * 0.6 + q.x * 0.4);",
        f"float m = smoothstep(t - f, t + f, fract(atan(q.y - 0.5, q.x - 0.5) * {f(k2)} + length(q - 0.5) * {f(k3)}));",
        f"float m = smoothstep(t - f, t + f, clamp(0.5 + 0.5 * sin(q.x * {f(6.0 + k3)} + q.y * {f(k1 * 8.0)}), 0.0, 1.0));",
        f"float m = smoothstep(t - f, t + f, step(0.5, fract(q.x * {f(2.0 + k3)} + {f(k1)})) * 0.5 + q.y * 0.5);",
    ]
    mask = masks[mode]
    text = """
uniform shader image;
uniform shader backdrop;
uniform float2 size;
uniform float4 screen;
uniform float time;
uniform float progress;
uniform float softness;
uniform float style;
layout(color) uniform half4 color;
float hash(float2 p) { return fract(sin(dot(p, float2(@H1, @H2))) * 43758.5453); }
half4 main(float2 coord) {
    half4 a = image.eval(coord);
    half4 b = backdrop.eval(coord);
    float2 q = (coord - screen.xy) / max(screen.zw, float2(1.0));
    float t = clamp(progress, 0.0, 1.0);
    float f = max(softness, 0.001);
@mask
    float shift = style * 0.03;
    m = clamp(m + shift, 0.0, 1.0);
    half4 outColor = mix(a, b, half(m));
    float flash = exp(-pow((t - 0.5) / max(f, 0.05), 2.0)) * @K;
    return half4(half3(clamp(float3(outColor.rgb) + float3(color.rgb) * flash, 0.0, 1.0)), outColor.a);
}
"""
    values = {"@mask": mask, "@H1": f(h1), "@H2": f(h2), "@K": f(rng.uniform(0.15, 0.5))}
    return fill(text, values)


def distort_shader(rng):
    mode = rng.randrange(8)
    k1 = rng.uniform(0.6, 4.0)
    k2 = rng.uniform(0.2, 2.4)
    phase = rng.uniform(0.0, 6.2831853)
    warps = [
        f"float2 warp = dir * amount * sin(length(d) * frequency * {f(k1)} + time + {f(phase)});",
        f"float ang = amount * sin(atan(d.y, d.x) * frequency + time + {f(phase)}); float2 warp = float2(d.x * cos(ang) - d.y * sin(ang), d.x * sin(ang) + d.y * cos(ang)) - d;",
        f"float2 warp = float2(sin(q.y * frequency * {f(k1)} + time + {f(phase)}), cos(q.x * frequency * {f(k1)} - time)) * amount;",
        f"float2 warp = d * amount / max(length(d), 0.01) * sin(length(d) * frequency * {f(k1)} + {f(phase)});",
        f"float ang = amount * {f(k2)} / (length(d) + 0.05); float2 warp = float2(d.x * cos(ang) - d.y * sin(ang), d.x * sin(ang) + d.y * cos(ang)) - d;",
        f"float2 warp = float2(sin(q.x * {f(k1 * 6.0)} + time + {f(phase)}), 0.0) * amount;",
        f"float2 warp = d * amount * (0.5 + 0.5 * sin(length(d) * frequency * {f(k2)} + {f(phase)}));",
        f"float2 warp = float2(sin(q.y * frequency + {f(phase)}), sin(q.x * frequency - {f(phase)})) * amount * {f(k1 * 0.4)};",
    ]
    warp = warps[mode]
    text = """
uniform shader image;
uniform float2 size;
uniform float4 screen;
uniform float time;
uniform float amount;
uniform float angle;
uniform float2 center;
uniform float frequency;
uniform float style;
half4 main(float2 coord) {
    float2 lo = screen.xy + 0.5;
    float2 hi = screen.xy + screen.zw - 0.5;
    float2 q = (coord - screen.xy) / max(screen.zw, float2(1.0));
    float2 d = q - center;
    float a = radians(angle);
    float2 dir = float2(cos(a), sin(a));
@warp
    float2 uv = clamp(q + warp, 0.0, 1.0);
    return image.eval(clamp(screen.xy + uv * screen.zw, lo, hi));
}
"""
    return fill(text, {"@warp": warp})


def damage_shader(rng):
    mode = rng.randrange(8)
    h1, h2 = rng.uniform(8.0, 40.0), rng.uniform(40.0, 120.0)
    k1 = rng.uniform(0.3, 2.5)
    k2 = rng.uniform(0.5, 6.0)
    phase = rng.uniform(0.0, 6.2831853)
    patterns = [
        f"float v = step(0.94, hash(floor(q * scale * {f(8.0 + k2)}) + floor(time * speed * 4.0))) * amount;",
        f"float v = step(0.9, hash(float2(q.y * {f(20.0 + k1 * 30.0)}, floor(time * 8.0)))) * amount;",
        f"float v = smoothstep(0.5, 0.9, abs(sin(q.y * scale * {f(10.0 + k2)} + time + {f(phase)}))) * amount;",
        f"float v = step(0.9, hash(floor(q * {f(4.0 + k2)}) + floor(time * 2.0))) * amount * {f(0.6 + k1 * 0.2)};",
        f"float v = step(0.7, hash(float2(floor(q.x * {f(6.0 + k1 * 8.0)}), q.y * {f(30.0 + k2 * 10.0)}))) * amount * 0.8;",
        f"float v = step(0.85, fract(sin((q.x + q.y * {f(k1)}) * {f(20.0 + k2)} + time))) * amount;",
        f"float v = step(0.8, hash(floor(q * scale * 3.0) + float2(floor(time * speed * 6.0), {f(phase)}))) * amount * {f(0.5 + k1 * 0.3)};",
        f"float v = smoothstep(0.6, 1.0, abs(sin(q.x * {f(8.0 + k2)} - time * speed + {f(phase)}))) * amount;",
    ]
    pattern = patterns[mode]
    text = """
uniform shader image;
uniform float2 size;
uniform float4 screen;
uniform float time;
uniform float amount;
uniform float scale;
uniform float speed;
layout(color) uniform half4 color;
uniform float style;
float hash(float2 p) { return fract(sin(dot(p, float2(@H1, @H2))) * 43758.5453); }
half4 main(float2 coord) {
    half4 src = image.eval(coord);
    float2 q = (coord - screen.xy) / max(screen.zw, float2(1.0));
@pattern
    v = clamp(v * (0.7 + 0.3 * sin(style * 1.7 + @P)), 0.0, 1.0);
    float3 rgb = float3(src.rgb) + float3(color.rgb) * v;
    float a = min(1.0, float(src.a) + v);
    return half4(half3(clamp(rgb, 0.0, 1.0)), a);
}
"""
    values = {"@pattern": pattern, "@H1": f(h1), "@H2": f(h2), "@P": f(phase)}
    return fill(text, values)


def build(effect):
    rng = random.Random(int(hashlib.md5(effect["id"].encode()).hexdigest()[:12], 16))
    fam = family(effect.get("params", []))
    if fam == "color":
        return color_shader(rng)
    if fam == "blur":
        return blur_shader(rng)
    if fam == "glow":
        return glow_shader(rng)
    if fam == "paint":
        return paint_shader(rng)
    if fam == "transition":
        return transition_shader(rng)
    if fam == "distort":
        return distort_shader(rng)
    if fam == "damage":
        return damage_shader(rng)
    raise SystemExit(f"{effect['id']}: unknown family")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--only", action="append", default=[])
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    keys = args.only or sorted(p.stem for p in PACK.glob("*.json") if p.stem.startswith(PREFIXES))
    seen = {}
    for key in keys:
        path = PACK / f"{key}.json"
        effect = json.loads(path.read_text(encoding="utf-8"))
        shader = build(effect)
        digest = hashlib.md5(shader.encode()).hexdigest()
        if digest in seen:
            print(f"collision {key} with {seen[digest]}")
            continue
        seen[digest] = key
        if not args.check:
            effect["sksl"] = shader
            path.write_text(json.dumps(effect, ensure_ascii=False, indent=1), encoding="utf-8")
    print(f"wrote {len(seen)} shaders")


if __name__ == "__main__":
    main()
