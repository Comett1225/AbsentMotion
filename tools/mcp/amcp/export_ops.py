import os
import shutil
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

from .core import REGISTRY, ToolError, rel, resolve, run_process, s_bool, s_int, s_string
from .imaging import cv2, np, pil
from .render_tools import build_plate, render_scene
from .scene_lib import parse_scene


def _app_binary(root, args):
    given = args.get("binary") or os.environ.get("ABSENTMOTION_APP") or os.environ.get("ABSENTMOTION_BIN") or ""
    if given:
        return resolve(root, given, must_exist=True, allow_dir=False)
    found = shutil.which("absentmotion")
    if found:
        return Path(found)
    for pattern in ("pc/build/install/*/bin/*", "build/install/*/bin/*", "pc/build/distributions/*/bin/*"):
        for candidate in sorted(root.glob(pattern)):
            if candidate.is_file() and "absent" in candidate.name.lower():
                return candidate
    raise ToolError("native app binary not found: pass binary=... or set ABSENTMOTION_APP to the built AbsentMotion desktop executable")


def _when_ms(scene, args):
    time_ms = int(args.get("time_ms", -1))
    if time_ms >= 0:
        return time_ms
    frame = int(args.get("frame", -1))
    if frame >= 0:
        fps = float(scene.get("fps", "30") or 30)
        return int(round(frame * 1000.0 / fps))
    return 0


@REGISTRY.register("export.frame_native", "export", "Render one specific frame of a scene with the real app engine (--render) to a PNG file.",
                   properties={"path": s_string("Scene XML file"), "out": s_string("Output PNG path"),
                               "time_ms": s_int("Frame time in milliseconds", minimum=0, default=-1),
                               "frame": s_int("Frame index instead of time_ms", minimum=0, default=-1),
                               "max_side": s_int("Longest output side in pixels (0 = native size)", minimum=0, maximum=8192, default=0),
                               "binary": s_string("AbsentMotion desktop binary path", default="")},
                   required=["path", "out"], tags=["export", "native", "scene"], idempotent=True)
def export_frame_native(root, args):
    binary = _app_binary(root, args)
    source = resolve(root, args["path"], must_exist=True, allow_dir=False)
    scene = parse_scene(source).getroot()
    when = _when_ms(scene, args)
    total = int(float(scene.get("totalTime", "0") or 0))
    if total > 0 and when > total:
        raise ToolError(f"frame time {when} ms is past the scene length {total} ms")
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    result = run_process([str(binary), "--render", str(source), str(target), str(when), str(int(args.get("max_side", 0)))],
                         root, timeout=600)
    if result["returncode"] != 0 or not target.exists():
        raise ToolError(f"native frame render failed ({result['returncode']}): {(result['stderr'] or result['stdout']).strip()[-300:]}")
    image = pil()[0].open(target)
    return {"path": rel(root, target), "width": image.width, "height": image.height, "time_ms": when, "native": True, "bytes": target.stat().st_size}


@REGISTRY.register("export.video_native", "export", "Export a scene to video with the real app engine and encoders (--export-video), optionally inside a time range.",
                   properties={"path": s_string("Scene XML file"), "out": s_string("Output video path"),
                               "start_ms": s_int("Range start in milliseconds (0 = project start)", minimum=0, default=0),
                               "end_ms": s_int("Range end in milliseconds (0 = project end)", minimum=0, default=0),
                               "fps": s_int("Frames per second (0 = project fps)", minimum=0, maximum=240, default=0),
                               "short_side": s_int("Short side in pixels (0 = project default)", minimum=0, maximum=4320, default=0),
                               "binary": s_string("AbsentMotion desktop binary path", default="")},
                   required=["path", "out"], tags=["export", "native", "scene", "video"])
def export_video_native(root, args):
    binary = _app_binary(root, args)
    source = resolve(root, args["path"], must_exist=True, allow_dir=False)
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    command = [str(binary), "--export-video", str(source), str(target), str(int(args.get("start_ms", 0))),
               str(int(args.get("end_ms", 0))), str(int(args.get("fps", 0))), str(int(args.get("short_side", 0)))]
    result = run_process(command, root, timeout=3600)
    if result["returncode"] != 0 or not target.exists():
        raise ToolError(f"native video export failed ({result['returncode']}): {(result['stderr'] or result['stdout']).strip()[-300:]}")
    return {"path": rel(root, target), "native": True, "bytes": target.stat().st_size,
            "start_ms": int(args.get("start_ms", 0)), "end_ms": int(args.get("end_ms", 0))}


@REGISTRY.register("export.video_frame", "export", "Extract one specific frame (by index or timestamp) from a video file to a PNG/JPG image.",
                   properties={"path": s_string("Video file"), "out": s_string("Output image path"),
                               "frame": s_int("Frame index (0-based)", minimum=0, default=-1),
                               "time_ms": s_int("Timestamp in milliseconds", minimum=0, default=-1)},
                   required=["path", "out"], tags=["export", "video", "frame"], idempotent=True)
def export_video_frame(root, args):
    source = resolve(root, args["path"], must_exist=True, allow_dir=False)
    cap = cv2().VideoCapture(str(source))
    if not cap.isOpened():
        raise ToolError("cannot open video")
    try:
        frame_no = int(args.get("frame", -1))
        time_ms = int(args.get("time_ms", -1))
        if time_ms >= 0:
            cap.set(cv2().CAP_PROP_POS_MSEC, float(time_ms))
        elif frame_no >= 0:
            cap.set(cv2().CAP_PROP_POS_FRAMES, float(frame_no))
        ok, image = cap.read()
        if not ok or image is None:
            raise ToolError("frame read failed (out of range?)")
        actual = int(cap.get(cv2().CAP_PROP_POS_FRAMES)) - 1
        target = resolve(root, args["out"])
        target.parent.mkdir(parents=True, exist_ok=True)
        if not cv2().imwrite(str(target), image):
            raise ToolError("cannot write frame image")
        return {"path": rel(root, target), "frame": actual, "width": int(image.shape[1]), "height": int(image.shape[0]),
                "bytes": target.stat().st_size}
    finally:
        cap.release()


def _scene_times(scene, args):
    fps = int(args.get("fps", 0) or float(scene.get("fps", "30") or 30))
    total = int(float(scene.get("totalTime", "0") or 0))
    start = int(args.get("start_ms", 0))
    end = int(args.get("end_ms", 0)) or total
    if end <= start or start < 0:
        raise ToolError(f"invalid export range {start}..{end} ms")
    count = int((end - start) * fps / 1000) + 1
    if count > 3600:
        raise ToolError(f"range renders {count} frames; narrow the range or lower fps (max 3600)")
    return fps, start, end, count


@REGISTRY.register("export.scene_frames", "export", "Export a scene as a PNG frame sequence for an exact time range at a fixed fps (approximate headless renderer).",
                   properties={"path": s_string("Scene XML file"), "out": s_string("Output directory"),
                               "fps": s_int("Frames per second (0 = project fps)", minimum=1, maximum=240, default=0),
                               "start_ms": s_int("Range start in milliseconds", minimum=0, default=0),
                               "end_ms": s_int("Range end in milliseconds (0 = project end)", minimum=0, default=0),
                               "max_side": s_int("Longest side in pixels", minimum=32, maximum=4096, default=720),
                               "workers": s_int("Parallel render workers (0 = auto)", minimum=0, maximum=16, default=0)},
                   required=["path", "out"], tags=["export", "scene", "frames"], idempotent=True)
def export_scene_frames(root, args):
    source = resolve(root, args["path"], must_exist=True, allow_dir=False)
    scene = parse_scene(source).getroot()
    fps, start, end, count = _scene_times(scene, args)
    target = resolve(root, args["out"])
    target.mkdir(parents=True, exist_ok=True)
    max_side = int(args.get("max_side", 720))
    workers = int(args.get("workers", 0)) or min(4, os.cpu_count() or 1)
    times = [start + round(i * 1000.0 / fps) for i in range(count)]
    plate = build_plate(root, scene, start, end, max_side=max_side)

    def paint(item):
        index, when = item
        image = render_scene(root, scene, when, max_side=max_side, plate=plate)
        frame_path = target / f"frame_{index:05d}.png"
        image.save(frame_path, compress_level=1)
        return index, image.width, image.height

    done = []
    if workers > 1 and count > 1:
        with ThreadPoolExecutor(max_workers=workers) as pool:
            done = list(pool.map(paint, enumerate(times)))
    else:
        done = [paint(item) for item in enumerate(times)]
    width = done[0][1] if done else 0
    height = done[0][2] if done else 0
    return {"dir": rel(root, target), "frames": len(done), "fps": fps, "width": width, "height": height,
            "start_ms": start, "end_ms": end, "workers": workers}


@REGISTRY.register("export.scene_video", "export", "Export a scene to MP4 or GIF: renders the exact frame range at a fixed fps, in parallel, then encodes it.",
                   properties={"path": s_string("Scene XML file"), "out": s_string("Output MP4/GIF path"),
                               "format": s_string("mp4 or gif", enum=["mp4", "gif"], default="mp4"),
                               "fps": s_int("Frames per second (0 = project fps)", minimum=1, maximum=240, default=0),
                               "start_ms": s_int("Range start in milliseconds", minimum=0, default=0),
                               "end_ms": s_int("Range end in milliseconds (0 = project end)", minimum=0, default=0),
                               "max_side": s_int("Longest side in pixels", minimum=32, maximum=4096, default=720),
                               "workers": s_int("Parallel render workers (0 = auto)", minimum=0, maximum=16, default=0)},
                   required=["path", "out"], tags=["export", "scene", "video"], idempotent=True)
def export_scene_video(root, args):
    source = resolve(root, args["path"], must_exist=True, allow_dir=False)
    scene = parse_scene(source).getroot()
    fps, start, end, count = _scene_times(scene, args)
    fmt = (args.get("format") or "mp4").lower()
    max_side = int(args.get("max_side", 720))
    workers = int(args.get("workers", 0)) or min(4, os.cpu_count() or 1)
    times = [start + round(i * 1000.0 / fps) for i in range(count)]

    plate = build_plate(root, scene, start, end, max_side=max_side)

    def paint(when):
        return render_scene(root, scene, when, max_side=max_side, plate=plate, keep_alpha=(fmt != "gif"))

    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    if fmt == "gif":
        if workers > 1 and count > 1:
            with ThreadPoolExecutor(max_workers=workers) as pool:
                frames = list(pool.map(paint, times))
        else:
            frames = [paint(when) for when in times]
        width, height = frames[0].width, frames[0].height
        duration = max(10, int(round(1000.0 / fps)))
        frames[0].save(target, save_all=True, append_images=frames[1:], duration=duration, loop=0)
        frame_count = len(frames)
    else:
        engine = cv2()
        first = paint(times[0])
        width, height = first.width, first.height
        writer = engine.VideoWriter(str(target), engine.VideoWriter_fourcc(*"mp4v"), float(fps), (width, height))
        if not writer.isOpened():
            raise ToolError("cannot open mp4 encoder")
        written = 0
        try:
            def emit(image):
                writer.write(engine.cvtColor(np().asarray(image), engine.COLOR_RGBA2BGR))

            emit(first)
            written = 1
            if workers > 1 and count > 1:
                with ThreadPoolExecutor(max_workers=workers) as pool:
                    pending = {}
                    for index in range(1, count):
                        if index - written >= workers * 2:
                            emit(pending.pop(written).result())
                            written += 1
                        pending[index] = pool.submit(paint, times[index])
                    while written < count:
                        emit(pending.pop(written).result())
                        written += 1
            else:
                for when in times[1:]:
                    emit(paint(when))
                    written += 1
        except BaseException:
            writer.release()
            target.unlink(missing_ok=True)
            raise
        writer.release()
        frame_count = written
    return {"path": rel(root, target), "format": fmt, "frames": frame_count, "fps": fps, "width": width, "height": height,
            "start_ms": start, "end_ms": end, "workers": workers, "bytes": target.stat().st_size}


@REGISTRY.register("export.bench_render", "export", "Benchmark the headless renderer on a scene: renders evenly spaced frames serially and reports milliseconds per frame.",
                   properties={"path": s_string("Scene XML file"),
                               "frames": s_int("Frames to render", minimum=1, maximum=240, default=30),
                               "max_side": s_int("Longest output side in pixels", minimum=32, maximum=4096, default=720)},
                   required=["path"], read_only=True, tags=["export", "bench", "render"], idempotent=True)
def export_bench_render(root, args):
    source = resolve(root, args["path"], must_exist=True, allow_dir=False)
    scene = parse_scene(source).getroot()
    total = int(float(scene.get("totalTime", "2000") or 2000))
    count = int(args.get("frames", 30))
    max_side = int(args.get("max_side", 720))
    render_scene(root, scene, 0, max_side=max_side)
    started = time.perf_counter()
    width = height = 0
    for i in range(count):
        t_ms = int(round((total - 1) * i / max(1, count - 1))) if count > 1 else 0
        image = render_scene(root, scene, t_ms, max_side=max_side)
        width, height = image.width, image.height
    seconds = time.perf_counter() - started
    return {"frames": count, "seconds": round(seconds, 4), "ms_per_frame": round(seconds * 1000 / count, 2),
            "width": width, "height": height, "max_side": max_side}


