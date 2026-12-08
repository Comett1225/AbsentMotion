#!/usr/bin/env python3
import argparse
import hashlib
import json
import math
import re
import sys
import time
import urllib.parse
import urllib.request
from pathlib import Path

try:
    import numpy as np
    import skia
    from PIL import Image, ImageDraw, ImageFilter
except ImportError as error:
    sys.exit(f"render_effect_thumbs: {error.name} is missing; pip install pillow numpy skia-python")

ROOT = Path(__file__).resolve().parents[1]
PACK = ROOT / "shared/assets/effects"
THUMBS = PACK / "thumb"
WORK = ROOT / "build/effect-photos"
SHOWCASE = json.loads((ROOT / "tools/effect_showcase.json").read_text(encoding="utf-8"))
SIDE = 512
UA = {"User-Agent": "AbsentMotion-effect-thumbs/1.0"}

GROUP_PHOTO = {
    "aecolor": "colour",
    "aetone": "landscape",
    "aeblur": "flower",
    "aeglow": "flower",
    "aedistort": "portrait",
    "aetime": "portrait",
    "aestylize": "landscape",
    "aenoise": "sunset",
    "aekey": "flower",
    "aeshake": "portrait",
}
DEFAULT_PHOTO = "landscape"

COLOURS = [
    ("#fff2c46b", "#ff2b1f4a"), ("#ff6be0c8", "#ff1a2d5c"), ("#ffff8a5b", "#ff3d1f66"),
    ("#ff9fd4ff", "#ff10203f"), ("#ffe9f27a", "#ff274a2e"), ("#ffffb3d9", "#ff3a1450"),
    ("#ffb8ff9e", "#ff1c3557"), ("#ffffd28a", "#ff20344f"), ("#ff9ab8ff", "#ff2a1436"),
]
GLOWS = ["#ffffd28a", "#ff7fd9ff", "#ffff9ad5", "#ffb7ffb0", "#ffffe9a8", "#ffd0c4ff"]


def thumbnail_placeholder(path: Path) -> bool:
    try:
        image = Image.open(path).convert("RGB")
    except Exception:
        return False
    if image.size != (SIDE, SIDE):
        return False
    strip = image.crop((0, int(SIDE * 0.9), SIDE, SIDE)).resize((1, 1))
    return sum(strip.getpixel((0, 0))) < 120


def photo(name: str, made: dict[str, Image.Image]) -> Image.Image:
    if name in made:
        return made[name]
    spec = SHOWCASE["photos"][name]
    if "grid" in spec:
        image = Image.new("RGB", (SIDE, SIDE), (38, 40, 50))
        draw = ImageDraw.Draw(image)
        for k in range(0, SIDE + 1, spec["grid"]):
            draw.line([(k, 0), (k, SIDE)], fill=(78, 82, 98), width=2)
            draw.line([(0, k), (SIDE, k)], fill=(78, 82, 98), width=2)
        made[name] = image
        return image
    if "from" in spec:
        base = photo(spec["from"], made)
        lo, hi = spec["cut"]
        mask = base.convert("L").point(lambda v: max(0, min(255, round((v / 255 - lo) / (hi - lo) * 255))))
        made[name] = Image.composite(base, Image.new("RGB", base.size, spec["backdrop"]), mask)
        return made[name]
    WORK.mkdir(parents=True, exist_ok=True)
    source = WORK / f"source-{name}.jpg"
    if not source.exists():
        query = urllib.parse.urlencode({"action": "query", "titles": spec["commons"], "prop": "imageinfo",
                                        "iiprop": "url", "iiurlwidth": 960, "format": "json", "formatversion": 2})
        info = json.loads(urllib.request.urlopen(urllib.request.Request(
            "https://commons.wikimedia.org/w/api.php?" + query, headers=UA), timeout=120).read())
        url = info["query"]["pages"][0]["imageinfo"][0]["thumburl"]
        source.write_bytes(urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=120).read())
    image = Image.open(source).convert("RGB")
    cx, cy, part = spec["crop"]
    s = part * min(image.size)
    x = min(max(cx * image.width - s / 2, 0), image.width - s)
    y = min(max(cy * image.height - s / 2, 0), image.height - s)
    made[name] = image.resize((SIDE, SIDE), Image.LANCZOS, box=(x, y, x + s, y + s))
    return made[name]


def rgba(text: str) -> list[float]:
    text = text.lower()
    if not text.startswith("#") or len(text) != 9:
        return [1.0, 1.0, 1.0, 1.0]
    a, r, g, b = (int(text[k:k + 2], 16) for k in (1, 3, 5, 7))
    return [r / 255, g / 255, b / 255, a / 255]


def template_values(effect: dict, variant: int) -> tuple[dict, bool]:
    params = {p["id"]: p for p in effect.get("params", [])}
    values = {p["id"]: p.get("default") for p in effect.get("params", [])}
    names = set(params)
    second = False
    tone1, tone2 = COLOURS[variant % len(COLOURS)]
    glow = GLOWS[variant % len(GLOWS)]

    def style(value: int) -> None:
        p = params.get("style")
        if p:
            low = 0 if p.get("min") is None else int(p["min"])
            high = 4 if p.get("max") is None else int(p["max"])
            values["style"] = max(low, min(high, value))

    if {"hue", "saturation", "brightness", "style"} <= names:
        values.update({"amount": 1, "hue": [120, 165, -120, 90, 45][variant % 5], "saturation": 1.5,
                       "brightness": 0.06})
        style(variant % 5)
    elif {"backdrop", "progress", "softness", "style", "color"} <= names:
        values.update({"progress": 0.45 + (variant % 3) * 0.1, "softness": 0.1, "color": "#ffffffff"})
        style(variant % 5)
        second = True
    elif {"scale", "speed", "coverage", "color1", "color2", "style"} <= names:
        values.update({"scale": 2.5 + (variant % 5) * 1.3, "coverage": 0.4 + (variant % 3) * 0.1,
                       "color1": tone1, "color2": tone2})
        style(variant % 6)
    elif {"color", "threshold", "radius", "intensity", "style", "amount"} <= names:
        values.update({"radius": 70 + (variant % 3) * 15, "intensity": 2.2 + (variant % 3) * 0.4,
                       "threshold": 0.55, "amount": 1, "color": glow})
        style(variant % 5)
    elif {"amount", "radius", "angle", "threshold"} <= names:
        values.update({"radius": 70, "amount": 1.3, "angle": (variant * 35) % 360, "threshold": 0.03})
    elif {"amount", "angle", "center", "frequency", "style"} <= names:
        values.update({"amount": 0.18 + (variant % 4) * 0.04, "frequency": 4 + variant % 5,
                       "angle": 20 + (variant % 8) * 20, "center": [0.5, 0.5]})
        style(variant % 5)
    elif {"amount", "scale", "speed", "color", "style"} <= names:
        values.update({"amount": 0.5 + (variant % 3) * 0.1, "scale": 6 + (variant % 4) * 2, "color": glow})
        style(variant % 5)
    else:
        for pid, p in params.items():
            if p["type"] == "color" and isinstance(values[pid], str):
                values[pid] = p.get("default")
    return values, second


def render(effect: dict, index: int, variant: int, made: dict[str, Image.Image], size: int, split: bool = True) -> np.ndarray:
    source = effect.get("sksl") or ""
    fx = skia.RuntimeEffect.MakeForShader(source)
    if fx is None:
        raise RuntimeError(f"{effect['id']}: shader does not compile")
    group = effect.get("group", "")
    values, second = template_values(effect, variant)
    main_name = GROUP_PHOTO.get(group, DEFAULT_PHOTO)
    backdrop_name = "landscape" if main_name != "landscape" else "colour"
    main = photo(main_name, made).resize((size, size), Image.LANCZOS)
    backdrop = photo(backdrop_name, made).resize((size, size), Image.LANCZOS)

    def shader_of(image: Image.Image) -> skia.Shader:
        array = np.array(image.convert("RGBA"))[..., [2, 1, 0, 3]].copy()
        surface = skia.Image.fromarray(array, colorType=skia.kRGBA_8888_ColorType)
        return surface.makeShader(skia.TileMode.kClamp, skia.TileMode.kClamp)

    children = {"image": shader_of(main), "backdrop": shader_of(backdrop), "below": shader_of(backdrop)}
    blurred = shader_of(main.filter(ImageFilter.GaussianBlur(4)))
    for name in ("blurred", "bright", "wide", "wider"):
        children[name] = blurred
    seconds = 0.4 + (index % 9) * 0.17
    builder = skia.RuntimeShaderBuilder(fx)
    for uniform in fx.uniforms():
        name = uniform.name
        if name == "size":
            builder.setUniform(name, skia.V2(float(size), float(size)))
        elif name == "screen":
            builder.setUniform(name, skia.V4(0.0, 0.0, float(size), float(size)))
        elif name == "time":
            builder.setUniform(name, seconds)
        elif name in ("fromLayer", "toLayer", "orient"):
            builder.setUniform(name, [1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0])
        elif name in ("visible", "extent"):
            builder.setUniform(name, skia.V4(0.0, 0.0, float(size), float(size)))
        elif name == "layer":
            builder.setUniform(name, skia.V2(float(size), float(size)))
        elif name == "duration":
            builder.setUniform(name, 2.0)
        elif name == "cycles":
            builder.setUniform(name, 1.0)
        elif name == "pixel":
            builder.setUniform(name, 1.0)
        elif name in values:
            value = values[name]
            if isinstance(value, str):
                value = rgba(value)
            if isinstance(value, (list, tuple)):
                floats = [float(x) for x in value]
                if len(floats) == 2:
                    builder.setUniform(name, skia.V2(*floats))
                elif len(floats) == 3:
                    builder.setUniform(name, skia.V3(*floats))
                elif len(floats) == 4:
                    builder.setUniform(name, skia.V4(*floats))
                else:
                    builder.setUniform(name, floats)
            elif isinstance(value, bool):
                builder.setUniform(name, 1.0 if value else 0.0)
            else:
                builder.setUniform(name, float(value))
        else:
            kind = str(uniform.type)
            if kind.endswith("Float2"):
                builder.setUniform(name, skia.V2(0.0, 0.0))
            elif kind.endswith("Float3"):
                builder.setUniform(name, skia.V3(0.0, 0.0, 0.0))
            elif kind.endswith("Float4"):
                builder.setUniform(name, skia.V4(0.0, 0.0, 0.0, 0.0))
            elif "3x3" in kind:
                builder.setUniform(name, [1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0])
            else:
                builder.setUniform(name, 0.0)
    for child in fx.children():
        builder.setChild(child.name, children.get(child.name, children["image"]))
    paint = skia.Paint(Shader=builder.makeShader())
    surface = skia.Surface(size, size)
    canvas = surface.getCanvas()
    canvas.clear(skia.ColorBLACK)
    canvas.drawRect(skia.Rect.MakeWH(size, size), paint)
    pixels = surface.makeImageSnapshot().toarray()
    if split:
        original = np.array(main.convert("RGBA"))
        middle = size // 2
        pixels[:, middle:] = original[:, middle:]
        pixels[:, middle - 1:middle + 1] = [245, 245, 245, 255]
    return pixels


def placeholders() -> list[str]:
    return sorted(path.stem for path in THUMBS.glob("*.webp")
                  if thumbnail_placeholder(path) and (PACK / f"{path.stem}.json").is_file())


def rendered_keys(size: int) -> list[str]:
    found = []
    for path in THUMBS.glob("*.webp"):
        try:
            if Image.open(path).size == (size, size):
                found.append(path.stem)
        except Exception:
            continue
    return sorted(found)


def save(effect: dict, index: int, variant: int, made: dict[str, Image.Image], path: Path, size: int, split: bool) -> None:
    pixels = render(effect, index, variant, made, size, split)
    image = Image.fromarray(pixels)
    image.save(path, "WEBP", quality=80, method=6)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--only", action="append", default=[], help="effect key (repeatable)")
    parser.add_argument("--all", action="store_true", help="render every placeholder tile")
    parser.add_argument("--list", action="store_true", help="print placeholder effect keys")
    parser.add_argument("--size", type=int, default=SIDE)
    parser.add_argument("--sheet", type=Path, help="write a contact sheet of the rendered tiles")
    parser.add_argument("--force", action="store_true", help="render even if the tile already looks real")
    parser.add_argument("--full", action="store_true", help="write the effect without the original half")
    args = parser.parse_args()

    keys = placeholders()
    if args.list:
        print("\n".join(keys))
        return
    if args.all:
        keys = sorted(set(keys) | set(rendered_keys(args.size)))
    by_shader: dict[str, list[str]] = {}
    for key in keys:
        definition = json.loads((PACK / f"{key}.json").read_text(encoding="utf-8"))
        if isinstance(definition, dict) and definition.get("sksl"):
            by_shader.setdefault(hashlib.md5(definition["sksl"].encode()).hexdigest(), []).append(key)
    variant_of = {key: number for group in by_shader.values() for number, key in enumerate(group)}
    if args.only:
        keys = args.only
    elif not args.all:
        parser.error("pass --only KEY, --all or --list")

    made: dict[str, Image.Image] = {}
    started = time.time()
    rendered = 0
    for index, key in enumerate(keys):
        definition = json.loads((PACK / f"{key}.json").read_text(encoding="utf-8"))
        if not isinstance(definition, dict) or not definition.get("sksl"):
            print(f"skip {key}: native effect")
            continue
        target = THUMBS / f"{key}.webp"
        if not args.force and not thumbnail_placeholder(target):
            continue
        try:
            save(definition, index, variant_of.get(key, index), made, target, args.size, not args.full)
        except Exception as error:
            print(f"fail {key}: {error}")
            continue
        rendered += 1
        if rendered % 25 == 0:
            print(f"{rendered} rendered, {time.time() - started:.0f}s")
    print(f"done: {rendered} tiles in {time.time() - started:.0f}s")

    if args.sheet:
        tiles = [Image.open(THUMBS / f"{key}.webp").convert("RGB") for key in keys if (THUMBS / f"{key}.webp").is_file()]
        if tiles:
            columns = min(8, len(tiles))
            rows = math.ceil(len(tiles) / columns)
            side = 160
            sheet = Image.new("RGB", (columns * side, rows * side), (24, 26, 32))
            for number, tile in enumerate(tiles):
                sheet.paste(tile.resize((side, side), Image.LANCZOS), ((number % columns) * side, (number // columns) * side))
            sheet.save(args.sheet)


if __name__ == "__main__":
    main()
