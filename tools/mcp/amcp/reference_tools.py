import json
import os
from pathlib import Path

from .core import (REGISTRY, ToolError, cache_dir, read_text, rel, resolve, s_array, s_bool, s_int, s_number, s_string,
                   write_json)
from .imaging import (cv2, hex_color, mean_abs_diff, np, open_image, pil, psnr, save_image, ssim)


def video_capture(root, args, key="path"):
    cv = cv2()
    path = resolve(root, args[key], must_exist=True, allow_dir=False)
    capture = cv.VideoCapture(str(path))
    if not capture.isOpened():
        raise ToolError(f"cannot open video: {args[key]}")
    return capture, path


def video_meta(capture):
    cv = cv2()
    fps = capture.get(cv.CAP_PROP_FPS) or 0.0
    frames = int(capture.get(cv.CAP_PROP_FRAME_COUNT) or 0)
    width = int(capture.get(cv.CAP_PROP_FRAME_WIDTH) or 0)
    height = int(capture.get(cv.CAP_PROP_FRAME_HEIGHT) or 0)
    duration_ms = int(round(frames / fps * 1000)) if fps > 0 else 0
    return {"fps": round(float(fps), 3), "frames": frames, "width": width, "height": height, "duration_ms": duration_ms}


def frame_at_index(capture, index):
    cv = cv2()
    capture.set(cv.CAP_PROP_POS_FRAMES, max(0, int(index)))
    ok, frame = capture.read()
    if not ok:
        return None
    return frame


def frame_to_pil(frame):
    cv = cv2()
    return pil()[0].fromarray(cv.cvtColor(frame, cv.COLOR_BGR2RGBA))


def small_gray(frame, side=64):
    cv = cv2()
    gray = cv.cvtColor(frame, cv.COLOR_BGR2GRAY)
    return cv.resize(gray, (side, side)).astype("float32") / 255.0


def read_frames(path, count):
    cv = cv2()
    capture = cv.VideoCapture(str(path))
    if not capture.isOpened():
        raise ToolError(f"cannot open video: {path}")
    meta = video_meta(capture)
    total = max(1, meta["frames"])
    indexes = [round(i * (total - 1) / max(1, count - 1)) for i in range(count)] if count > 1 else [0]
    frames = []
    for index in indexes:
        capture.set(cv.CAP_PROP_POS_FRAMES, int(index))
        ok, frame = capture.read()
        if ok:
            frames.append((int(index), frame))
    capture.release()
    return meta, frames


@REGISTRY.register("reference.video_info", "reference", "Read video metadata: resolution, fps, frame count and duration.",
                   raw={"path": s_string("Video file")}, required=["path"], tags=["reference", "video"], read_only=True)
def reference_video_info(root, args):
    capture, path = video_capture(root, args)
    meta = video_meta(capture)
    capture.release()
    return {"path": rel(root, path), "bytes": path.stat().st_size, **meta}


@REGISTRY.register("reference.stills", "reference", "Extract evenly spaced still frames from a video as PNG files.",
                   raw={"path": s_string("Video file"), "out": s_string("Output directory"),
                        "count": s_int("Number of stills", minimum=1, maximum=100, default=6),
                        "width": s_int("Optional resize width", minimum=16, maximum=4096, default=0)},
                   required=["path", "out"], tags=["reference", "video"], idempotent=True)
def reference_stills(root, args):
    target_dir = resolve(root, args["out"])
    target_dir.mkdir(parents=True, exist_ok=True)
    meta, frames = read_frames(resolve(root, args["path"], must_exist=True), int(args.get("count", 6)))
    Image, _, _, _, _ = pil()
    outputs = []
    for position, (index, frame) in enumerate(frames):
        image = frame_to_pil(frame)
        width = int(args.get("width", 0))
        if width > 0:
            height = max(1, round(image.height * width / image.width))
            image = image.resize((width, height))
        path = target_dir / f"still_{position:03d}_f{index:05d}.png"
        image.save(path)
        outputs.append({"path": rel(root, path), "frame": index})
    return {"path": rel(root, resolve(root, args["path"])), **meta, "count": len(outputs), "stills": outputs}


@REGISTRY.register("reference.contact_sheet", "reference", "Build a labeled contact sheet from video frames or an image directory.",
                   raw={"path": s_string("Video file or directory of images"), "out": s_string("Output image path"),
                        "count": s_int("Frames or images to include", minimum=1, maximum=64, default=12),
                        "columns": s_int("Grid columns", minimum=1, maximum=12, default=4),
                        "tile": s_int("Tile size in pixels", minimum=32, maximum=1024, default=180)},
                   required=["path", "out"], tags=["reference", "sheet"], idempotent=True)
def reference_contact_sheet(root, args):
    Image, ImageDraw, _, _, _ = pil()
    source = resolve(root, args["path"], must_exist=True)
    count = int(args.get("count", 12))
    images = []
    labels = []
    if source.is_dir():
        files = sorted(path for path in source.iterdir() if path.suffix.lower() in (".png", ".jpg", ".jpeg", ".webp"))
        for path in files[:count]:
            images.append(open_image(path).convert("RGB"))
            labels.append(path.name)
    else:
        meta, frames = read_frames(source, count)
        for index, frame in frames:
            images.append(frame_to_pil(frame).convert("RGB"))
            labels.append(f"f{index}")
    if not images:
        raise ToolError("no frames or images to tile")
    tile = int(args.get("tile", 180))
    columns = min(int(args.get("columns", 4)), len(images))
    rows = (len(images) + columns - 1) // columns
    sheet = Image.new("RGB", (columns * tile, rows * tile), (18, 20, 26))
    draw = ImageDraw.Draw(sheet)
    for i, image in enumerate(images):
        thumb = image.copy()
        thumb.thumbnail((tile, tile))
        x = (i % columns) * tile + (tile - thumb.width) // 2
        y = (i // columns) * tile + (tile - thumb.height) // 2
        sheet.paste(thumb, (x, y))
        draw.rectangle([(i % columns) * tile, (i // columns) * tile, (i % columns + 1) * tile - 1, (i // columns + 1) * tile - 1],
                       outline=(50, 54, 66))
        draw.text(((i % columns) * tile + 6, (i // columns) * tile + 4), labels[i][-18:], fill=(235, 235, 240))
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    sheet.save(target)
    return {"path": rel(root, target), "tiles": len(images), "columns": columns, "rows": rows, "tile": tile}


def shot_boundaries(path, threshold, min_shot_ms=0):
    cv = cv2()
    capture = cv.VideoCapture(str(path))
    if not capture.isOpened():
        raise ToolError(f"cannot open video: {path}")
    meta = video_meta(capture)
    fps = meta["fps"] or 30.0
    previous = None
    scores = []
    index = 0
    while True:
        ok, frame = capture.read()
        if not ok:
            break
        current = small_gray(frame)
        if previous is not None:
            score = float(np().mean(np().abs(current - previous)))
        else:
            score = 0.0
        scores.append({"frame": index, "score": round(score, 5), "ms": round(index / fps * 1000)})
        previous = current
        index += 1
    capture.release()
    shots = []
    start = 0
    for row in scores[1:]:
        if row["score"] >= threshold and row["ms"] - start >= min_shot_ms:
            shots.append({"start_frame": start, "end_frame": row["frame"] - 1, "start_ms": round(start / fps * 1000),
                          "end_ms": round((row["frame"] - 1) / fps * 1000), "cut_score": row["score"]})
            start = row["frame"]
    total = max(len(scores) - 1, start)
    shots.append({"start_frame": start, "end_frame": total, "start_ms": round(start / fps * 1000),
                  "end_ms": round(total / fps * 1000), "cut_score": 0.0})
    return meta, scores, shots


@REGISTRY.register("reference.shot_list", "reference", "Detect shot boundaries in a video using frame-change scores.",
                   raw={"path": s_string("Video file"), "threshold": s_number("Cut score threshold 0..1", minimum=0.0, maximum=1.0, default=0.04),
                        "min_shot_ms": s_int("Minimum shot duration in ms", minimum=0, default=150)},
                   required=["path"], tags=["reference", "video"], read_only=True)
def reference_shot_list(root, args):
    path = resolve(root, args["path"], must_exist=True, allow_dir=False)
    meta, scores, shots = shot_boundaries(path, float(args.get("threshold", 0.04)), int(args.get("min_shot_ms", 150)))
    return {"path": rel(root, path), **meta, "threshold": args.get("threshold", 0.04), "shot_count": len(shots), "shots": shots}


@REGISTRY.register("reference.keyframes", "reference", "Extract one representative keyframe image per detected shot.",
                   raw={"path": s_string("Video file"), "out": s_string("Output directory"),
                        "threshold": s_number("Cut score threshold", minimum=0.0, maximum=1.0, default=0.04),
                        "min_shot_ms": s_int("Minimum shot duration in ms", minimum=0, default=150)},
                   required=["path", "out"], tags=["reference", "video"], idempotent=True)
def reference_keyframes(root, args):
    cv = cv2()
    path = resolve(root, args["path"], must_exist=True, allow_dir=False)
    meta, scores, shots = shot_boundaries(path, float(args.get("threshold", 0.04)), int(args.get("min_shot_ms", 150)))
    target_dir = resolve(root, args["out"])
    target_dir.mkdir(parents=True, exist_ok=True)
    capture = cv.VideoCapture(str(path))
    outputs = []
    for number, shot in enumerate(shots):
        middle = (shot["start_frame"] + shot["end_frame"]) // 2
        capture.set(cv.CAP_PROP_POS_FRAMES, middle)
        ok, frame = capture.read()
        if ok:
            image = frame_to_pil(frame)
            target = target_dir / f"shot_{number:03d}_f{middle:05d}.png"
            image.save(target)
            outputs.append({"shot": number, "frame": middle, "ms": round(middle / (meta["fps"] or 30.0) * 1000), "path": rel(root, target)})
    capture.release()
    return {"shots": len(shots), "keyframes": outputs}


@REGISTRY.register("reference.frame_at", "reference", "Extract a single video frame at a millisecond time or frame index.",
                   raw={"path": s_string("Video file"), "out": s_string("Output image path"),
                        "ms": s_int("Time in milliseconds", minimum=0, default=None),
                        "frame": s_int("Frame index", minimum=0, default=None)},
                   required=["path", "out"], tags=["reference", "video"], idempotent=True)
def reference_frame_at(root, args):
    capture, path = video_capture(root, args)
    meta = video_meta(capture)
    if args.get("frame") is not None:
        index = int(args["frame"])
    elif args.get("ms") is not None:
        index = int(round(float(args["ms"]) / 1000.0 * (meta["fps"] or 30.0)))
    else:
        index = 0
    index = max(0, min(index, max(0, meta["frames"] - 1)))
    image = frame_at_index(capture, index)
    capture.release()
    if image is None:
        raise ToolError(f"frame {index} could not be read")
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    frame_to_pil(image).save(target)
    return {"path": rel(root, target), "frame": index, "ms": round(index / (meta["fps"] or 30.0) * 1000), "frame_info": meta}


@REGISTRY.register("reference.scene_score", "reference", "Compute per-frame visual change scores for a video.",
                   raw={"path": s_string("Video file"), "threshold": s_number("Cut threshold", minimum=0.0, maximum=1.0, default=0.04),
                        "limit": s_int("Maximum frames returned", minimum=1, maximum=5000, default=300)},
                   required=["path"], tags=["reference", "video"], read_only=True)
def reference_scene_score(root, args):
    path = resolve(root, args["path"], must_exist=True, allow_dir=False)
    meta, scores, shots = shot_boundaries(path, float(args.get("threshold", 0.04)), 0)
    cuts = [row for row in scores if row["score"] >= float(args.get("threshold", 0.04))]
    peak = max(scores, key=lambda row: row["score"]) if scores else None
    return {"path": rel(root, path), **meta, "samples": len(scores), "cuts": len(cuts), "peak": peak,
            "scores": scores[:int(args.get("limit", 300))]}


@REGISTRY.register("reference.image_info", "reference", "Read image dimensions, mode, alpha and average colour statistics.",
                   raw={"path": s_string("Image file")}, required=["path"], tags=["reference", "image"], read_only=True)
def reference_image_info(root, args):
    path = resolve(root, args["path"], must_exist=True, allow_dir=False)
    image = open_image(path)
    array = np().array(image)
    alpha = array[..., 3]
    mean = array[..., :3].reshape(-1, 3).mean(axis=0)
    data = {"path": rel(root, path), "width": image.width, "height": image.height, "mode": image.mode,
            "bytes": path.stat().st_size, "mean_rgb": [round(float(x), 2) for x in mean],
            "alpha_min": int(alpha.min()), "alpha_max": int(alpha.max()), "has_transparency": bool((alpha < 255).any())}
    return data


@REGISTRY.register("reference.image_diff", "reference", "Compare two images with SSIM, PSNR and pixel difference statistics.",
                   raw={"a": s_string("First image"), "b": s_string("Second image"),
                        "threshold": s_number("Optional SSIM threshold", minimum=0.0, maximum=1.0, default=None)},
                   required=["a", "b"], tags=["reference", "diff"], read_only=True)
def reference_image_diff(root, args):
    a = open_image(resolve(root, args["a"], must_exist=True, allow_dir=False))
    b = open_image(resolve(root, args["b"], must_exist=True, allow_dir=False))
    if a.size != b.size:
        b = b.resize(a.size)
    score = ssim(a, b)
    result = {"ssim": round(score, 6), "psnr": round(psnr(a, b), 4), "mean_abs_diff": round(mean_abs_diff(a, b), 4),
              "width": a.width, "height": a.height}
    if args.get("threshold") is not None:
        result["threshold"] = args["threshold"]
        result["passed"] = score >= args["threshold"]
    return result


@REGISTRY.register("reference.ssim", "reference", "Compute structural similarity between two images or directories of frames.",
                   raw={"a": s_string("Reference image or directory"), "b": s_string("Candidate image or directory"),
                        "threshold": s_number("Optional pass threshold", minimum=0.0, maximum=1.0, default=None)},
                   required=["a", "b"], tags=["reference", "diff"], read_only=True)
def reference_ssim(root, args):
    path_a = resolve(root, args["a"], must_exist=True)
    path_b = resolve(root, args["b"], must_exist=True)
    if path_a.is_dir() and path_b.is_dir():
        names = sorted({p.name for p in path_a.iterdir() if p.suffix.lower() in (".png", ".jpg", ".jpeg", ".webp")} &
                       {p.name for p in path_b.iterdir() if p.suffix.lower() in (".png", ".jpg", ".jpeg", ".webp")})
        if not names:
            raise ToolError("no matching image names in directories")
        scores = {}
        for name in names:
            scores[name] = round(ssim(open_image(path_a / name), open_image(path_b / name)), 6)
        mean = sum(scores.values()) / len(scores)
        result = {"frames": len(names), "mean_ssim": round(mean, 6), "min_ssim": min(scores.values()), "scores": scores}
    else:
        score = ssim(open_image(path_a), open_image(path_b))
        result = {"ssim": round(score, 6)}
    if args.get("threshold") is not None:
        metric = result.get("mean_ssim", result.get("ssim"))
        result["threshold"] = args["threshold"]
        result["passed"] = metric >= args["threshold"]
    return result


@REGISTRY.register("reference.psnr", "reference", "Compute PSNR between two images.",
                   raw={"a": s_string("First image"), "b": s_string("Second image")}, required=["a", "b"],
                   tags=["reference", "diff"], read_only=True)
def reference_psnr(root, args):
    a = open_image(resolve(root, args["a"], must_exist=True, allow_dir=False))
    b = open_image(resolve(root, args["b"], must_exist=True, allow_dir=False))
    if a.size != b.size:
        b = b.resize(a.size)
    return {"psnr": round(psnr(a, b), 4)}


@REGISTRY.register("reference.diff_heatmap", "reference", "Write an amplified visual difference image between two images.",
                   raw={"a": s_string("First image"), "b": s_string("Second image"), "out": s_string("Output image path"),
                        "gain": s_number("Amplification factor", minimum=1, maximum=64, default=4)},
                   required=["a", "b", "out"], tags=["reference", "diff"], idempotent=True)
def reference_diff_heatmap(root, args):
    Image, _, _, _, _ = pil()
    a = open_image(resolve(root, args["a"], must_exist=True, allow_dir=False))
    b = open_image(resolve(root, args["b"], must_exist=True, allow_dir=False))
    if a.size != b.size:
        b = b.resize(a.size)
    delta = np().abs(np().array(a.convert("RGB"), dtype="float32") - np().array(b.convert("RGB"), dtype="float32"))
    amplified = np().clip(delta * float(args.get("gain", 4)), 0, 255).astype("uint8")
    heat = np().zeros_like(amplified)
    heat[..., 0] = amplified.max(axis=2)
    heat[..., 1] = amplified.mean(axis=2) * 0.6
    heat[..., 2] = amplified.min(axis=2) * 0.3
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    Image.fromarray(heat).save(target)
    return {"path": rel(root, target), "mean_delta": round(float(delta.mean()), 4), "max_delta": float(delta.max())}


@REGISTRY.register("reference.crop", "reference", "Crop an image and save the result.",
                   raw={"path": s_string("Input image"), "out": s_string("Output image"), "x": s_int("Left", minimum=0, default=0),
                        "y": s_int("Top", minimum=0, default=0), "width": s_int("Width", minimum=1), "height": s_int("Height", minimum=1)},
                   required=["path", "out", "width", "height"], tags=["reference", "image"], idempotent=True)
def reference_crop(root, args):
    image = open_image(resolve(root, args["path"], must_exist=True, allow_dir=False))
    box = (int(args.get("x", 0)), int(args.get("y", 0)), int(args.get("x", 0)) + int(args["width"]), int(args.get("y", 0)) + int(args["height"]))
    cropped = image.crop(box)
    target = resolve(root, args["out"])
    save_image(cropped, target)
    return {"path": rel(root, target), "width": cropped.width, "height": cropped.height}


@REGISTRY.register("reference.resize", "reference", "Resize an image while keeping aspect ratio unless both sides are given.",
                   raw={"path": s_string("Input image"), "out": s_string("Output image"),
                        "width": s_int("Target width", minimum=1, default=None), "height": s_int("Target height", minimum=1, default=None)},
                   required=["path", "out"], tags=["reference", "image"], idempotent=True)
def reference_resize(root, args):
    image = open_image(resolve(root, args["path"], must_exist=True, allow_dir=False))
    width = args.get("width")
    height = args.get("height")
    if width is None and height is None:
        raise ToolError("pass width or height")
    if width is None:
        width = max(1, round(image.width * height / image.height))
    if height is None:
        height = max(1, round(image.height * width / image.width))
    resized = image.resize((int(width), int(height)))
    target = resolve(root, args["out"])
    save_image(resized, target)
    return {"path": rel(root, target), "width": resized.width, "height": resized.height}


@REGISTRY.register("reference.palette", "reference", "Extract the dominant colour palette from an image.",
                   raw={"path": s_string("Image file"), "count": s_int("Palette size", minimum=2, maximum=16, default=6)},
                   required=["path"], tags=["reference", "image"], read_only=True)
def reference_palette(root, args):
    image = open_image(resolve(root, args["path"], must_exist=True, allow_dir=False)).convert("RGB")
    count = int(args.get("count", 6))
    quantized = image.quantize(colors=count, method=2)
    palette = quantized.getpalette()
    counts = sorted(quantized.getcolors(), reverse=True)
    colors = []
    for amount, index in counts[:count]:
        r, g, b = palette[index * 3:index * 3 + 3]
        colors.append({"hex": f"#{r:02x}{g:02x}{b:02x}", "rgb": [r, g, b], "share": round(amount / (image.width * image.height), 4)})
    return {"path": rel(root, resolve(root, args["path"])), "palette": colors}


@REGISTRY.register("reference.histogram", "reference", "Compute a luminance histogram with configurable buckets.",
                   raw={"path": s_string("Image file"), "buckets": s_int("Bucket count", minimum=2, maximum=64, default=16)},
                   required=["path"], tags=["reference", "image"], read_only=True)
def reference_histogram(root, args):
    image = open_image(resolve(root, args["path"], must_exist=True, allow_dir=False)).convert("L")
    array = np().array(image)
    buckets = int(args.get("buckets", 16))
    counts, edges = np().histogram(array, bins=buckets, range=(0, 256))
    total = float(array.size)
    return {"path": rel(root, resolve(root, args["path"])), "buckets": buckets,
            "histogram": [{"low": int(edges[i]), "high": int(edges[i + 1]), "count": int(counts[i]), "share": round(float(counts[i]) / total, 4)}
                          for i in range(buckets)], "mean": round(float(array.mean()), 2)}


@REGISTRY.register("reference.compare_dirs", "reference", "Compare two directories of frames by name using mean SSIM and PSNR.",
                   raw={"a": s_string("Reference directory"), "b": s_string("Candidate directory"),
                        "pattern": s_string("Filename suffix filter", default=".png")},
                   required=["a", "b"], tags=["reference", "diff"], read_only=True)
def reference_compare_dirs(root, args):
    path_a = resolve(root, args["a"], must_exist=True, allow_dir=True)
    path_b = resolve(root, args["b"], must_exist=True, allow_dir=True)
    suffix = args.get("pattern", ".png")
    names = sorted(path.name for path in path_a.iterdir() if path.name.endswith(suffix) and (path_b / path.name).exists())
    if not names:
        raise ToolError("no matching frames to compare")
    rows = []
    for name in names:
        a = open_image(path_a / name)
        b = open_image(path_b / name)
        if a.size != b.size:
            b = b.resize(a.size)
        rows.append({"name": name, "ssim": round(ssim(a, b), 6), "psnr": round(psnr(a, b), 3)})
    return {"frames": len(rows), "mean_ssim": round(sum(row["ssim"] for row in rows) / len(rows), 6),
            "mean_psnr": round(sum(row["psnr"] for row in rows) / len(rows), 3), "frames_detail": rows}


@REGISTRY.register("reference.edges", "reference", "Run Sobel edge detection on an image and save the result.",
                   raw={"path": s_string("Input image"), "out": s_string("Output image path")},
                   required=["path", "out"], tags=["reference", "image"], idempotent=True)
def reference_edges(root, args):
    cv = cv2()
    source = resolve(root, args["path"], must_exist=True, allow_dir=False)
    array = cv.imread(str(source), cv.IMREAD_GRAYSCALE)
    if array is None:
        raise ToolError("cannot decode image")
    edges = cv.Sobel(array, cv.CV_16S, 1, 0, ksize=3)
    edges = cv.convertScaleAbs(edges)
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    cv.imwrite(str(target), edges)
    return {"path": rel(root, target), "mean_edge": round(float(edges.mean()), 3)}
