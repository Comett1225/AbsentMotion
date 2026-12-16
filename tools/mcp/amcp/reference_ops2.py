import json
import math
import re
from pathlib import Path

from .core import REGISTRY, ToolError, list_files, read_json, read_text, rel, resolve, s_array, s_bool, s_int, s_number, s_object, s_string, work_dir
from .image_ops import _img, _save

try:
    import numpy as np
except ImportError:
    np = None

try:
    from PIL import Image, ImageDraw
except ImportError as error:
    raise ToolError("pillow required") from error


def _gray(root, path, size=None):
    image = _img(root, path).convert("L")
    if size:
        image = image.resize(size)
    return np.asarray(image, dtype=np.float64)


@REGISTRY.register("reference.mean_color", "reference", "Average color of a frame as rgb+hex.",
                   properties={"path": s_string("Image")}, required=["path"], read_only=True, tags=["reference"])
def reference_mean_color(root, args):
    if np is None:
        raise ToolError("numpy required")
    arr = np.asarray(_img(root, args["path"]).convert("RGB"), dtype=np.float64)
    mean = arr.mean(axis=(0, 1))
    rgb = [int(round(v)) for v in mean]
    return {"rgb": rgb, "hex": "#{:02x}{:02x}{:02x}".format(*rgb)}


@REGISTRY.register("reference.brightness_transfer", "reference", "Match the brightness/contrast of a target frame to a reference using mean/std scaling.",
                   properties={"reference": s_string("Reference image"), "target": s_string("Image to adjust"), "out": s_string("Value", )},
                   required=["reference", "target"], idempotent=False, tags=["reference"])
def reference_brightness_transfer(root, args):
    if np is None:
        raise ToolError("numpy required")
    ref = _gray(root, args["reference"])
    tgt_img = _img(root, args["target"]).convert("RGB")
    tgt = np.asarray(tgt_img.convert("L"), dtype=np.float64)
    ref_mean, ref_std = float(ref.mean()), float(ref.std()) or 1.0
    tgt_mean, tgt_std = float(tgt.mean()), float(tgt.std()) or 1.0
    gain = ref_std / tgt_std
    shift = ref_mean - tgt_mean * gain
    arr = np.asarray(tgt_img, dtype=np.float64) * gain + shift
    out = arr.clip(0, 255).astype(np.uint8)
    from PIL import Image as PILImage
    result = {"gain": round(gain, 4), "shift": round(shift, 2)}
    saved = _save(PILImage.fromarray(out, "RGB"), resolve(root, args.get("out") or "build/mcp/work/reference/matched.png", allow_dir=False))
    return {**result, **saved}


@REGISTRY.register("reference.offset_find", "reference", "Find the translation offset between two similar frames via coarse correlation.",
                   properties={"a": s_string("Frame A"), "b": s_string("Frame B"), "max_shift": s_int("Value", minimum=2, maximum=120, default=24)},
                   required=["a", "b"], read_only=True, tags=["reference"])
def reference_offset_find(root, args):
    if np is None:
        raise ToolError("numpy required")
    a = _gray(root, args["a"])
    b = _gray(root, args["b"])
    if a.shape != b.shape:
        b = np.asarray(_img(root, args["b"]).convert("L").resize((a.shape[1], a.shape[0])), dtype=np.float64)
    best = {"dx": 0, "dy": 0, "score": None}
    limit = args.get("max_shift", 24)
    for dy in range(-limit, limit + 1, 2):
        for dx in range(-limit, limit + 1, 2):
            shifted = np.roll(np.roll(b, dy, axis=0), dx, axis=1)
            score = float(np.abs(a - shifted).mean())
            if best["score"] is None or score < best["score"]:
                best = {"dx": dx, "dy": dy, "score": round(score, 4)}
    return {"best": best, "search": limit}


@REGISTRY.register("reference.shot_boundaries", "reference", "Detect hard cuts in a still sequence by histogram distance.",
                   properties={"paths": s_array("Ordered stills"), "threshold": s_number("Value", minimum=0.01, maximum=1, default=0.35)},
                   required=["paths"], read_only=True, tags=["reference"])
def reference_shot_boundaries(root, args):
    if np is None:
        raise ToolError("numpy required")
    scores = []
    prev_hist = None
    names = []
    for path in args["paths"]:
        arr = np.asarray(_img(root, path).convert("L").resize((64, 64)), dtype=np.float64)
        hist, _ = np.histogram(arr, bins=16, range=(0, 256))
        hist = hist / max(1.0, hist.sum())
        names.append(Path(path).name)
        if prev_hist is not None:
            scores.append(round(float(np.abs(hist - prev_hist).sum()), 4))
        prev_hist = hist
    cuts = [{"between": [names[i], names[i + 1]], "distance": scores[i]}
            for i in range(len(scores)) if scores[i] >= args.get("threshold", 0.35)]
    return {"pairs": len(scores), "cuts": cuts, "distances": scores}


@REGISTRY.register("reference.median_stack", "reference", "Median-combine several stills to drop noise or people.",
                   properties={"paths": s_array("Stills"), "out": s_string("Value", )}, required=["paths"], idempotent=False, tags=["reference"])
def reference_median_stack(root, args):
    if np is None:
        raise ToolError("numpy required")
    if len(args["paths"]) < 3:
        raise ToolError("need at least three stills")
    arrs = []
    size = None
    for path in args["paths"]:
        image = _img(root, path).convert("RGB")
        size = size or image.size
        arrs.append(np.asarray(image.resize(size), dtype=np.float64))
    stacked = np.median(np.stack(arrs), axis=0).astype(np.uint8)
    from PIL import Image as PILImage
    return _save(PILImage.fromarray(stacked, "RGB"), resolve(root, args.get("out") or "build/mcp/work/reference/median.png", allow_dir=False))


@REGISTRY.register("reference.zoom_crop", "reference", "Center crop a fraction of the frame (0.5 = 50% zoom).",
                   properties={"path": s_string("Image"), "zoom": s_number("Value", minimum=0.1, maximum=1, default=0.5), "out": s_string("Value", )},
                   required=["path"], idempotent=False, tags=["reference"])
def reference_zoom_crop(root, args):
    image = _img(root, args["path"]).convert("RGB")
    zoom = args.get("zoom", 0.5)
    width = int(image.width * zoom)
    height = int(image.height * zoom)
    left = (image.width - width) // 2
    top = (image.height - height) // 2
    return _save(image.crop((left, top, left + width, top + height)),
                 resolve(root, args.get("out") or "build/mcp/work/reference/zoom.png", allow_dir=False))


@REGISTRY.register("reference.stills_report", "reference", "Metadata table for a folder of stills.",
                   properties={"dir": s_string("Stills dir"), "glob": s_string("Value", default="*.png"), "max": s_int("Value", minimum=1, maximum=400, default=100)},
                   required=["dir"], read_only=True, tags=["reference"])
def reference_stills_report(root, args):
    base = resolve(root, args["dir"], must_exist=True)
    files = sorted(f for f in base.glob(args.get("glob") or "*.png") if f.is_file())[:args.get("max", 100)]
    rows = []
    for f in files:
        image = _img(root, rel(root, f))
        rows.append({"file": f.name, "size": list(image.size), "mode": image.mode, "bytes": f.stat().st_size})
    sizes = {tuple(r["size"]) for r in rows}
    return {"count": len(rows), "unique_sizes": [list(s) for s in sizes], "rows": rows}


@REGISTRY.register("reference.color_distance", "reference", "RGB distance between the mean colors of two images.",
                   properties={"a": s_string("Image A"), "b": s_string("Image B")}, required=["a", "b"], read_only=True, tags=["reference"])
def reference_color_distance(root, args):
    if np is None:
        raise ToolError("numpy required")
    ma = np.asarray(_img(root, args["a"]).convert("RGB"), dtype=np.float64).mean(axis=(0, 1))
    mb = np.asarray(_img(root, args["b"]).convert("RGB"), dtype=np.float64).mean(axis=(0, 1))
    return {"distance": round(float(np.linalg.norm(ma - mb)), 3), "a": [round(v, 1) for v in ma], "b": [round(v, 1) for v in mb]}


@REGISTRY.register("reference.edge_density", "reference", "Fraction of strong-gradient pixels, a proxy for busyness.",
                   properties={"path": s_string("Image"), "threshold": s_int("Value", minimum=1, maximum=200, default=40)},
                   required=["path"], read_only=True, tags=["reference"])
def reference_edge_density(root, args):
    if np is None:
        raise ToolError("numpy required")
    arr = _gray(root, args["path"])
    gx = np.abs(np.diff(arr, axis=1))
    gy = np.abs(np.diff(arr, axis=0))
    strong = (gx > args.get("threshold", 40)).mean() + (gy > args.get("threshold", 40)).mean()
    return {"edge_density": round(float(strong), 5), "threshold": args.get("threshold", 40)}


@REGISTRY.register("reference.mirror_pair", "reference", "Save side-by-side and 50/50 blend previews of two frames.",
                   properties={"a": s_string("Frame A"), "b": s_string("Frame B"), "out_dir": s_string("Value", default="build/mcp/work/reference/pair")},
                   required=["a", "b"], idempotent=False, tags=["reference"])
def reference_mirror_pair(root, args):
    ia = _img(root, args["a"]).convert("RGB")
    ib = _img(root, args["b"]).convert("RGB").resize(ia.size)
    out_dir = resolve(root, args.get("out_dir") or "build/mcp/work/reference/pair", allow_dir=True)
    out_dir.mkdir(parents=True, exist_ok=True)
    side = Image.new("RGB", (ia.width * 2 + 8, ia.height), (20, 20, 20))
    side.paste(ia, (0, 0))
    side.paste(ib, (ia.width + 8, 0))
    side.save(out_dir / "side_by_side.png")
    blended = Image.blend(ia, ib, 0.5)
    blended.save(out_dir / "blend.png")
    return {"side": rel(root, out_dir / "side_by_side.png"), "blend": rel(root, out_dir / "blend.png")}


@REGISTRY.register("reference.grid_stats", "reference", "Divide a frame into n*m cells and report each mean brightness.",
                   properties={"path": s_string("Image"), "cols": s_int("Value", minimum=1, maximum=16, default=3), "rows": s_int("Value", minimum=1, maximum=16, default=3)},
                   required=["path"], read_only=True, tags=["reference"])
def reference_grid_stats(root, args):
    if np is None:
        raise ToolError("numpy required")
    arr = _gray(root, args["path"])
    h, w = arr.shape
    cells = []
    for r in range(args.get("rows", 3)):
        row = []
        for c in range(args.get("cols", 3)):
            cell = arr[r * h // args.get("rows", 3):(r + 1) * h // args.get("rows", 3),
                       c * w // args.get("cols", 3):(c + 1) * w // args.get("cols", 3)]
            row.append(round(float(cell.mean()), 2))
        cells.append(row)
    return {"cells": cells}


@REGISTRY.register("reference.frame_pair_score", "reference", "Combined similarity score: ssim-like + histogram + mean delta.",
                   properties={"a": s_string("Frame A"), "b": s_string("Frame B")}, required=["a", "b"], read_only=True, tags=["reference"])
def reference_frame_pair_score(root, args):
    from .image_ops import image_ssim, image_compare
    ssim = image_ssim(root, {"a": args["a"], "b": args["b"]})["ssim"]
    compare = image_compare(root, {"a": args["a"], "b": args["b"]})
    hist_score = None
    if np is not None:
        ha, _ = np.histogram(_gray(root, args["a"], (64, 64)), bins=16, range=(0, 256))
        hb, _ = np.histogram(_gray(root, args["b"], (64, 64)), bins=16, range=(0, 256))
        hist_score = round(float(1 - np.abs(ha - hb).sum() / max(1.0, ha.sum() + hb.sum())), 4)
    return {"ssim": ssim, "mean_delta": compare.get("mean_delta"), "exact_ratio": compare.get("exact_ratio"),
            "histogram_score": hist_score, "score": round((ssim + (hist_score or 0)) / 2, 4)}


@REGISTRY.register("reference.sequence_ssim", "reference", "SSIM of every consecutive pair in an ordered still list.",
                   properties={"paths": s_array("Stills"), "max": s_int("Value", minimum=1, maximum=100, default=50)},
                   required=["paths"], read_only=True, tags=["reference"])
def reference_sequence_ssim(root, args):
    from .image_ops import image_ssim
    scores = []
    for i in range(min(len(args["paths"]) - 1, args.get("max", 50))):
        a, b = args["paths"][i], args["paths"][i + 1]
        scores.append({"pair": [Path(a).name, Path(b).name], "ssim": image_ssim(root, {"a": a, "b": b})["ssim"]})
    return {"pairs": len(scores), "scores": scores}


@REGISTRY.register("reference.crop_fraction", "reference", "Crop by fractions of each edge (fractions of width/height).",
                   properties={"path": s_string("Image"), "left": s_number("Value", minimum=0, maximum=0.9, default=0),
                               "top": s_number("Value", minimum=0, maximum=0.9, default=0), "right": s_number("Value", minimum=0, maximum=0.9, default=0),
                               "bottom": s_number("Value", minimum=0, maximum=0.9, default=0), "out": s_string("Value", )},
                   required=["path"], idempotent=False, tags=["reference"])
def reference_crop_fraction(root, args):
    image = _img(root, args["path"]).convert("RGB")
    left = int(image.width * args.get("left", 0))
    top = int(image.height * args.get("top", 0))
    right = image.width - int(image.width * args.get("right", 0))
    bottom = image.height - int(image.height * args.get("bottom", 0))
    if right <= left or bottom <= top:
        raise ToolError("empty crop rect")
    return _save(image.crop((left, top, right, bottom)),
                 resolve(root, args.get("out") or "build/mcp/work/reference/crop.png", allow_dir=False))


@REGISTRY.register("reference.palette_transfer", "reference", "Quantize a target frame to the reference palette.",
                   properties={"reference": s_string("Palette source"), "target": s_string("Frame to remap"), "colors": s_int("Value", minimum=2, maximum=32, default=8),
                               "out": s_string("Value", )}, required=["reference", "target"], idempotent=False, tags=["reference"])
def reference_palette_transfer(root, args):
    ref = _img(root, args["reference"]).convert("RGB")
    target = _img(root, args["target"]).convert("RGB")
    palette_img = ref.resize((64, 64)).quantize(colors=args.get("colors", 8), method=Image.MEDIANCUT)
    mapped = target.quantize(palette=palette_img, dither=Image.FLOYDSTEINBERG).convert("RGB")
    return _save(mapped, resolve(root, args.get("out") or "build/mcp/work/reference/palette_transfer.png", allow_dir=False))
