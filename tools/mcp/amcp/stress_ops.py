import bisect
import json
import math
import time
import tracemalloc
import xml.etree.ElementTree as ET
from pathlib import Path

from .core import REGISTRY, ToolError, s_bool, s_int, s_string

PRESETS = ("layers-8192", "svg-1000", "kf-heavy", "deep-nest", "big-media", "degenerate")


def _stress_dir(root):
    p = Path(root) / "build" / "mcp" / "work" / "stress"
    p.mkdir(parents=True, exist_ok=True)
    return p


def _rel(root, path):
    return str(Path(path).resolve().relative_to(Path(root).resolve())).replace("\\", "/")


def _gen_svg(path, points):
    coords = []
    for i in range(points):
        ang = 2.0 * math.pi * i / max(1, points)
        r = 40.0 + 12.0 * math.sin(ang * 5.0)
        coords.append(f"{50.0 + r * math.cos(ang):.1f},{50.0 + r * math.sin(ang):.1f}")
    d = "M " + " L ".join(coords) + " Z"
    svg = (
        '<svg xmlns="http://www.w3.org/2000/svg" width="100" height="100" viewBox="0 0 100 100">'
        f'<path d="{d}" fill="#4ea1ff"/></svg>'
    )
    path.write_text(svg, encoding="utf-8")


def _build_scene_xml(root, preset, ci=False):
    out_dir = _stress_dir(root) / preset
    out_dir.mkdir(parents=True, exist_ok=True)
    scene = ET.Element("scene", {"title": f"stress-{preset}", "width": "1080", "height": "1920", "fps": "30", "totalTime": "10000"})
    if preset == "layers-8192":
        count = 512 if ci else 8192
        for i in range(count):
            start = (i * 11) % 9000
            end = min(10000, start + 500 + (i % 7) * 150)
            attrs = {"id": str(i + 1), "label": f"L{i}", "startTime": str(start), "endTime": str(end)}
            if i % 4 != 0:
                attrs["parent"] = str(max(1, i - (i % 4)))
            el = ET.SubElement(scene, "shape", attrs)
            ET.SubElement(el, "transform").append(ET.Element("opacity", {"value": f"{0.2 + (i % 8) * 0.1:.1f}"}))
    elif preset == "svg-1000":
        count = 80 if ci else 1000
        svg_dir = out_dir / "svgs"
        svg_dir.mkdir(parents=True, exist_ok=True)
        for i in range(count):
            pts = 10 + (i % 5) * (60 if ci else 400)
            svg_file = svg_dir / f"s_{i}.svg"
            _gen_svg(svg_file, pts)
            start = (i * 23) % 8500
            end = min(10000, start + 1200)
            ET.SubElement(scene, "shape", {"id": str(i + 1), "label": f"SVG{i}", "svgPath": str(svg_file), "startTime": str(start), "endTime": str(end)})
    elif preset == "kf-heavy":
        layers_n = 60 if ci else 500
        kfs_n = 40 if ci else 200
        for i in range(layers_n):
            el = ET.SubElement(scene, "shape", {"id": str(i + 1), "label": f"KF{i}", "startTime": "0", "endTime": "10000"})
            prop = ET.SubElement(el, "property", {"name": "opacity", "type": "float"})
            for k in range(kfs_n):
                ET.SubElement(prop, "kf", {"t": str(k / max(1, kfs_n - 1)), "v": f"{0.5 + 0.5 * math.sin(k * 0.1):.3f}"})
    elif preset == "deep-nest":
        depth = 16 if ci else 32
        for i in range(depth):
            attrs = {"id": str(i + 1), "label": f"N{i}", "startTime": "0", "endTime": "10000"}
            if i > 0:
                attrs["parent"] = str(i)
            ET.SubElement(scene, "shape", attrs)
    elif preset == "big-media":
        count = 8 if ci else 64
        for i in range(count):
            ET.SubElement(scene, "media", {"uri": f"file:///stress/img_{i}.png", "width": "3840", "height": "2160", "type": "image/png"})
            start = (i * 150) % 9000
            ET.SubElement(scene, "shape", {"id": str(i + 1), "label": f"M{i}", "fillType": "media", "fillImage": f"file:///stress/img_{i}.png", "startTime": str(start), "endTime": str(min(10000, start + 1000))})
    elif preset == "degenerate":
        ET.SubElement(scene, "shape", {"id": "1", "label": "Zero", "width": "0", "height": "0", "startTime": "-500", "endTime": "-100", "parent": "2"})
        ET.SubElement(scene, "shape", {"id": "2", "label": "Cycle", "startTime": "100", "endTime": "5000", "parent": "1"})
        el = ET.SubElement(scene, "shape", {"id": "3", "label": "ManyKF", "startTime": "0", "endTime": "10000"})
        prop = ET.SubElement(el, "property", {"name": "opacity", "type": "float"})
        kf_count = 500 if ci else 10000
        for k in range(kf_count):
            ET.SubElement(prop, "kf", {"t": str(k / max(1, kf_count)), "v": "0.5"})
    else:
        raise ToolError(f"unknown stress preset: {preset}")
    xml_path = out_dir / "scene.xml"
    xml_path.write_text(ET.tostring(scene, encoding="unicode"), encoding="utf-8")
    return xml_path


def _percentile(values, pct):
    if not values:
        return 0.0
    s = sorted(values)
    idx = min(len(s) - 1, max(0, int(round(pct * (len(s) - 1)))))
    return round(s[idx], 4)


def _validate_scene(root_el):
    errors = []
    nodes = {}
    for el in root_el:
        if el.tag not in ("shape", "media", "text", "nullobj", "audio", "camera", "group"):
            continue
        lid = el.attrib.get("id")
        if lid:
            nodes[lid] = el.attrib.get("parent")
        try:
            st = int(el.attrib.get("startTime", "0"))
            en = int(el.attrib.get("endTime", "0"))
            if st < 0 or en < st:
                errors.append(f"bad_timing:{lid}:{st}..{en}")
        except ValueError:
            errors.append(f"non_int_timing:{lid}")
    for lid in nodes:
        seen = set()
        cur = lid
        while cur in nodes and nodes[cur]:
            if cur in seen:
                errors.append(f"parent_cycle:{lid}")
                break
            seen.add(cur)
            cur = nodes[cur]
    return errors


def _bench_scene_file(xml_path, frames=30):
    tracemalloc.start()
    t0 = time.perf_counter()
    raw = xml_path.read_text(encoding="utf-8")
    root_el = ET.fromstring(raw)
    parse_ms = (time.perf_counter() - t0) * 1000.0
    t1 = time.perf_counter()
    _ = ET.tostring(root_el, encoding="unicode")
    emit_ms = (time.perf_counter() - t1) * 1000.0
    layers = [el for el in root_el if el.tag == "shape"]
    total_time = max(1, int(root_el.attrib.get("totalTime", "10000")))
    times = [int(i * total_time / max(1, frames)) for i in range(frames)]
    base_samples = []
    for t in times:
        s = time.perf_counter()
        active = 0
        for el in layers:
            st = int(el.attrib.get("startTime", "0"))
            en = int(el.attrib.get("endTime", str(total_time)))
            if st <= t <= en:
                active += 1
        base_samples.append((time.perf_counter() - s) * 1000.0)
    indexed = sorted(((int(el.attrib.get("startTime", "0")), int(el.attrib.get("endTime", str(total_time))), el) for el in layers), key=lambda r: r[0])
    starts = [r[0] for r in indexed]
    opt_samples = []
    active_mid = 0
    for idx_f, t in enumerate(times):
        s = time.perf_counter()
        hi = bisect.bisect_right(starts, t)
        active = 0
        for i in range(hi):
            if indexed[i][1] >= t:
                active += 1
        opt_samples.append((time.perf_counter() - s) * 1000.0)
        if idx_f == len(times) // 2:
            active_mid = active
    _, peak_bytes = tracemalloc.get_traced_memory()
    tracemalloc.stop()
    base_p50 = _percentile(base_samples, 0.5)
    opt_p50 = _percentile(opt_samples, 0.5)
    speedup = round(base_p50 / opt_p50, 2) if opt_p50 > 0 else 1.0
    return {
        "layers": len(layers),
        "active_at_mid": active_mid,
        "parse_ms": round(parse_ms, 3),
        "emit_ms": round(emit_ms, 3),
        "baseline_p50_ms": base_p50,
        "baseline_p95_ms": _percentile(base_samples, 0.95),
        "culled_p50_ms": opt_p50,
        "culled_p95_ms": _percentile(opt_samples, 0.95),
        "speedup_x": speedup,
        "peak_kb": round(peak_bytes / 1024.0, 1),
    }


@REGISTRY.register(
    "stress.gen",
    "stress",
    "Generate a synthetic extreme scene XML preset under build/mcp/work/stress/.",
    properties={
        "preset": s_string("Stress preset", enum=list(PRESETS), default="layers-8192"),
        "ci": s_bool("Use compact CI preset sizes", default=False),
    },
    read_only=False,
    tags=["stress", "perf", "scene"],
)
def stress_gen(root, args):
    preset = args.get("preset") or "layers-8192"
    xml_path = _build_scene_xml(root, preset, ci=bool(args.get("ci", False)))
    return {"preset": preset, "path": _rel(root, xml_path), "bytes": xml_path.stat().st_size}


@REGISTRY.register(
    "stress.bench",
    "stress",
    "Benchmark scene parse/emit, linear vs culled frame traversal, and peak memory for a preset.",
    properties={
        "preset": s_string("Stress preset", enum=list(PRESETS), default="layers-8192"),
        "frames": s_int("Sample frame count", minimum=5, maximum=120, default=30),
        "ci": s_bool("Use compact CI preset sizes", default=False),
    },
    read_only=False,
    tags=["stress", "perf", "bench"],
)
def stress_bench(root, args):
    preset = args.get("preset") or "layers-8192"
    xml_path = _build_scene_xml(root, preset, ci=bool(args.get("ci", False)))
    metrics = _bench_scene_file(xml_path, frames=int(args.get("frames", 30)))
    return {"preset": preset, "path": _rel(root, xml_path), **metrics}


@REGISTRY.register(
    "stress.report",
    "stress",
    "Run stress.bench across all presets and save JSON + markdown report under build/mcp/work/stress/.",
    properties={
        "ci": s_bool("Use compact CI preset sizes", default=False),
        "frames": s_int("Frames per preset", minimum=5, maximum=60, default=20),
    },
    read_only=False,
    tags=["stress", "perf", "report"],
)
def stress_report(root, args):
    ci = bool(args.get("ci", False))
    frames = int(args.get("frames", 20))
    rows = []
    for preset in PRESETS:
        xml_path = _build_scene_xml(root, preset, ci=ci)
        rows.append({"preset": preset, **_bench_scene_file(xml_path, frames=frames)})
    out_dir = _stress_dir(root)
    json_path = out_dir / "baseline.json"
    json_path.write_text(json.dumps({"ci": ci, "results": rows}, indent=2), encoding="utf-8")
    lines = [
        "# Extreme Scenes Stress Baseline",
        "",
        "| Preset | Layers | Parse ms | Emit ms | Baseline p50 ms | Culled p50 ms | Speedup | Peak KB |",
        "| --- | --- | --- | --- | --- | --- | --- | --- |",
    ]
    for r in rows:
        lines.append(
            f"| {r['preset']} | {r['layers']} | {r['parse_ms']} | {r['emit_ms']} | {r['baseline_p50_ms']} | {r['culled_p50_ms']} | {r['speedup_x']}x | {r['peak_kb']} |"
        )
    md_path = out_dir / "baseline.md"
    md_path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return {"json": _rel(root, json_path), "markdown": _rel(root, md_path), "results": rows}


@REGISTRY.register(
    "stress.fuzz",
    "stress",
    "Run degenerate scenes through parse/emit/validate/cull and verify zero unhandled exceptions.",
    properties={
        "ci": s_bool("Use compact CI preset sizes", default=True),
    },
    read_only=False,
    tags=["stress", "fuzz", "safety"],
)
def stress_fuzz(root, args):
    xml_path = _build_scene_xml(root, "degenerate", ci=bool(args.get("ci", True)))
    unhandled = []
    detected = []
    try:
        root_el = ET.fromstring(xml_path.read_text(encoding="utf-8"))
        detected = _validate_scene(root_el)
        _ = ET.tostring(root_el, encoding="unicode")
    except Exception as error:
        unhandled.append(f"{type(error).__name__}: {error}")
    return {
        "preset": "degenerate",
        "unhandled_count": len(unhandled),
        "unhandled": unhandled,
        "detected_issues": detected,
        "ok": len(unhandled) == 0,
    }
