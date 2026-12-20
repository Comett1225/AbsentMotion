import hashlib
import math
import re
import struct
import subprocess
import sys
import wave
from pathlib import Path
from xml.etree import ElementTree as ET

from .core import REGISTRY, ToolError, s_array, s_int, s_number, s_string

SRT_TIME_RE = re.compile(r"^(\d{2}):(\d{2}):(\d{2}),(\d{3})\s*-->\s*(\d{2}):(\d{2}):(\d{2}),(\d{3})$")
PLACEHOLDER_RE = re.compile(r"%(?:\d+\$)?[sdif]")
MODEL_PIN_RE = re.compile(r'hosted\("([^"]+)",\s*([0-9_]+),\s*"([0-9a-f]{64})"')


def _to_ms(h, m, s, ms):
    return ((int(h) * 60 + int(m)) * 60 + int(s)) * 1000 + int(ms)


def _fmt_ms(total):
    t = max(0, int(total))
    ms = t % 1000
    s = (t // 1000) % 60
    m = (t // 60000) % 60
    h = t // 3600000
    return f"{h:02d}:{m:02d}:{s:02d},{ms:03d}"


def _parse_srt_text(text):
    blocks = re.split(r"\r?\n\s*\r?\n", text.strip())
    cues = []
    for block in blocks:
        lines = [ln.strip() for ln in block.splitlines() if ln.strip()]
        if len(lines) < 2:
            continue
        idx = 0
        cue_id = None
        if lines[0].isdigit():
            cue_id = int(lines[0])
            idx = 1
        if idx >= len(lines):
            continue
        match = SRT_TIME_RE.match(lines[idx])
        if not match:
            continue
        g = match.groups()
        start_ms = _to_ms(g[0], g[1], g[2], g[3])
        end_ms = _to_ms(g[4], g[5], g[6], g[7])
        body = "\n".join(lines[idx + 1 :])
        cues.append({"id": cue_id if cue_id is not None else len(cues) + 1, "start_ms": start_ms, "end_ms": end_ms, "text": body})
    return cues


def _emit_srt(cues):
    out = []
    for i, c in enumerate(cues, start=1):
        out.append(f"{i}\n{_fmt_ms(c['start_ms'])} --> {_fmt_ms(c['end_ms'])}\n{c['text']}")
    return "\n\n".join(out) + ("\n" if out else "")


def _read_path(root, value):
    p = Path(value)
    if not p.is_absolute():
        p = Path(root) / value
    if not p.is_file():
        raise ToolError(f"file not found: {value}")
    return p


@REGISTRY.register("srt.parse", "srt", "Parse an SRT subtitle file or text into structured cues.",
                   properties={"path": s_string("Optional SRT path"), "text": s_string("Optional raw SRT text")},
                   read_only=True, tags=["srt", "captions"])
def srt_parse(root, args):
    raw = args.get("text") if args.get("text") is not None else _read_path(root, args["path"]).read_text(encoding="utf-8", errors="replace")
    cues = _parse_srt_text(raw)
    return {"count": len(cues), "cues": cues}


@REGISTRY.register("srt.validate", "srt", "Validate SRT timing order, overlaps, and empty cues.",
                   properties={"path": s_string("Optional SRT path"), "text": s_string("Optional raw SRT text")},
                   read_only=True, tags=["srt", "captions"])
def srt_validate(root, args):
    raw = args.get("text") if args.get("text") is not None else _read_path(root, args["path"]).read_text(encoding="utf-8", errors="replace")
    cues = _parse_srt_text(raw)
    issues = []
    prev_end = -1
    for c in cues:
        if c["end_ms"] <= c["start_ms"]:
            issues.append({"id": c["id"], "issue": "non_positive_duration"})
        if c["start_ms"] < prev_end:
            issues.append({"id": c["id"], "issue": "overlap"})
        if not c["text"].strip():
            issues.append({"id": c["id"], "issue": "empty_text"})
        prev_end = max(prev_end, c["end_ms"])
    return {"count": len(cues), "ok": not issues, "issues": issues}


@REGISTRY.register("srt.shift", "srt", "Shift all SRT cue timestamps by offset_ms.",
                   properties={"text": s_string("Raw SRT text"), "offset_ms": s_int("Offset in ms", default=0)},
                   required=["text"], read_only=True, tags=["srt", "captions"])
def srt_shift(root, args):
    offset = int(args.get("offset_ms", 0))
    cues = [{"id": c["id"], "start_ms": max(0, c["start_ms"] + offset), "end_ms": max(1, c["end_ms"] + offset), "text": c["text"]} for c in _parse_srt_text(args["text"])]
    return {"count": len(cues), "offset_ms": offset, "srt": _emit_srt(cues)}


@REGISTRY.register("srt.merge", "srt", "Merge two SRT texts sorted by start timestamp.",
                   properties={"a": s_string("First SRT text"), "b": s_string("Second SRT text")},
                   required=["a", "b"], read_only=True, tags=["srt", "captions"])
def srt_merge(root, args):
    cues = sorted(_parse_srt_text(args["a"]) + _parse_srt_text(args["b"]), key=lambda c: (c["start_ms"], c["end_ms"]))
    return {"count": len(cues), "srt": _emit_srt(cues)}


@REGISTRY.register("srt.diff", "srt", "Diff cue counts and text between two SRT strings.",
                   properties={"a": s_string("First SRT text"), "b": s_string("Second SRT text")},
                   required=["a", "b"], read_only=True, tags=["srt", "captions"])
def srt_diff(root, args):
    ca = _parse_srt_text(args["a"])
    cb = _parse_srt_text(args["b"])
    diffs = []
    for i in range(max(len(ca), len(cb))):
        ta = ca[i]["text"] if i < len(ca) else None
        tb = cb[i]["text"] if i < len(cb) else None
        if ta != tb:
            diffs.append({"index": i + 1, "a": ta, "b": tb})
    return {"count_a": len(ca), "count_b": len(cb), "diff_count": len(diffs), "diffs": diffs[:50]}


def _load_strings_xml(path):
    out = {}
    if not path.is_file():
        return out
    try:
        tree = ET.parse(path)
    except ET.ParseError:
        return out
    for node in tree.getroot().findall("string"):
        name = node.attrib.get("name")
        if name:
            out[name] = "".join(node.itertext())
    return out


def _locale_dirs(root):
    res = Path(root) / "shared" / "res"
    if not res.is_dir():
        return []
    return sorted(p for p in res.iterdir() if p.is_dir() and p.name.startswith("values-"))


@REGISTRY.register("locale.placeholders", "locale", "Check printf placeholder parity across shared/res/values-* locales.",
                   properties={"limit": s_int("Max mismatches to return", minimum=1, maximum=200, default=50)},
                   read_only=True, tags=["locale", "i18n"])
def locale_placeholders(root, args):
    base = _load_strings_xml(Path(root) / "shared" / "res" / "values" / "strings.xml")
    base_ph = {k: sorted(PLACEHOLDER_RE.findall(v)) for k, v in base.items()}
    limit = int(args.get("limit", 50))
    mismatches = []
    for d in _locale_dirs(root):
        loc = _load_strings_xml(d / "strings.xml")
        for k, v in loc.items():
            if k not in base_ph:
                continue
            got = sorted(PLACEHOLDER_RE.findall(v))
            if got != base_ph[k]:
                mismatches.append({"locale": d.name, "key": k, "expected": base_ph[k], "actual": got})
                if len(mismatches) >= limit:
                    return {"locales": len(_locale_dirs(root)), "count": len(mismatches), "mismatches": mismatches}
    return {"locales": len(_locale_dirs(root)), "count": len(mismatches), "mismatches": mismatches}


@REGISTRY.register("locale.missing", "locale", "Report missing string keys per locale compared to values/strings.xml.",
                   properties={"locale": s_string("Optional single locale folder, e.g. values-ru")},
                   read_only=True, tags=["locale", "i18n"])
def locale_missing(root, args):
    base = _load_strings_xml(Path(root) / "shared" / "res" / "values" / "strings.xml")
    target = args.get("locale")
    report = {}
    for d in _locale_dirs(root):
        if target and d.name != target:
            continue
        loc = _load_strings_xml(d / "strings.xml")
        missing = sorted(k for k in base if k not in loc)
        report[d.name] = {"missing_count": len(missing), "sample": missing[:15]}
    return {"base_keys": len(base), "locales": len(report), "report": report}


@REGISTRY.register("locale.summary", "locale", "Summarize translation coverage across all shared/res/values-* locales.",
                   read_only=True, tags=["locale", "i18n"])
def locale_summary(root, args):
    base = _load_strings_xml(Path(root) / "shared" / "res" / "values" / "strings.xml")
    total = max(1, len(base))
    rows = []
    for d in _locale_dirs(root):
        loc = _load_strings_xml(d / "strings.xml")
        covered = sum(1 for k in base if k in loc)
        rows.append({"locale": d.name, "keys": covered, "coverage_pct": round(covered * 100.0 / total, 1)})
    return {"base_keys": len(base), "locales": len(rows), "summary": rows}


def _read_wav_mono(path, max_frames=240000):
    with wave.open(str(path), "rb") as wf:
        ch = wf.getnchannels()
        sw = wf.getsampwidth()
        sr = wf.getframerate()
        n = min(wf.getnframes(), max_frames)
        raw = wf.readframes(n)
    if sw == 2:
        vals = struct.unpack(f"<{len(raw) // 2}h", raw)
        norm = 32768.0
    elif sw == 1:
        vals = tuple(v - 128 for v in raw)
        norm = 128.0
    else:
        raise ToolError(f"unsupported wav sample width: {sw}")
    if ch > 1:
        vals = vals[0::ch]
    samples = [v / norm for v in vals]
    return sr, samples


@REGISTRY.register("audio.stats", "audio", "Compute peak, RMS, and clipping ratio for a WAV file via stdlib wave.",
                   properties={"path": s_string("Path to WAV file")},
                   required=["path"], read_only=True, tags=["audio", "wav"])
def audio_stats(root, args):
    sr, samples = _read_wav_mono(_read_path(root, args["path"]))
    if not samples:
        return {"sample_rate": sr, "samples": 0, "peak": 0.0, "rms": 0.0, "clipped": 0}
    peak = max(abs(x) for x in samples)
    rms = math.sqrt(sum(x * x for x in samples) / len(samples))
    clipped = sum(1 for x in samples if abs(x) >= 0.999)
    return {"sample_rate": sr, "samples": len(samples), "peak": round(peak, 5), "rms": round(rms, 5), "clipped": clipped}


@REGISTRY.register("audio.silence", "audio", "Detect silence intervals in a WAV file below a threshold.",
                   properties={"path": s_string("Path to WAV file"), "threshold": s_number("Amplitude threshold", minimum=0.0, maximum=1.0, default=0.02), "min_ms": s_int("Minimum window ms", minimum=10, maximum=10000, default=200)},
                   required=["path"], read_only=True, tags=["audio", "wav"])
def audio_silence(root, args):
    sr, samples = _read_wav_mono(_read_path(root, args["path"]))
    thresh = float(args.get("threshold", 0.02))
    min_n = max(1, int(sr * int(args.get("min_ms", 200)) / 1000))
    windows = []
    start = None
    for i, x in enumerate(samples):
        if abs(x) < thresh:
            if start is None:
                start = i
        elif start is not None:
            if i - start >= min_n:
                windows.append({"start_ms": int(start * 1000 / sr), "end_ms": int(i * 1000 / sr)})
            start = None
    if start is not None and len(samples) - start >= min_n:
        windows.append({"start_ms": int(start * 1000 / sr), "end_ms": int(len(samples) * 1000 / sr)})
    return {"sample_rate": sr, "count": len(windows), "windows": windows}


@REGISTRY.register("audio.peaks", "audio", "Return normalized waveform peak buckets for a WAV file.",
                   properties={"path": s_string("Path to WAV file"), "buckets": s_int("Number of buckets", minimum=4, maximum=512, default=32)},
                   required=["path"], read_only=True, tags=["audio", "wav"])
def audio_peaks(root, args):
    sr, samples = _read_wav_mono(_read_path(root, args["path"]))
    buckets = int(args.get("buckets", 32))
    if not samples:
        return {"sample_rate": sr, "buckets": []}
    step = max(1, len(samples) // buckets)
    peaks = []
    for i in range(0, len(samples), step):
        seg = samples[i : i + step]
        peaks.append(round(max(abs(x) for x in seg), 4))
        if len(peaks) >= buckets:
            break
    return {"sample_rate": sr, "buckets": peaks}


@REGISTRY.register("model.probe", "model", "Inspect a local model file (.onnx/.bin/.param) for byte size and SHA-256.",
                   properties={"path": s_string("Path to model file")},
                   required=["path"], read_only=True, tags=["model", "ai"])
def model_probe(root, args):
    p = _read_path(root, args["path"])
    h = hashlib.sha256()
    with p.open("rb") as handle:
        while True:
            chunk = handle.read(65536)
            if not chunk:
                break
            h.update(chunk)
    return {"name": p.name, "bytes": p.stat().st_size, "sha256": h.hexdigest(), "ext": p.suffix.lower()}


@REGISTRY.register("model.pins", "model", "Parse pinned model filenames, byte sizes, and SHA-256 digests from AiModels.kt.",
                   read_only=True, tags=["model", "ai"])
def model_pins(root, args):
    p = Path(root) / "shared" / "kotlin" / "app" / "absentmotion" / "ai" / "AiModels.kt"
    if not p.is_file():
        return {"found": False, "count": 0, "pins": []}
    text = p.read_text(encoding="utf-8", errors="replace")
    pins = [{"name": m.group(1), "bytes": int(m.group(2).replace("_", "")), "sha256": m.group(3)} for m in MODEL_PIN_RE.finditer(text)]
    return {"found": True, "count": len(pins), "pins": pins}


@REGISTRY.register("effects.sksl_lint", "effects", "Run tools/effect_lint.py and return parsed summary.",
                   read_only=True, tags=["effects", "lint"])
def effects_sksl_lint(root, args):
    script = Path(root) / "tools" / "effect_lint.py"
    if not script.is_file():
        raise ToolError("tools/effect_lint.py not found")
    proc = subprocess.run([sys.executable, str(script)], cwd=str(root), capture_output=True, text=True, timeout=60, encoding="utf-8")
    lines = (proc.stdout or "").splitlines()
    tail = lines[-1] if lines else ""
    return {"returncode": proc.returncode, "summary": tail, "warnings": sum(1 for ln in lines if ln.startswith("warning "))}


@REGISTRY.register("runtime.checks", "runtime", "Run repo contract checks (comment, ui_contract, remaining_contract, effect_lint).",
                   properties={"checks": s_array("Optional subset of script names")},
                   read_only=True, tags=["runtime", "checks"])
def runtime_checks(root, args):
    default_scripts = ["comment_check.py", "ui_contract_check.py", "remaining_contract_check.py", "effect_lint.py"]
    chosen = args.get("checks") or default_scripts
    results = {}
    all_ok = True
    for name in chosen:
        script = Path(root) / "tools" / Path(name).name
        if not script.is_file():
            results[name] = {"ok": False, "error": "missing"}
            all_ok = False
            continue
        proc = subprocess.run([sys.executable, str(script)], cwd=str(root), capture_output=True, text=True, timeout=60, encoding="utf-8")
        ok = proc.returncode == 0
        if not ok:
            all_ok = False
        results[name] = {"ok": ok, "returncode": proc.returncode, "tail": ((proc.stdout or "") + (proc.stderr or "")).strip().splitlines()[-1:] or [""]}
    return {"ok": all_ok, "results": results}
