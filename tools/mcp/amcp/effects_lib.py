import hashlib
import json
import re
from pathlib import Path

from .core import ToolError, read_json, read_text

EFFECT_DIR = "shared/assets/effects"
PARAM_TYPES = ["float", "angle", "point", "wheel", "color", "switch", "choice", "text"]
COLOR_RE = re.compile(r"^#(?:[0-9a-fA-F]{6}|[0-9a-fA-F]{8})$")
_cache = {}


def effect_dir(root):
    return Path(root).resolve() / EFFECT_DIR


def load_all(root, refresh=False):
    root = Path(root).resolve()
    directory = effect_dir(root)
    index = directory / "index.json"
    stamp = index.stat().st_mtime_ns if index.exists() else 0
    key = (str(root), stamp)
    if not refresh and key in _cache:
        return _cache[key]
    rows = {}
    order = []
    if index.exists():
        try:
            order = json.loads(index.read_text(encoding="utf-8"))
        except ValueError:
            order = []
    for path in sorted(directory.glob("*.json")):
        if path.name in ("index.json", "foreign.json", "releases.json"):
            continue
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
        except ValueError:
            continue
        if not isinstance(data, dict):
            continue
        data = dict(data)
        data["_key"] = path.stem
        data["_file"] = path.name
        data.setdefault("id", path.stem)
        rows[path.stem] = data
    result = {"rows": rows, "order": order, "dir": directory}
    if len(_cache) > 4:
        _cache.clear()
    _cache[key] = result
    return result


def get_effect(root, key, refresh=False):
    data = load_all(root, refresh)
    rows = data["rows"]
    if key in rows:
        return rows[key]
    for row in rows.values():
        if row.get("id") == key:
            return row
    lower = key.lower()
    for row in rows.values():
        if row.get("name", "").lower() == lower:
            return row
    raise ToolError(f"effect not found: {key}")


def is_native(effect):
    return bool(effect.get("native")) or not effect.get("sksl")


def shader_digest(effect):
    source = effect.get("sksl") or ""
    return hashlib.md5(source.encode("utf-8")).hexdigest() if source else ""


def param_schema(param):
    kind = param.get("type", "float")
    node = {"description": param.get("label", param.get("id", ""))}
    if kind in ("float", "angle"):
        node["type"] = "number"
        if "min" in param:
            node["minimum"] = param["min"]
        if "max" in param:
            node["maximum"] = param["max"]
        node["default"] = param.get("default", 0)
        if "unit" in param:
            node["x-unit"] = param["unit"]
    elif kind == "switch":
        node["type"] = "boolean"
        node["default"] = bool(param.get("default", False))
    elif kind == "choice":
        options = param.get("options", [])
        node["type"] = "integer"
        node["minimum"] = 0
        node["maximum"] = max(0, len(options) - 1)
        node["enum"] = list(range(len(options)))
        node["x-options"] = list(options)
        node["default"] = param.get("default", 0)
    elif kind == "color":
        node["type"] = "string"
        node["pattern"] = "^#[0-9a-fA-F]{8}$"
        node["default"] = param.get("default", "#ffffffff")
    elif kind == "point":
        node["type"] = "array"
        node["items"] = {"type": "number"}
        node["minItems"] = 2
        node["maxItems"] = 2
        node["default"] = param.get("default", [0, 0])
    elif kind == "wheel":
        node["type"] = "array"
        node["items"] = {"type": "number"}
        node["minItems"] = 3
        node["maxItems"] = 3
        node["default"] = param.get("default", [0, 1, 0])
    elif kind == "text":
        node["type"] = "string"
        node["default"] = param.get("default", "")
    else:
        node["type"] = "string"
        node["default"] = param.get("default")
    return node


def validate_effect(effect, check_shader=False):
    errors = []
    warnings = []
    key = effect.get("_key", effect.get("id", "?"))
    if effect.get("id") != key:
        warnings.append(f"{key}: id differs from file name ({effect.get('id')})")
    for field in ("id", "name", "category", "description"):
        if not effect.get(field):
            errors.append(f"{key}: missing {field}")
    if effect.get("category") not in ("color", "distort", "procedural", "blur", "drawing", "3d", "move", "key", "text", "repeat", "other", "opacity", "ae"):
        errors.append(f"{key}: unknown category {effect.get('category')}")
    seen = set()
    for param in effect.get("params", []):
        pid = param.get("id")
        if not pid:
            errors.append(f"{key}: param without id")
            continue
        if pid in seen:
            errors.append(f"{key}: duplicate param {pid}")
        seen.add(pid)
        kind = param.get("type")
        if kind not in PARAM_TYPES:
            errors.append(f"{key}: param {pid} has unknown type {kind}")
            continue
        if "default" not in param:
            errors.append(f"{key}: param {pid} missing default")
            continue
        default = param["default"]
        if kind == "float":
            if not isinstance(default, (int, float)) or isinstance(default, bool):
                errors.append(f"{key}: param {pid} default must be a number")
            else:
                if "min" in param and default < param["min"]:
                    errors.append(f"{key}: param {pid} default below min")
                if "max" in param and default > param["max"]:
                    errors.append(f"{key}: param {pid} default above max")
        elif kind == "angle":
            if not isinstance(default, (int, float)) or isinstance(default, bool):
                errors.append(f"{key}: param {pid} default must be a number")
        elif kind == "switch":
            if not isinstance(default, bool) and default not in (0, 1):
                errors.append(f"{key}: param {pid} default must be boolean")
        elif kind == "choice":
            options = param.get("options", [])
            if not options:
                errors.append(f"{key}: param {pid} has no options")
            elif not isinstance(default, int) or not (0 <= default < len(options)):
                errors.append(f"{key}: param {pid} default not in options")
            if len(set(options)) != len(options):
                warnings.append(f"{key}: param {pid} has duplicate option names")
        elif kind == "color":
            if not isinstance(default, str) or not COLOR_RE.match(default):
                errors.append(f"{key}: param {pid} default must be #aarrggbb")
        elif kind == "point":
            if not isinstance(default, list) or len(default) != 2:
                errors.append(f"{key}: param {pid} default must be two numbers")
        elif kind == "wheel":
            if not isinstance(default, list) or len(default) != 3:
                errors.append(f"{key}: param {pid} default must be three numbers")
        elif kind == "text" and not isinstance(default, str):
            errors.append(f"{key}: param {pid} default must be text")
        if "min" in param and "max" in param and param["min"] > param["max"]:
            errors.append(f"{key}: param {pid} min above max")
        if kind in ("float", "angle") and "min" in param and "max" in param and param["max"] - param["min"] > 180 and param.get("percent"):
            warnings.append(f"{key}: param {pid} percent range is unusually wide")
    shader = effect.get("sksl")
    if shader:
        if not isinstance(shader, str) or "half4 main" not in shader and "void main" not in shader:
            errors.append(f"{key}: sksl has no main function")
        if check_shader:
            try:
                import skia
                if skia.RuntimeEffect.MakeForShader(shader) is None:
                    errors.append(f"{key}: sksl does not compile")
            except ImportError:
                warnings.append(f"{key}: skia-python unavailable, shader compile skipped")
    elif not effect.get("native") and effect.get("category") != "ae":
        errors.append(f"{key}: neither sksl nor native flag")
    return {"key": key, "errors": errors, "warnings": warnings}


def default_value(param):
    kind = param.get("type")
    value = param.get("default")
    if kind == "switch":
        return 1.0 if value else 0.0
    if kind == "color":
        if isinstance(value, str) and len(value) == 9 and value.startswith("#"):
            a, r, g, b = (int(value[i:i + 2], 16) / 255.0 for i in (1, 3, 5, 7))
            return [r, g, b, a]
        return [1.0, 1.0, 1.0, 1.0]
    if kind == "choice":
        return float(value or 0)
    if kind in ("point", "wheel"):
        return [float(x) for x in value] if isinstance(value, list) else [0.0, 0.0]
    if kind == "text":
        return ""
    try:
        return float(value)
    except (TypeError, ValueError):
        return 0.0
