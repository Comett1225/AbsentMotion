#!/usr/bin/env python3
import argparse
import html
import json
import math
import os
import re
import subprocess
import sys
import time
import urllib.parse
import urllib.request
from pathlib import Path
from PIL import Image, ImageChops, ImageDraw, ImageStat
from sdk import PACKAGE, adb_command

ROOT = Path(__file__).resolve().parents[1]
PACK = ROOT / "shared/assets/effects"
SLOW = ROOT / "android/src/compat/slow-assets/effects/thumb"
SHOWCASE = json.loads((ROOT / "tools/effect_showcase.json").read_text())
ADB = adb_command()
PKG = PACKAGE
APP_DIR = "files/effect-thumbs"
APP_PATH = f"/data/user/0/{PKG}/{APP_DIR}"
OUT_DIR = f"/sdcard/Android/data/{PKG}/files"
RENDER, THUMB, SAME = 384, 192, 2.0
HERO, HERO_QUALITY = 720, 55
SAMPLE = 512
OPTION = 128
BASE_FPS, ANIM_FPS, ANIM_BYTES, SLOW_BYTES, PRESET_FRAMES = 12, 30, 400_000, 150_000, 30
FREE = {"cc0", "pd"}
CREDITED = {"cc-by-3.0", "cc-by-4.0"}
TYPES = {"point": "vec2", "color": "color", "switch": "bool", "text": "string"}
UA = {"User-Agent": "AbsentMotion-effect-thumbs/1.0"}


def adb(*args):
    return subprocess.run(ADB + [str(a) for a in args], check=True, capture_output=True, text=True).stdout


def push(local, name):
    adb("push", local, f"/data/local/tmp/am-{name}")
    adb("shell", "run-as", PKG, "cp", f"/data/local/tmp/am-{name}", f"{APP_DIR}/{name}")
    adb("shell", "rm", f"/data/local/tmp/am-{name}")


def fetch(url):
    return urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=120).read()


def download(title, path, credit=None):
    query = urllib.parse.urlencode({"action": "query", "titles": title, "prop": "imageinfo", "iiprop": "url|extmetadata",
                                    "iiurlwidth": 960, "format": "json", "formatversion": 2})
    info = json.loads(fetch("https://commons.wikimedia.org/w/api.php?" + query))["query"]["pages"][0]["imageinfo"][0]
    licence = info["extmetadata"].get("License", {}).get("value", "")
    if licence in CREDITED and not credit:
        sys.exit(f"{title}: licence '{licence}' needs a \"credit\" in tools/effect_showcase.json")
    if licence not in FREE | CREDITED:
        sys.exit(f"{title}: licence '{licence}', only CC0, public domain or credited CC BY 3.0/4.0 photos may be used")
    path.write_bytes(fetch(info["thumburl"]))
    image = Image.open(path).convert("RGB")
    image.thumbnail((1024, 1024), Image.LANCZOS)
    image.save(path, quality=92)


def photo(name, work, made, side=RENDER):
    if name in made:
        return made[name]
    spec = SHOWCASE["photos"][name]
    if "grid" in spec:
        made[name] = Image.new("RGB", (side, side), (38, 40, 50))
        draw = ImageDraw.Draw(made[name])
        for k in range(0, side + 1, spec["grid"]):
            draw.line([(k, 0), (k, side)], fill=(78, 82, 98), width=2)
            draw.line([(0, k), (side, k)], fill=(78, 82, 98), width=2)
        return made[name]
    if "from" in spec:
        base = photo(spec["from"], work, made, side)
        lo, hi = spec["cut"]
        mask = base.convert("L").point(lambda v: max(0, min(255, round((v / 255 - lo) / (hi - lo) * 255))))
        made[name] = Image.composite(base, Image.new("RGB", base.size, spec["backdrop"]), mask)
        return made[name]
    source = work / f"source-{name}.jpg"
    if not source.exists():
        download(spec["commons"], source, spec.get("credit"))
    image = Image.open(source).convert("RGB")
    cx, cy, part = spec["crop"]
    s = part * min(image.size)
    x = min(max(cx * image.width - s / 2, 0), image.width - s)
    y = min(max(cy * image.height - s / 2, 0), image.height - s)
    made[name] = image.resize((side, side), Image.LANCZOS, box=(x, y, x + s, y + s))
    return made[name]


def photos(work):
    work.mkdir(parents=True, exist_ok=True)
    made = {}
    for name in ("colour", "landscape", "portrait", "sunset", "greenscreen"):
        photo(name, work, made, HERO).save(work / f"{name}.png")


def before(image, at):
    over = image.convert("RGBA")
    x = round(at * RENDER)
    draw = ImageDraw.Draw(over)
    draw.rectangle([x, 0, RENDER, RENDER], fill=(0, 0, 0, 0))
    draw.rectangle([x - 2, 0, x - 1, RENDER], fill=(255, 255, 255, 255))
    return over


def value(kind, v):
    if kind == "point":
        return ",".join(f"{float(x):.6f}" for x in v)
    if kind == "color":
        c = v.lower()
        return "#ff" + c[1:] if len(c) == 7 else c
    if kind == "switch":
        return "true" if v is True or v == 1 else "false"
    if kind == "text":
        return html.escape(v)
    return f"{float(v):.6f}"


def key_tag(v, kind, format_value):
    return f'<kf t="{v["t"]:.6f}" v="{format_value(v["v"])}"' + (f' e="{v["e"]}"' if v.get("e") else "") + "/>"


def prop(p, v):
    kind = TYPES.get(p["type"], "float")
    if isinstance(v, tuple):
        keys = "".join(f'<kf t="{t:.6f}" v="{value(p["type"], x)}"' + (f' e="{e}"' if e else "") + "/>" for t, x, e in v)
        return f'<property name="{p["id"]}" type="{kind}">{keys}</property>'
    if isinstance(v, list) and v and isinstance(v[0], dict):
        keys = "".join(key_tag(k, kind, lambda x: value(p["type"], x)) for k in v)
        return f'<property name="{p["id"]}" type="{kind}">{keys}</property>'
    if isinstance(v, list) and (p["type"] in ("float", "angle") or isinstance(v[0], list)):
        keys = "".join(f'<kf t="{k / (len(v) - 1):.6f}" v="{value(p["type"], x)}"/>' for k, x in enumerate(v))
        return f'<property name="{p["id"]}" type="{kind}">{keys}</property>'
    return f'<property name="{p["id"]}" type="{kind}" value="{value(p["type"], v)}"/>'


def layer(id, image, effect="", half=RENDER // 2, keys=None, end=999, shape=".rect"):
    c = RENDER // 2
    hw, hh = half if isinstance(half, list) else (half, half)
    if not keys:
        location = f'<location value="{c},{c},0"/>'
    elif isinstance(keys[0], dict):
        location = "<location>" + "".join(key_tag(k, "vec2", lambda xy: f"{c + xy[0]},{c + xy[1]},0") for k in keys) + "</location>"
    else:
        location = "<location>" + "".join(f'<kf t="{k / (len(keys) - 1):.6f}" v="{c + x},{c + y},0"/>' for k, (x, y) in enumerate(keys)) + "</location>"
    return (f'<shape id="{id}" label="{image}" startTime="0" endTime="{end}" s="{shape}" fillType="media" mediaFillMode="fill" '
            f'fillImage="file://{APP_PATH}/{image}.png"><transform>{location}</transform>'
            f'<property name="size" type="vec2" value="{hw},{hh}"/>{effect}</shape>')


def parented(id, image, effect, half, end):
    c = RENDER // 2
    keys = lambda tag, values: f"<{tag}>" + "".join(f'<kf t="{k / (len(values) - 1):.6f}" v="{v}"/>' for k, v in enumerate(values)) + f"</{tag}>"
    parent = (f'<nullobj id="{id}" label="parent" startTime="0" endTime="{end}"><transform><location value="{c},{c},0"/>'
              f'{keys("scale", ["1,1", "1.6,1.6", "1,1"])}{keys("rotation", [0, 360])}</transform></nullobj>')
    child = (f'<shape id="{id + 1}" label="{image}" startTime="0" endTime="{end}" s=".rect" fillType="media" mediaFillMode="fill" '
             f'fillImage="file://{APP_PATH}/{image}.png" parent="{id}"><transform><location value="{RENDER // 5},0,0"/></transform>'
             f'<property name="size" type="vec2" value="{half},{half}"/>{effect}</shape>')
    return parent + child


def words(id, content, effect="", end=999, font="googlefonts?name=Montserrat&amp;weight=700", size=18, y=0, opacity=None):
    c = RENDER // 2
    alpha = ""
    if isinstance(opacity, list) and opacity and isinstance(opacity[0], dict):
        alpha = "<opacity>" + "".join(key_tag(k, "float", lambda x: f"{float(x):.6f}") for k in opacity) + "</opacity>"
    elif opacity is not None:
        alpha = f'<opacity value="{float(opacity):.6f}"/>'
    return (f'<text id="{id}" label="text" startTime="0" endTime="{end}" fillType="color" size="{size}" wrapWidth="{RENDER - 48}" '
            f'align="center" font="{font}"><transform><location value="{c},{c + y},0"/>{alpha}</transform>'
            f'<fillColor value="#ffffffff"/><content>{content}</content>{effect}</text>')


def floor_bar(at, end):
    c = RENDER // 2
    return (f'<shape id="5" label="floor" startTime="0" endTime="{end}" s=".rect" fillType="color">'
            f'<transform><location value="{c},{at * RENDER:.2f},0"/></transform>'
            f'<property name="size" type="vec2" value="{c - 28},2"/><fillColor value="#99ffffff"/></shape>')


def sketch(id, effect="", end=999):
    c = RENDER // 2
    spiral = [(math.cos(k / 9) * (14 + k * 1.1), math.sin(k / 9) * (14 + k * 1.1)) for k in range(100)]
    wave = [(-130 + k * 6.5, 130 + math.sin(k / 3) * 18) for k in range(41)]
    strokes = "".join(f'<stroke color="{colour}" width="{width}" type="pen" points="' + ";".join(f"{x:.1f},{y:.1f},1" for x, y in line) + '"/>'
                      for line, colour, width in [(spiral, "#ffffc23d", 16), (wave, "#ff5eb7d9", 12)])
    return (f'<drawing id="{id}" label="drawing" startTime="0" endTime="{end}"><transform><location value="{c},{c - 20},0"/></transform>'
            f"{strokes}{effect}</drawing>")


def backdrops(show):
    return ["grid"] if show.get("layout") in ("move", "repeat", "text", "drawing", "parent") else [show["under"]] if "under" in show else []


def path_layer(show, end):
    c, (shape, half) = RENDER // 2, show["path"]
    return (f'<shape id="4" label="path" startTime="0" endTime="{end}" fillType="none" s="{shape}"><transform>'
            f'<location value="{c},{c},0"/></transform><property name="size" type="vec2" value="{half},{half}"/>'
            '<path-stroke><color value="#66ffffff"/><size value="3"/></path-stroke></shape>')


def slug(name):
    return re.sub("[^a-z0-9]+", "-", name.lower()).strip("-")


def preset_params(preset, seconds):
    out = {}
    for pid, v in preset["params"].items():
        if isinstance(v, list) and v and isinstance(v[0], list):
            fit = min(1, seconds / max(max(k[0] for k in v), 1e-3))
            out[pid] = tuple((min(1, k[0] * fit / seconds), k[1], k[2] if len(k) > 2 else None) for k in v)
        else:
            out[pid] = v
    return out


def scene(show, effect, preset=None):
    fx = ""
    if effect:
        params = {p["id"]: p["default"] for p in effect["params"]}
        chosen = {**preset_params(preset, show["animate"] / BASE_FPS), **show.get("params", {})} if preset else show.get("params", {})
        unknown = set(chosen) - set(params)
        if unknown:
            sys.exit(f"{effect['id']}: no such parameter {', '.join(sorted(unknown))}")
        params.update(chosen)
        pins = "".join(prop({"id": f"rest{k}", "type": "point"}, rest) + prop({"id": f"pin{k}", "type": "point"}, at)
                       for k, (rest, at) in enumerate(show.get("pins", []), 1))
        fx = f'<effect id="absent.{effect["id"]}" hidden="false">' + "".join(prop(p, params[p["id"]]) for p in effect["params"]) + pins + show.get("xml", "") + "</effect>"
    fps, total = (ANIM_FPS, round(show["animate"] * 1000 / BASE_FPS)) if "animate" in show else (30, 1000)
    layers = [layer(1, name, end=total - 1) for name in backdrops(show)]
    if "path" in show:
        layers.append(path_layer(show, total - 1))
    if "floor" in show:
        layers.append(floor_bar(show["floor"], total - 1))
    if show.get("layout") == "text":
        layers.append(words(2, show["text"], fx, total - 1, show.get("font", "googlefonts?name=Montserrat&amp;weight=700"), show.get("size", 18), show.get("y", 0), show.get("opacity")))
    elif show.get("layout") == "drawing":
        layers.append(sketch(2, fx, total - 1))
    elif show.get("layout") == "parent":
        layers.append(parented(2, show["photo"], fx, show.get("half") or RENDER // 8, total - 1))
    else:
        half = show.get("half") or {"move": RENDER // 4, "repeat": RENDER // 12}.get(show.get("layout"), RENDER // 2)
        layers.append(layer(2, show["photo"], fx, half, show.get("keys"), total - 1, show.get("shape", ".rect")))
    if "split" in show:
        layers.append(layer(3, f'{show["photo"]}-before{round(show["split"] * 100)}', end=total - 1))
    return (f'<scene title="thumb" width="{RENDER}" height="{RENDER}" fps="{fps}" totalTime="{total}" bgcolor="#00000000">'
            + "".join(layers) + "</scene>")


class Batch:
    def __init__(self, work):
        self.work, self.jobs, self.images, self.raw = work, [], {}, {}

    def add(self, name, xml, frames, size=None):
        (self.work / f"{name}.xml").write_text(xml)
        push(self.work / f"{name}.xml", f"{name}.xml")
        names = [f"thumbs-{name}-{f}" for f in frames]
        self.jobs += [f"{APP_PATH}/{name}.xml {f} {out}" + (f" {size}" if size else "") for f, out in zip(frames, names)]
        return names

    def run(self):
        (self.work / "list.txt").write_text("\n".join(self.jobs) + "\n")
        push(self.work / "list.txt", "list.txt")
        adb("logcat", "-c")
        adb("shell", "am", "force-stop", PKG)
        adb("shell", "am", "start", "-n", f"{PKG}/app.absentmotion.MainActivity", "--es", "batch", f"{APP_PATH}/list.txt")
        deadline = time.time() + 60 + 10 * len(self.jobs)
        while "batch done" not in (log := adb("logcat", "-d", "-s", "AMTest")):
            if time.time() > deadline:
                sys.exit(f"the app did not finish {len(self.jobs)} stills in time")
            time.sleep(1)
        for job in self.jobs:
            out = job.split()[2]
            if f"still {out} ok=true" not in log:
                sys.exit(f"{out}: the app could not render the still")
            adb("pull", f"{OUT_DIR}/{out}.png", self.work / f"{out}.png")
            adb("shell", "rm", f"{OUT_DIR}/{out}.png")
            self.raw[out] = Image.open(self.work / f"{out}.png").convert("RGBA")
            self.images[out] = self.raw[out].resize((THUMB, THUMB), Image.LANCZOS)

    def __getitem__(self, names):
        return [self.images[n] for n in names]


def span(count):
    return round(count * ANIM_FPS / BASE_FPS)


WORDS = ROOT / "tools/publish_forbidden.txt"
FORBIDDEN = [re.compile(w.strip().encode(), re.I) for w in WORDS.read_text(encoding="utf-8").splitlines() if w.strip()] if WORDS.exists() else []


def clean(path):
    data = path.read_bytes()
    return not any(p.search(data) for p in FORBIDDEN)


def save_still(image, path, quality, **options):
    for q in range(quality, quality - 6, -1):
        image.save(path, quality=q, **options)
        if clean(path):
            return
    sys.exit(f"{path.name}: its bytes keep spelling a word tools/publish_check.sh refuses")


def save_animated(frames, path, fps=ANIM_FPS, limit=ANIM_BYTES):
    opaque = all(f.getextrema()[3][0] == 255 for f in frames)
    frames = [f.convert("RGB") if opaque else f for f in frames]
    for quality in [q - step for q in range(80, 20, -10) for step in (0, 2, 4)]:
        frames[0].save(path, save_all=True, append_images=frames[1:], duration=round(1000 / fps), loop=0,
                       quality=quality, method=6, minimize_size=False)
        if path.stat().st_size <= limit and clean(path):
            return quality
    sys.exit(f"{path.name} stays above {limit} bytes")


def save_slow(frames, path):
    count = round(len(frames) * BASE_FPS / ANIM_FPS)
    path.parent.mkdir(parents=True, exist_ok=True)
    return save_animated([frames[min(len(frames) - 1, round(i * ANIM_FPS / BASE_FPS))] for i in range(count)], path, BASE_FPS, SLOW_BYTES)


def grid(images, size=THUMB):
    if len(images) == 1:
        return images[0]
    side = size // 2
    out = Image.new("RGBA", (size, size))
    for i, image in enumerate(images):
        cell = Image.alpha_composite(Image.new("RGBA", image.size, (0, 0, 0, 255)), image).resize((side - 4, side - 4), Image.LANCZOS)
        out.paste(cell, (i % 2 * side + 2, i // 2 * side + 2))
    return out


def detail(image):
    return ImageStat.Stat(Image.alpha_composite(Image.new("RGBA", image.size, (128, 128, 128, 255)), image).convert("L")).stddev[0]


def change(a, b):
    grey = Image.new("RGBA", a.size, (128, 128, 128, 255))
    a, b = Image.alpha_composite(grey, a).convert("RGB"), Image.alpha_composite(grey, b).convert("RGB")
    return sum(ImageStat.Stat(ImageChops.difference(a, b)).mean) / 3


def sheet(path, thumbs):
    cols = 8
    rows = -(-len(thumbs) // cols)
    out = Image.new("RGB", (cols * (THUMB + 8), rows * (THUMB + 24)), (34, 36, 44))
    draw = ImageDraw.Draw(out)
    for i, (key, image, diff) in enumerate(thumbs):
        x, y = (i % cols) * (THUMB + 8) + 4, (i // cols) * (THUMB + 24) + 4
        out.paste(Image.alpha_composite(Image.new("RGBA", image.size, (60, 62, 72, 255)), image).convert("RGB"), (x, y))
        draw.text((x, y + THUMB + 4), f"{key} {diff:.1f}", fill=(255, 255, 255) if diff >= SAME else (255, 90, 90))
    out.save(path)


def heroes(work, batch, planned, plain):
    big, jobs = Batch(work), []
    for key, show, base, rendered, target in planned:
        frames = list(range(span(show["animate"]))) if show.get("animate") else show.get("frames", [show.get("frame", 0)])
        if show.get("animate"):
            small, reference = batch[rendered], batch[plain[base]]
            changes = [change(f, r) for f, r in zip(small, reference)]
            floor = 0.75 * max(detail(f) for f in small + reference)
            keep = [i for i, f in enumerate(small) if detail(f) >= floor] or list(range(len(small)))
            frames = [frames[max(keep, key=lambda i: changes[i])]]
        if len(frames) == 1:
            effect = json.loads((PACK / f"{show.get('effect', key)}.json").read_text())
            jobs.append((key, big.add(f"{key}.hero", scene(show, effect), frames, HERO)))
        else:
            jobs.append((key, rendered))
    big.run()
    total = 0
    for key, names in jobs:
        images = [big.raw.get(n) or batch.raw[n] for n in names]
        image = grid(images, HERO) if len(images) > 1 else images[0].resize((HERO, HERO), Image.LANCZOS)
        out = image if image.getextrema()[3][0] < 255 else image.convert("RGB")
        target = PACK / "thumb" / f"{key}.hero.avif"
        save_still(out, target, HERO_QUALITY)
        total += target.stat().st_size
        print(f"{target.name:40} {target.stat().st_size // 1024} KB", flush=True)
    print(f"{len(jobs)} large pictures, {total // 1024} KB in all", flush=True)


def main():
    args = argparse.ArgumentParser(description="Renders the effect thumbnails on the emulator from tools/effect_showcase.json.")
    args.add_argument("--work", type=Path, required=True, help="folder for the downloaded photos and renders, outside the repository")
    args.add_argument("--sheet", type=Path, help="also write a contact sheet of the thumbnails here")
    args.add_argument("--only-options", action="store_true", help="render only the per-option pictures of choice settings listed under \"options\"")
    args.add_argument("--heroes", action="store_true", help="write only the large effect-page pictures (thumb/<key>.hero.avif)")
    args.add_argument("--photos", action="store_true", help="only write the photos Community effect thumbnails are rendered on (<work>/<name>.png) and stop")
    args.add_argument("--sample", type=Path, help="only write the photo the app previews added effects on (WebP) and stop")
    args.add_argument("keys", nargs="*", help="only these effects (default: every effect in index.json)")
    opts = args.parse_args()
    if opts.photos:
        return photos(opts.work)
    if opts.sample:
        opts.work.mkdir(parents=True, exist_ok=True)
        return save_still(photo("colour", opts.work, {}, SAMPLE), opts.sample, 80, method=6)
    index = json.loads((PACK / "index.json").read_text())
    keys = opts.keys or index + [s["key"] for k in index for s in json.loads((PACK / f"{k}.json").read_text()).get("shortcuts", [])]
    missing = [k for k in keys if k not in SHOWCASE["effects"]]
    if missing:
        sys.exit("no showcase for " + " ".join(missing))
    opts.work.mkdir(parents=True, exist_ok=True)
    adb("shell", "am", "force-stop", PKG)
    adb("shell", "run-as", PKG, "mkdir", "-p", APP_DIR)
    made, pushed, plain, thumbs, unchanged = {}, set(), {}, [], []
    batch, planned, options = Batch(opts.work), [], []
    def need(show):
        for name in ([show["photo"]] if "photo" in show else []) + backdrops(show):
            if name not in pushed:
                photo(name, opts.work, made).save(opts.work / f"{name}.png")
                push(opts.work / f"{name}.png", f"{name}.png")
                pushed.add(name)

    for key in keys:
        show = SHOWCASE["effects"][key]
        need(show)
        if "split" in show:
            name = f'{show["photo"]}-before{round(show["split"] * 100)}'
            if name not in pushed:
                before(made[show["photo"]], show["split"]).save(opts.work / f"{name}.png")
                push(opts.work / f"{name}.png", f"{name}.png")
                pushed.add(name)
        animated = show.get("animate", 0)
        frames = list(range(span(animated))) if animated else show.get("frames", [show.get("frame", 0)])
        base = (show.get("photo"), show.get("text"), show.get("under"), show.get("split"), tuple(frames), show.get("layout"),
                json.dumps(show.get("keys")), animated, json.dumps(show.get("path")), json.dumps(show.get("half")), show.get("shape"),
                show.get("y"), json.dumps(show.get("opacity")), show.get("floor"))
        if base not in plain:
            plain[base] = batch.add(f"plain{len(plain)}", scene(show, None), frames)
        effect = json.loads((PACK / f"{show.get('effect', key)}.json").read_text())
        for pid in [] if opts.heroes else show.get("options", []):
            param = next(p for p in effect["params"] if p["id"] == pid and p["type"] == "choice")
            for i in range(len(param["options"])):
                name = f"{key}.{pid}.{i}"
                look = dict(show, params={**show.get("params", {}), pid: i})
                options.append((batch.add(name, scene(look, effect), [frames[0]])[0], PACK / "thumb" / f"{name}.webp"))
        if opts.only_options:
            continue
        planned.append((key, show, base, batch.add(key, scene(show, effect), frames), PACK / "thumb" / f"{key}.webp"))
        for preset in [] if opts.heroes else effect.get("presets", []):
            name = f'{key}.{slug(preset["name"])}'
            custom = show.get("presets", {}).get(slug(preset["name"]), preset["name"])
            sample = {k: show[k] for k in ("layout", "photo", "half", "shape", "under") if k in show}
            sample.update(custom if isinstance(custom, dict) else {"text": custom})
            sample["animate"] = PRESET_FRAMES
            need(sample)
            frames = list(range(span(PRESET_FRAMES)))
            base = ("preset", json.dumps(sample, sort_keys=True))
            if base not in plain:
                plain[base] = batch.add(f"plain{len(plain)}", scene(sample, None), frames)
            planned.append((name, sample, base, batch.add(name, scene(sample, effect, preset), frames), PACK / "thumb" / f"{name}.webp"))
    batch.run()
    if opts.heroes:
        heroes(opts.work, batch, planned, plain)
        adb("shell", "run-as", PKG, "rm", "-r", APP_DIR)
        return
    for out, target in options:
        image = batch.raw[out]
        left = (image.width - OPTION) // 2
        picture = Image.alpha_composite(Image.new("RGBA", image.size, (0, 0, 0, 255)), image).crop((left, left, left + OPTION, left + OPTION)).convert("RGB")
        save_still(picture, target, 80, lossless=True, method=6)
        print(f"{target.name:32} {target.stat().st_size // 1024} KB", flush=True)
    for key, show, base, rendered, target in planned:
        reference, frames = batch[plain[base]], batch[rendered]
        if show.get("animate"):
            changes = [change(f, r) for f, r in zip(frames, reference)]
            diff, moving = max(changes), max(change(frames[0], f) for f in frames)
            image = frames[changes.index(diff)]
        else:
            image, moving = grid(frames), None
            diff = change(image, grid(reference))
        thumbs.append((key, image, diff))
        note = "   <- hardly visible" if diff < SAME else "   <- does not move" if moving is not None and moving < SAME else ""
        if show.get("animate"):
            if show.get("bounce"):
                frames = frames + frames[-2:0:-1]
            quality = save_animated(frames, target)
            note += f"   animated q{quality} {target.stat().st_size // 1024} KB"
            if getattr(Image.open(target), "n_frames", 1) > 1:
                slow = save_slow(frames, SLOW / target.name)
                note += f", compatible q{slow} {(SLOW / target.name).stat().st_size // 1024} KB"
            else:
                (SLOW / target.name).unlink(missing_ok=True)
        else:
            out = image if image.getextrema()[3][0] < 255 else image.convert("RGB")
            save_still(out, target, 82, method=6)
        print(f"{key:20} {show.get('photo', show.get('layout')):12} {diff:6.1f}{note}", flush=True)
        if diff < SAME or (moving is not None and moving < SAME):
            unchanged.append(key)
    adb("shell", "run-as", PKG, "rm", "-r", APP_DIR)
    if not opts.keys and not opts.only_options:
        for stale in (PACK / "thumb").iterdir():
            if not stale.name.endswith(".hero.avif") and stale.name not in {entry[4].name for entry in planned} | {target.name for _, target in options}:
                stale.unlink()
        for stale in SLOW.iterdir():
            if stale.name not in {entry[4].name for entry in planned if entry[1].get("animate")}:
                stale.unlink()
    if opts.sheet:
        sheet(opts.sheet, thumbs)
    if unchanged:
        sys.exit("hardly visible: " + " ".join(unchanged))


if __name__ == "__main__":
    main()
