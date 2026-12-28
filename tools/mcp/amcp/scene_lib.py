import copy
import json
import re
import xml.etree.ElementTree as ET
from pathlib import Path

from .core import ToolError, read_text
from .effects_lib import get_effect, load_all

LAYER_TAGS = ["shape", "text", "drawing", "embedScene", "camera", "audio", "nullobj", "model", "light"]
BLEND_MODES = ["normal", "multiply", "screen", "overlay", "diff", "lighten", "darken", "exclusion", "colorDodge",
               "colorBurn", "hardLight", "softLight", "color", "saturation", "hue", "luminosity", "add", "subtract"]
PROP_TYPE = {"float": "float", "angle": "float", "choice": "float", "switch": "bool", "color": "color",
             "point": "vec2", "wheel": "vec3", "text": "string"}


def parse_scene(path):
    path = Path(path)
    if not path.exists():
        raise ToolError(f"scene not found: {path}")
    try:
        tree = ET.parse(path)
    except ET.ParseError as error:
        raise ToolError(f"invalid scene XML: {error}") from error
    if tree.getroot().tag != "scene":
        raise ToolError(f"root element is {tree.getroot().tag}, expected scene")
    return tree


def serialize(root):
    clone = copy.deepcopy(root)
    ET.indent(clone, space="  ")
    body = ET.tostring(clone, encoding="unicode")
    return "<?xml version='1.0' encoding='UTF-8' ?>\n" + body + "\n"


def save_scene(root, path):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    text = serialize(root)
    if path.exists() and read_text(path) == text:
        return False
    path.write_text(text, encoding="utf-8")
    return True


def layers(root):
    return [child for child in list(root) if child.tag in LAYER_TAGS]


def next_id(root):
    numbers = []
    for element in root.iter():
        value = element.get("id")
        if value and value.isdigit():
            numbers.append(int(value))
    return str(max(numbers) + 1 if numbers else 1)


def find_layer(root, layer_id):
    for layer in layers(root):
        if layer.get("id") == str(layer_id):
            return layer
    raise ToolError(f"layer not found: {layer_id}")


def transform_of(layer, create=False):
    node = layer.find("transform")
    if node is None and create:
        node = ET.Element("transform")
        layer.insert(0, node)
    return node


def numbers(value):
    return [float(part) for part in str(value).replace(",", " ").split() if part.strip()]


def keyframes_of(node):
    return node.findall("kf")


def value_string(value):
    if isinstance(value, bool):
        return "true" if value else "false"
    if isinstance(value, (list, tuple)):
        return ",".join(f"{float(item):.6f}" for item in value)
    if isinstance(value, (int, float)):
        return f"{float(value):.6f}"
    return str(value)


def parse_value(text):
    if text is None:
        return None
    stripped = text.strip()
    if stripped in ("true", "false"):
        return stripped == "true"
    try:
        if "," in stripped:
            return [float(part) for part in stripped.split(",")]
        return float(stripped)
    except ValueError:
        return stripped


def get_prop_value(node, t=None):
    keyframes = keyframes_of(node)
    if keyframes:
        if t is None:
            return {"keyframes": [dict(kf.attrib) for kf in keyframes]}
        target = float(t)
        chosen = keyframes[0]
        for kf in keyframes:
            if float(kf.get("t", "0")) <= target:
                chosen = kf
        return parse_value(chosen.get("v"))
    return parse_value(node.get("value")) if "value" in node.attrib else (node.text or "")


def set_prop_value(node, value):
    if keyframes_of(node):
        raise ToolError("node is keyframed; use a keyframe tool")
    if isinstance(value, bool):
        node.set("value", "true" if value else "false")
    elif isinstance(value, (int, float)):
        node.set("value", f"{float(value):.6f}")
    elif isinstance(value, (list, tuple)):
        node.set("value", ",".join(f"{float(x):.6f}" for x in value))
    else:
        if node.get("type") == "string":
            node.text = str(value)
            node.attrib.pop("value", None)
        else:
            node.set("value", str(value))


def add_keyframe(node, t, value, ease=""):
    if "value" in node.attrib:
        existing = node.get("value")
        node.attrib.pop("value")
        first = ET.SubElement(node, "kf", {"t": "0.000000", "v": existing})
    keyframes = keyframes_of(node)
    target_t = f"{float(t):.6f}"
    for kf in keyframes:
        if abs(float(kf.get("t")) - float(t)) < 1e-6:
            kf.set("v", value_string(value))
            if ease:
                kf.set("e", ease)
            elif "e" in kf.attrib and ease == "":
                pass
            sort_keyframes(node)
            return kf
    attrs = {"t": target_t, "v": value_string(value)}
    if ease:
        attrs["e"] = ease
    kf = ET.SubElement(node, "kf", attrs)
    sort_keyframes(node)
    return kf


def sort_keyframes(node):
    keyframes = keyframes_of(node)
    ordered = sorted(keyframes, key=lambda item: float(item.get("t", "0")))
    for kf in keyframes:
        node.remove(kf)
    for kf in ordered:
        node.append(kf)


def layer_summary(layer):
    transform = layer.find("transform")
    props = []
    if transform is not None:
        for child in transform:
            props.append({"name": child.tag, "value": get_prop_value(child), "keyframes": len(keyframes_of(child))})
    effects = []
    for effect in layer.findall("effect"):
        params = []
        for prop in effect.findall("property"):
            params.append({"name": prop.get("name"), "type": prop.get("type"), "value": get_prop_value(prop),
                           "keyframes": len(keyframes_of(prop))})
        effects.append({"id": effect.get("id"), "hidden": effect.get("hidden") == "true", "params": params,
                        "keyframes": len(keyframes_of(effect))})
    return {"tag": layer.tag, "id": layer.get("id"), "label": layer.get("label"), "start": layer.get("startTime"),
            "end": layer.get("endTime"), "attrs": {k: v for k, v in layer.attrib.items() if k not in ("id", "label")},
            "transform": props, "effects": effects, "children": [child.tag for child in layer]}


def effect_default_properties(effect, overrides=None):
    overrides = overrides or {}
    properties = []
    for param in effect.get("params", []):
        value = overrides.get(param.get("id"), param.get("default"))
        kind = param.get("type")
        ptype = PROP_TYPE.get(kind, "float")
        entry = {"name": param.get("id"), "type": ptype}
        if kind == "switch":
            entry["value"] = "true" if value else "false"
        elif kind in ("float", "angle", "choice"):
            entry["value"] = f"{float(value):.6f}"
        elif kind in ("point", "wheel"):
            entry["value"] = ",".join(f"{float(x):.6f}" for x in value)
        elif kind == "color":
            entry["value"] = str(value)
        else:
            entry["value"] = str(value)
        properties.append(entry)
    return properties


def build_effect_element(root, key, overrides=None, hidden=False, alight_id=False):
    effect = get_effect(root, key)
    attrs = {"id": effect["id"] if alight_id else f"absent.{effect['_key']}"}
    if hidden:
        attrs["hidden"] = "true"
    node = ET.Element("effect", attrs)
    for prop in effect_default_properties(effect, overrides):
        ET.SubElement(node, "property", prop)
    return node, effect


def resolve_effect_key(root, effect_id):
    if not effect_id:
        return None
    data = load_all(root)
    candidate = effect_id
    if candidate.startswith("absent."):
        candidate = candidate[len("absent."):]
    if candidate in data["rows"]:
        return candidate
    short = candidate.split(".")[-1]
    if short in data["rows"]:
        return short
    for key, effect in data["rows"].items():
        if effect.get("id") == effect_id or effect.get("name", "").lower() == candidate.lower():
            return key
    return None


def validate_scene(root):
    errors = []
    warnings = []
    for field in ("width", "height", "fps"):
        value = root.get(field)
        if value is None:
            warnings.append(f"scene missing {field}")
        else:
            try:
                if int(float(value)) <= 0:
                    errors.append(f"scene {field} must be positive")
            except ValueError:
                errors.append(f"scene {field} is not numeric")
    seen = set()
    tags = {}
    for layer in layers(root):
        layer_id = layer.get("id")
        tags[layer.tag] = tags.get(layer.tag, 0) + 1
        if not layer_id:
            errors.append(f"{layer.tag}: layer without id")
        elif layer_id in seen:
            errors.append(f"duplicate layer id {layer_id}")
        seen.add(layer_id)
        try:
            start = int(float(layer.get("startTime", "0")))
            end = int(float(layer.get("endTime", "0")))
            if start > end:
                errors.append(f"layer {layer_id}: startTime after endTime")
        except ValueError:
            errors.append(f"layer {layer_id}: non-numeric timing")
        for effect in layer.findall("effect"):
            if not effect.get("id"):
                errors.append(f"layer {layer_id}: effect without id")
            names = set()
            for prop in effect.findall("property"):
                name = prop.get("name")
                if not name:
                    warnings.append(f"layer {layer_id}: effect property without name")
                if name in names:
                    warnings.append(f"layer {layer_id}: duplicate property {name}")
                names.add(name)
                previous = None
                for kf in keyframes_of(prop):
                    try:
                        current = float(kf.get("t", "0"))
                    except ValueError:
                        errors.append(f"layer {layer_id}: non-numeric keyframe time")
                        continue
                    if previous is not None and current < previous:
                        errors.append(f"layer {layer_id}: unsorted keyframes in {name}")
                    previous = current
    return {"valid": not errors, "errors": errors, "warnings": warnings, "layers": len(layers(root)), "tags": tags}
