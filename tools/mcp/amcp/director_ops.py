import json
import xml.etree.ElementTree as ET
from pathlib import Path

from .core import REGISTRY, ToolError, s_array, s_int, s_number, s_object, s_string

FORMATS = {
    "9:16": (1080, 1920),
    "16:9": (1920, 1080),
    "1:1": (1080, 1080),
}
STYLES = {
    "dynamic": {"min_ms": 500, "max_ms": 1500, "snap_step": 1, "transition": "fade", "overlap_ms": 120},
    "calm": {"min_ms": 2000, "max_ms": 4000, "snap_step": 4, "transition": "fade", "overlap_ms": 300},
    "beat-clip": {"min_ms": 400, "max_ms": 1000, "snap_step": 1, "transition": "none", "overlap_ms": 0},
}


def _beat_grid(duration_ms, bpm):
    step = int(round(60000.0 / max(40.0, float(bpm))))
    beats = list(range(0, max(1, int(duration_ms)) + 1, max(1, step)))
    if not beats or beats[-1] != duration_ms:
        beats.append(int(duration_ms))
    return beats


def _build_edl(clips, duration_ms, bpm, style, fmt):
    if style not in STYLES:
        raise ToolError(f"unknown style: {style}")
    if fmt not in FORMATS:
        raise ToolError(f"unknown format: {fmt}")
    if not clips:
        raise ToolError("clips list must not be empty")
    w, h = FORMATS[fmt]
    cfg = STYLES[style]
    beats = _beat_grid(duration_ms, bpm)
    snap_beats = beats[::cfg["snap_step"]]
    if snap_beats[-1] != duration_ms:
        snap_beats.append(duration_ms)
    ranked = sorted(clips, key=lambda c: float(c.get("score", 0.7)), reverse=True)
    segments = []
    dst = 0
    idx = 0
    beat_i = 0
    while dst < duration_ms:
        clip = ranked[idx % len(ranked)]
        clip_dur = max(100, int(clip.get("duration_ms", 4000)))
        target = dst + cfg["min_ms"]
        nxt = duration_ms
        while beat_i < len(snap_beats) and snap_beats[beat_i] < target:
            beat_i += 1
        if beat_i < len(snap_beats):
            nxt = min(duration_ms, snap_beats[beat_i])
        if nxt - dst > cfg["max_ms"]:
            nxt = min(duration_ms, dst + cfg["max_ms"])
        if duration_ms - nxt < 200:
            nxt = duration_ms
        seg_len = max(100, nxt - dst)
        src_in = (idx * 500) % max(1, clip_dur - min(seg_len, clip_dur)) if clip_dur > seg_len else 0
        src_out = min(clip_dur, src_in + seg_len)
        segments.append({
            "id": f"seg_{idx}",
            "clip": str(clip.get("path") or f"clip_{idx}.mp4"),
            "src_in_ms": src_in,
            "src_out_ms": src_out,
            "dst_start_ms": dst,
            "dst_end_ms": nxt,
            "score": round(float(clip.get("score", 0.7)), 3),
            "transition": cfg["transition"],
            "transition_ms": cfg["overlap_ms"] if cfg["transition"] != "none" else 0,
        })
        dst = nxt
        idx += 1
    return {
        "version": 1,
        "format": fmt,
        "width": w,
        "height": h,
        "fps": 30,
        "style": style,
        "music": {"duration_ms": int(duration_ms), "bpm": float(bpm)},
        "beats_ms": beats,
        "segments": segments,
    }


def _validate_edl(edl):
    issues = []
    if not isinstance(edl, dict) or edl.get("version") != 1:
        issues.append("invalid_version")
        return issues
    segs = edl.get("segments") or []
    if not segs:
        issues.append("empty_segments")
    beats = edl.get("beats_ms") or [0]
    for s in segs:
        st = int(s.get("dst_start_ms", -1))
        en = int(s.get("dst_end_ms", -1))
        if st < 0 or en <= st:
            issues.append(f"bad_dst:{s.get('id')}")
        if beats and min(abs(en - b) for b in beats) > 50 and en != int((edl.get("music") or {}).get("duration_ms", en)):
            issues.append(f"off_beat:{s.get('id')}:{en}")
    return issues


@REGISTRY.register(
    "director.plan",
    "director",
    "Generate a seeded Edit Decision List (EDL) JSON plan from clips, music duration, BPM, style, and format.",
    properties={
        "clips": s_array("Clip descriptors {path, duration_ms, score}", items=s_object("Clip")),
        "duration_ms": s_int("Music duration in ms", minimum=500, maximum=600000, default=10000),
        "bpm": s_number("Music tempo in BPM", minimum=40.0, maximum=220.0, default=120.0),
        "style": s_string("Editing style", enum=list(STYLES.keys()), default="dynamic"),
        "format": s_string("Target aspect format", enum=list(FORMATS.keys()), default="9:16"),
    },
    required=["clips"],
    read_only=True,
    tags=["director", "edl", "plan"],
)
def director_plan(root, args):
    return _build_edl(
        args["clips"],
        int(args.get("duration_ms", 10000)),
        float(args.get("bpm", 120.0)),
        args.get("style") or "dynamic",
        args.get("format") or "9:16",
    )


@REGISTRY.register(
    "director.validate",
    "director",
    "Validate an EDL JSON structure for timings, non-empty segments, and beat alignment within 50 ms.",
    properties={"edl": s_object("EDL JSON object")},
    required=["edl"],
    read_only=True,
    tags=["director", "edl", "validate"],
)
def director_validate(root, args):
    issues = _validate_edl(args["edl"])
    return {"ok": len(issues) == 0, "issues": issues}


@REGISTRY.register(
    "director.diff",
    "director",
    "Diff two EDL JSON plans by segment count, style, format, and timing changes.",
    properties={"before": s_object("Baseline EDL"), "after": s_object("Updated EDL")},
    required=["before", "after"],
    read_only=True,
    tags=["director", "edl", "diff"],
)
def director_diff(root, args):
    b = args["before"]
    a = args["after"]
    bsegs = {s.get("id"): s for s in b.get("segments") or []}
    asegs = {s.get("id"): s for s in a.get("segments") or []}
    added = sorted(k for k in asegs if k not in bsegs)
    removed = sorted(k for k in bsegs if k not in asegs)
    changed = [k for k in sorted(set(asegs) & set(bsegs)) if asegs[k] != bsegs[k]]
    return {"style_changed": b.get("style") != a.get("style"), "added": added, "removed": removed, "changed": changed}


@REGISTRY.register(
    "director.assemble",
    "director",
    "Translate an EDL JSON plan into an AbsentMotion scene XML file under build/mcp/work/director/.",
    properties={
        "edl": s_object("EDL JSON object"),
        "output": s_string("Output XML filename", default="director_scene.xml"),
    },
    required=["edl"],
    read_only=False,
    tags=["director", "edl", "scene"],
)
def director_assemble(root, args):
    edl = args["edl"]
    dur = int((edl.get("music") or {}).get("duration_ms", 10000))
    scene = ET.Element("scene", {
        "title": f"director-{edl.get('style', 'dynamic')}",
        "width": str(edl.get("width", 1080)),
        "height": str(edl.get("height", 1920)),
        "fps": str(edl.get("fps", 30)),
        "totalTime": str(dur),
    })
    for idx, seg in enumerate(edl.get("segments") or [], start=1):
        ET.SubElement(scene, "shape", {
            "id": str(idx),
            "label": str(seg.get("id") or f"seg_{idx}"),
            "fillType": "media",
            "fillVideo": str(seg.get("clip") or ""),
            "inTime": str(seg.get("src_in_ms", 0)),
            "outTime": str(seg.get("src_out_ms", 1000)),
            "startTime": str(seg.get("dst_start_ms", 0)),
            "endTime": str(seg.get("dst_end_ms", 1000)),
        })
    out_dir = Path(root) / "build" / "mcp" / "work" / "director"
    out_dir.mkdir(parents=True, exist_ok=True)
    out_path = out_dir / Path(args.get("output") or "director_scene.xml").name
    out_path.write_text(ET.tostring(scene, encoding="unicode"), encoding="utf-8")
    return {"path": str(out_path.relative_to(Path(root))).replace("\\", "/"), "segments": len(edl.get("segments") or []), "total_time_ms": dur}


@REGISTRY.register(
    "director.bench",
    "director",
    "Run the 3-fixture Director benchmark (dynamic/calm/beat-clip) and verify timing, beat-snap, and XML validity.",
    read_only=False,
    tags=["director", "bench"],
)
def director_bench(root, args):
    fixtures = [
        ("dynamic_9x16", "dynamic", "9:16", 120.0, 12000),
        ("calm_16x9", "calm", "16:9", 90.0, 16000),
        ("beatclip_1x1", "beat-clip", "1:1", 140.0, 10000),
    ]
    clips = [{"path": f"c_{i}.mp4", "duration_ms": 5000, "score": 0.5 + 0.1 * i} for i in range(5)]
    results = []
    for name, style, fmt, bpm, dur in fixtures:
        edl = _build_edl(clips, dur, bpm, style, fmt)
        issues = _validate_edl(edl)
        asm = director_assemble(root, {"edl": edl, "output": f"{name}.xml"})
        ET.parse(Path(root) / asm["path"])
        results.append({"fixture": name, "segments": len(edl["segments"]), "issues": issues, "ok": len(issues) == 0})
    return {"fixtures": len(results), "passed": sum(1 for r in results if r["ok"]), "results": results, "ok": all(r["ok"] for r in results)}
