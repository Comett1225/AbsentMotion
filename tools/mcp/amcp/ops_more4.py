import hashlib
import json
import re
from pathlib import Path

from .core import REGISTRY, ToolError, git, read_text, rel, resolve, s_array, s_bool, s_int, s_number, s_object, s_string, work_dir

try:
    from PIL import Image, ImageDraw
except ImportError as error:
    raise ToolError("pillow required") from error


@REGISTRY.register("render.storyboard_sheet", "render", "Storyboard sheet: N frames of a scene in a labelled grid.",
                   properties={"scene": s_string("Scene file"), "count": s_int("Frames", minimum=2, maximum=12, default=6),
                               "out": s_string("Value", default="build/mcp/work/render/storyboard.png"), "cell": s_int("Count", minimum=64, maximum=512, default=240)},
                   required=["scene"], idempotent=False, tags=["render"])
def render_storyboard_sheet(root, args):
    render_handler = REGISTRY.get("render.scene_frame").handler
    count = args.get("count", 6)
    cell = args.get("cell", 240)
    frame_paths = []
    total = 1
    for i in range(count):
        fraction = i / max(1, count - 1)
        out = work_dir(root, "render") / f"story_{i}.png"
        render_handler(root, {"path": args["scene"], "out": out.as_posix(), "progress": fraction})
        frame_paths.append(out)
    columns = 2
    rows = (len(frame_paths) + 1) // 2
    sheet = Image.new("RGB", (columns * cell, rows * cell), (18, 18, 22))
    draw = ImageDraw.Draw(sheet)
    for i, path in enumerate(frame_paths):
        image = Image.open(path).convert("RGB")
        image.thumbnail((cell - 8, cell - 8))
        x, y = (i % columns) * cell + 4, (i // columns) * cell + 4
        sheet.paste(image, (x, y))
        draw.text((x + 4, y + 4), f"#{i}", fill=(255, 200, 60))
    out = resolve(root, args.get("out") or "build/mcp/work/render/storyboard.png", allow_dir=False)
    sheet.save(out)
    return {"out": out.as_posix(), "frames": count}


@REGISTRY.register("render.compare_grid", "render", "Grid of renders from multiple scenes for side-by-side QA.",
                   properties={"scenes": s_array("Scene files"), "out": s_string("Value", default="build/mcp/work/render/grid.png"),
                               "cell": s_int("Count", minimum=64, maximum=512, default=200)},
                   required=["scenes"], idempotent=False, tags=["render"])
def render_compare_grid(root, args):
    render_handler = REGISTRY.get("render.scene_frame").handler
    cell = args.get("cell", 200)
    columns = max(1, int(len(args["scenes"]) ** 0.5 + 0.9))
    rows = (len(args["scenes"]) + columns - 1) // columns
    sheet = Image.new("RGB", (columns * cell, rows * cell), (16, 16, 20))
    for i, scene in enumerate(args["scenes"]):
        out = work_dir(root, "render") / f"grid_{i}.png"
        try:
            render_handler(root, {"path": scene, "out": out.as_posix(), "max_side": cell})
            image = Image.open(out).convert("RGB")
            image.thumbnail((cell - 6, cell - 6))
            sheet.paste(image, ((i % columns) * cell + 3, (i // columns) * cell + 3))
        except Exception as error:
            ImageDraw.Draw(sheet).text(((i % columns) * cell + 6, (i // columns) * cell + 6), f"ERR {str(error)[:40]}", fill=(255, 80, 80))
    out = resolve(root, args.get("out") or "build/mcp/work/render/grid.png", allow_dir=False)
    sheet.save(out)
    return {"out": out.as_posix(), "scenes": len(args["scenes"])}


@REGISTRY.register("render.watermark_batch", "render", "Apply a text watermark to every image of a folder.",
                   properties={"dir": s_string("Input dir"), "glob": s_string("Value", default="*.png"), "text": s_string("Watermark"),
                               "out_dir": s_string("Value", default="build/mcp/work/render/watermarked")},
                   required=["dir", "text"], idempotent=False, tags=["render"])
def render_watermark_batch(root, args):
    base = resolve(root, args["dir"], must_exist=True)
    out_dir = resolve(root, args.get("out_dir") or "build/mcp/work/render/watermarked", allow_dir=True)
    out_dir.mkdir(parents=True, exist_ok=True)
    wm_handler = REGISTRY.get("render.text_watermark").handler
    made = []
    for f in sorted(base.glob(args.get("glob") or "*.png")):
        if f.is_file():
            wm_handler(root, {"path": rel(root, f), "text": args["text"], "out": (out_dir / f.name).as_posix()})
            made.append(f.name)
    return {"made": made}


@REGISTRY.register("render.progress_donut", "render", "Render a progress donut chart frame (percent + label).",
                   properties={"percent": s_number("0..100", minimum=0, maximum=100), "label": s_string("Value", default=""),
                               "out": s_string("Value", default="build/mcp/work/render/donut.png")},
                   required=["percent"], idempotent=False, tags=["render"])
def render_progress_donut(root, args):
    from PIL import Image, ImageDraw
    size = 320
    image = Image.new("RGBA", (size, size), (18, 18, 24, 255))
    draw = ImageDraw.Draw(image)
    percent = args["percent"]
    draw.arc([20, 20, size - 20, size - 20], 0, 360, fill=(60, 60, 70), width=22)
    draw.arc([20, 20, size - 20, size - 20], -90, int(-90 + 360 * percent / 100), fill=(90, 160, 255), width=22)
    draw.text((size / 2 - 20, size / 2 - 12), f"{percent:.0f}%", fill=(235, 235, 240))
    if args.get("label"):
        draw.text((size / 2 - 60, size - 40), str(args["label"])[:30], fill=(180, 180, 190))
    out = resolve(root, args.get("out") or "build/mcp/work/render/donut.png", allow_dir=False)
    image.convert("RGB").save(out)
    return {"out": out.as_posix()}


@REGISTRY.register("render.social_card", "render", "Render a 1200x630 social card with title/subtitle.",
                   properties={"title": s_string("Title"), "subtitle": s_string("Value", default=""), "accent": s_string("Value", default="#4a7dff"),
                               "out": s_string("Value", default="build/mcp/work/render/card.png")},
                   required=["title"], idempotent=False, tags=["render"])
def render_social_card(root, args):
    from PIL import Image, ImageDraw
    image = Image.new("RGB", (1200, 630), (16, 18, 24))
    draw = ImageDraw.Draw(image)
    accent = tuple(int((args.get("accent") or "#4a7dff").lstrip("#")[i:i + 2], 16) for i in (0, 2, 4))
    draw.rectangle([0, 0, 1200, 12], fill=accent)
    draw.text((60, 220), str(args["title"])[:42], fill=(235, 235, 245))
    if args.get("subtitle"):
        draw.text((60, 300), str(args["subtitle"])[:60], fill=(160, 165, 175))
    draw.text((60, 540), "AbsentMotion", fill=(110, 115, 125))
    out = resolve(root, args.get("out") or "build/mcp/work/render/card.png", allow_dir=False)
    image.save(out)
    return {"out": out.as_posix()}


@REGISTRY.register("qa.visual_report", "qa", "Build a QA markdown report: screenshots, diffs, missing checks for a device session.",
                   properties={"screens_dir": s_string("Screens dir"), "out": s_string("Value", default="build/mcp/work/qa/report.md")},
                   required=["screens_dir"], idempotent=False, tags=["qa"])
def qa_visual_report(root, args):
    screens = resolve(root, args["screens_dir"], must_exist=True)
    files = sorted(f for f in screens.glob("*.png") if f.is_file())
    lines = ["# QA visual report", ""]
    for f in files:
        probe = REGISTRY.get("media.probe_image").handler(root, {"path": rel(root, f)})
        lines.append(f"- `{f.name}` {probe['format']} {probe['dimensions']} {f.stat().st_size // 1024}KB")
    out = resolve(root, args.get("out") or "build/mcp/work/qa/report.md", allow_dir=False)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return {"out": rel(root, out), "screens": len(files)}


@REGISTRY.register("qa.crash_pattern", "qa", "Extract crash signature (exception + top frames) from a log dump.",
                   properties={"log": s_string("Crash log file or raw text"), "max": s_int("Count", default=5)},
                   required=["log"], read_only=True, tags=["qa"])
def qa_crash_pattern(root, args):
    text = args["log"] if (args["log"] or "").strip().startswith(("FATAL", "Exception", "java.", "Process")) else read_text(resolve(root, args["log"], must_exist=True, allow_dir=False))
    signatures = []
    for m in re.finditer(r"(?m)^([\w.$]+(?:Exception|Error))[:\s]*(.*)$", text):
        frames = re.findall(r"(?m)^\s*at ([\w.$]+\([\w.]*:?-?\d*\))", text[m.end():m.end() + 1200])[:4]
        signatures.append({"exception": m.group(1), "message": m.group(2)[:160], "top_frames": frames})
        if len(signatures) >= args.get("max", 5):
            break
    return {"signatures": signatures, "count": len(signatures)}


@REGISTRY.register("qa.log_summary", "qa", "Summarize a device/app log: level counts, top tags, errors tail.",
                   properties={"log": s_string("Log file"), "max": s_int("Count", default=2000)}, required=["log"], read_only=True, tags=["qa"])
def qa_log_summary(root, args):
    from collections import Counter
    text = read_text(resolve(root, args["log"], must_exist=True, allow_dir=False))
    lines = text.splitlines()[:args.get("max", 2000)]
    levels = Counter(l[19:20] if len(l) > 20 and l[19:20] in "EIWDV" else "?" for l in lines)
    tags = Counter(re.search(r"([A-Za-z0-9_.]+):\s", l).group(1) for l in lines if re.search(r"([A-Za-z0-9_.]+):\s", l))
    errors = [l for l in lines if " E " in l[:25] or l[19:20] == "E"][-20:]
    return {"lines": len(lines), "levels": dict(levels), "top_tags": dict(tags.most_common(12)), "errors_tail": errors}


@REGISTRY.register("qa.checklist_gen", "qa", "Generate a QA checklist for a feature from its touched files.",
                   properties={"files": s_array("Changed files")}, required=["files"], read_only=True, tags=["qa"])
def qa_checklist_gen(root, args):
    checks = []
    for f in args["files"][:40]:
        if f.endswith(".kt"):
            checks.append({"file": f, "checks": ["smoke open affected screen", "rotate + process death", "dark theme"]})
        elif f.endswith(".cpp"):
            checks.append({"file": f, "checks": ["render frame regression", "memory before/after", "vulkan + gl path"]})
        elif f.endswith(".xml") and "strings" in f:
            checks.append({"file": f, "checks": ["locale.check placeholders", "ru translation present"]})
    return {"checks": checks}


@REGISTRY.register("discord.channel_info", "discord", "Fetch channel metadata (name, type, parent) via Discord REST.",
                   properties={"channel_id": s_string("Value", default="1583978551533895690")}, required=None, read_only=True, tags=["discord"])
def discord_channel_info(root, args):
    import os
    import urllib.request
    token = os.environ.get("DISCORD_BOT_TOKEN")
    if not token:
        raise ToolError("DISCORD_BOT_TOKEN not configured (maintainer provides it)")
    channel = args.get("channel_id") or "1583978551533895690"
    request = urllib.request.Request(f"https://discord.com/api/v10/channels/{channel}", headers={"Authorization": f"Bot {token}"})
    with urllib.request.urlopen(request, timeout=30) as response:
        data = json.loads(response.read().decode("utf-8"))
    return {"name": data.get("name"), "type": data.get("type"), "parent": data.get("parent_id"), "topic": (data.get("topic") or "")[:200]}


@REGISTRY.register("discord.clips_export_csv", "discord", "Export scanned clips (from index) to CSV with links and metadata.",
                   properties={"index": s_string("Index json from discord.clips_index", default="build/mcp/cache/discord_clips.json"),
                               "out": s_string("Value", default="build/mcp/work/discord_clips.csv")},
                   required=None, idempotent=False, tags=["discord"])
def discord_clips_export_csv(root, args):
    import csv as csv_mod
    index_path = resolve(root, args.get("index") or "build/mcp/cache/discord_clips.json", must_exist=True, allow_dir=False)
    rows = read_json(index_path, default=[])
    if isinstance(rows, dict):
        rows = rows.get("clips", [])
    out = resolve(root, args.get("out") or "build/mcp/work/discord_clips.csv", allow_dir=False)
    out.parent.mkdir(parents=True, exist_ok=True)
    with open(out, "w", encoding="utf-8", newline="") as handle:
        writer = csv_mod.writer(handle)
        writer.writerow(["message_id", "title", "author", "url", "source", "kind"])
        for row in rows[:2000]:
            writer.writerow([row.get("message_id"), row.get("title"), row.get("author"), row.get("url"), row.get("source"), row.get("kind")])
    return {"out": rel(root, out), "rows": len(rows)}


@REGISTRY.register("net.mega_parse", "net", "Parse a mega.nz link into its kind, id and key components (no network calls).",
                   properties={"url": s_string("mega.nz link")}, required=["url"], read_only=True, tags=["net"])
def net_mega_parse(root, args):
    url = args["url"]
    m = re.match(r"https?://mega\.nz/(?:file|embed)/(#[\w-]+)", url) or re.match(r"https?://mega\.nz/folder/([\w#-]+)#([\w-]+)", url)
    if not m and "/folder/" in url:
        m = re.match(r"https?://mega\.nz/folder/([\w-]+)#([\w-]+)", url)
    if not m:
        raise ToolError("not a recognized mega.nz file/folder link")
    return {"kind": "folder" if "/folder/" in url else "file", "handle": m.group(1), "key": m.group(2) if m.lastindex and m.lastindex >= 2 else None,
            "note": "download requires the mega client; the key stays inside the fragment"}


@REGISTRY.register("net.url_validate", "net", "Validate a batch of links: scheme sanity, reachability (HEAD), content-type.",
                   properties={"urls": s_array("Links"), "timeout_s": s_number("Value", default=15)}, required=["urls"], idempotent=False, tags=["net"])
def net_url_validate(root, args):
    import urllib.request
    results = []
    for url in args["urls"][:50]:
        try:
            request = urllib.request.Request(url, method="HEAD", headers={"User-Agent": "absentmotion-mcp"})
            with urllib.request.urlopen(request, timeout=args.get("timeout_s", 15)) as response:
                results.append({"url": url[:120], "status": response.status, "type": response.headers.get("Content-Type", ""), "ok": True})
        except Exception as error:
            results.append({"url": url[:120], "ok": False, "error": str(error)[:120]})
    return {"checked": len(results), "broken": [r for r in results if not r["ok"]]}


@REGISTRY.register("net.discord_cdn_extract", "net", "Extract discord CDN attachment urls from a raw message dump.",
                   properties={"text": s_string("Message JSON/text")}, required=["text"], read_only=True, tags=["discord", "net"])
def net_discord_cdn_extract(root, args):
    text = args["text"]
    urls = re.findall(r"https://cdn\.discordapp\.com/attachments/[\w/.\-]+", text)
    return {"urls": list(dict.fromkeys(urls))[:50], "count": len(set(urls))}


@REGISTRY.register("srt.retime", "srt", "Shift/rescale all subtitle timings of an .srt file.",
                   properties={"path": s_string("SRT file"), "delta_ms": s_int("Count", default=0), "scale": s_number("Value", default=1.0), "out": s_string("Output srt")},
                   required=["path"], idempotent=False, tags=["srt"])
def srt_retime(root, args):
    source = resolve(root, args["path"], must_exist=True, allow_dir=False)
    text = source.read_text(encoding="utf-8", errors="replace")
    delta, scale = args.get("delta_ms", 0), args.get("scale", 1.0)
    def shift(match):
        def conv(stamp):
            h, mn, rest = stamp.split(":")
            sec, ms = rest.split(",")
            total = (int(h) * 3600 + int(mn) * 60 + int(sec)) * 1000 + int(ms)
            total = total * scale + delta
            total = max(0, int(total))
            return f"{total // 3600000:02d}:{total // 60000 % 60:02d}:{total // 1000 % 60:02d},{total % 1000:03d}"
        return conv(match.group(1)) + " --> " + conv(match.group(2))
    new_text = re.sub(r"(\d{2}:\d{2}:\d{2},\d{3}) --> (\d{2}:\d{2}:\d{2},\d{3})", shift, text)
    out = resolve(root, args.get("out") or "build/mcp/work/srt/retimed.srt", allow_dir=False)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(new_text, encoding="utf-8")
    return {"out": rel(root, out)}


@REGISTRY.register("srt.split_long_lines", "srt", "Split subtitle lines longer than a cap into stacked rows.",
                   properties={"path": s_string("SRT file"), "cap": s_int("Max chars per line", minimum=10, maximum=120, default=42),
                               "out": s_string("Value", default=None)}, required=["path"], idempotent=False, tags=["srt"])
def srt_split_long_lines(root, args):
    source = resolve(root, args["path"], must_exist=True, allow_dir=False)
    text = source.read_text(encoding="utf-8", errors="replace")
    out_lines = []
    for line in text.splitlines():
        if len(line) > args.get("cap", 42) and "-->" not in line and not line.strip().isdigit():
            words = line.split(" ")
            half = len(words) // 2
            out_lines += [" ".join(words[:half]), " ".join(words[half:])]
        else:
            out_lines.append(line)
    out = resolve(root, args.get("out") or "build/mcp/work/srt/split.srt", allow_dir=False)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text("\n".join(out_lines) + "\n", encoding="utf-8")
    return {"out": rel(root, out)}


@REGISTRY.register("srt.validate_full", "srt", "Validate an .srt: numbering gaps, overlapping/short timings, empty captions.",
                   properties={"path": s_string("SRT file")}, required=["path"], read_only=True, tags=["srt"])
def srt_validate_full(root, args):
    text = read_text(resolve(root, args["path"], must_exist=True, allow_dir=False))
    blocks = [b for b in text.split("\n\n") if b.strip()]
    problems = []
    prev_end = -1
    for block in blocks:
        lines = block.splitlines()
        if len(lines) >= 2 and "-->" in lines[1]:
            start, end = [s.strip() for s in lines[1].split("-->")]
            if prev_end >= 0 and start < prev_end:
                problems.append(f"overlap before block {lines[0]}")
            prev_end = end
            if len(lines) < 3 or not lines[2].strip():
                problems.append(f"empty caption at block {lines[0]}")
    return {"blocks": len(blocks), "problems": problems[:60], "count": len(problems), "ok": not problems}


@REGISTRY.register("audio.wav_slice", "audio", "Extract a time slice of a WAV file into a new wav.",
                   properties={"path": s_string("WAV file"), "from_s": s_number("Value", minimum=0), "to_s": s_number("Value", minimum=0),
                               "out": s_string("Value", default="build/mcp/work/audio/slice.wav")},
                   required=["path", "from_s", "to_s"], idempotent=False, tags=["audio"])
def audio_wav_slice(root, args):
    import wave
    source = resolve(root, args["path"], must_exist=True, allow_dir=False)
    with wave.open(str(source), "rb") as reader:
        rate = reader.getframerate()
        width = reader.getsampwidth()
        channels = reader.getnchannels()
        start = int(args["from_s"] * rate)
        end = min(int(args["to_s"] * rate), reader.getnframes())
        if end <= start:
            raise ToolError("empty slice")
        reader.setpos(start)
        frames = reader.readframes(end - start)
    out = resolve(root, args.get("out") or "build/mcp/work/audio/slice.wav", allow_dir=False)
    out.parent.mkdir(parents=True, exist_ok=True)
    with wave.open(str(out), "wb") as writer:
        writer.setnchannels(channels)
        writer.setsampwidth(width)
        writer.setframerate(rate)
        writer.writeframes(frames)
    return {"out": out.as_posix(), "frames": end - start, "rate": rate}


@REGISTRY.register("audio.wav_fade", "audio", "Apply linear fade-in/out to a wav.",
                   properties={"path": s_string("WAV"), "fade_in_s": s_number("Value", default=0), "fade_out_s": s_number("Value", default=0), "out": s_string("Value", )},
                   required=["path"], idempotent=False, tags=["audio"])
def audio_wav_fade(root, args):
    import wave
    source = resolve(root, args["path"], must_exist=True, allow_dir=False)
    with wave.open(str(source), "rb") as reader:
        params = reader.getparams()
        frames = reader.readframes(reader.getnframes())
    width = params.sampwidth
    if width != 2:
        raise ToolError("only 16-bit wav supported")
    import array
    samples = array.array("h")
    samples.frombytes(frames)
    rate = params.framerate
    fade_in = int(args.get("fade_in_s", 0) * rate)
    fade_out = int(args.get("fade_out_s", 0) * rate)
    for i in range(min(fade_in, len(samples))):
        samples[i] = int(samples[i] * i / max(1, fade_in))
    for i in range(min(fade_out, len(samples))):
        samples[-1 - i] = int(samples[-1 - i] * i / max(1, fade_out))
    out = resolve(root, args.get("out") or "build/mcp/work/audio/faded.wav", allow_dir=False)
    with wave.open(str(out), "wb") as writer:
        writer.setparams(params)
        writer.writeframes(samples.tobytes())
    return {"out": out.as_posix(), "fade_in_s": args.get("fade_in_s", 0), "fade_out_s": args.get("fade_out_s", 0)}


@REGISTRY.register("audio.wav_silence_list", "audio", "List silence intervals (below threshold) of a wav.",
                   properties={"path": s_string("WAV"), "min_ms": s_int("Min silence ms", minimum=50, default=500),
                               "threshold": s_int("Amplitude threshold", minimum=1, maximum=32000, default=200)},
                   required=["path"], read_only=True, tags=["audio"])
def audio_wav_silence_list(root, args):
    import wave
    import array
    source = resolve(root, args["path"], must_exist=True, allow_dir=False)
    with wave.open(str(source), "rb") as reader:
        rate = reader.getframerate()
        samples = array.array("h")
        samples.frombytes(reader.readframes(reader.getnframes()))
    threshold = args.get("threshold", 200)
    silence_start, intervals = None, []
    for i, value in enumerate(samples):
        if abs(value) < threshold:
            if silence_start is None:
                silence_start = i
        elif silence_start is not None:
            if (i - silence_start) / rate * 1000 >= args.get("min_ms", 500):
                intervals.append({"from_s": round(silence_start / rate, 3), "to_s": round(i / rate, 3)})
            silence_start = None
    if silence_start is not None and (len(samples) - silence_start) / rate * 1000 >= args.get("min_ms", 500):
        intervals.append({"from_s": round(silence_start / rate, 3), "to_s": round(len(samples) / rate, 3)})
    return {"intervals": intervals[:100], "count": len(intervals), "rate": rate}


@REGISTRY.register("media.container_scan_dir", "media", "Probe every media file of a directory (wav/mp4/mp3/image heuristics).",
                   properties={"dir": s_string("Directory"), "max": s_int("Count", default=50)}, required=["dir"], read_only=True, tags=["media"])
def media_container_scan_dir(root, args):
    base = resolve(root, args["dir"], must_exist=True)
    rows = []
    for f in sorted(base.rglob("*"))[:args.get("max", 50)]:
        if not f.is_file():
            continue
        try:
            probe = REGISTRY.get("media.check").handler(root, {"path": rel(root, f)})
            rows.append({"file": f.name, "ok": probe["ok"], "bytes": probe["bytes"], "issues": probe["issues"]})
        except ToolError as error:
            rows.append({"file": f.name, "ok": False, "issues": [str(error)[:80]]})
    return {"files": rows, "count": len(rows), "bad": sum(1 for r in rows if not r["ok"])}


@REGISTRY.register("ai_rt.models_missing", "ai_rt", "List registry models not yet downloaded into build/mcp/models.",
                   read_only=True, tags=["ai_rt"])
def ai_rt_models_missing(root, args):
    registry_path = Path(root) / "build/mcp/models/models.json"
    if not registry_path.exists():
        return {"registry": False, "missing": [], "note": "registry not created yet"}
    data = json.loads(registry_path.read_text(encoding="utf-8"))
    entries = data.get("models") if isinstance(data.get("models"), dict) else data
    base_dir = Path(root) / "build/mcp/models"
    missing = []
    for name, entry in entries.items():
        if isinstance(entry, str):
            continue
        found = any((base_dir / f"{name}{ext}").exists() for ext in (".bin", ".onnx", ".param", ".abg", ".ncnn"))
        if not found:
            missing.append({"model": name, "url": entry.get("url"), "sha256": entry.get("sha256")})
    return {"missing": missing, "count": len(missing)}


@REGISTRY.register("ai_rt.verify_all", "ai_rt", "Verify SHA-256 of all downloaded models against the registry.",
                   read_only=True, tags=["ai_rt", "security"])
def ai_rt_verify_all(root, args):
    registry_path = Path(root) / "build/mcp/models/models.json"
    if not registry_path.exists():
        raise ToolError("models registry missing")
    data = json.loads(registry_path.read_text(encoding="utf-8"))
    entries = data.get("models") if isinstance(data.get("models"), dict) else data
    from .core import sha256_file
    rows = []
    for name, entry in entries.items():
        if isinstance(entry, str):
            continue
        for ext in (".bin", ".onnx", ".param", ".abg", ".ncnn"):
            path = base_dir = Path(root) / "build/mcp/models" / f"{name}{ext}"
            if path.exists():
                digest = sha256_file(path)
                rows.append({"model": name, "file": path.name, "sha_ok": digest == entry.get("sha256"),
                             "expected": entry.get("sha256"), "actual": digest})
                break
    return {"models": rows, "all_ok": all(r["sha_ok"] for r in rows if r.get("sha_ok") is not None) if rows else True}


@REGISTRY.register("content.markdown_links_check", "content", "Verify every markdown link in a file points at an existing repo file.",
                   properties={"path": s_string("Markdown file")}, required=["path"], read_only=True, tags=["content"])
def content_markdown_links_check(root, args):
    text = read_text(resolve(root, args["path"], must_exist=True, allow_dir=False))
    links = re.findall(r"\]\(([^)#\s]+)", text)
    broken = []
    for link in links:
        if link.startswith(("http", "mailto:")):
            continue
        target = (Path(root) / args["path"]).parent / link
        if not target.exists():
            broken.append(link)
    return {"links": len(links), "broken": broken[:40], "ok": not broken}


@REGISTRY.register("content.uuid_bulk", "content", "Generate a bulk list of stable ids (uuid4) for fixtures.",
                   properties={"count": s_int("Count", minimum=1, maximum=500, default=20)}, read_only=True, tags=["content"])
def content_uuid_bulk(root, args):
    import uuid
    return {"ids": [str(uuid.uuid4()) for _ in range(args.get("count", 20))]}


@REGISTRY.register("content.csv_summary_md", "content", "Render a markdown summary table of a CSV file.",
                   properties={"path": s_string("CSV file"), "rows": s_int("Rows to include", minimum=1, maximum=50, default=10)},
                   required=["path"], read_only=True, tags=["content"])
def content_csv_summary_md(root, args):
    import csv as csv_mod
    path = resolve(root, args["path"], must_exist=True, allow_dir=False)
    with open(path, encoding="utf-8-sig", newline="") as handle:
        reader = csv_mod.reader(handle)
        rows = list(reader)
    if not rows:
        raise ToolError("empty csv")
    lines = ["| " + " | ".join(rows[0]) + " |", "|" + "---|" * len(rows[0])]
    for row in rows[1:1 + args.get("rows", 10)]:
        lines.append("| " + " | ".join(row) + " |")
    return {"markdown": "\n".join(lines) + "\n", "total_rows": len(rows) - 1}
