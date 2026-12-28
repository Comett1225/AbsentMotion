import colorsys
import json
import math
import random
from pathlib import Path

from .core import REGISTRY, ToolError, list_files, read_json, rel, resolve, s_array, s_bool, s_int, s_number, s_object, s_string, work_dir
from .image_ops import _img, _save, image_ssim

try:
    import numpy as np
except ImportError:
    np = None

try:
    from PIL import Image, ImageDraw, ImageFont
except ImportError as error:
    raise ToolError("pillow required") from error


def _hex(color):
    color = str(color or "#202020").lstrip("#")
    if len(color) == 3:
        color = "".join(c * 2 for c in color)
    return tuple(int(color[i:i + 2], 16) for i in (0, 2, 4))


def _canvas(args, mode="RGB"):
    width, height = args.get("width", 640), args.get("height", 360)
    if not (1 <= width <= 8192 and 1 <= height <= 8192):
        raise ToolError("size out of range")
    return Image.new(mode, (width, height))


@REGISTRY.register("render.blank_frame", "render", "Solid color frame.",
                   properties={"width": s_int("Width", minimum=1, maximum=8192, default=640), "height": s_int("Height", minimum=1, maximum=8192, default=360),
                               "color": s_string("Hex color", default="#202020"), "out": s_string("Output path")},
                   idempotent=False, tags=["render"])
def render_blank_frame(root, args):
    image = _canvas(args)
    draw = ImageDraw.Draw(image)
    draw.rectangle([0, 0, image.width, image.height], fill=_hex(args.get("color")))
    return _save(image, resolve(root, args.get("out") or "build/mcp/work/render/blank.png", allow_dir=False))


@REGISTRY.register("render.gradient_frame", "render", "Linear or radial two-stop gradient frame.",
                   properties={"width": s_int("Width", minimum=1, maximum=8192, default=640), "height": s_int("Height", minimum=1, maximum=8192, default=360),
                               "from": s_string("Start color", default="#101018"), "to": s_string("End color", default="#e8e8f0"),
                               "kind": s_string("linear | radial | diagonal", enum=["linear", "radial", "diagonal"], default="linear"),
                               "angle": s_number("Degrees for linear", default=90), "out": s_string("Output path")},
                   idempotent=False, tags=["render"])
def render_gradient_frame(root, args):
    if np is None:
        raise ToolError("numpy required")
    width, height = args.get("width", 640), args.get("height", 360)
    a = np.array(_hex(args.get("from")), dtype=np.float64)
    b = np.array(_hex(args.get("to")), dtype=np.float64)
    xs = np.linspace(0, 1, width)[None, :]
    ys = np.linspace(0, 1, height)[:, None]
    kind = args.get("kind", "linear")
    if kind == "linear":
        angle = math.radians(args.get("angle", 90))
        t = (xs * math.cos(angle) + ys * math.sin(angle))
        t = (t - t.min()) / max(1e-9, t.max() - t.min())
    elif kind == "diagonal":
        t = (xs + ys) / 2
    else:
        t = np.sqrt((xs - 0.5) ** 2 + (ys - 0.5) ** 2) / 0.7071
    t = np.clip(t, 0, 1)[..., None]
    pixels = (a * (1 - t) + b * t).astype(np.uint8)
    image = Image.fromarray(pixels, "RGB")
    return _save(image, resolve(root, args.get("out") or "build/mcp/work/render/gradient.png", allow_dir=False))


@REGISTRY.register("render.checker_frame", "render", "Checkerboard frame with configurable square size.",
                   properties={"width": s_int("Width", minimum=1, maximum=8192, default=640), "height": s_int("Height", minimum=1, maximum=8192, default=360),
                               "cell": s_int("Square px", minimum=2, maximum=512, default=32),
                               "a": s_string("Value", default="#cccccc"), "b": s_string("Value", default="#333333"), "out": s_string("Value", )},
                   idempotent=False, tags=["render"])
def render_checker_frame(root, args):
    image = _canvas(args)
    draw = ImageDraw.Draw(image)
    cell = args.get("cell", 32)
    colors = (_hex(args.get("a")), _hex(args.get("b")))
    for y in range(0, image.height, cell):
        for x in range(0, image.width, cell):
            draw.rectangle([x, y, x + cell, y + cell], fill=colors[(x // cell + y // cell) % 2])
    return _save(image, resolve(root, args.get("out") or "build/mcp/work/render/checker.png", allow_dir=False))


@REGISTRY.register("render.noise_frame", "render", "Uniform noise frame with a fixed seed.",
                   properties={"width": s_int("Width", minimum=1, maximum=8192, default=640), "height": s_int("Height", minimum=1, maximum=8192, default=360),
                               "seed": s_int("Value", minimum=0, maximum=999999, default=7), "mono": s_bool("Gray noise", default=False),
                               "out": s_string("Value", )},
                   idempotent=False, tags=["render"])
def render_noise_frame(root, args):
    if np is None:
        raise ToolError("numpy required")
    rng = np.random.default_rng(args.get("seed", 7))
    width, height = args.get("width", 640), args.get("height", 360)
    if args.get("mono"):
        gray = rng.integers(0, 256, (height, width), dtype=np.uint8)
        pixels = np.stack([gray, gray, gray], axis=2)
    else:
        pixels = rng.integers(0, 256, (height, width, 3), dtype=np.uint8)
    return _save(Image.fromarray(pixels, "RGB"), resolve(root, args.get("out") or "build/mcp/work/render/noise.png", allow_dir=False))


@REGISTRY.register("render.letterbox", "render", "Pad an image to a target aspect with solid bars.",
                   properties={"path": s_string("Input"), "aspect": s_string("W:H or ratio like 1.777", default="1.7777"),
                               "color": s_string("Value", default="#000000"), "out": s_string("Value", )},
                   required=["path"], idempotent=False, tags=["render"])
def render_letterbox(root, args):
    image = _img(root, args["path"]).convert("RGB")
    aspect = args.get("aspect") or "1.7777"
    if ":" in aspect:
        aw, ah = [float(x) for x in aspect.split(":")]
        target = aw / ah
    else:
        target = float(aspect)
    color = _hex(args.get("color"))
    if image.width / image.height > target:
        height = max(1, round(image.width / target))
        canvas = Image.new("RGB", (image.width, height), color)
        canvas.paste(image, (0, (height - image.height) // 2))
    else:
        width = max(1, round(image.height * target))
        canvas = Image.new("RGB", (width, image.height), color)
        canvas.paste(image, ((width - image.width) // 2, 0))
    return _save(canvas, resolve(root, args.get("out") or "build/mcp/work/render/letterbox.png", allow_dir=False))


@REGISTRY.register("render.text_watermark", "render", "Burn a text watermark into a corner of an image.",
                   properties={"path": s_string("Input"), "text": s_string("Watermark text"), "out": s_string("Value", ),
                               "position": s_string("tl | tr | bl | br", enum=["tl", "tr", "bl", "br"], default="br"),
                               "size": s_int("Font px", minimum=6, maximum=200, default=18), "opacity": s_number("Value", minimum=0, maximum=1, default=0.5)},
                   required=["path", "text"], idempotent=False, tags=["render"])
def render_text_watermark(root, args):
    image = _img(root, args["path"]).convert("RGBA")
    font = None
    for name in ("arial.ttf", "seguisb.ttf", "DejaVuSans.ttf"):
        try:
            font = ImageFont.truetype(name, args.get("size", 18))
            break
        except OSError:
            continue
    if font is None:
        font = ImageFont.load_default()
    layer = Image.new("RGBA", image.size, (0, 0, 0, 0))
    draw = ImageDraw.Draw(layer)
    alpha = int(255 * args.get("opacity", 0.5))
    box = draw.textbbox((0, 0), args["text"], font=font)
    tw, th = box[2] - box[0], box[3] - box[1]
    margin = 12
    pos = {"tl": (margin, margin), "tr": (image.width - tw - margin, margin),
           "bl": (margin, image.height - th - margin), "br": (image.width - tw - margin, image.height - th - margin)}[args.get("position") or "br"]
    draw.text(pos, args["text"], font=font, fill=(255, 255, 255, alpha))
    out = Image.alpha_composite(image, layer).convert("RGB")
    return _save(out, resolve(root, args.get("out") or "build/mcp/work/render/watermarked.png", allow_dir=False))


@REGISTRY.register("render.frames_to_gif", "render", "Assemble PNG frames into an animated GIF.",
                   properties={"paths": s_array("Frame files in order"), "out": s_string("Value", ), "fps": s_number("Value", minimum=0.5, maximum=60, default=10),
                               "loop": s_int("0 = infinite", minimum=0, default=0)},
                   required=["paths"], idempotent=False, tags=["render"])
def render_frames_to_gif(root, args):
    if len(args["paths"]) < 1:
        raise ToolError("need frames")
    duration = int(1000 / args.get("fps", 10))
    frames = [_img(root, path).convert("P", palette=Image.ADAPTIVE, colors=255) for path in args["paths"]]
    out = resolve(root, args.get("out") or "build/mcp/work/render/out.gif", allow_dir=False)
    frames[0].save(out, save_all=True, append_images=frames[1:], duration=duration, loop=args.get("loop", 0))
    return {"out": rel(root, out), "frames": len(frames), "bytes": out.stat().st_size}


@REGISTRY.register("render.gif_to_frames", "render", "Extract GIF frames as PNGs into a folder.",
                   properties={"path": s_string("GIF"), "out_dir": s_string("Value", default="build/mcp/work/render/gifframes"), "max": s_int("Value", minimum=1, maximum=300, default=60)},
                   required=["path"], idempotent=False, tags=["render"])
def render_gif_to_frames(root, args):
    image = _img(root, args["path"])
    out_dir = resolve(root, args.get("out_dir") or "build/mcp/work/render/gifframes", allow_dir=True)
    out_dir.mkdir(parents=True, exist_ok=True)
    written = []
    for i in range(min(image.n_frames, args.get("max", 60))):
        image.seek(i)
        frame = image.convert("RGBA")
        target = out_dir / f"frame_{i:04d}.png"
        frame.save(target)
        written.append(rel(root, target))
    return {"frames": len(written), "out_dir": rel(root, out_dir), "written": written[:50]}


@REGISTRY.register("render.filmstrip", "render", "Horizontal strip of scaled frames for quick review.",
                   properties={"paths": s_array("Frames"), "out": s_string("Value", ), "width": s_int("Each tile px", minimum=32, maximum=1024, default=160)},
                   required=["paths"], idempotent=False, tags=["render"])
def render_filmstrip(root, args):
    if not args["paths"]:
        raise ToolError("need frames")
    width = args.get("width", 160)
    tiles = []
    for path in args["paths"]:
        image = _img(root, path).convert("RGB")
        scale = width / image.width
        tiles.append(image.resize((width, max(1, int(image.height * scale)))))
    strip = Image.new("RGB", (width * len(tiles), max(t.height for t in tiles)), (16, 16, 16))
    for i, tile in enumerate(tiles):
        strip.paste(tile, (i * width, 0))
    return _save(strip, resolve(root, args.get("out") or "build/mcp/work/render/filmstrip.png", allow_dir=False))


@REGISTRY.register("render.safe_area", "render", "Draw safe-area and rule-of-thirds guides over a frame.",
                   properties={"path": s_string("Input"), "out": s_string("Value", ), "margin": s_number("Fraction 0..0.4", minimum=0.01, maximum=0.4, default=0.05)},
                   required=["path"], idempotent=False, tags=["render"])
def render_safe_area(root, args):
    image = _img(root, args["path"]).convert("RGB")
    draw = ImageDraw.Draw(image)
    accent = (255, 80, 80)
    m = args.get("margin", 0.05)
    mx, my = int(image.width * m), int(image.height * m)
    draw.rectangle([mx, my, image.width - mx, image.height - my], outline=accent, width=2)
    for fraction in (1 / 3, 2 / 3):
        draw.line([(image.width * fraction, 0), (image.width * fraction, image.height)], fill=(80, 160, 255), width=1)
        draw.line([(0, image.height * fraction), (image.width, image.height * fraction)], fill=(80, 160, 255), width=1)
    return _save(image, resolve(root, args.get("out") or "build/mcp/work/render/safe_area.png", allow_dir=False))


@REGISTRY.register("render.bar_chart", "render", "Vertical bar chart PNG from values.",
                   properties={"values": s_array("Numbers", items={"type": "number"}), "labels": s_array("Optional labels"), "out": s_string("Value", ),
                               "width": s_int("Width", minimum=64, maximum=4096, default=640), "height": s_int("Value", minimum=64, maximum=4096, default=360),
                               "color": s_string("Value", default="#4a7dff")},
                   required=["values"], idempotent=False, tags=["render"])
def render_bar_chart(root, args):
    values = [float(v) for v in args["values"]]
    if not values:
        raise ToolError("no values")
    width, height = args.get("width", 640), args.get("height", 360)
    image = Image.new("RGB", (width, height), (18, 18, 22))
    draw = ImageDraw.Draw(image)
    accent = _hex(args.get("color"))
    lo, hi = min(0, min(values)), max(values) or 1
    n = len(values)
    bar_w = width / (n * 1.4)
    gap = bar_w * 0.4
    for i, value in enumerate(values):
        h = (value - lo) / max(1e-9, hi - lo) * (height - 40)
        x = gap + i * (bar_w + gap)
        draw.rectangle([x, height - 20 - h, x + bar_w, height - 20], fill=accent)
        if i < len(args.get("labels") or []):
            draw.text((x, height - 16), str(args["labels"][i])[:12], fill=(220, 220, 220))
    return _save(image, resolve(root, args.get("out") or "build/mcp/work/render/bars.png", allow_dir=False))


@REGISTRY.register("render.line_chart", "render", "Line chart PNG from numeric series.",
                   properties={"series": s_array("Series", items={"type": "array", "items": {"type": "number"}}), "out": s_string("Value", ),
                               "width": s_int("Width", minimum=64, maximum=4096, default=640), "height": s_int("Value", minimum=64, maximum=4096, default=360)},
                   required=["series"], idempotent=False, tags=["render"])
def render_line_chart(root, args):
    width, height = args.get("width", 640), args.get("height", 360)
    image = Image.new("RGB", (width, height), (18, 18, 22))
    draw = ImageDraw.Draw(image)
    palette = [(86, 156, 255), (255, 128, 64), (108, 220, 132), (226, 88, 120), (180, 130, 255)]
    all_values = [v for series in args["series"] for v in series]
    if not all_values:
        raise ToolError("no data")
    lo, hi = min(all_values), max(all_values) or 1
    for si, series in enumerate(args["series"]):
        if len(series) < 2:
            continue
        color = palette[si % len(palette)]
        pts = []
        for i, value in enumerate(series):
            x = 20 + (width - 40) * i / (len(series) - 1)
            y = height - 20 - (value - lo) / max(1e-9, hi - lo) * (height - 40)
            pts.append((x, y))
        draw.line(pts, fill=color, width=2)
        for p in pts:
            draw.ellipse([p[0] - 2, p[1] - 2, p[0] + 2, p[1] + 2], fill=color)
    return _save(image, resolve(root, args.get("out") or "build/mcp/work/render/lines.png", allow_dir=False))


@REGISTRY.register("render.histogram_png", "render", "Render an RGB histogram of an image as a PNG.",
                   properties={"path": s_string("Input"), "out": s_string("Value", )}, required=["path"], idempotent=False, tags=["render"])
def render_histogram_png(root, args):
    if np is None:
        raise ToolError("numpy required")
    image = _img(root, args["path"]).convert("RGB")
    arr = np.asarray(image)
    width, height = 640, 360
    canvas = Image.new("RGB", (width, height), (16, 16, 20))
    draw = ImageDraw.Draw(canvas)
    colors = [(255, 90, 90), (90, 255, 120), (110, 140, 255)]
    for channel, color in enumerate(colors):
        hist, _ = np.histogram(arr[..., channel], bins=128, range=(0, 256))
        peak = hist.max() or 1
        pts = []
        for i, count in enumerate(hist):
            x = i * width / 128
            y = height - count / peak * (height - 10)
            pts.append((x, y))
        draw.line(pts, fill=color, width=2)
    return _save(canvas, resolve(root, args.get("out") or "build/mcp/work/render/histogram.png", allow_dir=False))


@REGISTRY.register("render.color_ramp", "render", "Horizontal ramp through a list of hex colors.",
                   properties={"colors": s_array("Hex stops"), "width": s_int("Value", minimum=16, maximum=4096, default=640),
                               "height": s_int("Value", minimum=8, maximum=512, default=64), "out": s_string("Value", )},
                   required=["colors"], idempotent=False, tags=["render"])
def render_color_ramp(root, args):
    if np is None:
        raise ToolError("numpy required")
    stops = [np.array(_hex(c), dtype=np.float64) for c in args["colors"]]
    if len(stops) < 2:
        raise ToolError("need at least two colors")
    width = args.get("width", 640)
    xs = np.linspace(0, 1, width)
    ramp = np.zeros((width, 3))
    seg = len(stops) - 1
    for i, x in enumerate(xs):
        pos = x * seg
        lo = min(int(pos), seg - 1)
        frac = pos - lo
        ramp[i] = stops[lo] * (1 - frac) + stops[lo + 1] * frac
    image = Image.fromarray(np.tile(ramp.astype(np.uint8)[None, :, :], (args.get("height", 64), 1, 1)), "RGB")
    return _save(image, resolve(root, args.get("out") or "build/mcp/work/render/ramp.png", allow_dir=False))


@REGISTRY.register("render.frame_number_overlay", "render", "Stamp frame index text on each frame in a folder.",
                   properties={"dir": s_string("Frames dir"), "glob": s_string("Value", default="*.png"), "out_dir": s_string("Value", default="build/mcp/work/render/numbered"),
                               "size": s_int("Value", minimum=8, maximum=120, default=24)},
                   required=["dir"], idempotent=False, tags=["render"])
def render_frame_number_overlay(root, args):
    base = resolve(root, args["dir"], must_exist=True)
    out_dir = resolve(root, args.get("out_dir") or "build/mcp/work/render/numbered", allow_dir=True)
    out_dir.mkdir(parents=True, exist_ok=True)
    files = sorted(f for f in base.glob(args.get("glob") or "*.png") if f.is_file())
    written = 0
    for i, f in enumerate(files):
        image = _img(root, rel(root, f)).convert("RGB")
        draw = ImageDraw.Draw(image)
        draw.text((10, 10), f"#{i}", fill=(255, 220, 60))
        image.save(out_dir / f.name)
        written += 1
    return {"written": written, "out_dir": rel(root, out_dir)}


@REGISTRY.register("render.frame_stats_series", "render", "Per-frame mean brightness and stddev across a folder.",
                   properties={"dir": s_string("Frames dir"), "glob": s_string("Value", default="*.png"), "max": s_int("Value", minimum=1, maximum=500, default=120)},
                   required=["dir"], read_only=True, tags=["render"])
def render_frame_stats_series(root, args):
    if np is None:
        raise ToolError("numpy required")
    base = resolve(root, args["dir"], must_exist=True)
    files = sorted(f for f in base.glob(args.get("glob") or "*.png") if f.is_file())[:args.get("max", 120)]
    series = []
    for f in files:
        arr = np.asarray(_img(root, rel(root, f)).convert("L"), dtype=np.float64)
        series.append({"frame": f.name, "mean": round(float(arr.mean()), 2), "std": round(float(arr.std()), 2)})
    return {"frames": len(series), "series": series}


@REGISTRY.register("render.frame_diff_series", "render", "Consecutive frame diffs: mean abs delta per pair.",
                   properties={"dir": s_string("Frames dir"), "glob": s_string("Value", default="*.png"), "max": s_int("Value", minimum=2, maximum=300, default=60)},
                   required=["dir"], read_only=True, tags=["render"])
def render_frame_diff_series(root, args):
    if np is None:
        raise ToolError("numpy required")
    base = resolve(root, args["dir"], must_exist=True)
    files = sorted(f for f in base.glob(args.get("glob") or "*.png") if f.is_file())[:args.get("max", 60)]
    deltas = []
    prev = None
    for f in files:
        arr = np.asarray(_img(root, rel(root, f)).convert("L"), dtype=np.float64)
        if prev is not None and prev.shape == arr.shape:
            deltas.append({"between": [files[len(deltas)].name, f.name], "mean_delta": round(float(np.abs(arr - prev).mean()), 3)})
        prev = arr
    return {"pairs": len(deltas), "deltas": deltas}


@REGISTRY.register("render.batch_convert", "render", "Convert/resize every image in a folder.",
                   properties={"dir": s_string("Input dir"), "out_dir": s_string("Output dir"), "glob": s_string("Value", default="*.png"),
                               "format": s_string("png | jpg | webp", enum=["png", "jpg", "webp"], default="jpg"),
                               "width": s_int("Optional resize width", minimum=1, maximum=8192, default=None), "quality": s_int("Value", minimum=1, maximum=100, default=90)},
                   required=["dir", "out_dir"], idempotent=False, tags=["render"])
def render_batch_convert(root, args):
    base = resolve(root, args["dir"], must_exist=True)
    out_dir = resolve(root, args["out_dir"], allow_dir=True)
    out_dir.mkdir(parents=True, exist_ok=True)
    fmt = args.get("format") or "jpg"
    converted = 0
    for f in sorted(base.glob(args.get("glob") or "*.png")):
        if not f.is_file():
            continue
        image = _img(root, rel(root, f)).convert("RGB")
        if args.get("width"):
            scale = args["width"] / image.width
            image = image.resize((args["width"], max(1, int(image.height * scale))))
        image.save(out_dir / f"{f.stem}.{fmt}", quality=args.get("quality", 90))
        converted += 1
    return {"converted": converted, "out_dir": rel(root, out_dir)}


@REGISTRY.register("render.ssim_series", "render", "SSIM of each frame against a reference frame.",
                   properties={"paths": s_array("Frames"), "reference": s_string("Reference frame"), "max": s_int("Value", minimum=1, maximum=100, default=40)},
                   required=["paths", "reference"], read_only=True, tags=["render"])
def render_ssim_series(root, args):
    scores = []
    for path in args["paths"][:args.get("max", 40)]:
        scores.append({"frame": path, "ssim": image_ssim(root, {"a": path, "b": args["reference"]})["ssim"]})
    return {"reference": args["reference"], "count": len(scores), "scores": scores}


@REGISTRY.register("render.vignette", "render", "Darken frame edges with a radial vignette.",
                   properties={"path": s_string("Input"), "out": s_string("Value", ), "strength": s_number("Value", minimum=0, maximum=1, default=0.5)},
                   required=["path"], idempotent=False, tags=["render"])
def render_vignette(root, args):
    if np is None:
        raise ToolError("numpy required")
    image = _img(root, args["path"]).convert("RGB")
    arr = np.asarray(image, dtype=np.float64)
    h, w = arr.shape[:2]
    ys, xs = np.mgrid[0:h, 0:w]
    r = np.sqrt(((xs - w / 2) / (w / 2)) ** 2 + ((ys - h / 2) / (h / 2)) ** 2)
    mask = 1 - args.get("strength", 0.5) * np.clip(r - 0.4, 0, 1) / 0.6
    out = (arr * mask[..., None]).clip(0, 255).astype(np.uint8)
    return _save(Image.fromarray(out, "RGB"), resolve(root, args.get("out") or "build/mcp/work/render/vignette.png", allow_dir=False))
