import copy
import math
import random
import re
import xml.etree.ElementTree as ET
from pathlib import Path

from .core import REGISTRY, ToolError, rel, resolve, s_array, s_bool, s_int, s_number, s_object, s_string, write_json
from .scene_lib import (add_keyframe, find_layer, get_prop_value, keyframes_of, layer_summary, layers, next_id,
                        numbers, parse_scene, parse_value, save_scene, serialize, set_prop_value, sort_keyframes,
                        transform_of, value_string)

PROP_NODES = ["position", "scale", "rotation", "opacity", "anchor", "skew", "pivot", "volume"]


def _load(root, path):
    return parse_scene(resolve(root, path, must_exist=True, allow_dir=False))


def _save(root, path, tree):
    return save_scene(tree.getroot(), resolve(root, path, allow_dir=False))


def _prop(layer, name, create=False):
    transform = transform_of(layer, create=True)
    node = transform.find(name)
    if node is None and create:
        node = ET.SubElement(transform, name, {"type": "float", "value": "0.000000"})
    return node



@REGISTRY.register("scene.set_property", "scene", "Set any named property on a layer transform, creating it when missing.",
                   properties={"path": s_string("Scene file"), "layer": s_string("Layer id"),
                               "name": s_string("Property tag, e.g. position, scale, rotation, opacity"),
                               "value": s_string("Number, vec2 a,b or text"), "type": s_string("float | vec2 | color | bool", default="float")},
                   required=["path", "layer", "name", "value"], idempotent=False, tags=["scene"])
def scene_set_property(root, args):
    tree = _load(root, args["path"])
    layer = find_layer(tree.getroot(), args["layer"])
    transform = transform_of(layer, create=True)
    node = transform.find(args["name"])
    if node is None:
        node = ET.SubElement(transform, args["name"], {"type": args.get("type") or "float"})
    set_prop_value(node, parse_value(args["value"]) if (args.get("type") or "float") != "string" else args["value"])
    return {"changed": _save(root, args["path"], tree), "layer": args["layer"], "name": args["name"]}


@REGISTRY.register("scene.get_property", "scene", "Read a property value, its keyframes and type.",
                   properties={"path": s_string("Scene file"), "layer": s_string("Layer id"), "name": s_string("Property tag"),
                               "time": s_number("Sample time in seconds")},
                   required=["path", "layer", "name"], read_only=True, tags=["scene"])
def scene_get_property(root, args):
    tree = _load(root, args["path"])
    node = _prop(find_layer(tree.getroot(), args["layer"]), args["name"])
    if node is None:
        raise ToolError(f"property not found: {args['name']}")
    return {"value": get_prop_value(node, args.get("time")), "type": node.get("type"),
            "keyframes": [dict(kf.attrib) for kf in keyframes_of(node)]}


@REGISTRY.register("scene.clear_property", "scene", "Remove a property node (and its keyframes) from a layer.",
                   properties={"path": s_string("Scene file"), "layer": s_string("Layer id"), "name": s_string("Property tag")},
                   required=["path", "layer", "name"], idempotent=False, tags=["scene"])
def scene_clear_property(root, args):
    tree = _load(root, args["path"])
    node = _prop(find_layer(tree.getroot(), args["layer"]), args["name"])
    if node is None:
        raise ToolError(f"property not found: {args['name']}")
    transform = transform_of(find_layer(tree.getroot(), args["layer"]))
    transform.remove(node)
    return {"changed": _save(root, args["path"], tree), "removed": args["name"]}


@REGISTRY.register("scene.offset_layer", "scene", "Shift a layer position by dx/dy, moving keyframed points too.",
                   properties={"path": s_string("Scene file"), "layer": s_string("Layer id"), "dx": s_number("Value"), "dy": s_number("Value")},
                   required=["path", "layer", "dx", "dy"], idempotent=False, tags=["scene"])
def scene_offset_layer(root, args):
    tree = _load(root, args["path"])
    layer = find_layer(tree.getroot(), args["layer"])
    node = _prop(layer, "position", create=True)
    for kf in keyframes_of(node):
        parts = numbers(kf.get("v", "0,0"))
        while len(parts) < 2:
            parts.append(0.0)
        kf.set("v", value_string([parts[0] + args["dx"], parts[1] + args["dy"]]))
    if not keyframes_of(node):
        parts = numbers(node.get("value", "0,0"))
        while len(parts) < 2:
            parts.append(0.0)
        node.set("value", value_string([parts[0] + args["dx"], parts[1] + args["dy"]]))
    return {"changed": _save(root, args["path"], tree)}


@REGISTRY.register("scene.ramp_property", "scene", "Create linear keyframes for a property from value a to b over a time range.",
                   properties={"path": s_string("Scene file"), "layer": s_string("Layer id"), "name": s_string("Property tag"),
                               "a": s_number("From value"), "b": s_number("To value"), "t0": s_number("Start second", default=0), "t1": s_number("End second"),
                               "steps": s_int("Intermediate steps", minimum=0, maximum=64, default=0), "ease": s_string("Keyframe easing, e.g. ease-out")},
                   required=["path", "layer", "name", "a", "b", "t1"], idempotent=False, tags=["scene"])
def scene_ramp_property(root, args):
    tree = _load(root, args["path"])
    node = _prop(find_layer(tree.getroot(), args["layer"]), args["name"], create=True)
    steps = args.get("steps", 0)
    total = steps + 2
    for i in range(total):
        t = args.get("t0", 0) + (args["t1"] - args.get("t0", 0)) * i / (total - 1)
        value = args["a"] + (args["b"] - args["a"]) * i / (total - 1)
        add_keyframe(node, t, value, ease=args.get("ease") or "")
    return {"changed": _save(root, args["path"], tree), "keyframes": len(keyframes_of(node))}


@REGISTRY.register("scene.wave_property", "scene", "Animate a property with a sine or square wave of keyframes.",
                   properties={"path": s_string("Scene file"), "layer": s_string("Layer id"), "name": s_string("Property tag"),
                               "center": s_number("Start second", default=0), "amplitude": s_number("Value", default=1), "period": s_number("Seconds per cycle", default=1),
                               "t0": s_number("Start second", default=0), "t1": s_number("Value"), "samples": s_int("Value", minimum=2, maximum=256, default=16),
                               "wave": s_string("sine | square | triangle | saw", enum=["sine", "square", "triangle", "saw"], default="sine")},
                   required=["path", "layer", "name", "t1"], idempotent=False, tags=["scene"])
def scene_wave_property(root, args):
    tree = _load(root, args["path"])
    node = _prop(find_layer(tree.getroot(), args["layer"]), args["name"], create=True)
    wave = args.get("wave", "sine")
    amp, center = args.get("amplitude", 1), args.get("center", 0)
    period = max(0.01, args.get("period", 1))
    for i in range(args.get("samples", 16)):
        phase = ((args.get("t0", 0) + (args["t1"] - args.get("t0", 0)) * i / (args.get("samples", 16) - 1)) / period) % 1.0
        if wave == "sine":
            value = center + amp * math.sin(phase * 2 * math.pi)
        elif wave == "square":
            value = center + amp * (1 if phase < 0.5 else -1)
        elif wave == "triangle":
            value = center + amp * (4 * abs(phase - 0.5) - 1)
        else:
            value = center + amp * (2 * phase - 1)
        t = args.get("t0", 0) + (args["t1"] - args.get("t0", 0)) * i / (args.get("samples", 16) - 1)
        add_keyframe(node, t, value)
    return {"changed": _save(root, args["path"], tree), "keyframes": len(keyframes_of(node))}


@REGISTRY.register("scene.hold_property", "scene", "Hold a constant value over a range with two keyframes.",
                   properties={"path": s_string("Scene file"), "layer": s_string("Layer id"), "name": s_string("Property tag"),
                               "value": s_number("Value"), "t0": s_number("Start second", default=0), "t1": s_number("Value")},
                   required=["path", "layer", "name", "value", "t1"], idempotent=False, tags=["scene"])
def scene_hold_property(root, args):
    tree = _load(root, args["path"])
    node = _prop(find_layer(tree.getroot(), args["layer"]), args["name"], create=True)
    add_keyframe(node, args.get("t0", 0), args["value"])
    add_keyframe(node, args["t1"], args["value"])
    return {"changed": _save(root, args["path"], tree)}


@REGISTRY.register("scene.reverse_keyframes", "scene", "Mirror the keyframe times of one property around its midpoint.",
                   properties={"path": s_string("Scene file"), "layer": s_string("Layer id"), "name": s_string("Property tag")},
                   required=["path", "layer", "name"], idempotent=False, tags=["scene"])
def scene_reverse_keyframes(root, args):
    tree = _load(root, args["path"])
    node = _prop(find_layer(tree.getroot(), args["layer"]), args["name"])
    keyframes = keyframes_of(node)
    if not keyframes:
        raise ToolError("property has no keyframes")
    times = [float(kf.get("t", "0")) for kf in keyframes]
    lo, hi = min(times), max(times)
    for kf in keyframes:
        kf.set("t", f"{lo + hi - float(kf.get('t', '0')):.6f}")
    sort_keyframes(node)
    return {"changed": _save(root, args["path"], tree), "range": [lo, hi]}


@REGISTRY.register("scene.time_shift_layer", "scene", "Move a layer in time by a delta in ms.",
                   properties={"path": s_string("Scene file"), "layer": s_string("Layer id"), "delta_ms": s_int("Range", minimum=-600000, maximum=600000)},
                   required=["path", "layer", "delta_ms"], idempotent=False, tags=["scene"])
def scene_time_shift_layer(root, args):
    tree = _load(root, args["path"])
    layer = find_layer(tree.getroot(), args["layer"])
    delta = args["delta_ms"]
    for attr in ("startTime", "endTime"):
        base = float(layer.get(attr, "0") or 0)
        layer.set(attr, str(int(base + delta)))
    for node in layer.iter("kf"):
        node.set("t", f"{float(node.get('t', '0')) + delta / 1000.0:.6f}")
    return {"changed": _save(root, args["path"], tree)}


@REGISTRY.register("scene.set_layer_range", "scene", "Set startTime/endTime of a layer in ms.",
                   properties={"path": s_string("Scene file"), "layer": s_string("Layer id"), "start": s_int("Value", minimum=0),
                               "end": s_int("Value", minimum=0)},
                   required=["path", "layer", "start", "end"], idempotent=False, tags=["scene"])
def scene_set_layer_range(root, args):
    if args["end"] <= args["start"]:
        raise ToolError("end must be after start")
    tree = _load(root, args["path"])
    layer = find_layer(tree.getroot(), args["layer"])
    layer.set("startTime", str(args["start"]))
    layer.set("endTime", str(args["end"]))
    return {"changed": _save(root, args["path"], tree)}


@REGISTRY.register("scene.set_visibility", "scene", "Toggle layer hidden/locked/solo attributes.",
                   properties={"path": s_string("Scene file"), "layer": s_string("Layer id"),
                               "hidden": s_bool("Flag", default=None), "locked": s_bool("Flag", default=None), "solo": s_bool("Flag", default=None)},
                   required=["path", "layer"], idempotent=False, tags=["scene"])
def scene_set_visibility(root, args):
    tree = _load(root, args["path"])
    layer = find_layer(tree.getroot(), args["layer"])
    for key, value in (("hidden", args.get("hidden")), ("locked", args.get("locked")), ("solo", args.get("solo"))):
        if value is None:
            continue
        if value:
            layer.set(key, "true")
        elif key in layer.attrib:
            layer.attrib.pop(key)
    return {"changed": _save(root, args["path"], tree), "attrs": {k: v for k, v in layer.attrib.items() if k in ("hidden", "locked", "solo")}}


@REGISTRY.register("scene.toggle_visibility", "scene", "Flip a layer's hidden flag (visible becomes hidden and back).",
                   properties={"path": s_string("Scene file"), "layer": s_string("Layer id")},
                   required=["path", "layer"], idempotent=False, tags=["scene", "layer"])
def scene_toggle_visibility(root, args):
    tree = _load(root, args["path"])
    layer = find_layer(tree.getroot(), args["layer"])
    hidden = layer.get("hidden") == "true"
    if hidden:
        layer.attrib.pop("hidden", None)
    else:
        layer.set("hidden", "true")
    return {"changed": _save(root, args["path"], tree), "layer": layer.get("id"), "hidden": not hidden, "visible": hidden}


@REGISTRY.register("scene.set_parent", "scene", "Attach a layer to a parent layer id.",
                   properties={"path": s_string("Scene file"), "layer": s_string("Child layer id"), "parent": s_string("Parent layer id")},
                   required=["path", "layer", "parent"], idempotent=False, tags=["scene"])
def scene_set_parent(root, args):
    tree = _load(root, args["path"])
    scene_root = tree.getroot()
    child = find_layer(scene_root, args["layer"])
    parent = find_layer(scene_root, args["parent"])
    if child is parent:
        raise ToolError("cannot parent a layer to itself")
    child.set("parent", parent.get("id"))
    return {"changed": _save(root, args["path"], tree), "parent": parent.get("id")}


@REGISTRY.register("scene.clear_parent", "scene", "Detach a layer from its parent.",
                   properties={"path": s_string("Scene file"), "layer": s_string("Layer id")},
                   required=["path", "layer"], idempotent=False, tags=["scene"])
def scene_clear_parent(root, args):
    tree = _load(root, args["path"])
    layer = find_layer(tree.getroot(), args["layer"])
    layer.attrib.pop("parent", None)
    return {"changed": _save(root, args["path"], tree)}


@REGISTRY.register("scene.parent_chain", "scene", "List the full parent chain of a layer with transforms.",
                   properties={"path": s_string("Scene file"), "layer": s_string("Layer id")},
                   required=["path", "layer"], read_only=True, tags=["scene"])
def scene_parent_chain(root, args):
    tree = _load(root, args["path"])
    scene_root = tree.getroot()
    chain, current = [], find_layer(scene_root, args["layer"])
    seen = set()
    while current is not None:
        if current.get("id") in seen:
            raise ToolError(f"parent cycle at {current.get('id')}")
        seen.add(current.get("id"))
        chain.append({"id": current.get("id"), "label": current.get("label"), "parent": current.get("parent"),
                      "tag": current.tag})
        parent_id = current.get("parent")
        current = find_layer(scene_root, parent_id) if parent_id else None
    return {"depth": len(chain), "chain": chain}


@REGISTRY.register("scene.swap_layers", "scene", "Swap positions, transforms and effects of two layers.",
                   properties={"path": s_string("Scene file"), "a": s_string("First layer id"), "b": s_string("Second layer id")},
                   required=["path", "a", "b"], idempotent=False, tags=["scene"])
def scene_swap_layers(root, args):
    tree = _load(root, args["path"])
    scene_root = tree.getroot()
    first, second = find_layer(scene_root, args["a"]), find_layer(scene_root, args["b"])
    a_children = [c for c in list(first) if c.tag != "transform"]
    b_children = [c for c in list(second) if c.tag != "transform"]
    for child in list(first):
        first.remove(child)
    for child in list(second):
        second.remove(child)
    for child in a_children:
        second.append(copy.deepcopy(child))
    for child in b_children:
        first.append(copy.deepcopy(child))
    return {"changed": _save(root, args["path"], tree)}


@REGISTRY.register("scene.copy_layer_style", "scene", "Copy transform and effects from one layer to another.",
                   properties={"path": s_string("Scene file"), "from": s_string("Source layer id"), "to": s_string("Target layer id"),
                               "transform_only": s_bool("Flag", default=False)},
                   required=["path", "from", "to"], idempotent=False, tags=["scene"])
def scene_copy_layer_style(root, args):
    tree = _load(root, args["path"])
    source = find_layer(tree.getroot(), args["from"])
    target = find_layer(tree.getroot(), args["to"])
    src_transform = transform_of(source)
    dst_transform = transform_of(target, create=True)
    for child in list(dst_transform):
        dst_transform.remove(child)
    if src_transform is not None:
        for child in src_transform:
            dst_transform.append(copy.deepcopy(child))
    if not args.get("transform_only", False):
        for effect in target.findall("effect"):
            target.remove(effect)
        for effect in source.findall("effect"):
            target.append(copy.deepcopy(effect))
    return {"changed": _save(root, args["path"], tree)}


@REGISTRY.register("scene.align_layers", "scene", "Align layer positions to the extreme of a selection.",
                   properties={"path": s_string("Scene file"), "layers": s_array("Layer ids"),
                               "axis": s_string("x | y", enum=["x", "y"]),
                               "mode": s_string("min | max | center", enum=["min", "max", "center"])},
                   required=["path", "layers", "axis", "mode"], idempotent=False, tags=["scene"])
def scene_align_layers(root, args):
    tree = _load(root, args["path"])
    positions = []
    for layer_id in args["layers"]:
        node = _prop(find_layer(tree.getroot(), layer_id), "position", create=True)
        parts = numbers(node.get("value", "0,0"))
        while len(parts) < 2:
            parts.append(0.0)
        positions.append(parts)
    axis = 0 if args["axis"] == "x" else 1
    values = [p[axis] for p in positions]
    target = min(values) if args["mode"] == "min" else max(values) if args["mode"] == "max" else sum(values) / len(values)
    for layer_id, pos in zip(args["layers"], positions):
        pos[axis] = target
        node = _prop(find_layer(tree.getroot(), layer_id), "position", create=True)
        node.set("value", value_string(pos))
    return {"changed": _save(root, args["path"], tree), "target": target}


@REGISTRY.register("scene.distribute_layers", "scene", "Space layer positions evenly along an axis.",
                   properties={"path": s_string("Scene file"), "layers": s_array("Layer ids in order"), "axis": s_string("x | y", enum=["x", "y"]),
                               "start": s_number("Start second", default=0), "end": s_number("Value")},
                   required=["path", "layers", "axis", "end"], idempotent=False, tags=["scene"])
def scene_distribute_layers(root, args):
    tree = _load(root, args["path"])
    ids = args["layers"]
    if len(ids) < 2:
        raise ToolError("need at least two layers")
    axis = 0 if args["axis"] == "x" else 1
    start, end = args.get("start", 0), args["end"]
    for i, layer_id in enumerate(ids):
        value = start + (end - start) * i / (len(ids) - 1)
        node = _prop(find_layer(tree.getroot(), layer_id), "position", create=True)
        parts = numbers(node.get("value", "0,0"))
        while len(parts) < 2:
            parts.append(0.0)
        parts[axis] = value
        node.set("value", value_string(parts))
    return {"changed": _save(root, args["path"], tree), "span": [start, end]}


@REGISTRY.register("scene.batch_effect_param", "scene", "Set one effect parameter on every layer that uses that effect.",
                   properties={"path": s_string("Scene file"), "effect": s_string("Effect key or id"), "param": s_string("Parameter name"),
                               "value": s_string("New value")},
                   required=["path", "effect", "param", "value"], idempotent=False, tags=["scene", "effects"])
def scene_batch_effect_param(root, args):
    from .scene_lib import resolve_effect_key
    tree = _load(root, args["path"])
    scene_root = tree.getroot()
    resolved = resolve_effect_key(root, args["effect"])
    wanted = {f"absent.{resolved}", args["effect"]}
    touched = 0
    for effect in scene_root.iter("effect"):
        if effect.get("id") in wanted:
            for prop in effect.findall("property"):
                if prop.get("name") == args["param"]:
                    set_prop_value(prop, parse_value(args["value"]))
                    touched += 1
    if not touched:
        raise ToolError("no matching effect/property found")
    return {"changed": _save(root, args["path"], tree), "touched": touched}


@REGISTRY.register("scene.remove_effect_everywhere", "scene", "Delete an effect from all layers of a scene.",
                   properties={"path": s_string("Scene file"), "effect": s_string("Effect key or id")},
                   required=["path", "effect"], idempotent=False, tags=["scene", "effects"])
def scene_remove_effect_everywhere(root, args):
    from .scene_lib import resolve_effect_key
    tree = _load(root, args["path"])
    scene_root = tree.getroot()
    resolved = resolve_effect_key(root, args["effect"])
    wanted = {f"absent.{resolved}", args["effect"]}
    removed = 0
    for parent in scene_root.iter():
        for effect in list(parent.findall("effect")):
            if effect.get("id") in wanted:
                parent.remove(effect)
                removed += 1
    return {"changed": _save(root, args["path"], tree), "removed": removed}


@REGISTRY.register("scene.effect_usage", "scene", "Report which layers use which effects with counts.",
                   properties={"path": s_string("Scene file")}, required=["path"], read_only=True, tags=["scene"])
def scene_effect_usage(root, args):
    tree = _load(root, args["path"])
    usage = {}
    for layer in layers(tree.getroot()):
        for effect in layer.findall("effect"):
            slot = usage.setdefault(effect.get("id"), {"count": 0, "layers": []})
            slot["count"] += 1
            slot["layers"].append(layer.get("id"))
    return {"effects": len(usage), "usage": usage}


@REGISTRY.register("scene.set_background", "scene", "Set scene background color and optional fit type.",
                   properties={"path": s_string("Scene file"), "color": s_string("Hex color or name"), "fit": s_string("fillType", default="color")},
                   required=["path", "color"], idempotent=False, tags=["scene"])
def scene_set_background(root, args):
    tree = _load(root, args["path"])
    scene_root = tree.getroot()
    scene_root.set("fillType", args.get("fit") or "color")
    scene_root.set("fill", args["color"])
    return {"changed": _save(root, args["path"], tree)}


@REGISTRY.register("scene.set_text", "scene", "Change the string content of a text layer.",
                   properties={"path": s_string("Scene file"), "layer": s_string("Text layer id"), "text": s_string("New text"),
                               "wrap": s_number("Wrap width", default=None)},
                   required=["path", "layer", "text"], idempotent=False, tags=["scene"])
def scene_set_text(root, args):
    tree = _load(root, args["path"])
    layer = find_layer(tree.getroot(), args["layer"])
    if layer.tag != "text":
        raise ToolError(f"layer {args['layer']} is {layer.tag}, not text")
    node = layer.find("property[@name='text']")
    if node is None:
        transform = transform_of(layer, create=True)
        node = transform.find("text")
    if node is None:
        raise ToolError("text property not found")
    if args.get("wrap"):
        layer.set("wrap", str(args["wrap"]))
    node.text = args["text"]
    node.attrib.pop("value", None)
    return {"changed": _save(root, args["path"], tree)}


@REGISTRY.register("scene.set_font", "scene", "Change font family/size of a text layer.",
                   properties={"path": s_string("Scene file"), "layer": s_string("Text layer id"), "family": s_string("Value", default=None),
                               "size": s_number("Value", minimum=1, default=None), "weight": s_string("Value", default=None)},
                   required=["path", "layer"], idempotent=False, tags=["scene"])
def scene_set_font(root, args):
    tree = _load(root, args["path"])
    layer = find_layer(tree.getroot(), args["layer"])
    if layer.tag != "text":
        raise ToolError(f"layer {args['layer']} is {layer.tag}, not text")
    if args.get("family"):
        layer.set("fontFamily", args["family"])
    if args.get("weight"):
        layer.set("fontWeight", args["weight"])
    if args.get("size"):
        node = layer.find("property[@name='size']")
        if node is None:
            node = ET.SubElement(transform_of(layer, create=True), "property", {"name": "size", "type": "float"})
        node.set("value", f"{args['size']:.6f}")
    return {"changed": _save(root, args["path"], tree)}


@REGISTRY.register("scene.camera_set", "scene", "Position and rotate the scene camera layer.",
                   properties={"path": s_string("Scene file"), "layer": s_string("Camera layer id"), "x": s_number("Value", default=None),
                               "y": s_number("Value", default=None), "zoom": s_number("Value", minimum=0.01, default=None), "rotation": s_number("Value", default=None)},
                   required=["path", "layer"], idempotent=False, tags=["scene"])
def scene_camera_set(root, args):
    tree = _load(root, args["path"])
    layer = find_layer(tree.getroot(), args["layer"])
    if layer.tag != "camera":
        raise ToolError(f"layer {args['layer']} is {layer.tag}, not camera")
    for name, value in (("position", [args.get("x"), args.get("y")]), ("scale", args.get("zoom")), ("rotation", args.get("rotation"))):
        if value is None:
            continue
        node = _prop(layer, name if name != "scale" else "scale", create=True)
        if isinstance(value, list):
            parts = numbers(node.get("value", "0,0"))
            parts = [parts[0] if value[0] is None else value[0], parts[1] if value[1] is None else value[1]]
            node.set("value", value_string(parts))
        else:
            node.set("value", f"{float(value):.6f}")
    return {"changed": _save(root, args["path"], tree)}


@REGISTRY.register("scene.camera_shake", "scene", "Add a decaying shake to the camera position with keyframes.",
                   properties={"path": s_string("Scene file"), "layer": s_string("Camera layer id"), "amplitude": s_number("Value", default=20),
                               "duration": s_number("Seconds", default=1), "frequency": s_number("Value", default=12), "decay": s_number("Value", default=4)},
                   required=["path", "layer"], idempotent=False, tags=["scene"])
def scene_camera_shake(root, args):
    tree = _load(root, args["path"])
    layer = find_layer(tree.getroot(), args["layer"])
    if layer.tag != "camera":
        raise ToolError(f"layer {args['layer']} is {layer.tag}, not camera")
    node = _prop(layer, "position", create=True)
    rng = random.Random(12345)
    samples = max(2, int(args.get("duration", 1) * args.get("frequency", 12)))
    for i in range(samples):
        t = args.get("duration", 1) * i / samples
        decay = math.exp(-args.get("decay", 4) * t)
        value = [args.get("amplitude", 20) * decay * rng.uniform(-1, 1), args.get("amplitude", 20) * decay * rng.uniform(-1, 1)]
        add_keyframe(node, t, value)
    return {"changed": _save(root, args["path"], tree), "keyframes": len(keyframes_of(node))}


@REGISTRY.register("scene.add_audio", "scene", "Attach an audio layer referencing a media entry.",
                   properties={"path": s_string("Scene file"), "media": s_string("Media id from scene media_refs"),
                               "start": s_int("Start ms", minimum=0, default=0), "end": s_int("End ms", minimum=0),
                               "label": s_string("Value", default="Audio"), "volume": s_number("Value", minimum=0, maximum=2, default=1)},
                   required=["path", "media"], idempotent=False, tags=["scene"])
def scene_add_audio(root, args):
    tree = _load(root, args["path"])
    scene_root = tree.getroot()
    layer = ET.SubElement(scene_root, "audio", {"id": next_id(scene_root), "label": args.get("label") or "Audio",
                                                "media": args["media"], "startTime": str(args.get("start", 0)),
                                                "endTime": str(args.get("end") or args.get("start", 0) + 5000)})
    transform = ET.SubElement(layer, "transform")
    ET.SubElement(transform, "volume", {"type": "float", "value": f"{args.get('volume', 1):.6f}"})
    return {"changed": _save(root, args["path"], tree), "id": layer.get("id")}


@REGISTRY.register("scene.audio_fade", "scene", "Keyframe the volume of an audio layer with fade in/out.",
                   properties={"path": s_string("Scene file"), "layer": s_string("Audio layer id"),
                               "t0": s_number("Start second", default=0), "t1": s_number("Value"), "fade_in": s_number("Start second", default=0), "fade_out": s_number("Start second", default=0),
                               "level": s_number("Value", minimum=0, maximum=2, default=1)},
                   required=["path", "layer", "t1"], idempotent=False, tags=["scene"])
def scene_audio_fade(root, args):
    tree = _load(root, args["path"])
    layer = find_layer(tree.getroot(), args["layer"])
    node = _prop(layer, "volume", create=True)
    t0, t1 = args.get("t0", 0), args["t1"]
    level, fin, fout = args.get("level", 1), args.get("fade_in", 0), args.get("fade_out", 0)
    if fin > 0:
        add_keyframe(node, t0, 0)
        add_keyframe(node, t0 + fin, level)
    else:
        add_keyframe(node, t0, level)
    add_keyframe(node, max(t0 + fin, t1 - fout), level)
    if fout > 0:
        add_keyframe(node, t1, 0)
    return {"changed": _save(root, args["path"], tree), "keyframes": len(keyframes_of(node))}


@REGISTRY.register("scene.normalize_ids", "scene", "Renumber all layer ids sequentially and fix parent references.",
                   properties={"path": s_string("Scene file")}, required=["path"], idempotent=False, tags=["scene"])
def scene_normalize_ids(root, args):
    tree = _load(root, args["path"])
    scene_root = tree.getroot()
    mapping = {}
    for index, layer in enumerate(layers(scene_root), start=1):
        mapping[layer.get("id")] = str(index)
    for layer in layers(scene_root):
        layer.set("id", mapping[layer.get("id")])
    for layer in layers(scene_root):
        parent = layer.get("parent")
        if parent in mapping:
            layer.set("parent", mapping[parent])
    return {"changed": _save(root, args["path"], tree), "renumbered": len(mapping)}


@REGISTRY.register("scene.keyframe_times", "scene", "All keyframe times of a layer grouped by property.",
                   properties={"path": s_string("Scene file"), "layer": s_string("Layer id")},
                   required=["path", "layer"], read_only=True, tags=["scene"])
def scene_keyframe_times(root, args):
    tree = _load(root, args["path"])
    layer = find_layer(tree.getroot(), args["layer"])
    result = {}
    for node in layer.iter():
        keyframes = keyframes_of(node)
        if keyframes and node.tag != "kf":
            result[node.tag if node.tag != "property" else node.get("name", "property")] = [float(kf.get("t", "0")) for kf in keyframes]
    return {"layer": args["layer"], "properties": result}


@REGISTRY.register("scene.duration_from_layers", "scene", "Extend scene totalTime to cover the last layer end.",
                   properties={"path": s_string("Scene file"), "pad_ms": s_int("Count", minimum=0, default=0)},
                   required=["path"], idempotent=False, tags=["scene"])
def scene_duration_from_layers(root, args):
    tree = _load(root, args["path"])
    scene_root = tree.getroot()
    ends = []
    for layer in layers(scene_root):
        try:
            ends.append(float(layer.get("endTime", "0") or 0))
        except ValueError:
            continue
    if not ends:
        raise ToolError("scene has no layers with endTime")
    total = max(float(scene_root.get("totalTime", "0") or 0), max(ends) + args.get("pad_ms", 0))
    scene_root.set("totalTime", str(int(total)))
    return {"changed": _save(root, args["path"], tree), "total_time": int(total)}


@REGISTRY.register("scene.sort_layers", "scene", "Reorder layers by id, label, start time or z order reversal.",
                   properties={"path": s_string("Scene file"), "key": s_string("id | label | startTime | reverse", enum=["id", "label", "startTime", "reverse"])},
                   required=["path", "key"], idempotent=False, tags=["scene"])
def scene_sort_layers(root, args):
    tree = _load(root, args["path"])
    scene_root = tree.getroot()
    ordered = layers(scene_root)
    key = args["key"]
    if key == "reverse":
        ordered = ordered[::-1]
    else:
        ordered = sorted(ordered, key=lambda layer: (layer.get(key) or "").lower())
    anchor = list(scene_root).index(ordered[0])
    for layer in ordered:
        scene_root.remove(layer)
    for offset, layer in enumerate(ordered):
        scene_root.insert(anchor + offset, layer)
    return {"changed": _save(root, args["path"], tree), "order": [layer.get("id") for layer in ordered]}


@REGISTRY.register("scene.layer_tags_summary", "scene", "Count layers by tag with labels.",
                   properties={"path": s_string("Scene file")}, required=["path"], read_only=True, tags=["scene"])
def scene_layer_tags_summary(root, args):
    tree = _load(root, args["path"])
    counts = {}
    for layer in layers(tree.getroot()):
        counts.setdefault(layer.tag, []).append({"id": layer.get("id"), "label": layer.get("label")})
    return {"tags": {tag: len(items) for tag, items in counts.items()}, "detail": counts}


@REGISTRY.register("scene.export_keyframes_csv", "scene", "Export every keyframe of a scene to CSV.",
                   properties={"path": s_string("Scene file"), "out": s_string("Output CSV path")},
                   required=["path", "out"], idempotent=False, tags=["scene"])
def scene_export_keyframes_csv(root, args):
    import csv as csv_mod
    tree = _load(root, args["path"])
    rows = []
    for layer in layers(tree.getroot()):
        for node in layer.iter():
            for kf in keyframes_of(node):
                prop = node.tag if node.tag != "property" else node.get("name", "property")
                rows.append({"layer": layer.get("id"), "property": prop, "time": kf.get("t"), "value": kf.get("v"),
                             "ease": kf.get("e", "")})
    out = resolve(root, args["out"], allow_dir=False)
    out.parent.mkdir(parents=True, exist_ok=True)
    with open(out, "w", encoding="utf-8", newline="") as handle:
        writer = csv_mod.DictWriter(handle, fieldnames=["layer", "property", "time", "value", "ease"])
        writer.writeheader()
        writer.writerows(rows)
    return {"out": rel(root, out), "rows": len(rows)}


@REGISTRY.register("scene.snapshot", "scene", "Save a numbered copy of a scene into build/mcp/work/scenes.",
                   properties={"path": s_string("Scene file"), "note": s_string("Value", default="")}, required=["path"], idempotent=False, tags=["scene"])
def scene_snapshot(root, args):
    tree = _load(root, args["path"])
    stamp = __import__("time").strftime("%Y%m%d-%H%M%S")
    target_dir = resolve(root, "build/mcp/work/scenes", allow_dir=True)
    target_dir.mkdir(parents=True, exist_ok=True)
    target = target_dir / f"{Path(args['path']).stem}-{stamp}.xml"
    target.write_text(serialize(tree.getroot()), encoding="utf-8")
    return {"snapshot": target.as_posix(), "bytes": target.stat().st_size, "note": args.get("note") or ""}
