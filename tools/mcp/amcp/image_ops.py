import json
import shutil
from pathlib import Path

from .core import REGISTRY, ToolError, rel, resolve, s_array, s_bool, s_int, s_number, s_object, s_string, work_dir

try:
    from PIL import Image, ImageEnhance, ImageFilter, ImageStat
    Image.MAX_IMAGE_PIXELS = 200_000_000
except ImportError as error:
    raise ToolError("pillow is required for image tools") from error

try:
    import numpy as np
except ImportError:
    np = None


def _img(root, path):
    target = resolve(root, path, must_exist=True, allow_dir=False)
    try:
        return Image.open(target)
    except Exception as error:
        raise ToolError(f"cannot open image {path}: {error}") from error


def _out_path(root, path, suffix=None, default_dir="render"):
    if path:
        return resolve(root, path, allow_dir=False)
    return work_dir(root, default_dir) / "image_out.png"


def _save(image, target, quality=None):
    target = Path(target)
    target.parent.mkdir(parents=True, exist_ok=True)
    params = {"quality": quality} if quality and target.suffix.lower() in (".jpg", ".jpeg") else {}
    image.save(target, **params)
    return {"path": target.as_posix(), "bytes": target.stat().st_size}


@REGISTRY.register("image.info", "image", "Size, mode, format and basic metadata of an image.",
                   properties={"path": s_string("Image file")}, required=["path"], read_only=True, tags=["image"])
def image_info(root, args):
    image = _img(root, args["path"])
    return {"size": list(image.size), "mode": image.mode, "format": image.format,
            "animated": getattr(image, "is_animated", False), "frames": getattr(image, "n_frames", 1),
            "info_keys": sorted(k for k in image.info if k != "exif")}


@REGISTRY.register("image.stats", "image", "Per-channel mean, stddev, extrema and a 16-bin histogram.",
                   properties={"path": s_string("Image file")}, required=["path"], read_only=True, tags=["image"])
def image_stats(root, args):
    image = _img(root, args["path"]).convert("RGB")
    stat = ImageStat.Stat(image)
    hist = image.histogram()
    bins = [hist[i * 256:(i + 1) * 256] for i in range(3)]
    def bucket(ch):
        per = 256 // 16
        return [sum(ch[i * per:(i + 1) * per]) for i in range(16)]
    return {"mean": [round(v, 2) for v in stat.mean], "stddev": [round(v, 2) for v in stat.stddev],
            "extrema": stat.extrema, "histogram16": {"r": bucket(bins[0]), "g": bucket(bins[1]), "b": bucket(bins[2])}}


@REGISTRY.register("image.resize", "image", "Resize an image to width/height or a scale factor.",
                   properties={"path": s_string("Input"), "out": s_string("Output path"), "width": s_int("Size", minimum=1, maximum=8192),
                               "height": s_int("Size", minimum=1, maximum=8192), "scale": s_number("Factor", minimum=0.01, maximum=8),
                               "quality": s_int("Size", minimum=1, maximum=100)},
                   required=["path"], idempotent=False, tags=["image"])
def image_resize(root, args):
    image = _img(root, args["path"])
    width, height = args.get("width"), args.get("height")
    if width and height:
        size = (width, height)
    elif width or height:
        ratio = (width or height * image.width / image.height) / (image.width if width else image.height)
        size = (max(1, int(image.width * (width / image.width if width else ratio))),
                max(1, int(image.height * (height / image.height if height else ratio))))
    elif args.get("scale"):
        size = (max(1, int(image.width * args["scale"])), max(1, int(image.height * args["scale"])))
    else:
        raise ToolError("need width+height or scale")
    return _save(image.resize(size, Image.LANCZOS), _out_path(root, args.get("out")), args.get("quality"))


@REGISTRY.register("image.crop", "image", "Crop a rectangle; negative or missing edges clamp to the canvas.",
                   properties={"path": s_string("Input"), "out": s_string("Output"), "left": s_int("Size", minimum=0), "top": s_int("Size", minimum=0),
                               "width": s_int("Size", minimum=1, maximum=8192), "height": s_int("Size", minimum=1, maximum=8192)},
                   required=["path", "left", "top", "width", "height"], idempotent=False, tags=["image"])
def image_crop(root, args):
    image = _img(root, args["path"])
    box = (args["left"], args["top"], min(image.width, args["left"] + args["width"]),
           min(image.height, args["top"] + args["height"]))
    return _save(image.crop(box), _out_path(root, args.get("out")))


@REGISTRY.register("image.convert", "image", "Convert format and/or color mode (RGB, RGBA, L).",
                   properties={"path": s_string("Input"), "out": s_string("Output, extension picks the format"),
                               "mode": s_string("RGB | RGBA | L", enum=["RGB", "RGBA", "L"]), "quality": s_int("Size", minimum=1, maximum=100, default=90)},
                   required=["path", "out"], idempotent=False, tags=["image"])
def image_convert(root, args):
    image = _img(root, args["path"])
    mode = args.get("mode")
    if mode and mode != image.mode:
        image = image.convert(mode)
    if args.get("out", "").lower().endswith((".jpg", ".jpeg")) and image.mode in ("RGBA", "P"):
        image = image.convert("RGB")
    return _save(image, _out_path(root, args["out"]), args.get("quality", 90))


@REGISTRY.register("image.rotate", "image", "Rotate an image by degrees with optional expand.",
                   properties={"path": s_string("Input"), "out": s_string("Output"), "degrees": s_number("Factor", minimum=-360, maximum=360),
                               "expand": s_bool("Flag", default=True), "flip_h": s_bool("Flag", default=False), "flip_v": s_bool("Flag", default=False)},
                   required=["path", "degrees"], idempotent=False, tags=["image"])
def image_rotate(root, args):
    image = _img(root, args["path"])
    if args.get("degrees"):
        image = image.rotate(args["degrees"], expand=args.get("expand", True), resample=Image.BICUBIC)
    if args.get("flip_h"):
        image = image.transpose(Image.FLIP_LEFT_RIGHT)
    if args.get("flip_v"):
        image = image.transpose(Image.FLIP_TOP_BOTTOM)
    return _save(image, _out_path(root, args.get("out")))


@REGISTRY.register("image.adjust", "image", "Brightness, contrast, saturation and sharpness multipliers.",
                   properties={"path": s_string("Input"), "out": s_string("Output"), "brightness": s_number("Factor", minimum=0, maximum=4, default=1),
                               "contrast": s_number("Factor", minimum=0, maximum=4, default=1), "saturation": s_number("Factor", minimum=0, maximum=4, default=1),
                               "sharpness": s_number("Factor", minimum=0, maximum=4, default=1)},
                   required=["path"], idempotent=False, tags=["image"])
def image_adjust(root, args):
    image = _img(root, args["path"]).convert("RGB")
    for name, cls in (("brightness", ImageEnhance.Brightness), ("contrast", ImageEnhance.Contrast),
                      ("saturation", ImageEnhance.Color), ("sharpness", ImageEnhance.Sharpness)):
        factor = args.get(name, 1)
        if factor != 1:
            image = cls(image).enhance(factor)
    return _save(image, _out_path(root, args.get("out")))


@REGISTRY.register("image.filter", "image", "Apply blur, gaussian, sharpen, edge or grayscale filters.",
                   properties={"path": s_string("Input"), "out": s_string("Output"),
                               "op": s_string("blur | gaussian | sharpen | smooth | edge | grayscale | invert | contour | posterize",
                                              enum=["blur", "gaussian", "sharpen", "smooth", "edge", "grayscale", "invert", "contour", "posterize"]),
                               "radius": s_number("Factor", minimum=0, maximum=64, default=2)},
                   required=["path", "op"], idempotent=False, tags=["image"])
def image_filter(root, args):
    image = _img(root, args["path"]).convert("RGB")
    op = args["op"]
    if op == "blur":
        image = image.filter(ImageFilter.BLUR)
    elif op == "gaussian":
        image = image.filter(ImageFilter.GaussianBlur(args.get("radius", 2)))
    elif op == "sharpen":
        image = image.filter(ImageFilter.SHARPEN)
    elif op == "smooth":
        image = image.filter(ImageFilter.SMOOTH_MORE)
    elif op == "edge":
        image = image.filter(ImageFilter.FIND_EDGES)
    elif op == "contour":
        image = image.filter(ImageFilter.CONTOUR)
    elif op == "grayscale":
        image = image.convert("L").convert("RGB")
    elif op == "invert":
        from PIL import ImageOps
        image = ImageOps.invert(image)
    elif op == "posterize":
        from PIL import ImageOps
        image = ImageOps.posterize(image, max(1, min(8, int(args.get("radius", 2)))))
    return _save(image, _out_path(root, args.get("out")))


@REGISTRY.register("image.compare", "image", "Pixel metrics between two images: max/mean delta and exact-match ratio.",
                   properties={"a": s_string("Left image"), "b": s_string("Right image")},
                   required=["a", "b"], read_only=True, tags=["image"])
def image_compare(root, args):
    if np is None:
        raise ToolError("numpy is required")
    a = np.asarray(_img(root, args["a"]).convert("RGB"), dtype=np.int16)
    b = np.asarray(_img(root, args["b"]).convert("RGB"), dtype=np.int16)
    if a.shape != b.shape:
        return {"same_size": False, "a_shape": list(a.shape), "b_shape": list(b.shape)}
    delta = np.abs(a - b)
    return {"same_size": True, "max_delta": int(delta.max()), "mean_delta": round(float(delta.mean()), 3),
            "pixels_changed": int((delta.sum(axis=2) > 0).sum()), "total_pixels": int(a.shape[0] * a.shape[1]),
            "exact_ratio": round(float((delta.sum(axis=2) == 0).mean()), 5)}


@REGISTRY.register("image.ssim", "image", "Structural similarity of two images, downscaled to 512px for speed.",
                   properties={"a": s_string("Left image"), "b": s_string("Right image")}, required=["a", "b"], read_only=True, tags=["image"])
def image_ssim(root, args):
    if np is None:
        raise ToolError("numpy is required")
    a = _img(root, args["a"]).convert("L")
    b = _img(root, args["b"]).convert("L")
    if a.size != b.size:
        b = b.resize(a.size)
    width = min(a.width, 512)
    scale = width / a.width
    a = a.resize((width, max(1, int(a.height * scale))))
    b = b.resize((width, max(1, int(b.height * scale))))
    x = np.asarray(a, dtype=np.float64) / 255.0
    y = np.asarray(b, dtype=np.float64) / 255.0
    c1, c2 = (0.01 * 255) ** 2 / 65025, (0.03 * 255) ** 2 / 65025
    def blur(v):
        k = 4
        padded = np.pad(v, k, mode="reflect")
        integral = padded.cumsum(0).cumsum(1)
        integral = np.pad(integral, ((1, 0), (1, 0)))
        h, w = v.shape
        win = 2 * k + 1
        s1 = integral[win:win + h, win:win + w]
        s2 = integral[0:h, win:win + w]
        s3 = integral[win:win + h, 0:w]
        s4 = integral[0:h, 0:w]
        return (s1 - s2 - s3 + s4) / (win * win)
    mx, my = blur(x), blur(y)
    mxx, myy, mxy = blur(x * x), blur(y * y), blur(x * y)
    vx, vy, cxy = mxx - mx * mx, myy - my * my, mxy - mx * my
    ssim_map = ((2 * mx * my + c1) * (2 * cxy + c2)) / ((mx * mx + my * my + c1) * (vx + vy + c2))
    return {"ssim": round(float(ssim_map.mean()), 6), "size": list(a.size)}


@REGISTRY.register("image.composite", "image", "Paste one image over another at an offset with optional alpha blend.",
                   properties={"base": s_string("Base image"), "overlay": s_string("Top image"), "out": s_string("Output"),
                               "left": s_int("Size", minimum=0, default=0), "top": s_int("Size", minimum=0, default=0),
                               "alpha": s_number("Factor", minimum=0, maximum=1, default=1)},
                   required=["base", "overlay"], idempotent=False, tags=["image"])
def image_composite(root, args):
    base = _img(root, args["base"]).convert("RGBA")
    overlay = _img(root, args["overlay"]).convert("RGBA")
    alpha = args.get("alpha", 1)
    if alpha < 1:
        overlay = overlay.copy()
        a = overlay.getchannel("A").point(lambda v: int(v * alpha))
        overlay.putalpha(a)
    base.alpha_composite(overlay, (args.get("left", 0), args.get("top", 0)))
    return _save(base, _out_path(root, args.get("out")))


@REGISTRY.register("image.dominant_colors", "image", "Top colors via adaptive palette quantization.",
                   properties={"path": s_string("Image"), "colors": s_int("Size", minimum=2, maximum=32, default=6)},
                   required=["path"], read_only=True, tags=["image"])
def image_dominant_colors(root, args):
    image = _img(root, args["path"]).convert("RGB")
    small = image.resize((128, max(1, int(128 * image.height / image.width))))
    quant = small.quantize(colors=args.get("colors", 6), method=Image.MEDIANCUT)
    palette = quant.getpalette()
    counts = sorted(quant.getcolors(), reverse=True)
    total = sum(c for c, _ in counts) or 1
    out = []
    for count, index in counts[:args.get("colors", 6)]:
        rgb = tuple(palette[index * 3:index * 3 + 3])
        out.append({"rgb": list(rgb), "hex": "#{:02x}{:02x}{:02x}".format(*rgb), "share": round(count / total, 4)})
    return {"colors": out}


@REGISTRY.register("image.thumbnail_grid", "image", "Contact sheet: pack many images into a grid with fixed cell size.",
                   properties={"paths": s_array("Image paths"), "out": s_string("Output"), "cell": s_int("Cell px", minimum=16, maximum=1024, default=160),
                               "columns": s_int("Size", minimum=1, maximum=16, default=4)},
                   required=["paths"], idempotent=False, tags=["image"])
def image_thumbnail_grid(root, args):
    cell, columns = args.get("cell", 160), args.get("columns", 4)
    rows = (len(args["paths"]) + columns - 1) // columns
    sheet = Image.new("RGB", (columns * cell, rows * cell), (24, 24, 28))
    for i, path in enumerate(args["paths"]):
        image = _img(root, path).convert("RGB")
        image.thumbnail((cell - 4, cell - 4))
        x = (i % columns) * cell + (cell - image.width) // 2
        y = (i // columns) * cell + (cell - image.height) // 2
        sheet.paste(image, (x, y))
    return _save(sheet, _out_path(root, args.get("out"), default_dir="reference"))


@REGISTRY.register("image.split_grid", "image", "Cut an image into an n*m grid of tiles.",
                   properties={"path": s_string("Input"), "out_dir": s_string("Output directory"), "cols": s_int("Size", minimum=1, maximum=16),
                               "rows": s_int("Size", minimum=1, maximum=16), "prefix": s_string("Value", default="tile")},
                   required=["path", "cols", "rows"], idempotent=False, tags=["image"])
def image_split_grid(root, args):
    image = _img(root, args["path"])
    cols, rows = args["cols"], args["rows"]
    out_dir = resolve(root, args.get("out_dir") or "build/mcp/work/grid", allow_dir=True)
    out_dir.mkdir(parents=True, exist_ok=True)
    tw, th = image.width // cols, image.height // rows
    written = []
    for r in range(rows):
        for c in range(cols):
            tile = image.crop((c * tw, r * th, (c + 1) * tw, (r + 1) * th))
            p = out_dir / f"{args.get('prefix') or 'tile'}_{r}_{c}.png"
            tile.save(p)
            written.append(rel(root, p))
    return {"tiles": written, "tile_size": [tw, th]}


@REGISTRY.register("image.gif_info", "image", "Frame count, durations and total time of an animated GIF.",
                   properties={"path": s_string("GIF file")}, required=["path"], read_only=True, tags=["image"])
def image_gif_info(root, args):
    image = _img(root, args["path"])
    durations = []
    frames = getattr(image, "n_frames", 1)
    for i in range(min(frames, 200)):
        image.seek(i)
        durations.append(image.info.get("duration", 0))
    return {"frames": frames, "size": list(image.size), "durations_ms": durations,
            "total_ms": sum(durations), "loop": image.info.get("loop")}


@REGISTRY.register("image.border", "image", "Add a solid border and optional rounded corners.",
                   properties={"path": s_string("Input"), "out": s_string("Output"), "width": s_int("Size", minimum=1, maximum=200, default=4),
                               "color": s_string("Hex color", default="#000000")},
                   required=["path"], idempotent=False, tags=["image"])
def image_border(root, args):
    from PIL import ImageOps
    color = tuple(int((args.get("color") or "#000000").lstrip("#")[i:i + 2], 16) for i in (0, 2, 4))
    image = ImageOps.expand(_img(root, args["path"]).convert("RGB"), border=args.get("width", 4), fill=color)
    return _save(image, _out_path(root, args.get("out")))


@REGISTRY.register("image.mirror_pack", "image", "Copy an image into the work dir under a new name for render pipelines.",
                   properties={"path": s_string("Input"), "name": s_string("Work file name")}, required=["path"], idempotent=False, tags=["image"])
def image_mirror_pack(root, args):
    image = _img(root, args["path"])
    target = work_dir(root) / (args.get("name") or "mirror.png")
    if not target.suffix:
        target = target.with_suffix(".png")
    image.save(target)
    return {"path": target.as_posix(), "bytes": target.stat().st_size}
