#!/usr/bin/env python3
import json
import os
import subprocess
import sys
import tempfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools/render_bench"))
from run import effect_keys, effect_xml

LIBRARY = ROOT / "third_party/skia/out/mac-v2-2-arm64/libskia.a"
BINARY = os.environ.get("BIN", str(ROOT / "build/render_bench/current/render_bench"))
FRAME, STILLS = 1000 / 30, 12
MOVE = '<location><kf t="0" v="-60,380,0"/><kf t="0.5" v="1140,700,0"/><kf t="1" v="-60,380,0"/></location>'
TURN = ('<location value="540,540,0"/><scale><kf t="0" v="0.6,0.6"/><kf t="0.5" v="1.7,1.7"/><kf t="1" v="0.6,0.6"/></scale>'
        '<rotation><kf t="0" v="0"/><kf t="1" v="1000"/></rotation>')
TILT = '<tilt value="30,20"/>'


def layer(place, effects):
    return ('<shape id="5" startTime="0" endTime="3999" fillType="media" fillImage="synthetic" mediaFillMode="fill" s=".rect">'
            f'<transform>{place}</transform><property name="size" type="vec2" value="420,300"/>{effects}</shape>')


def turned(inside):
    return ('<embedScene id="9" startTime="0" endTime="3999"><transform><location value="540,540,0"/><tilt value="25,35"/></transform>'
            f'<scene width="1080" height="1080" fps="30" totalTime="3999">{inside}</scene></embedScene>')


CASES = {
    "plain layer": (lambda e: layer(TURN, e), "", 1000),
    "tilted layer": (lambda e: layer(TURN + TILT, e), "", 1000),
    "tilted layer with Tiles and Auto Shake": (lambda e: layer(TURN + TILT, e), "tiles autoshake", 1000),
    "layer with Glow": (lambda e: layer(TURN, e), "glow", 1000),
    "layer with Glow and Tiles": (lambda e: layer(TURN, e), "glow tiles", 1000),
    "turned group, Random Displace and Circular Ripple": (lambda e: turned(layer(MOVE, e)), "randomdisplace circularripple", 1500),
    "turned group, Oscillate and Gaussian Blur": (lambda e: turned(layer(MOVE, e)), "oscillate gaussianblur", 1500),
    "turned group, Auto Shake and Wave Warp": (lambda e: turned(layer(MOVE, e)), "autoshake wavewarp", 2000),
}


def draw(work, content, times, playing=False):
    work.mkdir(parents=True, exist_ok=True)
    text = f'<?xml version="1.0" encoding="UTF-8"?><scene title="t" width="1080" height="1080" bgcolor="#ff283848" totalTime="3999" fps="30">{content}</scene>'
    (work / "scene.xml").write_text(text)
    (work / "effects.txt").write_text("\n".join(effect_xml(k) for k in effect_keys(text)) + "\n")
    env = {k: v for k, v in os.environ.items() if k not in ("AM_FAST", "AM_GPU")}
    if playing:
        env["AM_FAST"] = "1"
    r = subprocess.run([BINARY, str(work / "effects.txt"), str(work / "scene.xml"), "0.25", "0", str(work), *map(str, times)], capture_output=True, text=True, env=env)
    if r.returncode != 0 or r.stderr.strip():
        raise RuntimeError(r.stderr)
    last = json.loads(r.stdout.strip().splitlines()[-1])
    return [np.fromfile(work / f"frame{i}.rgba", dtype=np.uint8).reshape(last["height"], last["width"], 4)[..., :3].astype(float) for i in range(len(times))]


def measure(tmp, name):
    build, effects, at = CASES[name]
    fx = "".join(f'<effect id="absent.{k}"/>' for k in effects.split())
    work = Path(tmp) / name
    stills = draw(work / "still", build(fx), [at] + [at + FRAME * ((i + 0.5) / STILLS - 0.5) for i in range(STILLS)])
    exact = np.mean(stills[1:], 0)
    blurred = build(fx + '<effect id="absent.motionblur"/>')
    apart = lambda picture: float(np.abs(picture - exact).mean())
    return apart(stills[0]), apart(draw(work / "export", blurred, [at])[0]), apart(draw(work / "play", blurred, [at], True)[0])


def main():
    if not LIBRARY.exists():
        print("skipped: the host Skia build is missing")
        return 0
    failures = 0
    with tempfile.TemporaryDirectory() as tmp, ThreadPoolExecutor(4) as pool:
        for name, (sharp, export, playing) in zip(CASES, pool.map(lambda n: measure(tmp, n), CASES)):
            limit = max(0.5 * sharp, 1.5)
            for kind, value in (("export", export), ("playing", playing)):
                if value > limit:
                    failures += 1
                    print(f"FAIL {name}, {kind}: {value:.2f} from the exact blur, without blur {sharp:.2f}")
            print(f"{name}: without blur {sharp:.2f}, export {export:.2f}, playing {playing:.2f}")
    print(f"motion blur: {len(CASES)} cases, {failures} failures")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
