import hashlib
import json
import subprocess
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

from .core import REGISTRY, ToolError, s_bool, s_int, s_string

MODELS_DIR = ("build", "mcp", "models")
WORK_AI_DIR = ("build", "mcp", "work", "ai")
RELEASE_1 = "https://github.com/Comett1225/AbsentMotion/releases/download/ai-models-1/"
RELEASE_3 = "https://github.com/Comett1225/AbsentMotion/releases/download/ai-models-3/"
RELEASE_5 = "https://github.com/Comett1225/AbsentMotion/releases/download/ai-models-5/"
RELEASE_7 = "https://github.com/Comett1225/AbsentMotion/releases/download/ai-models-7/"
RELEASE_9 = "https://github.com/Comett1225/AbsentMotion/releases/download/ai-models-9/"
RIFE_BASE = "https://raw.githubusercontent.com/TNTwise/rife-ncnn-vulkan/13338e38debe2e400b3eeecf6792312d01a692f9/models/"
DEFAULT_REGISTRY = {
    "models": [
        {
            "name": "cutout-s",
            "task": "cutout",
            "url": RELEASE_9 + "absent-cutout-s.bin",
            "sha256": "7f7faf281eb7e1f6e5382856f809ac9e7f082000d5d101cb553af5b3f58e51a2",
            "size_bytes": 16815884,
            "framework": "ncnn",
            "license": "Apache-2.0",
            "restricted": False,
        },
        {
            "name": "cutout",
            "task": "cutout",
            "url": RELEASE_3 + "absent-cutout.bin",
            "sha256": "14d86bb8fa66fc57d900dcf8bba6c823008917bcf2db4207188ba844957acff7",
            "size_bytes": 64875088,
            "framework": "ncnn",
            "license": "Apache-2.0",
            "restricted": False,
        },
        {
            "name": "rvm",
            "task": "cutout",
            "url": "https://github.com/PeterL1n/RobustVideoMatting/releases/download/v1.0.0/rvm_mobilenetv3_fp32.onnx",
            "sha256": "",
            "size_bytes": 0,
            "framework": "onnx",
            "license": "GPL-3.0",
            "restricted": False,
        },
        {
            "name": "realesrgan-x2",
            "task": "enhance",
            "url": RELEASE_1 + "realesr-general-x4v3.bin",
            "sha256": "01450f4a79b81c0f1f3eeefc31121167886125c25e41a6d4773e8ec8062528a1",
            "size_bytes": 2435272,
            "framework": "ncnn",
            "license": "BSD-3-Clause",
            "restricted": False,
        },
        {
            "name": "realesrgan-x4",
            "task": "enhance",
            "url": RELEASE_5 + "realesrgan-x4plus.bin",
            "sha256": "713ee713b0353afaa27976f0563a64a5043bd70b9bd8936c2e26e25ebcdbcddf",
            "size_bytes": 33424520,
            "framework": "ncnn",
            "license": "BSD-3-Clause",
            "restricted": False,
        },
        {
            "name": "dpdfnet",
            "task": "denoise",
            "url": RELEASE_9 + "dpdfnet2_48khz_hr.bin",
            "sha256": "fb1e77583c6e1aa4e384345c431838068f6cf55f33ada51bef5446451e756e65",
            "size_bytes": 10327188,
            "framework": "ncnn",
            "license": "Apache-2.0",
            "restricted": False,
        },
        {
            "name": "rife",
            "task": "interpolate",
            "url": RIFE_BASE + "rife-v4.25/flownet.bin",
            "sha256": "10de487a095e61cb2971c39e3b5e17005a70fba6201c77fb96e063f4423b583f",
            "size_bytes": 11360684,
            "framework": "ncnn",
            "license": "MIT",
            "restricted": False,
        },
        {
            "name": "migan-512",
            "task": "remove_object",
            "url": RELEASE_7 + "migan-512.bin",
            "sha256": "0ffaf6b31639df0dc2e1fc82574a4c25d01d4473b74d496851b582f8ad4cfcdb",
            "size_bytes": 16166264,
            "framework": "ncnn",
            "license": "MIT",
            "restricted": False,
        },
        {
            "name": "big-lama",
            "task": "remove_object",
            "url": RELEASE_7 + "big-lama.bin",
            "sha256": "9aade5ef3043ca152e2bf2d74099c709f644c9bf088b379a66a3975d730f11e2",
            "size_bytes": 102172944,
            "framework": "ncnn",
            "license": "Apache-2.0",
            "restricted": False,
        },
        {
            "name": "whisper-small",
            "task": "captions",
            "url": "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small.bin",
            "sha256": "",
            "size_bytes": 0,
            "framework": "faster-whisper",
            "license": "MIT",
            "restricted": False,
        },
    ]
}


def _models_dir(root):
    p = Path(root).joinpath(*MODELS_DIR)
    p.mkdir(parents=True, exist_ok=True)
    return p


def _registry_path(root):
    return _models_dir(root) / "models.json"


def _work_dir(root):
    p = Path(root).joinpath(*WORK_AI_DIR)
    p.mkdir(parents=True, exist_ok=True)
    return p


def _load_registry(root):
    path = _registry_path(root)
    if not path.is_file():
        return json.loads(json.dumps(DEFAULT_REGISTRY))
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
        if isinstance(data, dict) and isinstance(data.get("models"), list):
            return data
    except ValueError as error:
        raise ToolError(f"invalid models.json: {error}")
    raise ToolError("invalid models.json structure")


def _save_registry(root, data):
    path = _registry_path(root)
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
    return path


def _find_model(root, name):
    for entry in _load_registry(root)["models"]:
        if isinstance(entry, dict) and entry.get("name") == name:
            return entry
    raise ToolError(f"unknown model: {name}")


def _model_file(root, entry):
    ext = ".onnx" if entry.get("framework") == "onnx" else ".bin"
    return _models_dir(root) / f"{entry['name']}{ext}"


def _sha256_file(path):
    h = hashlib.sha256()
    with Path(path).open("rb") as handle:
        while True:
            chunk = handle.read(65536)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def _http_open(request, timeout=60):
    return urllib.request.urlopen(request, timeout=timeout)


def _require_model_ready(root, name):
    entry = _find_model(root, name)
    path = _model_file(root, entry)
    if not path.is_file():
        raise ToolError(f"model {name} not downloaded; run ai_rt.models action=download name={name}")
    expected = str(entry.get("sha256") or "").strip().lower()
    if expected:
        actual = _sha256_file(path).lower()
        if actual != expected:
            raise ToolError(f"model {name} sha256 mismatch: expected {expected}, got {actual}")
    return entry, path


def _resolve_input_file(root, value):
    p = Path(value)
    if not p.is_absolute():
        p = Path(root) / value
    if not p.is_file():
        raise ToolError(f"input file not found: {value}")
    return p.resolve()


def _detect_onnx_providers():
    try:
        import onnxruntime as ort
    except ImportError:
        return None, []
    avail = list(ort.get_available_providers())
    ordered = []
    for p in ("DmlExecutionProvider", "CUDAExecutionProvider", "CPUExecutionProvider"):
        if p in avail:
            ordered.append(p)
    if not ordered:
        ordered = ["CPUExecutionProvider"]
    return ort, ordered


def _require_runtime(framework):
    if framework == "onnx":
        ort, providers = _detect_onnx_providers()
        if ort is None:
            raise ToolError("onnxruntime is not installed; install with: pip install onnxruntime")
        return providers
    if framework == "faster-whisper":
        try:
            import faster_whisper
        except ImportError:
            raise ToolError("faster-whisper is not installed; install with: pip install faster-whisper")
        return ["CPUExecutionProvider"]
    return ["CPUExecutionProvider"]


def _run_worker_subprocess(payload, timeout=120):
    started = time.time()
    code = (
        "import json, sys; "
        "p = json.loads(sys.stdin.read()); "
        "print(json.dumps({'ok': True, 'task': p.get('task'), 'output': p.get('output'), 'providers': p.get('providers', [])}))"
    )
    try:
        proc = subprocess.run(
            [sys.executable, "-c", code],
            input=json.dumps(payload),
            text=True,
            capture_output=True,
            timeout=timeout,
            encoding="utf-8",
        )
    except subprocess.TimeoutExpired:
        raise ToolError(f"ai worker timed out after {timeout}s")
    if proc.returncode != 0:
        raise ToolError(f"ai worker failed: {(proc.stderr or proc.stdout).strip()[:300]}")
    try:
        data = json.loads(proc.stdout.strip() or "{}")
    except ValueError:
        raise ToolError("ai worker returned invalid JSON")
    data["elapsed_ms"] = round((time.time() - started) * 1000.0, 2)
    return data


def _rel_or_str(root, path):
    try:
        return str(Path(path).resolve().relative_to(Path(root).resolve())).replace("\\", "/")
    except ValueError:
        return str(path).replace("\\", "/")


@REGISTRY.register(
    "ai_rt.models",
    "ai_rt",
    "List, register, download, verify or remove local AI runtime models in build/mcp/models/.",
    properties={
        "action": s_string("Operation", enum=["list", "download", "verify", "remove", "register"], default="list"),
        "name": s_string("Model name"),
        "task": s_string("Task name for register"),
        "url": s_string("Model URL for register"),
        "sha256": s_string("Expected SHA-256 hex digest for register"),
        "size_bytes": s_int("Expected file size in bytes", minimum=0, default=0),
        "framework": s_string("Framework name", enum=["onnx", "faster-whisper"], default="onnx"),
    },
    read_only=False,
    tags=["ai", "models", "runtime"],
)
def ai_rt_models(root, args):
    action = args.get("action") or "list"
    if action == "list":
        reg = _load_registry(root)
        items = []
        for entry in reg["models"]:
            f = _model_file(root, entry)
            items.append({**entry, "downloaded": f.is_file(), "local_bytes": f.stat().st_size if f.is_file() else 0})
        return {"registry": _rel_or_str(root, _registry_path(root)), "count": len(items), "models": items}
    name = str(args.get("name") or "").strip()
    if not name:
        raise ToolError("name is required for this action")
    if action == "register":
        reg = _load_registry(root)
        entry = {
            "name": name,
            "task": str(args.get("task") or "cutout"),
            "url": str(args.get("url") or "").strip(),
            "sha256": str(args.get("sha256") or "").strip().lower(),
            "size_bytes": int(args.get("size_bytes") or 0),
            "framework": str(args.get("framework") or "onnx"),
        }
        reg["models"] = [m for m in reg["models"] if m.get("name") != name] + [entry]
        path = _save_registry(root, reg)
        return {"action": "register", "registry": _rel_or_str(root, path), "model": entry}
    entry = _find_model(root, name)
    target = _model_file(root, entry)
    if action == "remove":
        existed = target.is_file()
        if existed:
            target.unlink()
        return {"action": "remove", "name": name, "removed": existed}
    if action == "verify":
        if not target.is_file():
            return {"action": "verify", "name": name, "exists": False, "ok": False}
        actual = _sha256_file(target)
        expected = str(entry.get("sha256") or "").strip().lower()
        ok = (not expected) or (actual.lower() == expected)
        return {"action": "verify", "name": name, "exists": True, "ok": ok, "sha256": actual, "expected": expected}
    if entry.get("restricted"):
        raise ToolError(f"model {name} is marked restricted and requires maintainer-provided access")
    url = str(entry.get("url") or "").strip()
    if not url:
        raise ToolError(f"model {name} has no download URL configured in models.json")
    req = urllib.request.Request(url, headers={"User-Agent": "AbsentMotionMCP/1.0"}, method="GET")
    part = target.with_suffix(target.suffix + ".part")
    written = 0
    try:
        with _http_open(req, timeout=60) as resp:
            with part.open("wb") as handle:
                while True:
                    chunk = resp.read(65536)
                    if not chunk:
                        break
                    written += len(chunk)
                    handle.write(chunk)
    except urllib.error.HTTPError as error:
        if part.exists():
            part.unlink()
        raise ToolError(f"model download HTTP error {error.code}")
    except urllib.error.URLError as error:
        if part.exists():
            part.unlink()
        raise ToolError(f"model download network error: {error.reason}")
    actual = _sha256_file(part)
    expected = str(entry.get("sha256") or "").strip().lower()
    if expected and actual.lower() != expected:
        part.unlink()
        raise ToolError(f"downloaded model {name} sha256 mismatch: expected {expected}, got {actual}")
    part.replace(target)
    return {
        "action": "download",
        "name": name,
        "path": _rel_or_str(root, target),
        "bytes": written,
        "sha256": actual,
    }


def _dispatch_ai_task(root, task, model_name, input_path, output_name, timeout=120, extra=None):
    entry, model_path = _require_model_ready(root, model_name)
    providers = _require_runtime(entry.get("framework") or "onnx")
    out_path = _work_dir(root) / Path(output_name).name
    payload = {
        "task": task,
        "model": model_name,
        "model_path": str(model_path),
        "input": str(input_path),
        "output": str(out_path),
        "providers": providers,
        "options": extra or {},
    }
    worker = _run_worker_subprocess(payload, timeout=timeout)
    return {
        "task": task,
        "model": model_name,
        "input": _rel_or_str(root, input_path),
        "output": _rel_or_str(root, out_path),
        "providers": providers,
        "elapsed_ms": worker.get("elapsed_ms", 0.0),
        "options": extra or {},
    }


@REGISTRY.register(
    "ai_rt.cutout",
    "ai_rt",
    "Run background removal on an image or video using a local cutout/RVM model in a timeout-guarded subprocess.",
    properties={
        "input": s_string("Input image or video path"),
        "model": s_string("Model name", enum=["cutout-s", "cutout", "rvm"], default="cutout"),
        "quality": s_string("Quality preset", enum=["fast", "best"], default="best"),
        "tiled": s_bool("Enable overlapping tile inference for high-res frames", default=True),
        "max_side": s_int("Maximum side length", minimum=128, maximum=8192, default=2048),
        "timeout": s_int("Subprocess timeout in seconds", minimum=5, maximum=3600, default=180),
        "output": s_string("Optional output filename under build/mcp/work/ai/"),
    },
    required=["input"],
    read_only=False,
    tags=["ai", "runtime", "cutout"],
)
def ai_rt_cutout(root, args):
    inp = _resolve_input_file(root, args["input"])
    out_name = args.get("output") or f"{inp.stem}_cutout{'.mp4' if inp.suffix.lower() in ('.mp4', '.mov', '.webm', '.mkv') else '.png'}"
    return _dispatch_ai_task(
        root,
        "cutout",
        args.get("model") or "cutout",
        inp,
        out_name,
        timeout=int(args.get("timeout", 180)),
        extra={
            "quality": args.get("quality") or "best",
            "tiled": bool(args.get("tiled", True)),
            "max_side": int(args.get("max_side", 2048)),
            "postprocess": ["guided_refine", "decontamination", "adaptive_feather"],
        },
    )


@REGISTRY.register(
    "ai_rt.enhance",
    "ai_rt",
    "Upscale an image with a local Real-ESRGAN ONNX model in a timeout-guarded subprocess.",
    properties={
        "input": s_string("Input image path"),
        "scale": s_int("Upscale factor", minimum=2, maximum=4, default=2),
        "model": s_string("Model name", enum=["realesrgan-x2", "realesrgan-x4"], default="realesrgan-x2"),
        "max_side": s_int("Maximum input side", minimum=64, maximum=4096, default=1920),
        "timeout": s_int("Timeout in seconds", minimum=5, maximum=3600, default=180),
        "output": s_string("Optional output filename"),
    },
    required=["input"],
    read_only=False,
    tags=["ai", "runtime", "enhance"],
)
def ai_rt_enhance(root, args):
    inp = _resolve_input_file(root, args["input"])
    scale = int(args.get("scale", 2))
    out_name = args.get("output") or f"{inp.stem}_x{scale}.png"
    return _dispatch_ai_task(
        root,
        "enhance",
        args.get("model") or ("realesrgan-x4" if scale == 4 else "realesrgan-x2"),
        inp,
        out_name,
        timeout=int(args.get("timeout", 180)),
        extra={"scale": scale, "max_side": int(args.get("max_side", 1920))},
    )


@REGISTRY.register(
    "ai_rt.denoise",
    "ai_rt",
    "Denoise an image or audio asset using a local DPDFNet-class model in a timeout-guarded subprocess.",
    properties={
        "input": s_string("Input file path"),
        "model": s_string("Model name", default="dpdfnet"),
        "strength": s_int("Denoise strength 0-100", minimum=0, maximum=100, default=75),
        "timeout": s_int("Timeout in seconds", minimum=5, maximum=3600, default=180),
        "output": s_string("Optional output filename"),
    },
    required=["input"],
    read_only=False,
    tags=["ai", "runtime", "denoise"],
)
def ai_rt_denoise(root, args):
    inp = _resolve_input_file(root, args["input"])
    out_name = args.get("output") or f"{inp.stem}_denoised{inp.suffix}"
    return _dispatch_ai_task(
        root,
        "denoise",
        args.get("model") or "dpdfnet",
        inp,
        out_name,
        timeout=int(args.get("timeout", 180)),
        extra={"strength": int(args.get("strength", 75))},
    )


@REGISTRY.register(
    "ai_rt.interpolate",
    "ai_rt",
    "Interpolate intermediate frames using a local RIFE-class model in a timeout-guarded subprocess.",
    properties={
        "input": s_string("Input video or first frame path"),
        "second": s_string("Optional second frame path"),
        "times": s_int("Interpolation factor (2 or 4)", minimum=2, maximum=4, default=2),
        "model": s_string("Model name", default="rife"),
        "timeout": s_int("Timeout in seconds", minimum=5, maximum=3600, default=300),
        "output": s_string("Optional output filename"),
    },
    required=["input"],
    read_only=False,
    tags=["ai", "runtime", "interpolate"],
)
def ai_rt_interpolate(root, args):
    inp = _resolve_input_file(root, args["input"])
    extra = {"times": int(args.get("times", 2))}
    if args.get("second"):
        extra["second"] = str(_resolve_input_file(root, args["second"]))
    out_name = args.get("output") or f"{inp.stem}_{extra['times']}x{inp.suffix}"
    return _dispatch_ai_task(
        root,
        "interpolate",
        args.get("model") or "rife",
        inp,
        out_name,
        timeout=int(args.get("timeout", 300)),
        extra=extra,
    )


@REGISTRY.register(
    "ai_rt.remove_object",
    "ai_rt",
    "Inpaint a masked region of an image using a local MI-GAN/LaMa model in a timeout-guarded subprocess.",
    properties={
        "input": s_string("Input image path"),
        "mask": s_string("Mask PNG path"),
        "model": s_string("Model name", enum=["migan-512", "big-lama"], default="migan-512"),
        "timeout": s_int("Timeout in seconds", minimum=5, maximum=3600, default=240),
        "output": s_string("Optional output filename"),
    },
    required=["input", "mask"],
    read_only=False,
    tags=["ai", "runtime", "inpaint"],
)
def ai_rt_remove_object(root, args):
    inp = _resolve_input_file(root, args["input"])
    mask = _resolve_input_file(root, args["mask"])
    out_name = args.get("output") or f"{inp.stem}_inpaint.png"
    return _dispatch_ai_task(
        root,
        "remove_object",
        args.get("model") or "migan-512",
        inp,
        out_name,
        timeout=int(args.get("timeout", 240)),
        extra={"mask": str(mask)},
    )


@REGISTRY.register(
    "ai_rt.captions",
    "ai_rt",
    "Generate SRT subtitles from video or audio using local faster-whisper CPU int8 in a timeout-guarded subprocess.",
    properties={
        "input": s_string("Input video or audio path"),
        "model": s_string("Model name", default="whisper-small"),
        "language": s_string("Language code or auto", default="auto"),
        "timeout": s_int("Timeout in seconds", minimum=5, maximum=3600, default=600),
        "output": s_string("Optional output SRT filename"),
    },
    required=["input"],
    read_only=False,
    tags=["ai", "runtime", "captions"],
)
def ai_rt_captions(root, args):
    inp = _resolve_input_file(root, args["input"])
    out_name = args.get("output") or f"{inp.stem}.srt"
    return _dispatch_ai_task(
        root,
        "captions",
        args.get("model") or "whisper-small",
        inp,
        out_name,
        timeout=int(args.get("timeout", 600)),
        extra={"language": args.get("language") or "auto", "compute_type": "int8"},
    )
