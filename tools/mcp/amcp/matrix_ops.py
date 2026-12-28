import math
import re
import xml.etree.ElementTree as ET
from pathlib import Path

from .core import REGISTRY, ToolError, rel, resolve, s_array, s_bool, s_int, s_number, s_object, s_string
from .effects_lib import load_all
from .imaging import cv2, hex_color, np, open_image, pil
from .scene_lib import LAYER_TAGS, build_effect_element, find_layer, layers, next_id, parse_scene, resolve_effect_key, save_scene


def _guard(fn):
    def wrapped(root, args):
        try:
            return fn(root, args)
        except ToolError:
            raise
        except Exception as error:
            raise ToolError(str(error)) from error

    return wrapped


def _reg(name, group, summary, fn, properties, required, tags, read_only=False):
    REGISTRY.register(name, group, summary, properties=properties, required=required, tags=tags, read_only=read_only)(_guard(fn))


def _sanitize(value):
    return re.sub(r"[^a-z0-9]+", "_", str(value).lower()).strip("_")


def _load_scene(root, args):
    path = resolve(root, args["path"], must_exist=True, allow_dir=False)
    return path, parse_scene(path)


def _repo_root():
    here = Path(__file__).resolve()
    for parent in here.parents:
        if (parent / "shared" / "assets" / "effects").is_dir():
            return parent
    return here.parents[3]


def _fx_apply(root, args, key, preset):
    path, tree = _load_scene(root, args)
    layer = find_layer(tree.getroot(), args["layer"])
    merged = dict(preset)
    merged.update(args.get("overrides") or {})
    node, effect = build_effect_element(root, key, merged, bool(args.get("hidden", False)))
    layer.append(node)
    changed = save_scene(tree.getroot(), path)
    return {"changed": changed, "effect": effect["id"], "layer": args["layer"]}


def _strength_preset(effect, mode):
    for param in effect.get("params") or []:
        if param.get("type") not in ("float", "int"):
            continue
        default = param.get("default")
        if not isinstance(default, (int, float)):
            continue
        low = param.get("min")
        high = param.get("max")
        if mode == "soft":
            value = low + (default - low) * 0.35 if isinstance(low, (int, float)) else default * 0.35
        else:
            value = default + (high - default) * 0.8 if isinstance(high, (int, float)) else default * 1.8
        if isinstance(low, (int, float)):
            value = max(low, value)
        if isinstance(high, (int, float)):
            value = min(high, value)
        if param.get("type") == "int":
            value = int(round(value))
        return {param["id"]: value}
    return None


def _register_fx():
    rows = load_all(_repo_root())["rows"]
    seen = {}
    props = {"path": s_string("Scene file"), "layer": s_string("Layer id"),
             "overrides": s_object("Parameter overrides by id", default={}), "hidden": s_bool("Add the effect hidden", default=False)}
    for key in sorted(rows):
        effect = rows[key]
        effect_id = effect.get("id") or key
        base = _sanitize(key)
        count = seen.get(base, 0) + 1
        seen[base] = count
        suffix = base if count == 1 else f"{base}_{count}"
        label = effect.get("name") or effect_id

        def make(k=key):
            return lambda root, args: _fx_apply(root, args, k, {})

        _reg(f"fx.apply_{suffix}", "fx", f"Add the {label} effect to a layer with its default parameters.", make(), props, ["path", "layer"], ["fx", "preset", "scene"])
        preset = _strength_preset(effect, "soft")
        if preset:
            def make_soft(k=key, p=preset):
                return lambda root, args: _fx_apply(root, args, k, p)

            _reg(f"fx.soft_{suffix}", "fx", f"Add the {label} effect at a soft strength (first numeric parameter lowered toward its minimum).", make_soft(), props, ["path", "layer"], ["fx", "preset", "scene"])
        preset = _strength_preset(effect, "strong")
        if preset:
            def make_strong(k=key, p=preset):
                return lambda root, args: _fx_apply(root, args, k, p)

            _reg(f"fx.strong_{suffix}", "fx", f"Add the {label} effect at a strong strength (first numeric parameter raised toward its maximum).", make_strong(), props, ["path", "layer"], ["fx", "preset", "scene"])


def _grade_image(image, spec):
    arr = np().asarray(image.convert("RGB")).astype(np().float32)
    if spec.get("gray"):
        gray = arr.mean(axis=2, keepdims=True)
        arr = np().repeat(gray, 3, axis=2)
    if spec.get("sepia"):
        strength = float(spec["sepia"])
        r, g, b = arr[:, :, 0], arr[:, :, 1], arr[:, :, 2]
        sepia = np().stack((r * 0.393 + g * 0.769 + b * 0.189, r * 0.349 + g * 0.686 + b * 0.135, r * 0.272 + g * 0.534 + b * 0.131), axis=2)
        arr = arr * (1 - strength) + sepia * strength
    tint = spec.get("tint")
    if tint:
        arr = arr * np().array(tint, dtype=np().float32)
    arr = arr * float(spec.get("brightness", 1.0))
    contrast = float(spec.get("contrast", 1.0))
    if contrast != 1.0:
        mean = arr.mean()
        arr = (arr - mean) * contrast + mean
    color = float(spec.get("color", 1.0))
    if color != 1.0:
        gray = arr.mean(axis=2, keepdims=True)
        arr = gray + (arr - gray) * color
    out = pil()[0].fromarray(np().clip(arr, 0, 255).astype(np().uint8))
    sharpness = float(spec.get("sharpness", 1.0))
    _, _, _, filters, ops = pil()
    if sharpness > 1.0:
        out = out.filter(filters.UnsharpMask(radius=2, percent=int((sharpness - 1) * 150), threshold=0))
    elif sharpness < 1.0:
        out = pil()[0].blend(out.filter(filters.GaussianBlur(2)), out, sharpness)
    if spec.get("invert"):
        out = ops.invert(out)
    return out


def _soften(spec):
    soft = dict(spec)
    for key in ("brightness", "contrast", "color", "sharpness"):
        if key in soft:
            soft[key] = 1.0 + (float(soft[key]) - 1.0) * 0.45
    if "sepia" in soft:
        soft["sepia"] = float(soft["sepia"]) * 0.5
    if "tint" in soft:
        soft["tint"] = [1.0 + (float(v) - 1.0) * 0.45 for v in soft["tint"]]
    return soft


def _amplify(spec):
    big = dict(spec)
    for key in ("brightness", "contrast", "color", "sharpness"):
        if key in big:
            big[key] = 1.0 + (float(big[key]) - 1.0) * 1.7
    if "sepia" in big:
        big["sepia"] = min(1.0, float(big["sepia"]) * 1.5)
    return big


GRADES = [
    ("vivid", {"color": 1.35, "contrast": 1.12, "sharpness": 1.25}),
    ("faded", {"brightness": 1.12, "contrast": 0.82, "color": 0.7}),
    ("mono", {"gray": True, "contrast": 1.08}),
    ("noir", {"gray": True, "contrast": 1.35, "brightness": 0.94}),
    ("chrome", {"gray": True, "contrast": 1.2, "sharpness": 1.4}),
    ("sepia", {"sepia": 0.85}),
    ("vintage", {"sepia": 0.55, "brightness": 1.08, "contrast": 0.88, "color": 0.85}),
    ("warm", {"sepia": 0.35, "brightness": 1.05, "tint": [1.08, 1.0, 0.9]}),
    ("cool", {"tint": [0.9, 1.0, 1.12], "contrast": 1.05}),
    ("soft", {"contrast": 0.85, "brightness": 1.06, "sharpness": 0.7}),
    ("punchy", {"contrast": 1.3, "color": 1.25, "sharpness": 1.4}),
    ("pastel", {"color": 0.6, "brightness": 1.15, "contrast": 0.9}),
    ("neon", {"color": 1.6, "contrast": 1.25, "sharpness": 1.5}),
    ("muted", {"color": 0.75, "contrast": 0.95}),
    ("bright", {"brightness": 1.25, "contrast": 1.05}),
    ("dark", {"brightness": 0.7, "contrast": 1.1}),
    ("dreamy", {"sharpness": 0.4, "brightness": 1.1, "contrast": 0.92}),
    ("harsh", {"contrast": 1.45, "sharpness": 1.3}),
    ("invert", {"invert": True}),
    ("invert_vivid", {"invert": True, "color": 1.3, "contrast": 1.15}),
    ("golden", {"sepia": 0.45, "tint": [1.12, 1.02, 0.82], "brightness": 1.06}),
    ("forest", {"tint": [0.92, 1.08, 0.88], "color": 1.15}),
    ("dusk", {"tint": [1.05, 0.9, 1.05], "brightness": 0.92, "contrast": 1.08}),
    ("bleach", {"brightness": 1.18, "contrast": 0.72, "color": 0.55}),
]


def _grade_apply(root, args, spec):
    source = resolve(root, args["path"], must_exist=True, allow_dir=False)
    image = _grade_image(open_image(source), spec)
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    image.save(target)
    return {"path": rel(root, target), "width": image.width, "height": image.height, "bytes": target.stat().st_size}


def _register_grades():
    props = {"path": s_string("Source image"), "out": s_string("Output image")}
    for name, spec in GRADES:
        for suffix, variant in (("", spec), ("_soft", _soften(spec)), ("_max", _amplify(spec))):
            def make(s=variant):
                return lambda root, args: _grade_apply(root, args, s)

            _reg(f"grade.{name}{suffix}", "grade", f"Apply the {name} colour grade{suffix.replace('_', ' ')} to an image.", make(), props, ["path", "out"], ["grade", "preset", "image"])


def _img_apply(root, args, op):
    source = resolve(root, args["path"], must_exist=True, allow_dir=False)
    image = open_image(source).convert("RGB")
    _, _, _, filters, ops = pil()
    kind, value = op
    if kind == "blur":
        image = image.filter(filters.GaussianBlur(value))
    elif kind == "posterize":
        image = ops.posterize(image, value)
    elif kind == "solarize":
        image = ops.solarize(image, value)
    elif kind == "autocontrast":
        image = ops.autocontrast(image, cutoff=value)
    elif kind == "equalize":
        image = ops.equalize(image)
    elif kind == "rotate":
        image = image.rotate(value, expand=True, fillcolor=(0, 0, 0))
    elif kind == "flip_h":
        image = image.transpose(pil()[0].FLIP_LEFT_RIGHT)
    elif kind == "flip_v":
        image = image.transpose(pil()[0].FLIP_TOP_BOTTOM)
    elif kind == "resize_w":
        height = max(1, round(image.height * value / image.width))
        image = image.resize((value, height))
    elif kind == "channel":
        arr = np().asarray(image)
        keep = np().zeros_like(arr)
        keep[:, :, value] = arr[:, :, value]
        image = pil()[0].fromarray(keep)
    elif kind == "swap":
        arr = np().asarray(image)
        image = pil()[0].fromarray(arr[:, :, list(value)])
    elif kind == "brightness":
        arr = (np().asarray(image).astype(np().float32) * value)
        image = pil()[0].fromarray(np().clip(arr, 0, 255).astype(np().uint8))
    elif kind == "contrast":
        arr = np().asarray(image).astype(np().float32)
        arr = (arr - arr.mean()) * value + arr.mean()
        image = pil()[0].fromarray(np().clip(arr, 0, 255).astype(np().uint8))
    elif kind == "saturation":
        arr = np().asarray(image).astype(np().float32)
        gray = arr.mean(axis=2, keepdims=True)
        image = pil()[0].fromarray(np().clip(gray + (arr - gray) * value, 0, 255).astype(np().uint8))
    elif kind == "gamma":
        arr = np().asarray(image).astype(np().float32) / 255.0
        image = pil()[0].fromarray(np().clip((arr ** value) * 255, 0, 255).astype(np().uint8))
    elif kind == "hue":
        engine = cv2()
        arr = engine.cvtColor(np().asarray(image), engine.COLOR_RGB2BGR)
        hsv = engine.cvtColor(arr, engine.COLOR_BGR2HSV).astype(np().int16)
        hsv[:, :, 0] = (hsv[:, :, 0] + int(value) // 2) % 180
        image = pil()[0].fromarray(engine.cvtColor(hsv.astype(np().uint8), engine.COLOR_HSV2RGB))
    elif kind == "sharpen":
        image = image.filter(filters.UnsharpMask(radius=2, percent=int((value - 1) * 150), threshold=0))
    elif kind == "edges":
        image = image.filter(filters.FIND_EDGES)
    elif kind == "emboss":
        image = image.filter(filters.EMBOSS)
    elif kind == "contour":
        image = image.filter(filters.CONTOUR)
    elif kind == "smooth":
        image = image.filter(filters.SMOOTH)
    elif kind == "detail":
        image = image.filter(filters.DETAIL)
    elif kind == "gray":
        image = ops.grayscale(image).convert("RGB")
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    image.save(target)
    return {"path": rel(root, target), "width": image.width, "height": image.height, "bytes": target.stat().st_size}


IMG_OPS = []
for radius in (1, 2, 4, 8, 16):
    IMG_OPS.append((f"blur_{radius}", ("blur", radius), f"Gaussian blur with radius {radius}."))
for bits in (2, 3, 4, 5, 6):
    IMG_OPS.append((f"posterize_{bits}", ("posterize", bits), f"Posterize to {bits} bits per channel."))
for threshold in (64, 128, 192):
    IMG_OPS.append((f"solarize_{threshold}", ("solarize", threshold), f"Solarize above level {threshold}."))
for cutoff in (0, 1, 5):
    IMG_OPS.append((f"autocontrast_{cutoff}", ("autocontrast", cutoff), f"Autocontrast with cutoff {cutoff}."))
for angle in (-90, -45, 45, 90, 180):
    IMG_OPS.append((f"rotate_{'m' if angle < 0 else ''}{abs(angle)}", ("rotate", angle), f"Rotate by {angle} degrees."))
for width in (160, 320, 640, 1280):
    IMG_OPS.append((f"resize_w{width}", ("resize_w", width), f"Resize to width {width}."))
for name, channel in (("red", 0), ("green", 1), ("blue", 2)):
    IMG_OPS.append((f"channel_{name}", ("channel", channel), f"Keep only the {name} channel."))
for name, perm in (("rgb_rbg", (0, 2, 1)), ("rgb_gbr", (1, 2, 0)), ("rgb_brg", (2, 0, 1)), ("rgb_bgr", (2, 1, 0)), ("rgb_grb", (1, 0, 2))):
    IMG_OPS.append((f"swap_{name}", ("swap", perm), f"Swap channels: {name}."))
for factor in (0.5, 0.75, 1.25, 1.5, 2.0):
    IMG_OPS.append((f"brightness_{int(factor * 100)}", ("brightness", factor), f"Multiply brightness by {factor}."))
for factor in (0.6, 0.8, 1.25, 1.5, 1.8):
    IMG_OPS.append((f"contrast_{int(factor * 100)}", ("contrast", factor), f"Scale contrast by {factor}."))
for factor in (0.0, 0.5, 1.5, 2.0):
    IMG_OPS.append((f"saturation_{int(factor * 100)}", ("saturation", factor), f"Scale saturation by {factor}."))
for gamma in (0.5, 0.8, 1.25, 2.0):
    IMG_OPS.append((f"gamma_{int(gamma * 100)}", ("gamma", gamma), f"Apply gamma {gamma}."))
for degrees in (45, 90, 180, 270):
    IMG_OPS.append((f"hue_{degrees}", ("hue", degrees), f"Shift hue by {degrees} degrees."))
for factor in (1.5, 2.5, 4.0):
    IMG_OPS.append((f"sharpen_{int(factor * 10)}", ("sharpen", factor), f"Sharpen with strength {factor}."))
IMG_OPS += [
    ("flip_horizontal", ("flip_h", None), "Mirror the image horizontally."),
    ("flip_vertical", ("flip_v", None), "Mirror the image vertically."),
    ("equalize", ("equalize", None), "Equalize the histogram."),
    ("find_edges", ("edges", None), "Find edges (white on black)."),
    ("emboss", ("emboss", None), "Emboss effect."),
    ("contour", ("contour", None), "Contour effect."),
    ("smooth", ("smooth", None), "Smooth the image."),
    ("detail", ("detail", None), "Detail enhancement filter."),
    ("grayscale", ("gray", None), "Convert to grayscale."),
]


def _register_img():
    props = {"path": s_string("Source image"), "out": s_string("Output image")}
    for name, op, summary in IMG_OPS:
        def make(o=op):
            return lambda root, args: _img_apply(root, args, o)

        _reg(f"img.{name}", "img", summary, make(), props, ["path", "out"], ["image", "preset"])


def _all_layers(root_el):
    return [el for el in root_el.iter() if el.tag in LAYER_TAGS]


def _batch_flag(root, args, attr, value):
    path, tree = _load_scene(root, args)
    targets = _all_layers(tree.getroot())
    changed = 0
    for layer in targets:
        if value:
            if layer.get(attr) != "true":
                layer.set(attr, "true")
                changed += 1
        elif attr in layer.attrib:
            layer.attrib.pop(attr)
            changed += 1
    save_scene(tree.getroot(), path)
    return {"layers": len(targets), "changed": changed, "attr": attr, "value": value}


def _batch_opacity(root, args, value):
    path, tree = _load_scene(root, args)
    targets = _all_layers(tree.getroot())
    changed = 0
    skipped = 0
    for layer in targets:
        transform = layer.find("transform")
        if transform is None:
            transform = ET.SubElement(layer, "transform")
            layer.remove(transform)
            layer.insert(0, transform)
        node = transform.find("opacity")
        if node is not None and node.findall("kf"):
            skipped += 1
            continue
        if node is None:
            node = ET.SubElement(transform, "opacity", {"type": "float"})
        node.set("value", str(value))
        changed += 1
    save_scene(tree.getroot(), path)
    return {"layers": len(targets), "changed": changed, "skipped_keyframed": skipped, "opacity": value}


def _batch_reorder(root, args, mode):
    path, tree = _load_scene(root, args)
    scene_root = tree.getroot()
    children = list(scene_root)
    positions = [i for i, child in enumerate(children) if child.tag in LAYER_TAGS]
    layer_els = [children[i] for i in positions]
    if mode == "reverse":
        ordered = list(reversed(layer_els))
    elif mode == "by_start":
        ordered = sorted(layer_els, key=lambda el: float(el.get("startTime", "0") or 0))
    else:
        seed = int(args.get("seed", 1))
        ordered = list(layer_els)
        state = seed

        def rnd(mod):
            nonlocal state
            state = (state * 1103515245 + 12345) % (2 ** 31)
            return state % mod

        for i in range(len(ordered) - 1, 0, -1):
            j = rnd(i + 1)
            ordered[i], ordered[j] = ordered[j], ordered[i]
    for pos, el in zip(positions, ordered):
        scene_root.remove(el)
    for pos, el in zip(positions, ordered):
        scene_root.insert(pos, el)
    save_scene(scene_root, path)
    return {"layers": len(ordered), "mode": mode}


def _register_batch():
    path_prop = {"path": s_string("Scene file")}
    for name, attr, value in (
            ("hide_all_layers", "hidden", True), ("show_all_layers", "hidden", False),
            ("lock_all_layers", "locked", True), ("unlock_all_layers", "locked", False)):
        def make(a=attr, v=value):
            return lambda root, args: _batch_flag(root, args, a, v)

        _reg(f"batch.{name}", "batch", f"Set {attr}={str(value).lower()} on every layer in the scene.", make(), path_prop, ["path"], ["batch", "scene", "preset"])
    for pct in (0, 25, 50, 75, 100):
        def make(v=pct / 100.0):
            return lambda root, args: _batch_opacity(root, args, v)

        _reg(f"batch.set_all_opacity_{pct}", "batch", f"Set every layer's opacity to {pct}% (keyframed opacity layers are skipped).", make(), path_prop, ["path"], ["batch", "scene", "preset"])
    from .scene_ops2 import scene_align_layers, scene_distribute_layers

    align_props = {"path": s_string("Scene file"), "layers": s_array("Layer ids", items=s_string("Layer id")), "start": s_number("Distribute start", default=0), "end": s_number("Distribute end")}
    for name, axis, mode in (("align_left", "x", "min"), ("align_right", "x", "max"), ("align_center_x", "x", "mean"),
                             ("align_top", "y", "min"), ("align_bottom", "y", "max"), ("align_center_y", "y", "mean")):
        def make(ax=axis, md=mode):
            return lambda root, args: scene_align_layers(root, {"path": args["path"], "layers": args.get("layers") or [], "axis": ax, "mode": md})

        _reg(f"batch.{name}", "batch", f"Align the given layers: {name.replace('_', ' ')}.", make(), align_props, ["path", "layers"], ["batch", "scene", "preset"])
    for name, axis in (("distribute_horizontal", "x"), ("distribute_vertical", "y")):
        def make(ax=axis):
            return lambda root, args: scene_distribute_layers(root, {"path": args["path"], "layers": args.get("layers") or [], "axis": ax, "start": args.get("start", 0), "end": args.get("end", 0)})

        _reg(f"batch.{name}", "batch", f"Spread the given layers evenly along the {name.split('_')[1]} axis between start and end.", make(), align_props, ["path", "layers", "end"], ["batch", "scene", "preset"])
    reorder_props = {"path": s_string("Scene file"), "seed": s_int("Shuffle seed", minimum=1, default=1)}
    for name, mode in (("reverse_layers", "reverse"), ("sort_layers_by_start", "by_start"), ("shuffle_layers", "shuffle")):
        def make(m=mode):
            return lambda root, args: _batch_reorder(root, args, m)

        _reg(f"batch.{name}", "batch", f"Reorder top-level layers: {name.replace('_', ' ')}.", make(), reorder_props, ["path"], ["batch", "scene"])


def _text_preset(root, args, spec):
    path, tree = _load_scene(root, args)
    scene_root = tree.getroot()
    width = float(scene_root.get("width", "1080") or 1080)
    height = float(scene_root.get("height", "1920") or 1920)
    total = float(scene_root.get("totalTime", "3000") or 3000)
    start = int(args.get("start_ms", 0))
    end = int(args.get("end_ms", 0)) or int(total)
    pos_name, size_name, theme = spec
    frac = {"center": (0.5, 0.5), "top": (0.5, 0.12), "bottom": (0.5, 0.88), "lower_third": (0.5, 0.72)}[pos_name]
    size_frac = {"small": 0.045, "title": 0.09, "huge": 0.16}[size_name]
    colors = {"white": "#ffffffff", "black": "#ff000000", "accent": "#ff4ec2c2", "warning": "#ffffb020"}
    layer = ET.Element("text", {"id": next_id(scene_root), "label": "Preset text", "startTime": str(start), "endTime": str(end),
                                "size": str(max(8, round(min(width, height) * size_frac)))})
    transform = ET.SubElement(layer, "transform")
    ET.SubElement(transform, "location", {"value": f"{width * frac[0]:g},{height * frac[1]:g},0"})
    ET.SubElement(layer, "fillColor", {"value": colors[theme]})
    content = ET.SubElement(layer, "content")
    content.text = args.get("text") or "Your text"
    scene_root.append(layer)
    changed = save_scene(scene_root, path)
    return {"changed": changed, "layer": layer.get("id"), "preset": "_".join(spec)}


def _register_text():
    props = {"path": s_string("Scene file"), "text": s_string("Text content", default="Your text"),
             "start_ms": s_int("Start in milliseconds", minimum=0, default=0), "end_ms": s_int("End in milliseconds (0 = scene end)", minimum=0, default=0)}
    for pos in ("center", "top", "bottom", "lower_third"):
        for size_name in ("small", "title", "huge"):
            for theme in ("white", "black", "accent", "warning"):
                spec = (pos, size_name, theme)

                def make(s=spec):
                    return lambda root, args: _text_preset(root, args, s)

                _reg(f"text.add_{pos}_{size_name}_{theme}", "text", f"Add a {size_name} text layer at the {pos.replace('_', ' ')} in {theme}.", make(), props, ["path"], ["text", "preset", "scene"])


def _register_export_presets():
    from .export_ops import export_scene_frames, export_scene_video

    props = {"path": s_string("Scene XML file"), "out": s_string("Output path"),
             "start_ms": s_int("Range start in milliseconds", minimum=0, default=0),
             "end_ms": s_int("Range end in milliseconds (0 = project end)", minimum=0, default=0),
             "workers": s_int("Parallel render workers (0 = auto)", minimum=0, maximum=16, default=0)}
    for fmt in ("mp4", "gif"):
        for side in (240, 360, 480, 720, 1080):
            for fps in (12, 24, 30, 60):
                preset = {"format": fmt, "fps": fps, "max_side": side}

                def make(p=preset):
                    def handler(root, args):
                        merged = dict(p)
                        merged.update({k: args[k] for k in ("path", "out", "start_ms", "end_ms", "workers") if args.get(k) not in (None, "")})
                        return export_scene_video(root, merged)

                    return handler

                _reg(f"export.preset_{fmt}_{side}p{fps}", "export", f"Export the scene as {fmt.upper()} at {fps} fps with the longest side {side}px (preset).", make(), props, ["path", "out"], ["export", "preset", "scene"])
    for side in (360, 720):
        for fps in (12, 24, 30, 60):
            preset = {"fps": fps, "max_side": side}

            def make(p=preset):
                def handler(root, args):
                    merged = dict(p)
                    merged.update({k: args[k] for k in ("path", "out", "start_ms", "end_ms", "workers") if args.get(k) not in (None, "")})
                    return export_scene_frames(root, merged)

                return handler

            _reg(f"export.frames_preset_{side}p{fps}", "export", f"Export the scene as a PNG frame sequence at {fps} fps, longest side {side}px (preset).", make(), props, ["path", "out"], ["export", "preset", "scene", "frames"])



def _anim_preset(root, args, kind, duration_ms):
    from .scene_ops2 import scene_ramp_property, scene_wave_property

    path, tree = _load_scene(root, args)
    layer = find_layer(tree.getroot(), args["layer"])
    start_ms = int(args.get("start_ms", -1))
    if start_ms < 0:
        start_ms = int(float(layer.get("startTime", "0") or 0))
    t0 = start_ms / 1000.0
    t1 = t0 + duration_ms / 1000.0
    base = {"path": args["path"], "layer": args["layer"]}
    if kind == "fade_in":
        result = scene_ramp_property(root, {**base, "name": "opacity", "a": 0.0, "b": 1.0, "t0": t0, "t1": t1, "steps": 8})
    elif kind == "fade_out":
        result = scene_ramp_property(root, {**base, "name": "opacity", "a": 1.0, "b": 0.0, "t0": t0, "t1": t1, "steps": 8})
    elif kind == "spin_cw":
        result = scene_ramp_property(root, {**base, "name": "rotation", "a": 0.0, "b": 360.0, "t0": t0, "t1": t1, "steps": 16})
    elif kind == "spin_ccw":
        result = scene_ramp_property(root, {**base, "name": "rotation", "a": 0.0, "b": -360.0, "t0": t0, "t1": t1, "steps": 16})
    elif kind == "sway":
        result = scene_wave_property(root, {**base, "name": "rotation", "center": 0.0, "amplitude": 15.0, "period": duration_ms / 1000.0, "wave": "sine", "t0": t0, "t1": t1, "samples": 24})
    elif kind == "wiggle":
        result = scene_wave_property(root, {**base, "name": "rotation", "center": 0.0, "amplitude": 5.0, "period": 0.3, "wave": "sine", "t0": t0, "t1": t1, "samples": 32})
    elif kind == "pulse_opacity":
        result = scene_wave_property(root, {**base, "name": "opacity", "center": 0.75, "amplitude": 0.25, "period": duration_ms / 1000.0, "wave": "sine", "t0": t0, "t1": t1, "samples": 24})
    else:
        result = scene_wave_property(root, {**base, "name": "opacity", "center": 0.5, "amplitude": 0.5, "period": duration_ms / 1000.0, "wave": "square", "t0": t0, "t1": t1, "samples": 24})
    result = dict(result)
    result["preset"] = kind
    return result


def _register_anim():
    props = {"path": s_string("Scene file"), "layer": s_string("Layer id"),
             "start_ms": s_int("Animation start in milliseconds (-1 = layer start)", minimum=-1, default=-1)}
    kinds = ["fade_in", "fade_out", "spin_cw", "spin_ccw", "sway", "wiggle", "pulse_opacity", "blink_opacity"]
    for kind in kinds:
        for duration in (500, 1000, 2000):
            def make(k=kind, d=duration):
                return lambda root, args: _anim_preset(root, args, k, d)

            _reg(f"anim.{kind}_{duration}ms", "anim", f"Apply the {kind.replace('_', ' ')} animation preset over {duration} ms.", make(), props, ["path", "layer"], ["anim", "preset", "scene"])


def _video_preset(root, args, mode, param):
    source = resolve(root, args["path"], must_exist=True, allow_dir=False)
    engine = cv2()
    cap = engine.VideoCapture(str(source))
    if not cap.isOpened():
        raise ToolError("cannot open video")
    try:
        src_fps = cap.get(engine.CAP_PROP_FPS) or 30.0
        width = int(cap.get(engine.CAP_PROP_FRAME_WIDTH))
        height = int(cap.get(engine.CAP_PROP_FRAME_HEIGHT))
        target = resolve(root, args["out"])
        target.parent.mkdir(parents=True, exist_ok=True)
        if mode == "resize":
            scale = min(1.0, param / max(width, height, 1))
            out_w = max(2, int(width * scale) // 2 * 2)
            out_h = max(2, int(height * scale) // 2 * 2)
            out_fps = src_fps
        elif mode == "fps":
            out_w, out_h, out_fps = width, height, float(param)
        else:
            out_w, out_h, out_fps = width, height, src_fps
        writer = engine.VideoWriter(str(target), engine.VideoWriter_fourcc(*"mp4v"), float(out_fps), (out_w, out_h))
        if not writer.isOpened():
            raise ToolError("cannot open mp4 encoder")
        written = 0
        index = 0
        next_time = 0.0
        try:
            while True:
                ok, frame = cap.read()
                if not ok or frame is None:
                    break
                if mode == "fps":
                    if index / src_fps < next_time - 1e-6:
                        index += 1
                        continue
                    next_time += 1.0 / out_fps
                if mode == "resize":
                    frame = engine.resize(frame, (out_w, out_h))
                elif mode == "gray":
                    frame = engine.cvtColor(engine.cvtColor(frame, engine.COLOR_BGR2GRAY), engine.COLOR_GRAY2BGR)
                writer.write(frame)
                written += 1
                index += 1
        finally:
            writer.release()
        if written == 0:
            raise ToolError("no frames decoded")
        return {"path": rel(root, target), "frames": written, "width": out_w, "height": out_h, "fps": out_fps, "bytes": target.stat().st_size}
    finally:
        cap.release()


def _register_media():
    props = {"path": s_string("Source video"), "out": s_string("Output MP4")}
    for side in (360, 480, 720, 1080):
        def make(s=side):
            return lambda root, args: _video_preset(root, args, "resize", s)

        _reg(f"media.video_fit_{side}p", "media", f"Resize a video so its longest side is {side}px, keeping the aspect ratio.", make(), props, ["path", "out"], ["media", "preset", "video"])
    for fps in (12, 24, 30):
        def make(f=fps):
            return lambda root, args: _video_preset(root, args, "fps", f)

        _reg(f"media.video_fps_{fps}", "media", f"Resample a video to {fps} fps by dropping or repeating frames.", make(), props, ["path", "out"], ["media", "preset", "video"])

    def gray(root, args):
        return _video_preset(root, args, "gray", None)

    _reg("media.video_grayscale", "media", "Convert a video to grayscale.", gray, props, ["path", "out"], ["media", "preset", "video"])


def _static_number(layer, tag):
    transform = layer.find("transform")
    if transform is None:
        return None
    node = transform.find(tag)
    if node is None or node.findall("kf"):
        return None
    try:
        return [float(part) for part in str(node.get("value", "")).replace(",", " ").split()]
    except ValueError:
        return None


def _qa_scan(root, args, rule):
    path, tree = _load_scene(root, args)
    scene_root = tree.getroot()
    all_layers = _all_layers(scene_root)
    issues = []

    def label(layer):
        return layer.get("label") or layer.get("id") or layer.tag

    if rule == "hidden_layers":
        issues = [label(l) for l in all_layers if l.get("hidden") == "true"]
    elif rule == "locked_layers":
        issues = [label(l) for l in all_layers if l.get("locked") == "true"]
    elif rule == "unnamed_layers":
        issues = [f"{l.tag} id={l.get('id')}" for l in all_layers if not (l.get("label") or "").strip()]
    elif rule == "instant_layers":
        for l in all_layers:
            try:
                if float(l.get("endTime", "0") or 0) <= float(l.get("startTime", "0") or 0):
                    issues.append(label(l))
            except ValueError:
                pass
    elif rule == "negative_times":
        issues = [label(l) for l in all_layers if float(l.get("startTime", "0") or 0) < 0]
    elif rule == "opacity_out_of_range":
        for l in all_layers:
            vals = _static_number(l, "opacity")
            if vals and (vals[0] < 0 or vals[0] > 1.001):
                issues.append(f"{label(l)} opacity={vals[0]}")
    elif rule == "missing_fill":
        issues = [label(l) for l in all_layers if l.tag == "shape" and l.get("fillType", "color") == "color" and l.find("fillColor") is None]
    elif rule == "unknown_effects":
        for el in scene_root.iter("effect"):
            eid = el.get("id") or ""
            if resolve_effect_key(root, eid) is None:
                issues.append(eid)
    elif rule == "duplicate_ids":
        seen = {}
        for el in scene_root.iter():
            value = el.get("id")
            if value:
                seen[value] = seen.get(value, 0) + 1
        issues = [f"{k} x{v}" for k, v in sorted(seen.items()) if v > 1]
    elif rule == "missing_media_files":
        for el in scene_root.iter():
            for attr in ("fillImage", "src", "uri"):
                uri = el.get(attr)
                if uri and not uri.startswith(("http:", "https:", "content:")) and not resolve(root, uri).exists():
                    issues.append(uri)
    elif rule == "text_no_content":
        issues = [label(l) for l in all_layers if l.tag == "text" and not (l.findtext("content") or "").strip()]
    elif rule == "zero_size_shapes":
        for l in all_layers:
            if l.tag != "shape":
                continue
            for prop in l.findall("property"):
                if prop.get("name") == "size":
                    try:
                        vals = [float(part) for part in str(prop.get("value", "")).replace(",", " ").split()]
                    except ValueError:
                        vals = []
                    if vals and min(vals) <= 0:
                        issues.append(label(l))
    elif rule == "too_many_layers":
        if len(all_layers) > 300:
            issues = [f"{len(all_layers)} layers (over 300)"]
    elif rule == "no_audio_layers":
        if not any(l.tag == "audio" for l in all_layers):
            issues = ["scene has no audio layer"]
    elif rule == "no_camera_layer":
        if not any(l.kind if hasattr(l, "kind") else l.get("kind") == "camera" for l in all_layers) and not any(el.tag == "camera" for el in all_layers):
            issues = ["scene has no camera layer"]
    elif rule == "transparent_background":
        bg = scene_root.get("bgcolor", "")
        if not bg or bg.lower().startswith("#00"):
            issues = [f"bgcolor={bg or '(unset)'}"]
    elif rule == "missing_dimensions":
        for field in ("width", "height", "fps"):
            if not scene_root.get(field):
                issues.append(f"missing {field}")
    elif rule == "bad_fps":
        try:
            fps = float(scene_root.get("fps", "30") or 30)
            if fps < 1 or fps > 240:
                issues = [f"fps={fps}"]
        except ValueError:
            issues = [f"fps={scene_root.get('fps')}"]
    elif rule == "many_keyframes":
        for el in scene_root.iter():
            count = len(el.findall("kf"))
            if count > 200:
                issues.append(f"{el.tag} has {count} keyframes")
    elif rule == "unsorted_keyframes":
        for el in scene_root.iter():
            times = []
            for kf in el.findall("kf"):
                try:
                    times.append(float(kf.get("t", "0")))
                except ValueError:
                    pass
            if times != sorted(times):
                issues.append(f"{el.tag} keyframes out of order")
    elif rule == "offscreen_layers":
        width = float(scene_root.get("width", "1080") or 1080)
        height = float(scene_root.get("height", "1920") or 1920)
        for l in all_layers:
            vals = _static_number(l, "location")
            if vals and len(vals) >= 2 and not (-width <= vals[0] <= width * 2 and -height <= vals[1] <= height * 2):
                issues.append(f"{label(l)} at {vals[0]},{vals[1]}")
    elif rule == "audio_no_source":
        issues = [label(l) for l in all_layers if l.tag == "audio" and not l.get("src")]
    elif rule == "no_transform":
        issues = [label(l) for l in all_layers if l.tag in ("shape", "text", "drawing") and l.find("transform") is None]
    elif rule == "short_layers":
        for l in all_layers:
            try:
                if 0 < float(l.get("endTime", "0") or 0) - float(l.get("startTime", "0") or 0) < 100:
                    issues.append(label(l))
            except ValueError:
                pass
    return {"rule": rule, "count": len(issues), "issues": issues[:50]}


QA_RULES = ["hidden_layers", "locked_layers", "unnamed_layers", "instant_layers", "negative_times", "opacity_out_of_range",
            "missing_fill", "unknown_effects", "duplicate_ids", "missing_media_files", "text_no_content", "zero_size_shapes",
            "too_many_layers", "no_audio_layers", "no_camera_layer", "transparent_background", "missing_dimensions", "bad_fps",
            "many_keyframes", "unsorted_keyframes", "offscreen_layers", "audio_no_source", "no_transform", "short_layers"]


def _register_qa():
    props = {"path": s_string("Scene file")}
    for rule in QA_RULES:
        def make(r=rule):
            return lambda root, args: _qa_scan(root, args, r)

        _reg(f"qa.check_{rule}", "qa", f"Scan the scene for {rule.replace('_', ' ')} problems.", make(), props, ["path"], ["qa", "scene", "check"], read_only=True)


def _template_scene(root, args, spec):
    (width, height), bg, fps = spec
    target = resolve(root, args["out"], allow_dir=False)
    target.parent.mkdir(parents=True, exist_ok=True)
    text = ET.Element("text", {"id": "2", "label": "Title", "startTime": "0", "endTime": "3000",
                               "size": str(max(12, round(min(width, height) * 0.09)))})
    transform = ET.SubElement(text, "transform")
    ET.SubElement(transform, "location", {"value": f"{width // 2},{height // 2},0"})
    ET.SubElement(text, "fillColor", {"value": "#ffffffff"})
    content = ET.SubElement(text, "content")
    content.text = args.get("text") or "Your text"
    scene_root = ET.Element("scene", {"id": "1", "width": str(width), "height": str(height), "fps": str(fps),
                                      "totalTime": "3000", "bgcolor": bg[1], "label": args.get("title") or "Untitled"})
    scene_root.append(text)
    tree = ET.ElementTree(scene_root)
    ET.indent(tree, space="  ")
    target.write_text(ET.tostring(scene_root, encoding="unicode"), encoding="utf-8")
    return {"path": rel(root, target), "width": width, "height": height, "fps": fps, "background": bg[0], "bytes": target.stat().st_size}


def _register_templates():
    props = {"out": s_string("Output scene XML path"), "text": s_string("Sample text layer content", default="Your text"),
             "title": s_string("Project title", default="Untitled")}
    aspects = {"16x9": (1920, 1080), "9x16": (1080, 1920), "1x1": (1080, 1080), "4x5": (1080, 1350), "21x9": (2520, 1080)}
    backgrounds = {"black": "#ff000000", "white": "#ffffffff", "brand": "#ff4ec2c2", "transparent": "#00000000"}
    for aspect_name, size in aspects.items():
        for bg_name, bg_value in backgrounds.items():
            for fps in (24, 30, 60):
                spec = (size, (bg_name, bg_value), fps)

                def make(s=spec):
                    return lambda root, args: _template_scene(root, args, s)

                _reg(f"template.{aspect_name}_{bg_name}_{fps}", "template", f"Create a blank {aspect_name} scene with {bg_name} background at {fps} fps plus a sample text layer.", make(), props, ["out"], ["template", "preset", "scene"])


def _convert_image(root, args, fmt, quality):
    source = resolve(root, args["path"], must_exist=True, allow_dir=False)
    image = open_image(source)
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    if fmt in ("jpg", "jpeg"):
        image.convert("RGB").save(target, quality=quality)
    elif fmt == "webp":
        image.save(target, quality=quality)
    else:
        image.save(target)
    return {"path": rel(root, target), "format": fmt, "quality": quality, "bytes": target.stat().st_size}


def _register_convert():
    props = {"path": s_string("Source image"), "out": s_string("Output image")}
    for fmt, qualities in (("png", [None]), ("jpg", [60, 80, 95]), ("webp", [60, 80, 95])):
        for quality in qualities:
            name = f"convert.image_{fmt}" + ("" if quality is None else f"_{quality}")

            def make(f=fmt, q=quality):
                return lambda root, args: _convert_image(root, args, f, q or 90)

            _reg(name, "convert", f"Convert an image to {fmt.upper()}" + ("" if quality is None else f" at quality {quality}") + ".", make(), props, ["path", "out"], ["convert", "preset", "image"], read_only=False)


_register_fx()
_register_grades()
_register_img()
_register_batch()
_register_text()
_register_export_presets()
_register_anim()
_register_media()
_register_qa()
_register_templates()
_register_convert()
