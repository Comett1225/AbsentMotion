import math
from pathlib import Path

from .core import ToolError, read_json
from .effects_lib import default_value, get_effect


def require(module, hint):
    try:
        return __import__(module)
    except ImportError as error:
        raise ToolError(f"{hint} is required for this tool") from error


def pil():
    from PIL import Image, ImageDraw, ImageFont, ImageFilter, ImageOps
    return Image, ImageDraw, ImageFont, ImageFilter, ImageOps


def np():
    import numpy
    return numpy


def cv2():
    return require("cv2", "opencv-python")


_HEX_CACHE = {}


def hex_color(value):
    if isinstance(value, str):
        cached = _HEX_CACHE.get(value)
        if cached is not None:
            return cached
        result = _parse_hex_color(value)
        _HEX_CACHE[value] = result
        return result
    return 255, 255, 255, 255


def _parse_hex_color(value):
    if value.startswith("#"):
        text = value.lstrip("#")
        if len(text) == 8:
            a, r, g, b = (int(text[i:i + 2], 16) for i in (0, 2, 4, 6))
            return r, g, b, a
        if len(text) == 6:
            return int(text[0:2], 16), int(text[2:4], 16), int(text[4:6], 16), 255
    return 255, 255, 255, 255


def rgba_floats(value):
    r, g, b, a = hex_color(value)
    return [r / 255.0, g / 255.0, b / 255.0, a / 255.0]


def open_image(path):
    Image, _, _, _, _ = pil()
    try:
        return Image.open(path).convert("RGBA")
    except Exception as error:
        raise ToolError(f"cannot open image: {path}") from error


def save_image(image, path, quality=92):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    image.save(path, quality=quality)


def uniform_values(effect, overrides):
    values = {}
    for param in effect.get("params", []):
        pid = param.get("id")
        if pid is None:
            continue
        value = overrides.get(pid, param.get("default"))
        kind = param.get("type")
        if kind == "color":
            values[pid] = rgba_floats(str(value))
        elif kind in ("point", "wheel"):
            values[pid] = [float(x) for x in value]
        elif kind == "switch":
            values[pid] = 1.0 if value else 0.0
        elif kind == "choice":
            values[pid] = float(value or 0)
        elif kind == "float" or kind == "angle":
            values[pid] = float(value)
    return values


def render_effect_pixels(root, effect_key, image, overrides=None, size=None, time=0.4, effect_def=None):
    skia = require("skia", "skia-python")
    numpy = np()
    from PIL import ImageFilter as PILFilter
    effect = effect_def if effect_def is not None else get_effect(root, effect_key)
    effect_label = effect.get("_key") or effect.get("id", "effect")
    source = effect.get("sksl")
    if not source:
        raise ToolError(f"{effect_label} is a native effect without SkSL")
    runtime = skia.RuntimeEffect.MakeForShader(source)
    if runtime is None:
        raise ToolError(f"{effect_label}: shader does not compile")
    width = image.width
    height = image.height
    side = int(size or max(width, height))
    if image.size != (side, side):
        image = image.resize((side, side))
    array = numpy.array(image.convert("RGBA"))
    premul = array.copy()
    alpha = premul[..., 3:4].astype("float32") / 255.0
    premul[..., :3] = (premul[..., :3].astype("float32") * alpha).astype("uint8")
    surface_source = skia.Image.fromarray(premul, colorType=skia.kRGBA_8888_ColorType)
    source_shader = surface_source.makeShader(skia.TileMode.kClamp, skia.TileMode.kClamp)
    blurred_image = image.filter(PILFilter.GaussianBlur(4))
    blurred_premul = numpy.array(blurred_image)
    alpha = blurred_premul[..., 3:4].astype("float32") / 255.0
    blurred_premul[..., :3] = (blurred_premul[..., :3].astype("float32") * alpha).astype("uint8")
    blurred_shader = skia.Image.fromarray(blurred_premul, colorType=skia.kRGBA_8888_ColorType).makeShader(
        skia.TileMode.kClamp, skia.TileMode.kClamp)
    values = uniform_values(effect, overrides or {})
    builder = skia.RuntimeShaderBuilder(runtime)
    for uniform in runtime.uniforms():
        name = uniform.name
        if name == "size":
            builder.setUniform(name, skia.V2(float(side), float(side)))
        elif name == "screen":
            builder.setUniform(name, skia.V4(0.0, 0.0, float(side), float(side)))
        elif name == "time":
            builder.setUniform(name, float(time))
        elif name in ("fromLayer", "toLayer", "orient"):
            builder.setUniform(name, [1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0])
        elif name in ("visible", "extent"):
            builder.setUniform(name, skia.V4(0.0, 0.0, float(side), float(side)))
        elif name == "layer":
            builder.setUniform(name, skia.V2(float(side), float(side)))
        elif name == "duration":
            builder.setUniform(name, 2.0)
        elif name == "cycles":
            builder.setUniform(name, 1.0)
        elif name == "pixel":
            builder.setUniform(name, 1.0)
        elif name in values:
            value = values[name]
            if isinstance(value, list):
                if len(value) == 2:
                    builder.setUniform(name, skia.V2(*value))
                elif len(value) == 3:
                    builder.setUniform(name, skia.V3(*value))
                elif len(value) == 4:
                    builder.setUniform(name, skia.V4(*value))
                else:
                    builder.setUniform(name, [float(x) for x in value])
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
    for child in runtime.children():
        is_blur = any(token in child.name.lower() for token in ("blur", "bright", "wide"))
        builder.setChild(child.name, blurred_shader if is_blur else source_shader)
    paint = skia.Paint(Shader=builder.makeShader())
    surface = skia.Surface(side, side)
    canvas = surface.getCanvas()
    canvas.clear(skia.ColorTRANSPARENT)
    canvas.drawRect(skia.Rect.MakeWH(side, side), paint)
    pixels = surface.makeImageSnapshot().toarray()
    return numpy.array(pixels, copy=True)


def render_effect_image(root, effect_key, image, overrides=None, size=None, time=0.4):
    Image, _, _, _, _ = pil()
    pixels = render_effect_pixels(root, effect_key, image, overrides, size, time)
    return Image.fromarray(pixels)


def render_definition_image(effect, image, overrides=None, size=None, time=0.4):
    Image, _, _, _, _ = pil()
    pixels = render_effect_pixels(None, effect.get("id", "effect"), image, overrides, size, time, effect_def=effect)
    return Image.fromarray(pixels)


def to_gray(image):
    return np().array(image.convert("L"), dtype="float64")


def ssim(a, b):
    numpy = np()
    cv = cv2()
    x = to_gray(a)
    y = to_gray(b)
    if x.shape != y.shape:
        h = min(x.shape[0], y.shape[0])
        w = min(x.shape[1], y.shape[1])
        x = x[:h, :w]
        y = y[:h, :w]
    c1 = (0.01 * 255) ** 2
    c2 = (0.03 * 255) ** 2
    k = (11, 11)
    sigma = 1.5
    mu_x = cv.GaussianBlur(x, k, sigma)
    mu_y = cv.GaussianBlur(y, k, sigma)
    sigma_x = cv.GaussianBlur(x * x, k, sigma) - mu_x * mu_x
    sigma_y = cv.GaussianBlur(y * y, k, sigma) - mu_y * mu_y
    sigma_xy = cv.GaussianBlur(x * y, k, sigma) - mu_x * mu_y
    numerator = (2 * mu_x * mu_y + c1) * (2 * sigma_xy + c2)
    denominator = (mu_x ** 2 + mu_y ** 2 + c1) * (sigma_x + sigma_y + c2)
    return float(numpy.mean(numerator / denominator))


def psnr(a, b):
    numpy = np()
    x = numpy.array(a.convert("RGB"), dtype="float64")
    y = numpy.array(b.convert("RGB"), dtype="float64")
    if x.shape != y.shape:
        h = min(x.shape[0], y.shape[0])
        w = min(x.shape[1], y.shape[1])
        x = x[:h, :w]
        y = y[:h, :w]
    mse = float(numpy.mean((x - y) ** 2))
    if mse == 0:
        return 100.0
    return float(10 * math.log10(255.0 * 255.0 / mse))


def mean_abs_diff(a, b):
    numpy = np()
    x = numpy.array(a.convert("RGB"), dtype="float64")
    y = numpy.array(b.convert("RGB"), dtype="float64")
    if x.shape != y.shape:
        h = min(x.shape[0], y.shape[0])
        w = min(x.shape[1], y.shape[1])
        x = x[:h, :w]
        y = y[:h, :w]
    return float(numpy.mean(numpy.abs(x - y)))


def sample_grid_image(size=256, style="gradient"):
    Image, ImageDraw, _, _, _ = pil()
    image = Image.new("RGBA", (size, size), (20, 24, 34, 255))
    draw = ImageDraw.Draw(image)
    if style == "grid":
        for k in range(0, size + 1, max(8, size // 8)):
            draw.line([(k, 0), (k, size)], fill=(90, 110, 150, 255), width=2)
            draw.line([(0, k), (size, k)], fill=(90, 110, 150, 255), width=2)
        draw.ellipse([size * 0.3, size * 0.3, size * 0.7, size * 0.7], fill=(240, 180, 80, 255))
    else:
        for y in range(size):
            t = y / max(1, size - 1)
            color = (int(40 + 180 * t), int(80 + 100 * (1 - t)), int(210 - 120 * t), 255)
            draw.line([(0, y), (size, y)], fill=color)
        draw.rectangle([size * 0.18, size * 0.18, size * 0.48, size * 0.48], fill=(250, 240, 230, 255))
        draw.ellipse([size * 0.52, size * 0.5, size * 0.86, size * 0.84], fill=(30, 30, 40, 255))
    return image


def parse_size(text, default=(256, 256)):
    if not text:
        return default
    parts = str(text).lower().replace("x", " ").split()
    if len(parts) != 2:
        raise ToolError("size must look like 512x512")
    return int(parts[0]), int(parts[1])
