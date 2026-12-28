import json
import re
import shutil
import time
from pathlib import Path

from .core import REGISTRY, ToolError, list_files, read_json, read_text, rel, resolve, s_array, s_bool, s_int, s_number, s_object, s_string, work_dir, write_json


def _adb(args_str: str, timeout: int = 60) -> dict:
    from .core import run_process
    result = run_process(["adb"] + args_str.split(), cwd=".", timeout=timeout)
    if result["returncode"] != 0:
        raise ToolError(f"adb failed: {(result.stderr or result.stdout).strip()[:300]}")
    return result


@REGISTRY.register("device.list", "device", "List connected adb devices with state.",
                   read_only=True, tags=["device"])
def device_devices(root, args):
    raw = _adb("devices -l")["stdout"]
    lines = [l for l in raw.splitlines() if "device" in l and not l.startswith("List")]
    return {"devices": [l.strip() for l in lines], "count": len(lines)}


@REGISTRY.register("device.screen_capture", "device", "Capture the device screen into the workspace.",
                   properties={"serial": s_string("Device serial (empty = first)"), "out": s_string("Value", default="build/mcp/work/device/screen.png")},
                   idempotent=False, tags=["device"])
def device_screenshot(root, args):
    serial = f"-s {args['serial']} " if args.get("serial") else ""
    out = resolve(root, args.get("out") or "build/mcp/work/device/screen.png", allow_dir=False)
    out.parent.mkdir(parents=True, exist_ok=True)
    _adb(f"{serial}exec-out screencap -p > {out.as_posix()}", timeout=60)
    return {"out": out.as_posix(), "bytes": out.stat().st_size}


@REGISTRY.register("device.app_install", "device", "Install an APK on the device.",
                   properties={"apk": s_string("APK path"), "serial": s_string("Value", default=None)}, required=["apk"], idempotent=False, tags=["device"])
def device_install(root, args):
    serial = f"-s {args['serial']} " if args.get("serial") else ""
    apk = resolve(root, args["apk"], must_exist=True, allow_dir=False)
    raw = _adb(f"{serial}install -r {apk.as_posix()}", timeout=300)["stdout"]
    return {"installed": apk.name, "output": raw.strip()[-300:]}


@REGISTRY.register("device.logs", "device", "Grab device logcat, optionally filtered by tag or since marker.",
                   properties={"serial": s_string("Value", default=None), "filter": s_string("grep filter", default=""),
                               "lines": s_int("Tail lines", minimum=10, maximum=5000, default=500)},
                   read_only=True, tags=["device"])
def device_logcat(root, args):
    serial = f"-s {args['serial']} " if args.get("serial") else ""
    raw = _adb(f"{serial}logcat -d -t {args.get('lines', 500)}", timeout=60)["stdout"]
    if args.get("filter"):
        raw = "\n".join(l for l in raw.splitlines() if args["filter"].lower() in l.lower())
    return {"lines": raw.splitlines()[-args.get("lines", 500):]}


@REGISTRY.register("device.ui_tap", "device", "Tap device coordinates (ui automation).",
                   properties={"x": s_int("Count", minimum=0), "y": s_int("Count", minimum=0), "serial": s_string("Value", default=None)},
                   required=["x", "y"], idempotent=False, tags=["device"])
def device_ui_tap(root, args):
    serial = f"-s {args['serial']} " if args.get("serial") else ""
    _adb(f"{serial}shell input tap {args['x']} {args['y']}")
    return {"tapped": [args["x"], args["y"]]}


@REGISTRY.register("device.ui_dump_xml", "device", "Dump the UI hierarchy (uiautomator) as XML for agents to inspect.",
                   properties={"serial": s_string("Value", default=None), "out": s_string("Value", default="build/mcp/work/device/ui.xml")},
                   idempotent=False, tags=["device"])
def device_ui_dump(root, args):
    serial = f"-s {args['serial']} " if args.get("serial") else ""
    out = resolve(root, args.get("out") or "build/mcp/work/device/ui.xml", allow_dir=False)
    out.parent.mkdir(parents=True, exist_ok=True)
    _adb(f"{serial}shell uiautomator dump /sdcard/ui.xml", timeout=60)
    raw = _adb(f"{serial}shell cat /sdcard/ui.xml", timeout=60)["stdout"]
    out.write_text(raw, encoding="utf-8")
    return {"out": out.as_posix(), "bytes": out.stat().st_size}


@REGISTRY.register("device.record_screen", "device", "Record the device screen for N seconds into an mp4.",
                   properties={"seconds": s_int("Duration", minimum=1, maximum=180, default=15), "serial": s_string("Value", default=None),
                               "out": s_string("Value", default="build/mcp/work/device/screen.mp4")},
                   idempotent=False, tags=["device"])
def device_record_screen(root, args):
    serial = f"-s {args['serial']} " if args.get("serial") else ""
    out = resolve(root, args.get("out") or "build/mcp/work/device/screen.mp4", allow_dir=False)
    out.parent.mkdir(parents=True, exist_ok=True)
    _adb(f"{serial}shell screenrecord --time-limit {args.get('seconds', 15)} /sdcard/rec.mp4", timeout=args.get("seconds", 15) + 60)
    _adb(f"{serial}pull /sdcard/rec.mp4 {out.as_posix()}", timeout=120)
    _adb(f"{serial}shell rm /sdcard/rec.mp4")
    return {"out": out.as_posix(), "bytes": out.stat().st_size}


@REGISTRY.register("device.app_start", "device", "Launch an app package/activity on the device.",
                   properties={"package": s_string("App package"), "activity": s_string("Activity or monkey intent", default=""),
                               "serial": s_string("Value", default=None)},
                   required=["package"], idempotent=False, tags=["device"])
def device_app_start(root, args):
    serial = f"-s {args['serial']} " if args.get("serial") else ""
    if args.get("activity"):
        _adb(f"{serial}shell am start -n {args['package']}/{args['activity']}")
    else:
        _adb(f"{serial}shell monkey -p {args['package']} -c android.intent.category.LAUNCHER 1")
    return {"started": args["package"]}


@REGISTRY.register("img.crop_border", "image", "Trim uniform border pixels (auto-detects the border color).",
                   properties={"path": s_string("Input"), "out": s_string("Output"), "tolerance": s_int("Color tolerance", minimum=0, maximum=100, default=8)},
                   required=["path"], idempotent=False, tags=["image"])
def img_crop_border(root, args):
    from PIL import Image
    import numpy as np
    image = Image.open(resolve(root, args["path"], must_exist=True, allow_dir=False)).convert("RGB")
    arr = np.asarray(image)
    corner = arr[0, 0].astype(int)
    diff = np.abs(arr.astype(int) - corner).sum(axis=2)
    mask = diff > args.get("tolerance", 8)
    rows = mask.any(axis=1)
    cols = mask.any(axis=0)
    if not rows.any() or not cols.any():
        raise ToolError("image is uniform")
    top, bottom = int(rows.argmax()), int(len(rows) - rows[::-1].argmax())
    left, right = int(cols.argmax()), int(len(cols) - cols[::-1].argmax())
    cropped = image.crop((left, top, right, bottom))
    cropped.save(resolve(root, args.get("out") or "build/mcp/work/img/cropped.png", allow_dir=False))
    return {"crop_box": [left, top, right, bottom], "size": list(cropped.size)}


@REGISTRY.register("img.pad_to", "image", "Pad an image with letterbox bars to an exact canvas.",
                   properties={"path": s_string("Input"), "width": s_int("Count", minimum=1, maximum=8192), "height": s_int("Count", minimum=1, maximum=8192),
                               "color": s_string("Hex", default="#000000"), "out": s_string("Output")},
                   required=["path", "width", "height"], idempotent=False, tags=["image"])
def img_pad_to(root, args):
    from PIL import Image
    image = Image.open(resolve(root, args["path"], must_exist=True, allow_dir=False)).convert("RGB")
    canvas = Image.new("RGB", (args["width"], args["height"]), tuple(int((args.get("color") or "#000000").lstrip("#")[i:i + 2], 16) for i in (0, 2, 4)))
    scale = min(args["width"] / image.width, args["height"] / image.height)
    resized = image.resize((max(1, int(image.width * scale)), max(1, int(image.height * scale))))
    canvas.paste(resized, ((args["width"] - resized.width) // 2, (args["height"] - resized.height) // 2))
    out = resolve(root, args.get("out") or "build/mcp/work/img/padded.png", allow_dir=False)
    canvas.save(out)
    return {"out": out.as_posix(), "size": [args["width"], args["height"]]}


@REGISTRY.register("img.collage", "image", "Compose several images into one grid collage.",
                   properties={"paths": s_array("Images"), "out": s_string("Output"), "columns": s_int("Count", minimum=1, maximum=8, default=2),
                               "cell": s_int("Cell px", minimum=32, maximum=1024, default=320)},
                   required=["paths"], idempotent=False, tags=["image"])
def img_collage(root, args):
    from PIL import Image
    cell = args.get("cell", 320)
    columns = args.get("columns", 2)
    rows = (len(args["paths"]) + columns - 1) // columns
    canvas = Image.new("RGB", (columns * cell, rows * cell), (20, 20, 24))
    for i, path in enumerate(args["paths"]):
        image = Image.open(resolve(root, path, must_exist=True, allow_dir=False)).convert("RGB")
        image.thumbnail((cell - 8, cell - 8))
        x = (i % columns) * cell + (cell - image.width) // 2
        y = (i // columns) * cell + (cell - image.height) // 2
        canvas.paste(image, (x, y))
    out = resolve(root, args.get("out") or "build/mcp/work/img/collage.png", allow_dir=False)
    canvas.save(out)
    return {"out": out.as_posix(), "cells": len(args["paths"])}


@REGISTRY.register("img.exif_read", "image", "Read EXIF metadata of a JPEG/HEIC image.",
                   properties={"path": s_string("Image")}, required=["path"], read_only=True, tags=["image"])
def img_exif_read(root, args):
    from PIL import Image
    from PIL.ExifTags import TAGS
    image = Image.open(resolve(root, args["path"], must_exist=True, allow_dir=False))
    exif = image.getexif()
    return {"file": rel(root, resolve(root, args["path"])), "exif": {TAGS.get(k, k): str(v)[:120] for k, v in list(exif.items())[:40]}}


@REGISTRY.register("scene.time_offset_all", "scene", "Shift every layer (and keyframes) of a scene by a time delta.",
                   properties={"path": s_string("Scene file"), "delta_ms": s_int("Count", minimum=-600000, maximum=600000), "out": s_string("Output")},
                   required=["path", "delta_ms"], idempotent=False, tags=["scene"])
def scene_time_offset_all(root, args):
    import xml.etree.ElementTree as ET
    tree = ET.parse(resolve(root, args["path"], must_exist=True, allow_dir=False))
    root = tree.getroot()
    delta = args["delta_ms"]
    for layer in root:
        if layer.tag in ("scene", "media"):
            continue
        for attr in ("startTime", "endTime"):
            if layer.get(attr):
                layer.set(attr, str(int(float(layer.get(attr)) + delta)))
        for kf in root.iter("kf"):
            if kf.get("t"):
                kf.set("t", f"{float(kf.get('t')) + delta / 1000.0:.6f}")
    out = resolve(root, args.get("out") or "build/mcp/work/scene/shifted.xml", allow_dir=False)
    out.parent.mkdir(parents=True, exist_ok=True)
    tree.write(out, encoding="unicode", xml_declaration=True)
    return {"out": rel(root, out)}


@REGISTRY.register("scene.scale_timings", "scene", "Scale all timings of a scene by a factor (slow-mo / fast-forward the whole project).",
                   properties={"path": s_string("Scene file"), "factor": s_number("Value", minimum=0.1, maximum=10), "out": s_string("Value", )},
                   required=["path", "factor"], idempotent=False, tags=["scene"])
def scene_scale_timings(root, args):
    import xml.etree.ElementTree as ET
    tree = ET.parse(resolve(root, args["path"], must_exist=True, allow_dir=False))
    root = tree.getroot()
    factor = args["factor"]
    for layer in root:
        for attr in ("startTime", "endTime"):
            if layer.get(attr):
                layer.set(attr, str(int(float(layer.get(attr)) * factor)))
    if root.get("totalTime"):
        root.set("totalTime", str(int(float(root.get("totalTime")) * factor)))
    for kf in root.iter("kf"):
        if kf.get("t"):
            kf.set("t", f"{float(kf.get('t')) * factor:.6f}")
    out = resolve(root, args.get("out") or "build/mcp/work/scene/scaled.xml", allow_dir=False)
    tree.write(out, encoding="unicode", xml_declaration=True)
    return {"out": rel(root, out), "factor": factor}


@REGISTRY.register("scene.cleanup_unused_media", "scene", "List media declarations that no layer references.",
                   properties={"path": s_string("Scene file")}, required=["path"], read_only=True, tags=["scene"])
def scene_cleanup_unused_media(root, args):
    import xml.etree.ElementTree as ET
    tree = ET.parse(resolve(root, args["path"], must_exist=True, allow_dir=False))
    root = tree.getroot()
    uris = {m.get("uri") for m in root.findall("media") if m.get("uri")}
    used = set()
    def walk(node):
        for child in node:
            if child.get("uri") and child.tag != "media":
                used.add(child.get("uri"))
            walk(child)
    walk(root)
    text = open(resolve(root, args["path"]), encoding="utf-8", errors="replace").read()
    unused = sorted(u for u in uris if u not in used and text.count(str(u)) <= 1)
    return {"declarations": len(uris), "unused": unused[:80], "count": len(unused)}


@REGISTRY.register("scene.export_edl", "scene", "Export a scene as a Director-style EDL JSON (layers with trims and order).",
                   properties={"path": s_string("Scene file"), "out": s_string("Value", default="build/mcp/work/scene/scene.edl.json")},
                   required=["path"], idempotent=False, tags=["scene", "director"])
def scene_export_edl(root, args):
    import xml.etree.ElementTree as ET
    tree = ET.parse(resolve(root, args["path"], must_exist=True, allow_dir=False))
    root = tree.getroot()
    clips = []
    for layer in root:
        if layer.get("startTime") is None or layer.get("endTime") is None:
            continue
        clips.append({"id": layer.get("id"), "kind": layer.tag, "label": layer.get("label"),
                      "start": layer.get("startTime"), "end": layer.get("endTime"),
                      "effects": [e.get("id") for e in layer.findall("effect")]})
    clips.sort(key=lambda c: float(c.get("start") or 0))
    edl = {"format": "absentmotion-edl/1", "fps": root.get("fps"), "totalTime": root.get("totalTime"), "clips": clips}
    out = resolve(root, args.get("out") or "build/mcp/work/scene/scene.edl.json", allow_dir=False)
    out.parent.mkdir(parents=True, exist_ok=True)
    write_json(out, edl)
    return {"out": rel(root, out), "clips": len(clips)}


@REGISTRY.register("project.churn_hotspots", "project", "Source files with the most churn in recent commits (from git).",
                   properties={"count": s_int("Commits", minimum=10, maximum=1000, default=300), "top": s_int("Count", default=25)},
                   read_only=True, tags=["project", "git"])
def project_churn_hotspots(root, args):
    from .core import git
    from collections import Counter
    raw = git(root, "log", f"-{args.get('count', 300)}", "--name-only", "--format=")
    hot = Counter(l for l in raw["stdout"].splitlines() if l.strip())
    return {"top": [{"file": k, "changes": v} for k, v in hot.most_common(args.get("top", 25))]}


@REGISTRY.register("project.complexity_report", "project", "Kotlin files sorted by naive complexity (length, nesting, imports).",
                   properties={"base": s_string("Value", default="shared/kotlin"), "top": s_int("Count", minimum=1, maximum=100, default=30)},
                   read_only=True, tags=["project"])
def project_complexity_report(root, args):
    base = resolve(root, args.get("base") or "shared/kotlin", must_exist=True)
    rows = []
    for f in base.rglob("*.kt"):
        if not f.is_file() or "build" in f.parts:
            continue
        text = read_text(f)
        score = text.count("\n") + text.count("    ") // 4 + len(re.findall(r"(?m)^\s*if\s*\(|when\s*\(|for\s*\(|while\s*\(", text)) * 2
        rows.append({"file": rel(root, f), "score": score, "lines": text.count("\n") + 1, "imports": len(re.findall(r"(?m)^import ", text))})
    rows.sort(key=lambda r: -r["score"])
    return {"top": rows[:args.get("top", 30)]}


@REGISTRY.register("project.public_api", "project", "Public (no modifier/internal) top-level Kotlin declarations of a file.",
                   properties={"path": s_string("Kotlin file")}, required=["path"], read_only=True, tags=["project"])
def project_public_api(root, args):
    text = read_text(resolve(root, args["path"], must_exist=True, allow_dir=False))
    public = []
    for m in re.finditer(r"(?m)^fun\s+(\w+)|(?m)^class\s+(\w+)|(?m)^object\s+(\w+)|(?m)^interface\s+(\w+)", text):
        name = next(g for g in m.groups() if g)
        public.append({"name": name, "line": text[:m.start()].count("\n") + 1})
    return {"file": args["path"], "public_declarations": public[:100]}


@REGISTRY.register("release.whatsnew_render", "release", "Render the whats-new section of the changelog as plain store text (500 char cap).",
                   read_only=True, tags=["release"])
def release_whatsnew_render(root, args):
    changelog = Path(root) / "CHANGELOG.md"
    if not changelog.exists():
        raise ToolError("CHANGELOG.md not found")
    text = changelog.read_text(encoding="utf-8")
    head = text.split("\n\n", 1)[0]
    clean = re.sub(r"[#*`>\[\]]", "", head).strip()
    return {"store_text": clean[:500], "chars": len(clean[:500]), "total_head_chars": len(clean)}


@REGISTRY.register("release.signing_check", "release", "Verify signing-related files exist and store-keystore hygiene.",
                   read_only=True, tags=["release"])
def release_signing_check(root, args):
    candidates = ["android/keystore.properties", "android/signing.properties", "keystore.properties"]
    found = [c for c in candidates if (Path(root) / c).exists()]
    leaks = []
    for f in found:
        text = read_text(Path(root) / f)
        for pattern in ("storePassword", "keyPassword", "keyAlias"):
            if pattern in text:
                leaks.append(f"{f} contains {pattern}")
    return {"signing_files": found, "credential_fields": leaks,
            "note": "credentials belong in ignored files, never in git"}


@REGISTRY.register("store.screenshot_set", "store", "Render a scene into a full set of Play Store screenshot sizes.",
                   properties={"scene": s_string("Scene file"), "out_dir": s_string("Value", default="build/mcp/work/store"),
                               "sizes": s_array("Sizes WxH", default=["1080x1920", "1080x1080", "1920x1080"])},
                   required=["scene"], idempotent=False, tags=["store", "render"])
def store_screenshot_set(root, args):
    render_handler = REGISTRY.get("render.scene_frame").handler
    out_dir = resolve(root, args.get("out_dir") or "build/mcp/work/store", allow_dir=True)
    out_dir.mkdir(parents=True, exist_ok=True)
    made = []
    for size in args.get("sizes") or ["1080x1920"]:
        w, h = [int(x) for x in size.split("x")]
        out = out_dir / f"shot_{w}x{h}.png"
        render_handler(root, {"path": args["scene"], "out": out.as_posix(), "width": w, "height": h})
        made.append(out.name)
    return {"out_dir": rel(root, out_dir), "made": made}


@REGISTRY.register("ai_rt.cache_list", "ai_rt", "List cached AI outputs keyed by content hash.",
                   read_only=True, tags=["ai_rt"])
def ai_rt_cache_list(root, args):
    cache = Path(root) / "build/mcp/ai_cache"
    items = []
    if cache.exists():
        for f in sorted(cache.rglob("*")):
            if f.is_file():
                items.append({"file": rel(root, f), "kb": round(f.stat().st_size / 1024, 1), "mtime": int(f.stat().st_mtime)})
    return {"entries": items, "count": len(items)}


@REGISTRY.register("ai_rt.cache_clear", "ai_rt", "Clear the AI output cache.",
                   idempotent=False, tags=["ai_rt"])
def ai_rt_cache_clear(root, args):
    cache = Path(root) / "build/mcp/ai_cache"
    removed = 0
    if cache.exists():
        for f in cache.rglob("*"):
            if f.is_file():
                f.unlink()
                removed += 1
    return {"removed": removed}


@REGISTRY.register("ai_rt.cache_key", "ai_rt", "Compute the content-hash cache key for an asset + model + params triple.",
                   properties={"asset": s_string("Asset file"), "model": s_string("Model name"), "params": s_object("Parameters")},
                   required=["asset", "model"], read_only=True, tags=["ai_rt"])
def ai_rt_cache_key(root, args):
    from .core import sha256_file
    asset_hash = sha256_file(resolve(root, args["asset"], must_exist=True, allow_dir=False))
    blob = json.dumps({"asset": asset_hash, "model": args["model"], "params": args.get("params") or {}}, sort_keys=True)
    return {"cache_key": hashlib.sha256(blob.encode("utf-8")).hexdigest()[:32], "asset_sha256": asset_hash}
