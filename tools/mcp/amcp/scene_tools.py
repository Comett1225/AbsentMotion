import copy
import json
import re
import xml.etree.ElementTree as ET
from pathlib import Path

from .core import (REGISTRY, ToolError, read_json, read_text, rel, resolve, s_array, s_bool, s_int, s_number,
                   s_string, s_object, write_json)
from .effects_lib import get_effect, load_all
from .scene_lib import (BLEND_MODES, LAYER_TAGS, PROP_TYPE, add_keyframe, build_effect_element, effect_default_properties,
                        find_layer, get_prop_value, keyframes_of, layer_summary, layers, next_id, numbers, parse_scene,
                        resolve_effect_key, save_scene, serialize, set_prop_value, sort_keyframes, transform_of,
                        validate_scene, value_string)

SCENE_OUT = s_string("Output scene path (defaults to path)", default="")


def load(root, args):
    path = resolve(root, args["path"], must_exist=True, allow_dir=False)
    return parse_scene(path).getroot(), path


def output_path(root, args, original):
    target = args.get("out") or ""
    return resolve(root, target) if target else original


def commit(root, scene_root, args, original, extra=None):
    target = output_path(root, args, original)
    changed = save_scene(scene_root, target)
    result = {"path": rel(root, target), "changed": changed}
    if extra:
        result.update(extra)
    return result


@REGISTRY.register("scene.parse", "scene", "Parse an Alight Motion scene XML into a structured summary.",
                   raw={"path": s_string("Scene XML file")}, required=["path"], tags=["scene", "parse"], read_only=True)
def scene_parse(root, args):
    scene, path = load(root, args)
    return {"path": rel(root, path), "metadata": dict(scene.attrib), "layers": [layer_summary(layer) for layer in layers(scene)][:200],
            "layer_count": len(layers(scene)), "media": [dict(item.attrib) for item in scene.findall("media")][:100],
            "bookmarks": [item.get("t") for item in scene.findall("bookmark")]}


@REGISTRY.register("scene.validate", "scene", "Validate scene structure: timings, ids, effects, keyframe order.",
                   raw={"path": s_string("Scene XML file")}, required=["path"], tags=["scene", "validate"], read_only=True)
def scene_validate(root, args):
    scene, path = load(root, args)
    report = validate_scene(scene)
    report["path"] = rel(root, path)
    return report


@REGISTRY.register("scene.emit", "scene", "Normalize and rewrite a scene XML file.",
                   raw={"path": s_string("Scene XML file"), "out": SCENE_OUT}, required=["path"], tags=["scene", "write"], idempotent=True)
def scene_emit(root, args):
    scene, path = load(root, args)
    target = output_path(root, args, path)
    changed = save_scene(scene, target)
    return {"path": rel(root, target), "changed": changed, "bytes": len(serialize(scene).encode("utf-8"))}


@REGISTRY.register("scene.to_json", "scene", "Serialize a scene XML tree to a JSON document with optional output file.",
                   raw={"path": s_string("Scene XML file"), "out": s_string("Optional JSON output path", default="")},
                   required=["path"], tags=["scene", "json"], read_only=True)
def scene_to_json(root, args):
    scene, path = load(root, args)

    def node_to_dict(element):
        entry = {"tag": element.tag, "attrs": dict(element.attrib)}
        if element.text and element.text.strip():
            entry["text"] = element.text
        if list(element):
            entry["children"] = [node_to_dict(child) for child in element]
        return entry

    model = {"format": "amcp-scene-json/1", "scene": node_to_dict(scene)}
    if args.get("out"):
        target = resolve(root, args["out"])
        write_json(target, model)
        return {"path": rel(root, target), "layers": len(layers(scene)), "bytes": target.stat().st_size}
    return model


@REGISTRY.register("scene.from_json", "scene", "Build a scene XML file from a scene JSON model.",
                   raw={"model": s_string("Model file path", default=""), "out": s_string("Output scene XML path"),
                        "inline": s_object("Inline scene JSON model", default={})},
                   tags=["scene", "write"], idempotent=True)
def scene_from_json(root, args):
    if args.get("inline"):
        model = args["inline"]
    elif args.get("model"):
        model = read_json(resolve(root, args["model"], must_exist=True, allow_dir=False))
    else:
        raise ToolError("pass model or inline")
    if not args.get("out"):
        raise ToolError("out is required")

    def dict_to_node(entry):
        node = ET.Element(entry["tag"], entry.get("attrs", {}))
        if entry.get("text"):
            node.text = entry["text"]
        for child in entry.get("children", []):
            node.append(dict_to_node(child))
        return node

    scene = dict_to_node(model["scene"])
    target = resolve(root, args["out"])
    changed = save_scene(scene, target)
    return {"path": rel(root, target), "changed": changed, "layers": len(layers(scene))}


@REGISTRY.register("scene.metadata", "scene", "Return scene-level attributes and timing.",
                   raw={"path": s_string("Scene XML file")}, required=["path"], tags=["scene", "info"], read_only=True)
def scene_metadata(root, args):
    scene, path = load(root, args)
    return {"path": rel(root, path), "metadata": dict(scene.attrib),
            "total_ms": int(float(scene.get("totalTime", "0") or 0)), "fps": int(float(scene.get("fps", "30") or 30)),
            "width": int(float(scene.get("width", "1080") or 1080)), "height": int(float(scene.get("height", "1920") or 1920))}


@REGISTRY.register("scene.set_metadata", "scene", "Update scene attributes such as title, size, fps, background and duration.",
                   raw={"path": s_string("Scene XML file"), "title": s_string("Scene title", default=""),
                        "width": s_int("Scene width", minimum=1, maximum=16384, default=None),
                        "height": s_int("Scene height", minimum=1, maximum=16384, default=None),
                        "fps": s_int("Frames per second", minimum=1, maximum=240, default=None),
                        "total_time": s_int("Total duration in ms", minimum=0, default=None),
                        "bgcolor": s_string("Background #aarrggbb", default=""), "out": SCENE_OUT},
                   required=["path"], tags=["scene", "write"], idempotent=True)
def scene_set_metadata(root, args):
    scene, path = load(root, args)
    updated = {}
    if args.get("title"):
        scene.set("title", args["title"])
        updated["title"] = args["title"]
    for key, attr in (("width", "width"), ("height", "height"), ("fps", "fps"), ("total_time", "totalTime")):
        if args.get(key) is not None:
            scene.set(attr, str(args[key]))
            if key in ("width", "height"):
                scene.set("export" + attr[0].upper() + attr[1:], str(args[key]))
            updated[attr] = str(args[key])
    if args.get("bgcolor"):
        if not re.match(r"^#[0-9a-fA-F]{8}$", args["bgcolor"]):
            raise ToolError("bgcolor must be #aarrggbb")
        scene.set("bgcolor", args["bgcolor"])
        updated["bgcolor"] = args["bgcolor"]
    return commit(root, scene, args, path, {"updated": updated})


@REGISTRY.register("scene.layers", "scene", "List layers with ids, labels, timing and effect count.",
                   raw={"path": s_string("Scene XML file")}, required=["path"], tags=["scene", "layers"], read_only=True)
def scene_layers(root, args):
    scene, path = load(root, args)
    rows = []
    for index, layer in enumerate(layers(scene)):
        rows.append({"index": index, "tag": layer.tag, "id": layer.get("id"), "label": layer.get("label"),
                     "name": layer.get("name"), "start": layer.get("startTime"), "end": layer.get("endTime"),
                     "parent": layer.get("parent"), "blend": layer.get("blending") or "normal",
                     "effects": len(layer.findall("effect")), "children": len(list(layer))})
    return {"path": rel(root, path), "count": len(rows), "layers": rows}


@REGISTRY.register("scene.layer", "scene", "Get one layer in detail including transform, effects and properties.",
                   raw={"path": s_string("Scene XML file"), "layer": s_string("Layer id")},
                   required=["path", "layer"], tags=["scene", "layers"], read_only=True)
def scene_layer(root, args):
    scene, path = load(root, args)
    layer = find_layer(scene, args["layer"])
    return {"path": rel(root, path), **layer_summary(layer)}


@REGISTRY.register("scene.add_shape", "scene", "Add a shape layer (rect, roundrect, circle, star, triangle) to a scene.",
                   raw={"path": s_string("Scene XML file"), "kind": s_string("Shape kind", enum=["rect", "roundrect", "circle", "star", "triangle"], default="rect"),
                        "x": s_number("Center X", default=540), "y": s_number("Center Y", default=960),
                        "width": s_number("Width", minimum=0.1, default=200), "height": s_number("Height", minimum=0.1, default=200),
                        "color": s_string("Fill color #aarrggbb", default="#ff4ec2c2"), "label": s_string("Layer label", default=""),
                        "start": s_int("Start ms", minimum=0, default=0), "end": s_int("End ms", minimum=0, default=None),
                        "id": s_string("Optional explicit layer id", default=""), "out": SCENE_OUT},
                   required=["path"], tags=["scene", "write"], idempotent=False)
def scene_add_shape(root, args):
    scene, path = load(root, args)
    layer_id = args.get("id") or next_id(scene)
    if any(item.get("id") == str(layer_id) for item in layers(scene)):
        raise ToolError(f"layer id already exists: {layer_id}")
    kind = args.get("kind", "rect")
    end = args["end"] if args.get("end") is not None else int(float(scene.get("totalTime", "3000") or 3000))
    layer = ET.Element("shape", {"id": str(layer_id), "label": args.get("label") or kind.capitalize(),
                                 "startTime": str(args.get("start", 0)), "endTime": str(end), "fillType": "color",
                                 "mediaFillMode": "fill", "s": "." + kind})
    transform = ET.SubElement(layer, "transform")
    ET.SubElement(transform, "location", {"value": value_string([args.get("x", 540), args.get("y", 960), 0.0])})
    ET.SubElement(layer, "fillColor", {"value": args.get("color", "#ff4ec2c2")})
    ET.SubElement(layer, "property", {"name": "size", "type": "vec2", "value": value_string([args.get("width", 200), args.get("height", 200)])})
    scene.append(layer)
    return commit(root, scene, args, path, {"layer_id": str(layer_id), "kind": kind})


@REGISTRY.register("scene.add_text", "scene", "Add a text layer to a scene.",
                   raw={"path": s_string("Scene XML file"), "content": s_string("Text content"),
                        "x": s_number("Center X", default=540), "y": s_number("Center Y", default=960),
                        "size": s_number("Font size", minimum=1, default=48), "color": s_string("Fill color", default="#ffffffff"),
                        "font": s_string("Font id", default="googlefonts?name=Roboto&weight=400"),
                        "align": s_string("Alignment", enum=["left", "center", "right", "justify"], default="center"),
                        "wrap": s_number("Wrap width", minimum=1, default=1000), "label": s_string("Layer label", default="Text"),
                        "start": s_int("Start ms", minimum=0, default=0), "end": s_int("End ms", minimum=0, default=None),
                        "id": s_string("Optional explicit id", default=""), "out": SCENE_OUT},
                   required=["path", "content"], tags=["scene", "write"], idempotent=False)
def scene_add_text(root, args):
    scene, path = load(root, args)
    layer_id = args.get("id") or next_id(scene)
    if any(item.get("id") == str(layer_id) for item in layers(scene)):
        raise ToolError(f"layer id already exists: {layer_id}")
    end = args["end"] if args.get("end") is not None else int(float(scene.get("totalTime", "3000") or 3000))
    layer = ET.Element("text", {"id": str(layer_id), "label": args.get("label", "Text"), "startTime": str(args.get("start", 0)),
                                "endTime": str(end), "fillType": "color", "mediaFillMode": "fill",
                                "size": f"{float(args.get('size', 48)):.6f}", "font": args.get("font", "googlefonts?name=Roboto&weight=400"),
                                "wrapWidth": str(args.get("wrap", 1000)), "align": args.get("align", "center")})
    transform = ET.SubElement(layer, "transform")
    ET.SubElement(transform, "location", {"value": value_string([args.get("x", 540), args.get("y", 960), 0.0])})
    ET.SubElement(layer, "fillColor", {"value": args.get("color", "#ffffffff")})
    content = ET.SubElement(layer, "content")
    content.text = args["content"]
    scene.append(layer)
    return commit(root, scene, args, path, {"layer_id": str(layer_id)})


@REGISTRY.register("scene.add_media", "scene", "Add a media-filled layer and its media declaration.",
                   raw={"path": s_string("Scene XML file"), "uri": s_string("Media path or uri"),
                        "width": s_number("Width", minimum=0.1, default=400), "height": s_number("Height", minimum=0.1, default=400),
                        "x": s_number("Center X", default=540), "y": s_number("Center Y", default=960),
                        "media_type": s_string("MIME type", default="image/png"), "label": s_string("Layer label", default="Media"),
                        "id": s_string("Optional id", default=""), "out": SCENE_OUT},
                   required=["path", "uri"], tags=["scene", "write"], idempotent=False)
def scene_add_media(root, args):
    scene, path = load(root, args)
    uri = args["uri"]
    if not any(item.get("uri") == uri for item in scene.findall("media")):
        attrs = {"uri": uri, "filename": Path(uri).name, "title": Path(uri).name, "type": args.get("media_type", "image/png")}
        local = root / uri
        if local.exists():
            attrs["size"] = str(local.stat().st_size)
        declaration = ET.Element("media", attrs)
        index = next((i for i, child in enumerate(list(scene)) if child.tag in LAYER_TAGS), len(list(scene)))
        scene.insert(index, declaration)
    layer_id = args.get("id") or next_id(scene)
    layer = ET.Element("shape", {"id": str(layer_id), "label": args.get("label", "Media"), "startTime": "0",
                                 "endTime": scene.get("totalTime", "3000"), "fillType": "media", "mediaFillMode": "fill",
                                 "s": ".rect", "fillImage": uri})
    transform = ET.SubElement(layer, "transform")
    ET.SubElement(transform, "location", {"value": value_string([args.get("x", 540), args.get("y", 960), 0.0])})
    ET.SubElement(layer, "property", {"name": "size", "type": "vec2", "value": value_string([args.get("width", 400), args.get("height", 400)])})
    scene.append(layer)
    return commit(root, scene, args, path, {"layer_id": str(layer_id), "uri": uri})


@REGISTRY.register("scene.remove_layer", "scene", "Remove a layer by id.",
                   raw={"path": s_string("Scene XML file"), "layer": s_string("Layer id"), "out": SCENE_OUT},
                   required=["path", "layer"], tags=["scene", "write"], idempotent=False)
def scene_remove_layer(root, args):
    scene, path = load(root, args)
    layer = find_layer(scene, args["layer"])
    scene.remove(layer)
    return commit(root, scene, args, path, {"removed": args["layer"]})


@REGISTRY.register("scene.duplicate_layer", "scene", "Clone a layer with a fresh id, offset and sibling placement.",
                   raw={"path": s_string("Scene XML file"), "layer": s_string("Layer id"), "dx": s_number("X offset", default=40),
                        "dy": s_number("Y offset", default=40), "out": SCENE_OUT},
                   required=["path", "layer"], tags=["scene", "write"], idempotent=False)
def scene_duplicate_layer(root, args):
    scene, path = load(root, args)
    source = find_layer(scene, args["layer"])
    clone = copy.deepcopy(source)
    new_id = next_id(scene)
    clone.set("id", new_id)
    clone.set("label", (source.get("label") or source.tag) + " copy")
    transform = clone.find("transform")
    if transform is not None:
        location = transform.find("location")
        if location is not None and location.get("value"):
            coords = numbers(location.get("value"))
            if len(coords) >= 2:
                coords[0] += float(args.get("dx", 40))
                coords[1] += float(args.get("dy", 40))
                location.set("value", value_string(coords))
    children = list(scene)
    scene.insert(children.index(source) + 1, clone)
    return commit(root, scene, args, path, {"source": args["layer"], "layer_id": new_id})


@REGISTRY.register("scene.trim_layer", "scene", "Trim a layer to a new start and end time on the timeline.",
                   raw={"path": s_string("Scene XML file"), "layer": s_string("Layer id"),
                        "start_ms": s_int("New start time in ms, -1 keeps the current start", default=-1),
                        "end_ms": s_int("New end time in ms, -1 keeps the current end", default=-1),
                        "out": SCENE_OUT},
                   required=["path", "layer"], tags=["scene", "write"], idempotent=True)
def scene_trim_layer(root, args):
    scene, path = load(root, args)
    layer = find_layer(scene, args["layer"])
    total = int(float(scene.get("totalTime", "0") or 0))
    start = int(args.get("start_ms", -1))
    end = int(args.get("end_ms", -1))
    if start < 0:
        start = int(float(layer.get("startTime", "0") or 0))
    if end < 0:
        end = int(float(layer.get("endTime", "0") or 0))
    if total > 0:
        end = min(end, total)
    start = max(0, start)
    if end <= start:
        raise ToolError(f"trim range {start}..{end} ms is empty")
    layer.set("startTime", str(start))
    layer.set("endTime", str(end))
    return commit(root, scene, args, path,
                  {"layer_id": args["layer"], "start_ms": start, "end_ms": end, "duration_ms": end - start})


@REGISTRY.register("scene.split_layer", "scene", "Split a layer at a time into left and right halves.",
                   raw={"path": s_string("Scene XML file"), "layer": s_string("Layer id"),
                        "time_ms": s_int("Split time in ms strictly inside the layer range"),
                        "label": s_string("Label for the right half", default=""),
                        "out": SCENE_OUT},
                   required=["path", "layer", "time_ms"], tags=["scene", "write"], idempotent=False)
def scene_split_layer(root, args):
    scene, path = load(root, args)
    layer = find_layer(scene, args["layer"])
    start = int(float(layer.get("startTime", "0") or 0))
    end = int(float(layer.get("endTime", "0") or 0))
    at = int(args["time_ms"])
    if not start < at < end:
        raise ToolError(f"split time {at} ms is outside layer range {start}..{end} ms")
    right = copy.deepcopy(layer)
    right.set("id", str(next_id(scene)))
    right.set("label", args.get("label") or (layer.get("label") or layer.tag) + " cut")
    layer.set("endTime", str(at))
    right.set("startTime", str(at))
    children = list(scene)
    scene.insert(children.index(layer) + 1, right)
    return commit(root, scene, args, path,
                  {"left_id": layer.get("id"), "right_id": right.get("id"), "split_ms": at,
                   "left_range": [start, at], "right_range": [at, end]})


@REGISTRY.register("scene.reorder_layer", "scene", "Move a layer to another index in the layer stack.",
                   raw={"path": s_string("Scene XML file"), "layer": s_string("Layer id"), "index": s_int("Target index among layers", minimum=0),
                        "out": SCENE_OUT}, required=["path", "layer", "index"], tags=["scene", "write"], idempotent=False)
def scene_reorder_layer(root, args):
    scene, path = load(root, args)
    layer = find_layer(scene, args["layer"])
    stack = layers(scene)
    stack.remove(layer)
    target = max(0, min(int(args["index"]), len(stack)))
    scene.remove(layer)
    if target >= len(stack):
        scene.append(layer)
    else:
        children = list(scene)
        scene.insert(children.index(stack[target]), layer)
    return commit(root, scene, args, path, {"layer_id": args["layer"], "index": target})


@REGISTRY.register("scene.rename_layer", "scene", "Set a layer's label.",
                   raw={"path": s_string("Scene XML file"), "layer": s_string("Layer id"), "label": s_string("New label"), "out": SCENE_OUT},
                   required=["path", "layer", "label"], tags=["scene", "write"], idempotent=True)
def scene_rename_layer(root, args):
    scene, path = load(root, args)
    layer = find_layer(scene, args["layer"])
    layer.set("label", args["label"])
    return commit(root, scene, args, path, {"layer_id": args["layer"], "label": args["label"]})


@REGISTRY.register("scene.set_transform", "scene", "Set layer transform values such as location, scale, rotation or opacity.",
                   raw={"path": s_string("Scene XML file"), "layer": s_string("Layer id"),
                        "property": s_string("Transform property", enum=["location", "scale", "rotation", "opacity", "pivot", "skew", "anchor"]),
                        "value": {}, "out": SCENE_OUT},
                   required=["path", "layer", "property", "value"], tags=["scene", "write"], idempotent=True)
def scene_set_transform(root, args):
    scene, path = load(root, args)
    layer = find_layer(scene, args["layer"])
    transform = transform_of(layer, create=True)
    node = transform.find(args["property"])
    if node is None:
        node = ET.SubElement(transform, args["property"])
    if keyframes_of(node):
        raise ToolError(f"{args['property']} is keyframed; use scene.add_keyframe")
    value = args["value"]
    if args["property"] in ("location", "scale", "pivot", "anchor", "skew") and not isinstance(value, list):
        value = numbers(value) if isinstance(value, str) else [value, value]
    set_prop_value(node, value)
    return commit(root, scene, args, path, {"layer_id": args["layer"], "property": args["property"]})


@REGISTRY.register("scene.transform", "scene", "Read the transform block of a layer with keyframe details.",
                   raw={"path": s_string("Scene XML file"), "layer": s_string("Layer id")},
                   required=["path", "layer"], tags=["scene", "read"], read_only=True)
def scene_transform(root, args):
    scene, path = load(root, args)
    layer = find_layer(scene, args["layer"])
    transform = layer.find("transform")
    props = []
    if transform is not None:
        for child in transform:
            props.append({"name": child.tag, "value": get_prop_value(child), "keyframes": [dict(kf.attrib) for kf in keyframes_of(child)]})
    return {"path": rel(root, path), "layer_id": args["layer"], "transform": props}


@REGISTRY.register("scene.keyframes", "scene", "List keyframes across the scene, optionally filtered to one layer and target.",
                   raw={"path": s_string("Scene XML file"), "layer": s_string("Optional layer id", default=""),
                        "target": s_string("Optional transform or effect target", default="")},
                   required=["path"], tags=["scene", "keyframes"], read_only=True)
def scene_keyframes(root, args):
    scene, path = load(root, args)
    rows = []
    selected = [find_layer(scene, args["layer"])] if args.get("layer") else layers(scene)
    for layer in selected:
        transform = layer.find("transform")
        if transform is not None:
            for child in transform:
                if args.get("target") and child.tag != args["target"]:
                    continue
                for kf in keyframes_of(child):
                    rows.append({"layer": layer.get("id"), "target": child.tag, "t": float(kf.get("t", "0")),
                                 "value": kf.get("v"), "ease": kf.get("e") or ""})
        for index, effect in enumerate(layer.findall("effect")):
            for prop in effect.findall("property"):
                target = f"effect:{index}:{prop.get('name')}"
                if args.get("target") and args["target"] not in (prop.get("name"), target):
                    continue
                for kf in keyframes_of(prop):
                    rows.append({"layer": layer.get("id"), "target": target, "t": float(kf.get("t", "0")),
                                 "value": kf.get("v"), "ease": kf.get("e") or ""})
    rows.sort(key=lambda row: (row["layer"] or "", row["target"], row["t"]))
    return {"path": rel(root, path), "count": len(rows), "keyframes": rows[:1000]}


def resolve_target(layer, target):
    if target.startswith("effect:"):
        parts = target.split(":", 2)
        if len(parts) != 3:
            raise ToolError("effect target must be effect:<index>:<property>")
        index = int(parts[1])
        effects = layer.findall("effect")
        if not 0 <= index < len(effects):
            raise ToolError(f"effect index {index} out of range")
        effect = effects[index]
        prop = next((item for item in effect.findall("property") if item.get("name") == parts[2]), None)
        if prop is None:
            prop = ET.SubElement(effect, "property", {"name": parts[2], "type": "float"})
        return prop
    transform = transform_of(layer, create=True)
    node = transform.find(target)
    if node is None:
        if target not in ("location", "scale", "rotation", "opacity", "pivot", "skew", "anchor"):
            raise ToolError(f"transform target not found: {target}")
        node = ET.SubElement(transform, target)
    return node


@REGISTRY.register("scene.add_keyframe", "scene", "Add or replace a keyframe on a transform or effect property.",
                   raw={"path": s_string("Scene XML file"), "layer": s_string("Layer id"),
                        "target": s_string("Transform property or effect:<index>:<property>"),
                        "t": s_number("Normalized time 0..1 or ms when ms=true", minimum=0),
                        "value": {}, "ease": s_string("Easing expression, empty for linear", default=""),
                        "ms": s_bool("Interpret t as milliseconds relative to layer", default=False),
                        "out": SCENE_OUT}, required=["path", "layer", "target", "t", "value"], tags=["scene", "write"], idempotent=True)
def scene_add_keyframe(root, args):
    scene, path = load(root, args)
    layer = find_layer(scene, args["layer"])
    node = resolve_target(layer, args["target"])
    t = float(args["t"])
    if args.get("ms", False):
        start = float(layer.get("startTime", "0") or 0)
        end = float(layer.get("endTime", str(start + 1000)) or start + 1000)
        t = (t - start) / max(1.0, end - start)
    value = args["value"]
    if isinstance(value, bool):
        stored = "true" if value else "false"
    elif isinstance(value, (int, float)):
        stored = float(value)
    elif isinstance(value, list):
        stored = [float(x) for x in value]
    else:
        stored = value
    add_keyframe(node, t, stored, args.get("ease", ""))
    return commit(root, scene, args, path, {"layer_id": args["layer"], "target": args["target"], "t": round(t, 6)})


@REGISTRY.register("scene.remove_keyframe", "scene", "Remove a keyframe at a time from a transform or effect property.",
                   raw={"path": s_string("Scene XML file"), "layer": s_string("Layer id"),
                        "target": s_string("Transform property or effect:<index>:<property>"),
                        "t": s_number("Keyframe time", minimum=0), "out": SCENE_OUT},
                   required=["path", "layer", "target", "t"], tags=["scene", "write"], idempotent=True)
def scene_remove_keyframe(root, args):
    scene, path = load(root, args)
    layer = find_layer(scene, args["layer"])
    node = resolve_target(layer, args["target"])
    removed = 0
    for kf in keyframes_of(node):
        if abs(float(kf.get("t", "0")) - float(args["t"])) < 1e-6:
            node.remove(kf)
            removed += 1
    return commit(root, scene, args, path, {"removed": removed})


@REGISTRY.register("scene.easing", "scene", "List easing expressions used in scene keyframes with counts.",
                   raw={"path": s_string("Scene XML file")}, required=["path"], tags=["scene", "keyframes"], read_only=True)
def scene_easing(root, args):
    scene, path = load(root, args)
    counts = {}
    for element in scene.iter():
        if element.tag == "kf":
            ease = element.get("e") or "linear"
            counts[ease] = counts.get(ease, 0) + 1
    return {"path": rel(root, path), "count": len(counts), "easings": [{"ease": key, "count": counts[key]} for key in sorted(counts, key=lambda k: -counts[k])]}


@REGISTRY.register("scene.set_easing", "scene", "Set or clear the easing expression on a keyframe.",
                   raw={"path": s_string("Scene XML file"), "layer": s_string("Layer id"), "target": s_string("Transform or effect property"),
                        "t": s_number("Keyframe time", minimum=0), "ease": s_string("Easing string, empty to clear", default=""),
                        "out": SCENE_OUT}, required=["path", "layer", "target", "t"], tags=["scene", "write"], idempotent=True)
def scene_set_easing(root, args):
    scene, path = load(root, args)
    layer = find_layer(scene, args["layer"])
    node = resolve_target(layer, args["target"])
    found = False
    for kf in keyframes_of(node):
        if abs(float(kf.get("t", "0")) - float(args["t"])) < 1e-6:
            if args.get("ease"):
                kf.set("e", args["ease"])
            else:
                kf.attrib.pop("e", None)
            found = True
    if not found:
        raise ToolError("keyframe not found at that time")
    return commit(root, scene, args, path, {"layer_id": args["layer"], "target": args["target"], "ease": args.get("ease", "")})


@REGISTRY.register("scene.effects", "scene", "List effects attached to layers with id, index and properties.",
                   raw={"path": s_string("Scene XML file"), "layer": s_string("Optional layer id", default="")},
                   required=["path"], tags=["scene", "effects"], read_only=True)
def scene_effects(root, args):
    scene, path = load(root, args)
    selected = [find_layer(scene, args["layer"])] if args.get("layer") else layers(scene)
    rows = []
    for layer in selected:
        for index, effect in enumerate(layer.findall("effect")):
            params = {prop.get("name"): get_prop_value(prop) for prop in effect.findall("property")}
            rows.append({"layer": layer.get("id"), "index": index, "id": effect.get("id"), "hidden": effect.get("hidden") == "true",
                         "resolved": resolve_effect_key(root, effect.get("id")), "params": params})
    return {"path": rel(root, path), "count": len(rows), "effects": rows[:1000]}


@REGISTRY.register("scene.add_effect", "scene", "Attach a registry effect to a layer with default or overridden parameters.",
                   raw={"path": s_string("Scene XML file"), "layer": s_string("Layer id"), "key": s_string("Effect key, id or name"),
                        "overrides": s_object("Parameter overrides by id", default={}), "hidden": s_bool("Mark effect hidden", default=False),
                        "alight_id": s_bool("Use Alight id instead of absent.<key>", default=False), "out": SCENE_OUT},
                   required=["path", "layer", "key"], tags=["scene", "write"], idempotent=False)
def scene_add_effect(root, args):
    scene, path = load(root, args)
    layer = find_layer(scene, args["layer"])
    overrides = args.get("overrides") or {}
    effect = get_effect(root, args["key"])
    known = {param["id"] for param in effect.get("params", [])}
    unknown = sorted(set(overrides) - known)
    if unknown:
        raise ToolError(f"unknown params for {effect['_key']}: {', '.join(unknown)}")
    node, effect = build_effect_element(root, effect["_key"], overrides, bool(args.get("hidden", False)), bool(args.get("alight_id", False)))
    layer.append(node)
    index = len(layer.findall("effect")) - 1
    return commit(root, scene, args, path, {"layer_id": args["layer"], "effect_index": index, "effect_id": node.get("id")})


@REGISTRY.register("scene.remove_effect", "scene", "Remove an attached effect by index or id from a layer.",
                   raw={"path": s_string("Scene XML file"), "layer": s_string("Layer id"), "index": s_int("Effect index", minimum=0, default=None),
                        "effect_id": s_string("Effect id or registry key", default=""), "out": SCENE_OUT},
                   required=["path", "layer"], tags=["scene", "write"], idempotent=False)
def scene_remove_effect(root, args):
    scene, path = load(root, args)
    layer = find_layer(scene, args["layer"])
    effects = layer.findall("effect")
    target = None
    if args.get("index") is not None:
        if not 0 <= args["index"] < len(effects):
            raise ToolError("effect index out of range")
        target = effects[args["index"]]
    elif args.get("effect_id"):
        wanted = args["effect_id"]
        for effect in effects:
            if effect.get("id") == wanted or resolve_effect_key(root, effect.get("id")) == resolve_effect_key(root, wanted):
                target = effect
                break
    if target is None:
        raise ToolError("effect not found")
    layer.remove(target)
    return commit(root, scene, args, path, {"removed": target.get("id")})


def parse_override_value(text, prop_type):
    if prop_type == "float":
        try:
            return float(text)
        except (TypeError, ValueError) as error:
            raise ToolError(f"expected a number, got {text!r}") from error
    if prop_type == "bool":
        if isinstance(text, bool):
            return text
        if str(text).lower() in ("true", "false"):
            return str(text).lower() == "true"
        raise ToolError("expected a boolean")
    if prop_type == "vec2" or prop_type == "vec3":
        if isinstance(text, list):
            return text
        return numbers(text)
    if prop_type == "color":
        if not isinstance(text, str) or not re.match(r"^#[0-9a-fA-F]{8}$", text):
            raise ToolError("expected #aarrggbb")
        return text
    return str(text)


@REGISTRY.register("scene.set_effect_property", "scene", "Set a parameter value on an attached effect.",
                   raw={"path": s_string("Scene XML file"), "layer": s_string("Layer id"),
                        "effect": s_string("Effect id or registry key"), "property": s_string("Property name"), "value": {},
                        "out": SCENE_OUT}, required=["path", "layer", "effect", "property", "value"], tags=["scene", "write"], idempotent=True)
def scene_set_effect_property(root, args):
    scene, path = load(root, args)
    layer = find_layer(scene, args["layer"])
    wanted = resolve_effect_key(root, args["effect"]) or args["effect"]
    effect = None
    for item in layer.findall("effect"):
        if item.get("id") == args["effect"] or resolve_effect_key(root, item.get("id")) == wanted:
            effect = item
            break
    if effect is None:
        raise ToolError(f"effect not attached: {args['effect']}")
    prop = next((item for item in effect.findall("property") if item.get("name") == args["property"]), None)
    if prop is None:
        definition = None
        try:
            definition = get_effect(root, wanted)
        except ToolError:
            definition = None
        ptype = "float"
        if definition:
            source = next((p for p in definition.get("params", []) if p.get("id") == args["property"]), None)
            if source is None:
                raise ToolError(f"{wanted}: unknown property {args['property']}")
            ptype = PROP_TYPE.get(source.get("type"), "float")
        prop = ET.SubElement(effect, "property", {"name": args["property"], "type": ptype})
    if keyframes_of(prop):
        raise ToolError("property is keyframed; use scene.add_keyframe")
    value = parse_override_value(args["value"], prop.get("type", "float"))
    if prop.get("type") == "float":
        stored = float(value)
    elif prop.get("type") == "bool":
        stored = bool(value)
    else:
        stored = value
    set_prop_value(prop, stored)
    return commit(root, scene, args, path, {"layer_id": args["layer"], "property": args["property"], "value": stored})


@REGISTRY.register("scene.effect_properties", "scene", "Read properties of one attached effect.",
                   raw={"path": s_string("Scene XML file"), "layer": s_string("Layer id"), "index": s_int("Effect index", minimum=0, default=0)},
                   required=["path", "layer"], tags=["scene", "read"], read_only=True)
def scene_effect_properties(root, args):
    scene, path = load(root, args)
    layer = find_layer(scene, args["layer"])
    effects = layer.findall("effect")
    index = int(args.get("index", 0))
    if not 0 <= index < len(effects):
        raise ToolError("effect index out of range")
    effect = effects[index]
    properties = []
    for prop in effect.findall("property"):
        properties.append({"name": prop.get("name"), "type": prop.get("type"), "value": get_prop_value(prop),
                           "keyframes": [dict(kf.attrib) for kf in keyframes_of(prop)]})
    return {"path": rel(root, path), "layer_id": args["layer"], "index": index, "id": effect.get("id"),
            "resolved": resolve_effect_key(root, effect.get("id")), "properties": properties}


@REGISTRY.register("scene.blend_modes", "scene", "List supported blend modes and the ones present in a scene.",
                   raw={"path": s_string("Optional scene XML file", default="")}, tags=["scene", "info"], read_only=True)
def scene_blend_modes(root, args):
    used = {}
    if args.get("path"):
        scene, path = load(root, args)
        for layer in layers(scene):
            mode = layer.get("blending") or "normal"
            used[mode] = used.get(mode, 0) + 1
    return {"modes": BLEND_MODES, "used": used}


@REGISTRY.register("scene.set_blend_mode", "scene", "Set a layer's blend mode.",
                   raw={"path": s_string("Scene XML file"), "layer": s_string("Layer id"),
                        "mode": s_string("Blend mode", enum=BLEND_MODES), "out": SCENE_OUT},
                   required=["path", "layer", "mode"], tags=["scene", "write"], idempotent=True)
def scene_set_blend_mode(root, args):
    scene, path = load(root, args)
    layer = find_layer(scene, args["layer"])
    if args["mode"] == "normal":
        layer.attrib.pop("blending", None)
    else:
        layer.set("blending", args["mode"])
    return commit(root, scene, args, path, {"layer_id": args["layer"], "mode": args["mode"]})


@REGISTRY.register("scene.find", "scene", "Filter layers by tag, label, effect id, blend or parent.",
                   raw={"path": s_string("Scene XML file"), "tag": s_string("Layer tag", default=""),
                        "label": s_string("Label substring", default=""), "effect": s_string("Effect id substring", default=""),
                        "has_effects": s_bool("Only layers with effects or require none via effect", default=False),
                        "min_effects": s_int("Minimum effect count", minimum=0, default=0), "parent": s_string("Parent id", default="")},
                   required=["path"], tags=["scene", "search"], read_only=True)
def scene_find(root, args):
    scene, path = load(root, args)
    found = []
    for layer in layers(scene):
        if args.get("tag") and layer.tag != args["tag"]:
            continue
        if args.get("label") and args["label"].lower() not in (layer.get("label") or "").lower():
            continue
        if args.get("parent") and layer.get("parent") != args["parent"]:
            continue
        effects = [effect.get("id", "") for effect in layer.findall("effect")]
        if args.get("effect") and not any(args["effect"].lower() in item.lower() for item in effects):
            continue
        if args.get("has_effects") and not effects:
            continue
        if len(effects) < int(args.get("min_effects", 0)):
            continue
        found.append({"id": layer.get("id"), "tag": layer.tag, "label": layer.get("label"), "effects": len(effects)})
    return {"path": rel(root, path), "count": len(found), "layers": found}


@REGISTRY.register("scene.stats", "scene", "Count layers, effects, keyframes, media and property types in a scene.",
                   raw={"path": s_string("Scene XML file")}, required=["path"], tags=["scene", "info"], read_only=True)
def scene_stats(root, args):
    scene, path = load(root, args)
    tags = {}
    effect_count = 0
    keyframe_count = 0
    keyframed = 0
    effect_ids = {}
    for layer in layers(scene):
        tags[layer.tag] = tags.get(layer.tag, 0) + 1
        for effect in layer.findall("effect"):
            effect_count += 1
            effect_ids[effect.get("id")] = effect_ids.get(effect.get("id"), 0) + 1
        for element in layer.iter():
            if element.tag == "kf":
                keyframe_count += 1
    for element in scene.iter():
        if keyframes_of(element) if element.tag in ("property", "location", "scale", "rotation", "opacity", "pivot", "anchor", "skew") else False:
            keyframed += 1
    return {"path": rel(root, path), "layer_count": sum(tags.values()), "tags": tags, "effects": effect_count,
            "unique_effect_ids": len(effect_ids), "keyframes": keyframe_count, "animated_properties": keyframed,
            "media": len(scene.findall("media")), "bookmarks": len(scene.findall("bookmark"))}


@REGISTRY.register("scene.media_refs", "scene", "List media declarations and every layer reference to media.",
                   raw={"path": s_string("Scene XML file")}, required=["path"], tags=["scene", "media"], read_only=True)
def scene_media_refs(root, args):
    scene, path = load(root, args)
    declarations = [dict(item.attrib) for item in scene.findall("media")]
    refs = []
    for layer in layers(scene):
        for key, value in layer.attrib.items():
            if value and ("/" in value or value.endswith((".png", ".jpg", ".jpeg", ".mp4", ".m4a", ".webp"))) and key in ("fillImage", "src", "uri", "image", "audio"):
                refs.append({"layer": layer.get("id"), "attr": key, "uri": value})
    return {"path": rel(root, path), "declarations": declarations, "references": refs, "count": len(refs)}


@REGISTRY.register("scene.remap_media", "scene", "Rewrite every reference from one media uri to another.",
                   raw={"path": s_string("Scene XML file"), "uri": s_string("Existing uri"), "new_uri": s_string("Replacement uri"),
                        "out": SCENE_OUT}, required=["path", "uri", "new_uri"], tags=["scene", "write"], idempotent=True)
def scene_remap_media(root, args):
    scene, path = load(root, args)
    changes = 0
    for element in scene.iter():
        for key, value in list(element.attrib.items()):
            if value == args["uri"]:
                element.set(key, args["new_uri"])
                changes += 1
    if args["uri"] == args["new_uri"]:
        changes = 0
    return commit(root, scene, args, path, {"changes": changes})


@REGISTRY.register("scene.timeline_range", "scene", "Compute scene duration, frame count and layer time bounds.",
                   raw={"path": s_string("Scene XML file")}, required=["path"], tags=["scene", "info"], read_only=True)
def scene_timeline_range(root, args):
    scene, path = load(root, args)
    total = int(float(scene.get("totalTime", "0") or 0))
    fps = max(1, int(float(scene.get("fps", "30") or 30)))
    starts = [int(float(layer.get("startTime", "0") or 0)) for layer in layers(scene)]
    ends = [int(float(layer.get("endTime", "0") or 0)) for layer in layers(scene)]
    return {"path": rel(root, path), "total_ms": total, "fps": fps, "frames": round(total * fps / 1000),
            "layer_min_start": min(starts) if starts else 0, "layer_max_end": max(ends) if ends else 0,
            "beyond_total": sorted({layer.get("id") for layer in layers(scene) if int(float(layer.get("endTime", "0") or 0)) > total})}


@REGISTRY.register("scene.merge", "scene", "Merge layers and media declarations from another scene into a scene, reassigning ids.",
                   raw={"path": s_string("Scene XML file"), "other": s_string("Scene to merge in"), "out": SCENE_OUT},
                   required=["path", "other"], tags=["scene", "write"], idempotent=False)
def scene_merge(root, args):
    scene, path = load(root, args)
    other_scene, _ = load(root, {"path": args["other"]})
    existing_uris = {item.get("uri") for item in scene.findall("media")}
    media_added = 0
    for item in other_scene.findall("media"):
        if item.get("uri") not in existing_uris:
            scene.append(copy.deepcopy(item))
            existing_uris.add(item.get("uri"))
            media_added += 1
    added = []
    for layer in layers(other_scene):
        clone = copy.deepcopy(layer)
        new_id = next_id(scene)
        clone.set("id", new_id)
        scene.append(clone)
        added.append(new_id)
    return commit(root, scene, args, path, {"added_layers": added, "media_added": media_added})


@REGISTRY.register("scene.check_effects", "scene", "Check that every attached effect resolves to the effect pack or compatibility table.",
                   raw={"path": s_string("Scene XML file")}, required=["path"], tags=["scene", "validate"], read_only=True)
def scene_check_effects(root, args):
    scene, path = load(root, args)
    compat = root / "tools" / "alight_compat.json"
    compat_ids = set()
    if compat.exists():
        for row in read_json(compat):
            compat_ids.add(row.get("id"))
            compat_ids.add("com.alightcreative.effects." + str(row.get("id")))
            compat_ids.add("com.alightcreative.effect." + str(row.get("id")))
    rows = []
    unresolved = []
    for layer in layers(scene):
        for effect in layer.findall("effect"):
            effect_id = effect.get("id")
            resolved = resolve_effect_key(root, effect_id)
            known_compat = effect_id in compat_ids or (effect_id or "").split(".")[-1] in compat_ids
            row = {"layer": layer.get("id"), "id": effect_id, "resolved": resolved, "compat": known_compat}
            rows.append(row)
            if resolved is None and not known_compat:
                unresolved.append(row)
    return {"path": rel(root, path), "total": len(rows), "unresolved": len(unresolved), "unresolved_effects": unresolved[:100],
            "resolved": sum(1 for row in rows if row["resolved"] or row["compat"])}


@REGISTRY.register("scene.registry_lookup", "scene", "Resolve an effect id or Alight name across the registry and compatibility table.",
                   raw={"query": s_string("Effect id, key or name")}, required=["query"], tags=["scene", "effects"], read_only=True)
def scene_registry_lookup(root, args):
    query = args["query"]
    resolved = resolve_effect_key(root, query)
    compat = []
    path = root / "tools" / "alight_compat.json"
    if path.exists():
        needle = query.lower()
        for row in read_json(path):
            if str(row.get("name", "")).lower() == needle or str(row.get("id", "")).lower() == needle or str(row.get("id", "")).lower() == needle.split(".")[-1]:
                compat.append(row)
    detail = None
    if resolved:
        effect = get_effect(root, resolved)
        detail = {"key": resolved, "id": effect.get("id"), "name": effect.get("name"), "category": effect.get("category"),
                  "vendor": effect.get("vendor"), "params": len(effect.get("params", []))}
    return {"query": query, "resolved": resolved, "effect": detail, "compat": compat[:20]}


@REGISTRY.register("scene.compat_report", "scene", "Summarize which effect ids in a scene are native pack effects, Alight-compatible or unknown.",
                   raw={"path": s_string("Scene XML file")}, required=["path"], tags=["scene", "compat"], read_only=True)
def scene_compat_report(root, args):
    scene, path = load(root, args)
    report = scene_check_effects(root, {"path": args["path"]})
    compat_path = root / "tools" / "alight_compat.json"
    measured = {}
    if compat_path.exists():
        for row in read_json(compat_path):
            measured[row.get("id")] = row.get("measured", "unknown")
    resolved = 0
    compat = 0
    unknown = 0
    for row in report.get("unresolved_effects", []):
        unknown += 1
    counts = {}
    for layer in layers(scene):
        for effect in layer.findall("effect"):
            effect_id = effect.get("id")
            if resolve_effect_key(root, effect_id):
                resolved += 1
                counts["pack"] = counts.get("pack", 0) + 1
            elif effect_id in report.get("unresolved_effects", []) or True:
                key = effect_id.split(".")[-1] if effect_id else ""
                if key in measured:
                    compat += 1
                    label = measured[key]
                    counts[label] = counts.get(label, 0) + 1
                else:
                    unknown += 1
                    counts["unknown"] = counts.get("unknown", 0) + 1
    return {"path": rel(root, path), "total": report["total"], "pack": resolved, "compat": compat, "unknown": unknown, "counts": counts}


@REGISTRY.register("scene.sanitize", "scene", "Repair a scene: drop id-less effects, clamp negative times, sort keyframes, dedupe media.",
                   raw={"path": s_string("Scene XML file"), "out": SCENE_OUT}, required=["path"], tags=["scene", "write"], idempotent=True)
def scene_sanitize(root, args):
    scene, path = load(root, args)
    changes = {"removed_effects": 0, "clamped_times": 0, "sorted_keyframes": 0, "media_removed": 0}
    for layer in layers(scene):
        for effect in list(layer.findall("effect")):
            if not effect.get("id"):
                layer.remove(effect)
                changes["removed_effects"] += 1
                continue
            for prop in effect.findall("property"):
                keyframes = keyframes_of(prop)
                previous = None
                ordered = True
                for kf in keyframes:
                    current = float(kf.get("t", "0") or 0)
                    if previous is not None and current < previous:
                        ordered = False
                    previous = current
                if not ordered:
                    sort_keyframes(prop)
                    changes["sorted_keyframes"] += 1
        start = layer.get("startTime")
        end = layer.get("endTime")
        if start is not None and float(start) < 0:
            layer.set("startTime", "0")
            changes["clamped_times"] += 1
        if end is not None and float(end) < 0:
            layer.set("endTime", "0")
            changes["clamped_times"] += 1
    seen = set()
    for item in list(scene.findall("media")):
        uri = item.get("uri")
        if uri in seen:
            scene.remove(item)
            changes["media_removed"] += 1
        seen.add(uri)
    return commit(root, scene, args, path, {"changes": changes})


@REGISTRY.register("scene.create", "scene", "Create a new empty scene XML file with metadata.",
                   raw={"out": s_string("Output scene path"), "title": s_string("Scene title", default="Untitled"),
                        "width": s_int("Width", minimum=1, maximum=16384, default=1080),
                        "height": s_int("Height", minimum=1, maximum=16384, default=1920),
                        "fps": s_int("FPS", minimum=1, maximum=240, default=30),
                        "total_time": s_int("Duration ms", minimum=0, default=3000),
                        "bgcolor": s_string("Background #aarrggbb", default="#ff000000")},
                   required=["out"], tags=["scene", "write"], idempotent=True)
def scene_create(root, args):
    if not re.match(r"^#[0-9a-fA-F]{8}$", args.get("bgcolor", "#ff000000")):
        raise ToolError("bgcolor must be #aarrggbb")
    scene = ET.Element("scene", {"title": args.get("title", "Untitled"), "width": str(args.get("width", 1080)),
                                 "height": str(args.get("height", 1920)), "exportWidth": str(args.get("width", 1080)),
                                 "exportHeight": str(args.get("height", 1920)), "precompose": "dynamicResolution",
                                 "bgcolor": args.get("bgcolor", "#ff000000"), "totalTime": str(args.get("total_time", 3000)),
                                 "fps": str(args.get("fps", 30)), "am": "app.absentmotion", "amplatform": "android",
                                 "retime": "freeze", "retimeAdaptFPS": "false"})
    target = resolve(root, args["out"])
    changed = save_scene(scene, target)
    return {"path": rel(root, target), "changed": changed}


@REGISTRY.register("scene.add_bookmark", "scene", "Add a timeline bookmark at a frame or millisecond time.",
                   raw={"path": s_string("Scene XML file"), "t": s_int("Time in ms", minimum=0), "out": SCENE_OUT},
                   required=["path", "t"], tags=["scene", "write"], idempotent=True)
def scene_add_bookmark(root, args):
    scene, path = load(root, args)
    existing = {int(float(item.get("t", "0"))) for item in scene.findall("bookmark")}
    added = False
    if int(args["t"]) not in existing:
        scene.append(ET.Element("bookmark", {"t": str(int(args["t"]))}))
        added = True
    return commit(root, scene, args, path, {"added": added, "bookmarks": len(scene.findall("bookmark"))})


@REGISTRY.register("scene.parent_children", "scene", "List parent-child layer relationships in a scene.",
                   raw={"path": s_string("Scene XML file")}, required=["path"], tags=["scene", "layers"], read_only=True)
def scene_parent_children(root, args):
    scene, path = load(root, args)
    by_parent = {}
    roots = []
    for layer in layers(scene):
        parent = layer.get("parent")
        if parent:
            by_parent.setdefault(parent, []).append(layer.get("id"))
        else:
            roots.append(layer.get("id"))
    return {"path": rel(root, path), "roots": roots, "children": by_parent}
