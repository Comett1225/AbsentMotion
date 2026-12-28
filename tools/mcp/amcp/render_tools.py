import math
import os
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

from .core import (REGISTRY, ToolError, read_json, rel, resolve, s_array, s_bool, s_int, s_number, s_object, s_string)
from .effects_lib import get_effect
from .imaging import (cv2, hex_color, np, open_image, parse_size, pil, render_effect_image, save_image,
                      sample_grid_image)
from .scene_lib import keyframes_of, layers, parse_scene


def source_image(root, args, size=None, key="source"):
    Image, _, _, _, _ = pil()
    if args.get(key):
        path = resolve(root, args[key], must_exist=True, allow_dir=False)
        image = open_image(path)
    else:
        image = sample_grid_image(512, args.get("style", "gradient"))
    side = int(size or image.width)
    side = max(16, min(side, 2048))
    return image.resize((side, side))


@REGISTRY.register("render.effect_frame", "render", "Render an effect's SkSL shader on an image to a PNG or WebP file.",
                   raw={"key": s_string("Effect key, id or name"), "out": s_string("Output image path"),
                        "source": s_string("Optional source image", default=""), "size": s_int("Output size in px", minimum=16, maximum=2048, default=384),
                        "params": s_object("Parameter overrides", default={}), "time": s_number("Shader time value", minimum=0, default=0.4),
                        "threshold": s_number("Optional quality gate is not used here", minimum=0, maximum=1, default=None)},
                   required=["key", "out"], tags=["render", "effect"], idempotent=True)
def render_effect_frame(root, args):
    image = source_image(root, args, args.get("size", 384))
    rendered = render_effect_image(root, args["key"], image, args.get("params") or {}, image.width, float(args.get("time", 0.4)))
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    if target.suffix.lower() == ".webp":
        rendered.save(target, "WEBP", quality=88)
    else:
        save_image(rendered.convert("RGB"), target)
    return {"path": rel(root, target), "key": get_effect(root, args["key"])["_key"], "width": rendered.width,
            "height": rendered.height, "bytes": target.stat().st_size}


@REGISTRY.register("render.effect_sheet", "render", "Render a contact sheet of multiple effects on the same source image.",
                   raw={"keys": s_array("Effect keys", items=s_string("Effect key")), "out": s_string("Output image path"),
                        "source": s_string("Optional source image", default=""), "size": s_int("Tile size", minimum=32, maximum=512, default=160),
                        "columns": s_int("Grid columns", minimum=1, maximum=10, default=4), "time": s_number("Shader time", minimum=0, default=0.4)},
                   required=["keys", "out"], tags=["render", "sheet"], idempotent=True)
def render_effect_sheet(root, args):
    Image, ImageDraw, _, _, _ = pil()
    keys = args["keys"][:24]
    if not keys:
        raise ToolError("keys must not be empty")
    side = int(args.get("size", 160))
    base = source_image(root, args, side)
    columns = min(int(args.get("columns", 4)), len(keys))
    rows = (len(keys) + columns - 1) // columns
    sheet = Image.new("RGB", (columns * side, rows * side), (16, 18, 24))
    draw = ImageDraw.Draw(sheet)
    for i, key in enumerate(keys):
        rendered = render_effect_image(root, key, base, {}, side, float(args.get("time", 0.4))).convert("RGB")
        sheet.paste(rendered, ((i % columns) * side, (i // columns) * side))
        draw.rectangle([(i % columns) * side, (i // columns) * side, (i % columns + 1) * side - 1, (i // columns + 1) * side - 1], outline=(52, 56, 68))
        draw.text(((i % columns) * side + 5, (i // columns) * side + 4), get_effect(root, key)["_key"][-20:], fill=(245, 245, 250))
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    sheet.save(target)
    return {"path": rel(root, target), "keys": keys, "tiles": len(keys), "columns": columns, "rows": rows}


@REGISTRY.register("render.effect_compare", "render", "Render a source image and effect output side by side with a divider.",
                   raw={"key": s_string("Effect key"), "source": s_string("Optional source image", default=""),
                        "out": s_string("Output image path"), "size": s_int("Output size", minimum=32, maximum=1024, default=384),
                        "params": s_object("Parameter overrides", default={}), "time": s_number("Shader time", minimum=0, default=0.4)},
                   required=["key", "out"], tags=["render", "effect"], idempotent=True)
def render_effect_compare(root, args):
    Image, ImageDraw, _, _, _ = pil()
    base = source_image(root, args, args.get("size", 384))
    rendered = render_effect_image(root, args["key"], base, args.get("params") or {}, base.width, float(args.get("time", 0.4))).convert("RGB")
    combined = Image.new("RGB", (base.width * 2 + 3, base.height), (245, 245, 245))
    combined.paste(base.convert("RGB"), (0, 0))
    combined.paste(rendered, (base.width + 3, 0))
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    combined.save(target)
    return {"path": rel(root, target), "width": combined.width, "height": combined.height}


@REGISTRY.register("render.effect_thumb", "render", "Render a split preview thumbnail for an effect (effect left, original right).",
                   raw={"key": s_string("Effect key"), "out": s_string("Output WebP or PNG path"), "source": s_string("Optional source image", default=""),
                        "size": s_int("Thumbnail size", minimum=32, maximum=1024, default=384),
                        "params": s_object("Parameter overrides", default={}), "time": s_number("Shader time", minimum=0, default=0.4)},
                   required=["key", "out"], tags=["render", "thumbnail"], idempotent=True)
def render_effect_thumb(root, args):
    Image, _, _, _, _ = pil()
    side = int(args.get("size", 384))
    base = source_image(root, args, side)
    rendered = render_effect_image(root, args["key"], base, args.get("params") or {}, side, float(args.get("time", 0.4))).convert("RGB")
    original = base.convert("RGB")
    split = rendered.copy()
    middle = side // 2
    split.paste(original.crop((middle, 0, side, side)), (middle, 0))
    pixels = np().array(split)
    pixels[:, max(0, middle - 1):middle + 1] = [245, 245, 245]
    final = Image.fromarray(pixels)
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    if target.suffix.lower() == ".webp":
        final.save(target, "WEBP", quality=86)
    else:
        final.save(target)
    return {"path": rel(root, target), "size": side}


def interp_value(node, progress):
    keyframes = keyframes_of(node)
    if not keyframes:
        return None
    frames = sorted(((float(kf.get("t", "0")), kf.get("v", "")) for kf in keyframes), key=lambda item: item[0])
    if progress <= frames[0][0]:
        return frames[0][1]
    if progress >= frames[-1][0]:
        return frames[-1][1]
    for i in range(len(frames) - 1):
        t0, v0 = frames[i]
        t1, v1 = frames[i + 1]
        if t0 <= progress <= t1:
            ratio = (progress - t0) / max(1e-6, t1 - t0)

            def parts(text):
                values = []
                for chunk in str(text).replace(",", " ").split():
                    try:
                        values.append(float(chunk))
                    except ValueError:
                        values.append(chunk)
                return values

            a = parts(v0)
            b = parts(v1)
            if len(a) == len(b) and all(isinstance(x, float) for x in a + b):
                return [x + (y - x) * ratio for x, y in zip(a, b)]
            return v0
    return frames[-1][1]


def transform_at(layer, t_ms, fps):
    attrs = {}
    transform = layer.find("transform")
    if transform is None:
        return attrs
    for child in transform:
        progress = None
        keyframes = keyframes_of(child)
        if keyframes:
            start = float(layer.get("startTime", "0") or 0)
            end = float(layer.get("endTime", str(start + 1000)) or start + 1000)
            progress = (t_ms - start) / max(1.0, end - start)
            raw = interp_value(child, progress)
            attrs[child.tag] = raw
        elif "value" in child.attrib:
            attrs[child.tag] = child.get("value")
    return attrs


def as_numbers(text, count=3, default=None):
    if text is None:
        return default
    values = []
    if isinstance(text, (list, tuple)):
        for chunk in text:
            try:
                values.append(float(chunk))
            except (TypeError, ValueError):
                pass
    else:
        for chunk in str(text).replace(",", " ").split():
            try:
                values.append(float(chunk))
            except ValueError:
                pass
    while len(values) < count:
        values.append(0.0)
    return values[:count]


def scene_color(element, attr="value", default=None):
    if element is None:
        return hex_color(default or "#ffffffff")
    return hex_color(element.get(attr, default or "#ffffffff"))


_TILE_CACHE = {}
_MEDIA_CACHE = {}
_PIL_CLASSES = None


def _pil_classes():
    global _PIL_CLASSES
    if _PIL_CLASSES is None:
        _PIL_CLASSES = pil()
    return _PIL_CLASSES


_MEDIA_PIXELS = [0]


def _media_image(path):
    global _MEDIA_PIXELS
    stamp = path.stat()
    key = (str(path), stamp.st_mtime_ns, stamp.st_size)
    image = _MEDIA_CACHE.get(key)
    if image is not None:
        return image
    image = open_image(path).convert("RGBA")
    pixels = image.width * image.height
    if _MEDIA_PIXELS[0] + pixels > 64_000_000 or len(_MEDIA_CACHE) >= 64:
        _MEDIA_CACHE.clear()
        _MEDIA_PIXELS[0] = 0
    _MEDIA_CACHE[key] = image
    _MEDIA_PIXELS[0] += pixels
    return image


_FONT_CACHE = {}


def _font(size):
    font = _FONT_CACHE.get(size)
    if font is None:
        _, _, ImageFont, _, _ = pil()
        try:
            font = ImageFont.load_default(size=size)
        except Exception:
            font = ImageFont.load_default()
        _FONT_CACHE[size] = font
    return font


def _layer_active(layer, t_ms):
    start = float(layer.get("startTime", "0") or 0)
    end = float(layer.get("endTime", "0") or 0)
    return not (end > start and not (start <= t_ms <= end))


def _paint_layer(root, canvas, draw, layer, t_ms, fps, ox, oy, s, alpha_mul, center):
    if layer.get("hidden") == "true" or not _layer_active(layer, t_ms):
        return
    Image, ImageDraw, ImageFont, _, _ = _pil_classes()
    attrs = transform_at(layer, t_ms, fps)
    loc = as_numbers(attrs.get("location"), 3, [center[0], center[1], 0])
    sc = as_numbers(attrs.get("scale"), 2, [1.0, 1.0])
    rot = -float(as_numbers(attrs.get("rotation"), 1, [0.0])[0])
    opacity = float(as_numbers(attrs.get("opacity"), 1, [1.0])[0])
    alpha = max(0.0, min(1.0, opacity)) * alpha_mul
    if alpha <= 0.0:
        return
    cx = ox + loc[0] * s
    cy = oy + loc[1] * s
    ks = s * abs(sc[0])
    if layer.tag == "embedScene":
        inner = layer.find("scene")
        iw = float((inner.get("width") if inner is not None else layer.get("width")) or 0)
        ih = float((inner.get("height") if inner is not None else layer.get("height")) or 0)
        gs = s * abs(sc[0])
        nox = cx - iw / 2 * gs
        noy = cy - ih / 2 * gs
        for child in layers(inner if inner is not None else layer):
            _paint_layer(root, canvas, draw, child, t_ms, fps, nox, noy, gs, alpha, (iw / 2, ih / 2))
        return
    if layer.tag == "text":
        fill = scene_color(layer.find("fillColor"), default="#ffffffff")
        text = (layer.findtext("content") or "").strip()
        size = max(6, int(float(layer.get("size", "48") or 48) * ks))
        font = _font(size)
        fill = (fill[0], fill[1], fill[2], int(fill[3] * alpha))
        if alpha < 1.0:
            tile = Image.new("RGBA", canvas.size, (0, 0, 0, 0))
            ImageDraw.Draw(tile).multiline_text((cx, cy), text, fill=fill, font=font, anchor="mm", align="center")
            canvas.alpha_composite(tile)
        else:
            draw.multiline_text((cx, cy), text, fill=fill, font=font, anchor="mm", align="center")
        return
    if layer.tag == "drawing":
        target = draw
        tile = None
        if alpha < 1.0:
            tile = Image.new("RGBA", canvas.size, (0, 0, 0, 0))
            target = ImageDraw.Draw(tile)
        for stroke in layer.findall("stroke"):
            try:
                color = hex_color(stroke.get("color") or "#ffffffff")
            except Exception:
                continue
            color = (color[0], color[1], color[2], int(color[3] * alpha))
            width = max(1, int(float(stroke.get("width", "1") or 1) * ks))
            pts = []
            for chunk in (stroke.get("points") or "").split(";"):
                parts = chunk.split(",")
                if len(parts) >= 2:
                    try:
                        pts.append((cx + float(parts[0]) * ks, cy + float(parts[1]) * ks))
                    except ValueError:
                        pass
            if len(pts) == 1:
                px, py = pts[0]
                r = max(1, width // 2)
                target.ellipse([px - r, py - r, px + r, py + r], fill=color)
            elif len(pts) > 1:
                target.line(pts, fill=color, width=width, joint="curve")
        if tile is not None:
            canvas.alpha_composite(tile)
        return
    if layer.tag != "shape":
        return
    fill_type = layer.get("fillType", "color")
    if fill_type == "media":
        uri = layer.get("fillImage")
        local = root / uri if uri else None
        if local and local.exists():
            try:
                media_image = _media_image(local)
                size_prop = next((prop for prop in layer.findall("property") if prop.get("name") == "size"), None)
                size_numbers = as_numbers(size_prop.get("value") if size_prop is not None else None, 2, [200, 200])
                target_w = max(1, int(size_numbers[0] * ks))
                target_h = max(1, int(size_numbers[1] * ks))
                media_image = media_image.resize((target_w, target_h))
                if alpha < 1.0:
                    ach = media_image.getchannel("A").point(lambda v: int(v * alpha))
                    media_image.putalpha(ach)
                if rot:
                    media_image = media_image.rotate(rot, expand=True)
                canvas.alpha_composite(media_image, (max(0, int(cx - media_image.width / 2)), max(0, int(cy - media_image.height / 2))))
            except Exception:
                pass
        return
    fill = scene_color(layer.find("fillColor"), default="#ff4ec2c2")
    size_prop = next((prop for prop in layer.findall("property") if prop.get("name") == "size"), None)
    size_numbers = as_numbers(size_prop.get("value") if size_prop is not None else None, 2, [200.0, 200.0])
    w = max(1, size_numbers[0] * ks)
    h = max(1, size_numbers[1] * ks)
    color = (fill[0], fill[1], fill[2], int(fill[3] * alpha))
    kind = (layer.get("s") or ".rect").lstrip(".")
    if rot or alpha < 1.0:
        reach = math.hypot(w, h) / 2 if rot else max(w, h) / 2
        if cx + reach < 0 or cy + reach < 0 or cx - reach > canvas.width or cy - reach > canvas.height:
            return
        tile_w = int(math.ceil(w)) + 4
        tile_h = int(math.ceil(h)) + 4
        cache_key = (kind, round(w, 2), round(h, 2), color, round(float(rot), 3), tile_w, tile_h)
        tile = _TILE_CACHE.get(cache_key)
        if tile is None:
            tile = Image.new("RGBA", (tile_w, tile_h), (0, 0, 0, 0))
            tdraw = ImageDraw.Draw(tile)
            _shape_on(tdraw, kind, [tile_w / 2 - w / 2, tile_h / 2 - h / 2, tile_w / 2 + w / 2, tile_h / 2 + h / 2], color, w, h)
            if rot:
                angle = rot % 360.0
                if angle == int(angle) and int(angle) % 90 == 0:
                    turns = {0.0: None, 90.0: Image.ROTATE_90_COUNTERCLOCKWISE, 180.0: Image.ROTATE_180, 270.0: Image.ROTATE_90_CLOCKWISE}[angle]
                    if turns is not None:
                        tile = tile.transpose(turns)
                else:
                    tile = tile.rotate(rot, expand=True, resample=Image.BILINEAR)
            if len(_TILE_CACHE) >= 512:
                _TILE_CACHE.clear()
            _TILE_CACHE[cache_key] = tile
        canvas.alpha_composite(tile, (int(cx - tile.width / 2), int(cy - tile.height / 2)))
    else:
        if cx + w / 2 < 0 or cy + h / 2 < 0 or cx - w / 2 > canvas.width or cy - h / 2 > canvas.height:
            return
        _shape_on(draw, kind, [cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2], color, w, h)


def _shape_on(draw, kind, box, color, w, h):
    if kind in ("circle", "ellipse", "oval"):
        draw.ellipse(box, fill=color)
    elif kind in ("roundrect", "rounded"):
        radius = max(0, int(min(w, h) * 0.18))
        draw.rounded_rectangle(box, radius=radius, fill=color)
    elif kind == "triangle":
        x0, y0, x1, y1 = box
        draw.polygon([((x0 + x1) / 2, y0), (x1, y1), (x0, y1)], fill=color)
    elif kind == "star":
        x0, y0, x1, y1 = box
        cx, cy = (x0 + x1) / 2, (y0 + y1) / 2
        points = []
        for k in range(10):
            angle = -math.pi / 2 + k * math.pi / 5
            radius = (min(w, h) / 2) * (1.0 if k % 2 == 0 else 0.45)
            points.append((cx + math.cos(angle) * radius, cy + math.sin(angle) * radius))
        draw.polygon(points, fill=color)
    else:
        draw.rectangle(box, fill=color)


def _canvas_size(scene, scale, max_side):
    orig_w = int(float(scene.get("width", "1080") or 1080))
    orig_h = int(float(scene.get("height", "1920") or 1920))
    width, height = orig_w, orig_h
    if max_side:
        factor = float(max_side) / max(width, height)
        width = max(32, int(width * factor))
        height = max(32, int(height * factor))
        scale *= factor
    return orig_w, orig_h, width, height, scale


def _is_static_layer(layer):
    transform_el = layer.find("transform")
    if transform_el is not None:
        for child in transform_el:
            if child.findall("kf"):
                return False
    if layer.tag == "embedScene":
        inner = layer.find("scene")
        return all(_is_static_layer(child) for child in layers(inner if inner is not None else layer))
    return True


def _active_throughout(layer, t0, t1):
    start = float(layer.get("startTime", "0") or 0)
    end = float(layer.get("endTime", "0") or 0)
    return start <= t0 and (end == 0 or end >= t1)


def build_plate(root, scene, t0, t1, scale=1.0, max_side=None):
    top = layers(scene)
    count = 0
    for layer in top:
        if not _is_static_layer(layer) or not _active_throughout(layer, t0, t1):
            break
        count += 1
    if count == 0:
        return None
    Image, ImageDraw, _, _, _ = pil()
    orig_w, orig_h, width, height, scale = _canvas_size(scene, scale, max_side)
    canvas = Image.new("RGBA", (width, height), hex_color(scene.get("bgcolor", "#ff000000")))
    draw = ImageDraw.Draw(canvas, "RGBA")
    fps = float(scene.get("fps", "30") or 30)
    for layer in top[:count]:
        _paint_layer(root, canvas, draw, layer, t0, fps, 0.0, 0.0, scale, 1.0, (orig_w / 2, orig_h / 2))
    return canvas, count


def render_scene(root, scene, t_ms, scale=1.0, max_side=None, plate=None, keep_alpha=False):
    Image, ImageDraw, _, _, _ = pil()
    orig_w, orig_h, width, height, scale = _canvas_size(scene, scale, max_side)
    fps = float(scene.get("fps", "30") or 30)
    if plate is not None and plate[0].size == (width, height):
        canvas = plate[0].copy()
        skip = plate[1]
    else:
        canvas = Image.new("RGBA", (width, height), hex_color(scene.get("bgcolor", "#ff000000")))
        skip = 0
    draw = ImageDraw.Draw(canvas, "RGBA")
    for layer in layers(scene)[skip:]:
        _paint_layer(root, canvas, draw, layer, t_ms, fps, 0.0, 0.0, scale, 1.0, (orig_w / 2, orig_h / 2))
    return canvas if keep_alpha else canvas.convert("RGB")


@REGISTRY.register("render.scene_frame", "render", "Render an approximate headless frame of a scene XML at a given time.",
                   raw={"path": s_string("Scene XML file"), "out": s_string("Output image path"),
                        "time_ms": s_int("Time in ms", minimum=0, default=0),
                        "max_side": s_int("Optional maximum output side", minimum=32, maximum=4096, default=720)},
                   required=["path", "out"], tags=["render", "scene"], idempotent=True)
def render_scene_frame(root, args):
    path = resolve(root, args["path"], must_exist=True, allow_dir=False)
    scene = parse_scene(path).getroot()
    image = render_scene(root, scene, int(args.get("time_ms", 0)), max_side=args.get("max_side", 720))
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    image.save(target)
    return {"path": rel(root, target), "width": image.width, "height": image.height, "time_ms": int(args.get("time_ms", 0))}


@REGISTRY.register("render.scene_frames", "render", "Render a sequence of scene frames and optionally build a preview sheet.",
                   raw={"path": s_string("Scene XML file"), "out": s_string("Output directory"),
                        "count": s_int("Frame count", minimum=2, maximum=120, default=8),
                        "max_side": s_int("Maximum side", minimum=32, maximum=2048, default=360),
                        "sheet": s_string("Optional contact sheet output path", default=""), "workers": s_int("Parallel render workers (0 = auto)", minimum=0, maximum=16, default=0)},
                   required=["path", "out"], tags=["render", "scene"], idempotent=True)
def render_scene_frames(root, args):
    Image, _, _, _, _ = pil()
    scene = parse_scene(resolve(root, args["path"], must_exist=True, allow_dir=False)).getroot()
    total = int(float(scene.get("totalTime", "2000") or 2000))
    count = int(args.get("count", 8))
    target_dir = resolve(root, args["out"])
    target_dir.mkdir(parents=True, exist_ok=True)
    workers = int(args.get("workers", 0)) or min(4, os.cpu_count() or 1)
    plate = build_plate(root, scene, 0, max(0, total - 1), max_side=args.get("max_side", 360))

    def paint(item):
        index, t_ms = item
        image = render_scene(root, scene, t_ms, max_side=args.get("max_side", 360), plate=plate)
        path = target_dir / f"scene_{index:03d}.png"
        image.save(path, compress_level=1)
        return {"path": rel(root, path), "time_ms": t_ms}

    items = [(i, int(round((total - 1) * i / max(1, count - 1))) if count > 1 else 0) for i in range(count)]
    if workers > 1 and count > 1:
        with ThreadPoolExecutor(max_workers=workers) as pool:
            files = list(pool.map(paint, items))
    else:
        files = [paint(item) for item in items]
    result = {"frames": files, "count": len(files)}
    if args.get("sheet"):
        tile = 180
        columns = min(4, len(files))
        rows = (len(files) + columns - 1) // columns
        sheet = Image.new("RGB", (columns * tile, rows * tile), (16, 18, 24))
        for i, row in enumerate(files):
            thumb = Image.open(root / row["path"]).convert("RGB")
            thumb.thumbnail((tile, tile))
            sheet.paste(thumb, ((i % columns) * tile + (tile - thumb.width) // 2, (i // columns) * tile + (tile - thumb.height) // 2))
        sheet_target = resolve(root, args["sheet"])
        sheet_target.parent.mkdir(parents=True, exist_ok=True)
        sheet.save(sheet_target)
        result["sheet"] = rel(root, sheet_target)
    return result


@REGISTRY.register("render.export_mp4", "render", "Encode a directory of PNG frames or image list into an MP4 video.",
                   raw={"frames": s_string("Directory of frames or a single image to loop"),
                        "out": s_string("Output mp4 path"), "fps": s_number("Frames per second", minimum=1, maximum=120, default=30),
                        "width": s_int("Output width, 0 keeps source", minimum=0, maximum=4096, default=0),
                        "height": s_int("Output height, 0 keeps source", minimum=0, maximum=4096, default=0),
                        "loops": s_int("Times to repeat the frames", minimum=1, maximum=20, default=1)},
                   required=["frames", "out"], tags=["render", "video"], idempotent=True)
def render_export_mp4(root, args):
    cv = cv2()
    source = resolve(root, args["frames"], must_exist=True)
    if source.is_dir():
        files = sorted(path for path in source.iterdir() if path.suffix.lower() in (".png", ".jpg", ".jpeg", ".webp"))
    else:
        files = [source] * 4
    if not files:
        raise ToolError("no image frames found")
    if args.get("loops", 1) > 1:
        files = files * int(args["loops"])
    first = cv.imread(str(files[0]))
    if first is None:
        raise ToolError("cannot read first frame")
    height, width = first.shape[:2]
    out_width = int(args.get("width", 0) or width)
    out_height = int(args.get("height", 0) or height)
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    writer = cv.VideoWriter(str(target), cv.VideoWriter_fourcc(*"mp4v"), float(args.get("fps", 30)), (out_width, out_height))
    if not writer.isOpened():
        raise ToolError("cannot open mp4 encoder")
    for path in files:
        frame = cv.imread(str(path))
        if frame is None:
            continue
        if frame.shape[1] != out_width or frame.shape[0] != out_height:
            frame = cv.resize(frame, (out_width, out_height))
        writer.write(frame)
    writer.release()
    return {"path": rel(root, target), "frames": len(files), "fps": args.get("fps", 30), "width": out_width,
            "height": out_height, "bytes": target.stat().st_size}


@REGISTRY.register("render.export_gif", "render", "Encode image frames into an animated GIF.",
                   raw={"frames": s_string("Directory of frames"), "out": s_string("Output gif path"),
                        "fps": s_number("Frames per second", minimum=1, maximum=60, default=12),
                        "width": s_int("Width in pixels", minimum=16, maximum=1024, default=320)},
                   required=["frames", "out"], tags=["render", "video"], idempotent=True)
def render_export_gif(root, args):
    Image, _, _, _, _ = pil()
    source = resolve(root, args["frames"], must_exist=True)
    files = sorted(path for path in source.iterdir() if path.suffix.lower() in (".png", ".jpg", ".jpeg", ".webp")) if source.is_dir() else [source]
    if not files:
        raise ToolError("no frames found")
    width = int(args.get("width", 320))
    images = []
    for path in files:
        image = open_image(path).convert("RGB")
        height = max(1, round(image.height * width / image.width))
        images.append(image.resize((width, height)))
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    duration = max(10, int(round(1000 / float(args.get("fps", 12)))))
    images[0].save(target, save_all=True, append_images=images[1:], duration=duration, loop=0)
    return {"path": rel(root, target), "frames": len(images), "width": width, "bytes": target.stat().st_size}


@REGISTRY.register("render.montage", "render", "Arrange a list of images into a labeled montage.",
                   raw={"images": s_array("Image paths", items=s_string("Image path")), "out": s_string("Output path"),
                        "columns": s_int("Columns", minimum=1, maximum=12, default=4), "tile": s_int("Tile size", minimum=32, maximum=1024, default=180)},
                   required=["images", "out"], tags=["render", "sheet"], idempotent=True)
def render_montage(root, args):
    Image, ImageDraw, _, _, _ = pil()
    paths = [resolve(root, item, must_exist=True, allow_dir=False) for item in args["images"]]
    if not paths:
        raise ToolError("images must not be empty")
    tile = int(args.get("tile", 180))
    columns = min(int(args.get("columns", 4)), len(paths))
    rows = (len(paths) + columns - 1) // columns
    sheet = Image.new("RGB", (columns * tile, rows * tile), (16, 18, 24))
    draw = ImageDraw.Draw(sheet)
    for i, path in enumerate(paths):
        image = open_image(path).convert("RGB")
        image.thumbnail((tile, tile))
        sheet.paste(image, ((i % columns) * tile + (tile - image.width) // 2, (i // columns) * tile + (tile - image.height) // 2))
        draw.text(((i % columns) * tile + 5, (i // columns) * tile + 4), path.name[-20:], fill=(240, 240, 245))
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    sheet.save(target)
    return {"path": rel(root, target), "tiles": len(paths), "columns": columns, "rows": rows}


@REGISTRY.register("render.side_by_side", "render", "Join two images horizontally with a divider.",
                   raw={"a": s_string("Left image"), "b": s_string("Right image"), "out": s_string("Output path")},
                   required=["a", "b", "out"], tags=["render", "compare"], idempotent=True)
def render_side_by_side(root, args):
    Image, _, _, _, _ = pil()
    left = open_image(resolve(root, args["a"], must_exist=True, allow_dir=False)).convert("RGB")
    right = open_image(resolve(root, args["b"], must_exist=True, allow_dir=False)).convert("RGB")
    if left.height != right.height:
        right = right.resize((max(1, round(right.width * left.height / right.height)), left.height))
    combined = Image.new("RGB", (left.width + right.width + 3, left.height), (240, 240, 240))
    combined.paste(left, (0, 0))
    combined.paste(right, (left.width + 3, 0))
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    combined.save(target)
    return {"path": rel(root, target), "width": combined.width, "height": combined.height}


@REGISTRY.register("render.text_card", "render", "Draw a text card over a solid background or an image.",
                   raw={"out": s_string("Output image path"), "text": s_string("Card text"),
                        "background": s_string("Optional background image", default=""), "color": s_string("Background or text color", default=""),
                        "text_color": s_string("Text color #aarrggbb", default="#ffffffff"),
                        "width": s_int("Width", minimum=16, maximum=4096, default=720), "height": s_int("Height", minimum=16, maximum=4096, default=405),
                        "size": s_int("Font size", minimum=8, maximum=256, default=44)},
                   required=["out", "text"], tags=["render", "text"], idempotent=True)
def render_text_card(root, args):
    Image, ImageDraw, ImageFont, _, _ = pil()
    if args.get("background"):
        image = open_image(resolve(root, args["background"], must_exist=True, allow_dir=False)).convert("RGB")
        image = image.resize((int(args.get("width", 720)), int(args.get("height", 405))))
    else:
        image = Image.new("RGB", (int(args.get("width", 720)), int(args.get("height", 405))), hex_color(args.get("color") or "#ff14161f")[:3])
    draw = ImageDraw.Draw(image)
    try:
        font = ImageFont.load_default(size=int(args.get("size", 44)))
    except Exception:
        font = ImageFont.load_default()
    color = hex_color(args.get("text_color", "#ffffffff"))[:3]
    draw.multiline_text((image.width // 2, image.height // 2), args["text"], fill=color, font=font, anchor="mm", align="center")
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    image.save(target)
    return {"path": rel(root, target), "width": image.width, "height": image.height}


@REGISTRY.register("render.grid_overlay", "render", "Overlay a labeled layout grid on an image.",
                   raw={"path": s_string("Input image"), "out": s_string("Output image"), "spacing": s_int("Grid spacing in px", minimum=8, maximum=1024, default=64),
                        "color": s_string("Line color #aarrggbb", default="#ff60d0ff")},
                   required=["path", "out"], tags=["render", "layout"], idempotent=True)
def render_grid_overlay(root, args):
    Image, ImageDraw, _, _, _ = pil()
    image = open_image(resolve(root, args["path"], must_exist=True, allow_dir=False)).convert("RGBA")
    overlay = Image.new("RGBA", image.size, (0, 0, 0, 0))
    draw = ImageDraw.Draw(overlay)
    color = hex_color(args.get("color", "#ff60d0ff"))
    spacing = int(args.get("spacing", 64))
    for x in range(0, image.width, spacing):
        draw.line([(x, 0), (x, image.height)], fill=color, width=1)
    for y in range(0, image.height, spacing):
        draw.line([(0, y), (image.width, y)], fill=color, width=1)
    combined = Image.alpha_composite(image, overlay).convert("RGB")
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    combined.save(target)
    return {"path": rel(root, target), "spacing": spacing, "width": image.width, "height": image.height}


@REGISTRY.register("render.color_frame", "render", "Render a solid or vertical gradient background frame with optional title.",
                   raw={"out": s_string("Output image path"), "width": s_int("Width", minimum=16, maximum=4096, default=640),
                        "height": s_int("Height", minimum=16, maximum=4096, default=640),
                        "top": s_string("Top color #aarrggbb", default="#ff203050"), "bottom": s_string("Bottom color #aarrggbb", default="#ff101018"),
                        "title": s_string("Optional title text", default="")},
                   required=["out"], tags=["render", "frame"], idempotent=True)
def render_color_frame(root, args):
    Image, ImageDraw, ImageFont, _, _ = pil()
    numpy = np()
    width = int(args.get("width", 640))
    height = int(args.get("height", 640))
    top = np().array(hex_color(args.get("top", "#ff203050"))[:3], dtype="float32")
    bottom = np().array(hex_color(args.get("bottom", "#ff101018"))[:3], dtype="float32")
    ramp = np().linspace(0, 1, height)[:, None, None]
    array = (top[None, None, :] * (1 - ramp) + bottom[None, None, :] * ramp).astype("uint8")
    array = numpy.repeat(array, width, axis=1)
    image = Image.fromarray(array, "RGB")
    if args.get("title"):
        draw = ImageDraw.Draw(image)
        try:
            font = ImageFont.load_default(size=max(16, height // 10))
        except Exception:
            font = ImageFont.load_default()
        draw.text((width // 2, height // 2), args["title"], fill=(255, 255, 255), font=font, anchor="mm")
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    image.save(target)
    return {"path": rel(root, target), "width": width, "height": height}


@REGISTRY.register("render.param_sweep", "render", "Render a parameter sweep sheet for an effect across numeric values.",
                   raw={"key": s_string("Effect key"), "param": s_string("Numeric parameter id"), "out": s_string("Output sheet path"),
                        "source": s_string("Optional source image", default=""),
                        "values": s_array("Values to try", items=s_number("Value"), default=[]),
                        "count": s_int("Values when list is empty", minimum=2, maximum=9, default=5),
                        "size": s_int("Tile size", minimum=32, maximum=512, default=160)},
                   required=["key", "param", "out"], tags=["render", "effect"], idempotent=True)
def render_param_sweep(root, args):
    Image, ImageDraw, _, _, _ = pil()
    effect = get_effect(root, args["key"])
    param = next((item for item in effect.get("params", []) if item.get("id") == args["param"]), None)
    if param is None or param.get("type") not in ("float", "angle"):
        raise ToolError("param must be a numeric parameter of the effect")
    values = args.get("values") or []
    if not values:
        low = float(param.get("min", 0.0))
        high = float(param.get("max", 1.0))
        count = int(args.get("count", 5))
        values = [round(low + (high - low) * i / max(1, count - 1), 4) for i in range(count)]
    side = int(args.get("size", 160))
    base = source_image(root, args, side)
    sheet = Image.new("RGB", (side * len(values), side), (16, 18, 24))
    draw = ImageDraw.Draw(sheet)
    for i, value in enumerate(values):
        rendered = render_effect_image(root, effect["_key"], base, {args["param"]: float(value)}, side, 0.4).convert("RGB")
        sheet.paste(rendered, (i * side, 0))
        draw.text((i * side + 5, 4), f"{args['param']}={value}", fill=(245, 245, 250))
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    sheet.save(target)
    return {"path": rel(root, target), "param": args["param"], "values": values}
