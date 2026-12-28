import json
import re
import subprocess
import time
from pathlib import Path

from .core import REGISTRY, ToolError, s_bool, s_int, s_number, s_object, s_string

STACK_FRAME_RE = re.compile(r"at\s+([\w.$]+)\.([\w$<>]+)\(([^():]+):(\d+)\)")
PERF_CACHE = ("build", "mcp", "cache", "perf_history.json")


def _run_adb(args, timeout=60):
    try:
        proc = subprocess.run(["adb"] + list(args), capture_output=True, text=True, timeout=timeout, encoding="utf-8", errors="replace")
    except FileNotFoundError:
        raise ToolError("adb not found on PATH")
    except subprocess.TimeoutExpired:
        raise ToolError(f"adb timed out after {timeout}s")
    if proc.returncode != 0:
        raise ToolError(f"adb error ({proc.returncode}): {(proc.stderr or proc.stdout).strip()[:300]}")
    return proc.stdout


def _work_dir(root, *parts):
    p = Path(root).joinpath("build", "mcp", "work", *parts)
    p.mkdir(parents=True, exist_ok=True)
    return p


def _rel(root, path):
    try:
        return str(Path(path).resolve().relative_to(Path(root).resolve())).replace("\\", "/")
    except ValueError:
        return str(path).replace("\\", "/")


@REGISTRY.register(
    "device.install",
    "device",
    "Install an APK onto a connected Android device via adb.",
    properties={
        "apk": s_string("Path to APK file"),
        "serial": s_string("Optional adb device serial"),
        "replace": s_bool("Pass -r to reinstall keeping data", default=True),
    },
    required=["apk"],
    read_only=False,
    tags=["device", "adb", "qa"],
)
def device_install(root, args):
    apk = Path(args["apk"])
    if not apk.is_absolute():
        apk = Path(root) / args["apk"]
    if not apk.is_file():
        raise ToolError(f"APK not found: {args['apk']}")
    cmd = []
    if args.get("serial"):
        cmd.extend(["-s", str(args["serial"])])
    cmd.append("install")
    if args.get("replace", True):
        cmd.append("-r")
    cmd.append(str(apk))
    out = _run_adb(cmd, timeout=180)
    return {"apk": _rel(root, apk), "output": out.strip()}


@REGISTRY.register(
    "device.screenshot",
    "device",
    "Capture a screenshot from a connected Android device via adb into build/mcp/work/qa/.",
    properties={
        "output": s_string("Output PNG filename", default="screen.png"),
        "serial": s_string("Optional adb device serial"),
    },
    read_only=False,
    tags=["device", "adb", "screenshot"],
)
def device_screenshot(root, args):
    out_path = _work_dir(root, "qa") / Path(args.get("output") or "screen.png").name
    remote = "/sdcard/am_mcp_screen.png"
    prefix = ["-s", str(args["serial"])] if args.get("serial") else []
    _run_adb(prefix + ["shell", "screencap", "-p", remote], timeout=30)
    _run_adb(prefix + ["pull", remote, str(out_path)], timeout=30)
    _run_adb(prefix + ["shell", "rm", "-f", remote], timeout=15)
    return {"path": _rel(root, out_path), "bytes": out_path.stat().st_size if out_path.is_file() else 0}


@REGISTRY.register(
    "device.logcat_tail",
    "device",
    "Read the last N lines of adb logcat with optional package/tag filter.",
    properties={
        "lines": s_int("Number of lines", minimum=1, maximum=2000, default=100),
        "tag": s_string("Optional logcat tag filter"),
        "serial": s_string("Optional adb device serial"),
    },
    read_only=True,
    tags=["device", "adb", "logcat"],
)
def device_logcat_tail(root, args):
    lines = int(args.get("lines", 100))
    cmd = ["-s", str(args["serial"])] if args.get("serial") else []
    cmd.extend(["logcat", "-d", "-t", str(lines)])
    if args.get("tag"):
        cmd.extend(["-s", str(args["tag"])])
    out = _run_adb(cmd, timeout=30)
    rows = out.splitlines()
    return {"count": len(rows), "lines": rows}


@REGISTRY.register(
    "device.ui_dump",
    "device",
    "Dump current UI hierarchy XML from a connected Android device via uiautomator.",
    properties={
        "output": s_string("Output XML filename", default="ui_dump.xml"),
        "serial": s_string("Optional adb device serial"),
    },
    read_only=False,
    tags=["device", "adb", "ui"],
)
def device_ui_dump(root, args):
    out_path = _work_dir(root, "qa") / Path(args.get("output") or "ui_dump.xml").name
    remote = "/sdcard/am_mcp_ui.xml"
    prefix = ["-s", str(args["serial"])] if args.get("serial") else []
    _run_adb(prefix + ["shell", "uiautomator", "dump", remote], timeout=30)
    _run_adb(prefix + ["pull", remote, str(out_path)], timeout=30)
    return {"path": _rel(root, out_path), "bytes": out_path.stat().st_size if out_path.is_file() else 0}


@REGISTRY.register(
    "qa.visual_regression",
    "qa",
    "Compare a screenshot against a golden image using reference.ssim and check a pass threshold.",
    properties={
        "actual": s_string("Actual screenshot path"),
        "golden": s_string("Golden reference image path"),
        "threshold": s_number("Minimum SSIM to pass", minimum=0.0, maximum=1.0, default=0.95),
    },
    required=["actual", "golden"],
    read_only=True,
    tags=["qa", "visual", "ssim"],
)
def qa_visual_regression(root, args):
    threshold = float(args.get("threshold", 0.95))
    res = REGISTRY.call("reference.ssim", {"a": args["actual"], "b": args["golden"]}, root)["result"]
    score = float(res.get("ssim", 0.0))
    return {"actual": args["actual"], "golden": args["golden"], "ssim": score, "threshold": threshold, "ok": score >= threshold}


def _blame_line(root, rel_path, line):
    try:
        proc = subprocess.run(
            ["git", "blame", "-L", f"{line},{line}", "--porcelain", "--", rel_path],
            cwd=str(root),
            capture_output=True,
            text=True,
            timeout=15,
            encoding="utf-8",
            errors="replace",
        )
    except (FileNotFoundError, subprocess.TimeoutExpired):
        return None
    if proc.returncode != 0 or not proc.stdout:
        return None
    first = proc.stdout.splitlines()[0].split()
    return first[0][:12] if first else None


@REGISTRY.register(
    "crash.analyze",
    "crash",
    "Parse an Android/JVM stack trace, map frames to repo files, and optionally blame the introducing commit.",
    properties={
        "trace": s_string("Raw stack trace text"),
        "limit": s_int("Maximum suspect frames", minimum=1, maximum=30, default=10),
        "blame": s_bool("Look up git blame commit for matched repo frames", default=False),
    },
    required=["trace"],
    read_only=True,
    tags=["crash", "debug", "git"],
)
def crash_analyze(root, args):
    trace = str(args["trace"])
    limit = int(args.get("limit", 10))
    do_blame = bool(args.get("blame", False))
    suspects = []
    search_roots = [Path(root) / "shared" / "kotlin", Path(root) / "android" / "src" / "main" / "kotlin"]
    for match in STACK_FRAME_RE.finditer(trace):
        cls_name, method, filename, line_s = match.group(1), match.group(2), match.group(3), match.group(4)
        line = int(line_s)
        found_rel = None
        if cls_name.startswith("app.absentmotion"):
            for base in search_roots:
                if not base.is_dir():
                    continue
                for hit in base.rglob(filename):
                    found_rel = _rel(root, hit)
                    break
                if found_rel:
                    break
        entry = {"class": cls_name, "method": method, "file": filename, "line": line, "repo_path": found_rel}
        if found_rel and do_blame:
            entry["commit"] = _blame_line(root, found_rel, line)
        if found_rel or cls_name.startswith("app.absentmotion"):
            suspects.append(entry)
        if len(suspects) >= limit:
            break
    exc_line = next((l.strip() for l in trace.splitlines() if "Exception" in l or "Error:" in l), "")
    return {"exception": exc_line, "count": len(suspects), "suspects": suspects}


@REGISTRY.register(
    "perf.track",
    "perf",
    "Record or query stress.bench history in build/mcp/cache/perf_history.json and alert on >10% regression.",
    properties={
        "action": s_string("Operation", enum=["record", "history", "check", "reset"], default="history"),
        "preset": s_string("Preset name for record/check", default="layers-8192"),
        "p50_ms": s_number("Measured p50 frame time in ms for record", minimum=0.0),
        "peak_kb": s_number("Measured peak memory KB for record", minimum=0.0, default=0.0),
        "commit": s_string("Optional git commit SHA", default=""),
        "threshold_pct": s_number("Regression alert threshold percent", minimum=1.0, maximum=200.0, default=10.0),
    },
    read_only=False,
    tags=["perf", "benchmark", "history"],
)
def perf_track(root, args):
    path = Path(root).joinpath(*PERF_CACHE)
    path.parent.mkdir(parents=True, exist_ok=True)
    action = args.get("action") or "history"
    if action == "reset":
        path.write_text(json.dumps({"runs": []}, indent=2), encoding="utf-8")
        return {"action": "reset", "path": _rel(root, path), "runs": 0}
    data = {"runs": []}
    if path.is_file():
        try:
            loaded = json.loads(path.read_text(encoding="utf-8"))
            if isinstance(loaded, dict) and isinstance(loaded.get("runs"), list):
                data = loaded
        except ValueError:
            pass
    preset = str(args.get("preset") or "layers-8192")
    threshold = float(args.get("threshold_pct", 10.0))
    if action == "record":
        if args.get("p50_ms") is None:
            raise ToolError("p50_ms is required for record")
        entry = {
            "ts": int(time.time()),
            "preset": preset,
            "p50_ms": float(args["p50_ms"]),
            "peak_kb": float(args.get("peak_kb") or 0.0),
            "commit": str(args.get("commit") or ""),
        }
        prev = [r for r in data["runs"] if r.get("preset") == preset]
        alert = False
        delta_pct = 0.0
        if prev and prev[-1]["p50_ms"] > 0:
            delta_pct = round((entry["p50_ms"] - prev[-1]["p50_ms"]) / prev[-1]["p50_ms"] * 100.0, 2)
            alert = delta_pct > threshold
        data["runs"].append(entry)
        path.write_text(json.dumps(data, indent=2), encoding="utf-8")
        return {"action": "record", "entry": entry, "delta_pct": delta_pct, "regression_alert": alert}
    if action == "check":
        rows = [r for r in data["runs"] if r.get("preset") == preset]
        if len(rows) < 2:
            return {"action": "check", "preset": preset, "regression_alert": False, "count": len(rows)}
        prev, cur = rows[-2]["p50_ms"], rows[-1]["p50_ms"]
        delta_pct = round((cur - prev) / prev * 100.0, 2) if prev > 0 else 0.0
        return {"action": "check", "preset": preset, "prev_p50_ms": prev, "cur_p50_ms": cur, "delta_pct": delta_pct, "regression_alert": delta_pct > threshold}
    filtered = [r for r in data["runs"] if not args.get("preset") or r.get("preset") == preset]
    return {"action": "history", "path": _rel(root, path), "count": len(filtered), "runs": filtered[-20:]}
