import wave
from array import array

from .core import REGISTRY, ToolError, rel, resolve, s_bool, s_int, s_object, s_string
from .effects_lib import load_all
from .imaging import cv2, open_image, pil
from .matrix_ops import _fx_apply, _reg, _repo_root, _sanitize
from .scene_lib import parse_scene, save_scene


def _strong_value(param):
    kind = param.get("type")
    default = param.get("default")
    if kind in ("float", "angle"):
        if not isinstance(default, (int, float)):
            return None
        low, high = param.get("min"), param.get("max")
        if isinstance(high, (int, float)):
            value = default + (high - default) * 0.8
        elif default != 0:
            value = default * 1.8
        elif isinstance(low, (int, float)) and low < 0:
            value = low * 0.8
        else:
            value = 1.0
        if isinstance(low, (int, float)):
            value = max(low, value)
        if isinstance(high, (int, float)):
            value = min(high, value)
        return value if abs(value - default) > 1e-9 else None
    if kind == "choice":
        options = param.get("options") or []
        if not options:
            return None
        value = len(options) - 1
        return value if value != default else None
    if kind == "switch":
        return True if default is not True else None
    if kind == "color":
        return None if default == "#ff4ec2c2" else "#ff4ec2c2"
    if kind == "point":
        if not isinstance(default, (list, tuple)) or len(default) < 2 or not isinstance(default[0], (int, float)):
            return None
        probe = {"type": "float", "default": default[0], "min": param.get("min"), "max": param.get("max")}
        value = _strong_value(probe)
        return [value, value] if value is not None else None
    return None


def _register_fxp():
    rows = load_all(_repo_root())["rows"]
    props = {"path": s_string("Scene file"), "layer": s_string("Layer id"),
             "overrides": s_object("Parameter overrides by id", default={}), "hidden": s_bool("Add the effect hidden", default=False)}
    seen = {}
    made = 0
    for key in sorted(rows):
        effect = rows[key]
        label = effect.get("name") or effect.get("id") or key
        for param in effect.get("params") or []:
            value = _strong_value(param)
            if value is None:
                continue
            base = _sanitize(effect.get("id") or key) + "_" + _sanitize(param.get("id") or "param")
            count = seen.get(base, 0) + 1
            seen[base] = count
            suffix = base if count == 1 else f"{base}_{count}"
            name = f"fxp.{suffix}"
            if name in REGISTRY.tools:
                continue
            preset = {param.get("id"): value}

            def make(k=key, p=preset):
                return lambda root, args: _fx_apply(root, args, k, p)

            _reg(name, "fxp", f"Add the {label} effect with its {param.get('id')} parameter raised to a strong value.", make(), props, ["path", "layer"], ["fx", "preset", "scene", "param"])
            made += 1
    return made


def _img_exact(root, args, size):
    source = resolve(root, args["path"], must_exist=True, allow_dir=False)
    image = open_image(source).convert("RGB").resize(size)
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    image.save(target)
    return {"path": rel(root, target), "width": image.width, "height": image.height, "bytes": target.stat().st_size}


def _img_crop(root, args, anchor, pct):
    source = resolve(root, args["path"], must_exist=True, allow_dir=False)
    image = open_image(source).convert("RGB")
    keep_w = max(1, int(image.width * pct / 100))
    keep_h = max(1, int(image.height * pct / 100))
    anchors = {
        "center": ((image.width - keep_w) // 2, (image.height - keep_h) // 2),
        "top_left": (0, 0),
        "top_right": (image.width - keep_w, 0),
        "bottom_left": (0, image.height - keep_h),
        "bottom_right": (image.width - keep_w, image.height - keep_h),
        "top_center": ((image.width - keep_w) // 2, 0),
        "bottom_center": ((image.width - keep_w) // 2, image.height - keep_h),
        "left_center": (0, (image.height - keep_h) // 2),
        "right_center": (image.width - keep_w, (image.height - keep_h) // 2),
    }
    left, top = anchors[anchor]
    cropped = image.crop((left, top, left + keep_w, top + keep_h))
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    cropped.save(target)
    return {"path": rel(root, target), "width": cropped.width, "height": cropped.height, "bytes": target.stat().st_size}


def _register_img2():
    props = {"path": s_string("Source image"), "out": s_string("Output image")}
    sizes = [(160, 90), (240, 135), (320, 180), (480, 270), (640, 360), (960, 540), (1280, 720), (1920, 1080),
             (90, 160), (135, 240), (180, 320), (270, 480), (360, 640), (540, 960), (720, 1280), (1080, 1920),
             (300, 300), (600, 600), (1200, 1200), (400, 300), (800, 600), (300, 400), (600, 800)]
    for width, height in sizes:
        def make(s=(width, height)):
            return lambda root, args: _img_exact(root, args, s)

        _reg(f"img.resizeexact_{width}x{height}", "img", f"Resize the image to exactly {width}x{height} (aspect ratio not preserved).", make(), props, ["path", "out"], ["image", "preset"])
    for anchor in ("center", "top_left", "top_right", "bottom_left", "bottom_right", "top_center", "bottom_center", "left_center", "right_center"):
        for pct in (50, 75):
            def make(a=anchor, p=pct):
                return lambda root, args: _img_crop(root, args, a, p)

            _reg(f"img.crop_{anchor}_{pct}", "img", f"Crop the image keeping the {pct}% {anchor.replace('_', ' ')} region.", make(), props, ["path", "out"], ["image", "preset"])


def _wav_op(root, args, op):
    source = resolve(root, args["path"], must_exist=True, allow_dir=False)
    try:
        with wave.open(str(source), "rb") as wf:
            channels, width, rate, frames = wf.getnchannels(), wf.getsampwidth(), wf.getframerate(), wf.getnframes()
            raw = wf.readframes(frames)
    except (wave.Error, EOFError) as error:
        raise ToolError(f"cannot read WAV: {error}") from error
    if width != 2:
        raise ToolError("only 16-bit PCM WAV files are supported")
    samples = array("h")
    samples.frombytes(raw)
    out_channels = channels

    def clamp(value):
        return max(-32768, min(32767, int(round(value))))

    total_frames = frames
    if op.startswith("gain_"):
        factor = int(op.split("_")[1]) / 100.0
        samples = array("h", (clamp(s * factor) for s in samples))
    elif op == "normalize":
        peak = max((abs(s) for s in samples), default=0)
        if peak > 0:
            factor = 32767 / peak
            samples = array("h", (clamp(s * factor) for s in samples))
    elif op in ("fade_in", "fade_out"):
        ramp = max(1, min(total_frames, rate))
        out = array("h", samples)
        for frame in range(ramp):
            at = ramp - 1 - frame if op == "fade_out" else frame
            mul = (frame + 1) / (ramp + 1) if op == "fade_in" else 1 - (frame + 1) / (ramp + 1)
            for ch in range(channels):
                idx = at * channels + ch
                if idx < len(out):
                    out[idx] = clamp(out[idx] * mul)
        samples = out
    elif op == "reverse":
        blocks = [samples[i:i + channels] for i in range(0, len(samples), channels)]
        samples = array("h")
        for block in reversed(blocks):
            samples.extend(block)
    elif op == "mono":
        if channels > 1:
            mono = array("h")
            for i in range(0, len(samples) - channels + 1, channels):
                mono.append(clamp(sum(samples[i:i + channels]) / channels))
            samples = mono
            out_channels = 1
    elif op == "speed_50":
        blocks = [samples[i:i + channels] for i in range(0, len(samples), channels)]
        samples = array("h")
        for block in blocks:
            samples.extend(block)
            samples.extend(block)
        total_frames = len(blocks) * 2
    elif op == "speed_200":
        blocks = [samples[i:i + channels] for i in range(0, len(samples), channels)]
        samples = array("h")
        for block in blocks[::2]:
            samples.extend(block)
        total_frames = (len(blocks) + 1) // 2
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    with wave.open(str(target), "wb") as out:
        out.setnchannels(out_channels)
        out.setsampwidth(2)
        out.setframerate(rate)
        out.writeframes(samples.tobytes())
    return {"path": rel(root, target), "channels": out_channels, "rate": rate, "frames": total_frames, "bytes": target.stat().st_size}


def _register_audio2():
    props = {"path": s_string("WAV file (16-bit PCM)"), "out": s_string("Output WAV")}
    ops = [("gain_50", "Halve the volume of a WAV file."), ("gain_150", "Raise the volume of a WAV file by 1.5x."),
           ("gain_200", "Double the volume of a WAV file."), ("fade_in", "Fade the first second of a WAV in from silence."),
           ("fade_out", "Fade the last second of a WAV out to silence."), ("reverse", "Reverse a WAV file."),
           ("mono", "Convert a WAV file to mono by averaging channels."), ("normalize", "Normalize a WAV file so its peak reaches full scale."),
           ("speed_50", "Slow a WAV file to half speed by repeating every frame."), ("speed_200", "Speed a WAV file up 2x by dropping every other frame.")]
    for name, summary in ops:
        def make(n=name):
            return lambda root, args: _wav_op(root, args, n)

        _reg(f"audio.wav_{name}", "audio", summary, make(), props, ["path", "out"], ["audio", "preset"])


def _thumb(root, args, pct):
    source = resolve(root, args["path"], must_exist=True, allow_dir=False)
    engine = cv2()
    cap = engine.VideoCapture(str(source))
    if not cap.isOpened():
        raise ToolError("cannot open video")
    try:
        total = int(cap.get(engine.CAP_PROP_FRAME_COUNT))
        if total <= 0:
            raise ToolError("video frame count unavailable")
        index = min(total - 1, max(0, round(total * pct / 100)))
        cap.set(engine.CAP_PROP_POS_FRAMES, float(index))
        ok, frame = cap.read()
        if not ok or frame is None:
            raise ToolError("thumbnail frame read failed")
        target = resolve(root, args["out"])
        target.parent.mkdir(parents=True, exist_ok=True)
        if not engine.imwrite(str(target), frame):
            raise ToolError("cannot write thumbnail")
        return {"path": rel(root, target), "pct": pct, "frame": index, "width": int(frame.shape[1]), "height": int(frame.shape[0]), "bytes": target.stat().st_size}
    finally:
        cap.release()


def _register_thumbs():
    props = {"path": s_string("Video file"), "out": s_string("Output image")}
    for pct in (0, 25, 50, 75, 100):
        def make(p=pct):
            return lambda root, args: _thumb(root, args, p)

        _reg(f"media.thumb_{pct}", "media", f"Extract a thumbnail at {pct}% of a video's duration.", make(), props, ["path", "out"], ["media", "preset", "video"])


BG_THEMES = {
    "black": "#ff000000", "white": "#ffffffff", "brand": "#ff4ec2c2", "transparent": "#00000000",
    "dark_blue": "#ff0b1026", "forest": "#ff12291a", "sunset": "#ff2b1020", "purple": "#ff1d1033",
    "pink": "#ff33102a", "gray": "#ff26262b", "navy": "#ff0a1a33", "cream": "#fff2e6cf",
}


def _bg_theme(root, args, color):
    source = resolve(root, args["path"], must_exist=True, allow_dir=False)
    tree = parse_scene(source)
    tree.getroot().set("bgcolor", color)
    changed = save_scene(tree.getroot(), source)
    return {"changed": changed, "bgcolor": color}


def _register_bg():
    props = {"path": s_string("Scene file")}
    for name, color in BG_THEMES.items():
        def make(c=color):
            return lambda root, args: _bg_theme(root, args, c)

        _reg(f"scene.bg_{name}", "scene", f"Set the scene background colour to the {name} theme ({color}).", make(), props, ["path"], ["scene", "preset"])


_register_fxp()
_register_img2()
_register_audio2()
_register_thumbs()
_register_bg()
