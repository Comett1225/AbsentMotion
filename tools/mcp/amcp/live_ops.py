import copy
import time
import uuid
import xml.etree.ElementTree as ET

from .core import REGISTRY, ToolError, rel, resolve, s_bool, s_int, s_number, s_object, s_string, write_json
from .scene_lib import layers as scene_layers, parse_scene, serialize

SESSIONS = {}


def _session(sid):
    session = SESSIONS.get(sid)
    if session is None:
        raise ToolError(f"unknown live session: {sid}; call live.open first")
    return session


def _require_layer(session, layer_id):
    for layer in scene_layers(session["root"]):
        if layer.get("id") == str(layer_id):
            return layer
    raise ToolError(f"layer not found: {layer_id}")


@REGISTRY.register("live.open", "live", "Open a scene XML as an in-memory editing session with an undo stack.",
                   properties={"path": s_string("Scene XML path"), "session": s_string("Session id, auto-generated when empty")},
                   required=["path"], read_only=False, tags=["live", "scene"])
def live_open(root, args):
    path = resolve(root, args["path"], must_exist=True, allow_dir=False)
    sid = args.get("session") or uuid.uuid4().hex[:10]
    SESSIONS[sid] = {"id": sid, "path": path, "root": parse_scene(path).getroot(), "stack": [], "redo": [], "opened": time.time()}
    return {"session": sid, "path": rel(root, path), "layers": len(scene_layers(SESSIONS[sid]["root"]))}


@REGISTRY.register("live.sessions", "live", "List open live editing sessions.",
                   read_only=True, tags=["live"])
def live_sessions(root, args):
    return {"sessions": [{"id": s["id"], "path": s["path"].as_posix(), "opened": s["opened"],
                          "undo_depth": len(s["stack"]), "redo_depth": len(s["redo"])} for s in SESSIONS.values()]}


@REGISTRY.register("live.state", "live", "Read the current in-memory scene state of a live session.",
                   properties={"session": s_string("Session id"), "layer": s_string("Optional single layer id")},
                   required=["session"], read_only=True, tags=["live"])
def live_state(root, args):
    session = _session(args["session"])
    root = session["root"]
    if args.get("layer"):
        layer = _require_layer(session, args["layer"])
        return {"session": session["id"], "layer": {k: v for k, v in layer.attrib.items()},
                "children": [c.tag for c in layer], "xml": serialize(ET.ElementTree(layer)).strip()}
    return {"session": session["id"], "layers": [{"id": l.get("id"), "tag": l.tag, "label": l.get("label"),
                                                  "start": l.get("startTime"), "end": l.get("endTime")} for l in scene_layers(root)],
            "totalTime": root.get("totalTime"), "fps": root.get("fps")}


@REGISTRY.register("live.set_layer_attr", "live", "Set attributes of a layer in a live session (kept in memory until live.save).",
                   properties={"session": s_string("Session id"), "layer": s_string("Layer id"),
                               "attrs": s_object("Attributes to set, e.g. {\"label\": \"Intro\", \"endTime\": \"4000\"}")},
                   required=["session", "layer", "attrs"], idempotent=False, tags=["live"])
def live_set_layer_attr(root, args):
    session = _session(args["session"])
    layer = _require_layer(session, args["layer"])
    before = dict(layer.attrib)
    session["stack"].append(("attr", layer.get("id"), copy.deepcopy(layer.attrib), copy.deepcopy(session["root"])))
    session["redo"].clear()
    for key, value in (args.get("attrs") or {}).items():
        layer.set(key, str(value))
    return {"changed": {k: v for k, v in layer.attrib.items() if before.get(k) != v}, "undo_depth": len(session["stack"])}


@REGISTRY.register("live.set_scene_attr", "live", "Set scene-level attributes (width, height, fps, totalTime, background).",
                   properties={"session": s_string("Session id"), "attrs": s_object("Scene attributes")},
                   required=["session", "attrs"], idempotent=False, tags=["live"])
def live_set_scene_attr(root, args):
    session = _session(args["session"])
    root = session["root"]
    session["stack"].append(("scene", None, copy.deepcopy(root.attrib), copy.deepcopy(root)))
    session["redo"].clear()
    changed = {}
    for key, value in (args.get("attrs") or {}).items():
        old = root.get(key)
        root.set(key, str(value))
        changed[key] = {"from": old, "to": str(value)}
    return {"changed": changed}


@REGISTRY.register("live.remove_layer", "live", "Remove a layer from the live session.",
                   properties={"session": s_string("Session id"), "layer": s_string("Layer id")},
                   required=["session", "layer"], idempotent=False, tags=["live"])
def live_remove_layer(root, args):
    session = _session(args["session"])
    layer = _require_layer(session, args["layer"])
    parent = session["root"]
    session["stack"].append(("remove", layer.get("id"), copy.deepcopy(layer.attrib), copy.deepcopy(session["root"])))
    parent.remove(layer)
    return {"removed": layer.get("id"), "layers": len(scene_layers(parent))}


@REGISTRY.register("live.add_effect", "live", "Attach an effect element (raw XML fragment) to a layer in a live session.",
                   properties={"session": s_string("Session id"), "layer": s_string("Layer id"),
                               "xml": s_string("Effect XML fragment, e.g. <effect id=\"absent.blur\"><property .../></effect>")},
                   required=["session", "layer", "xml"], idempotent=False, tags=["live"])
def live_add_effect(root, args):
    session = _session(args["session"])
    layer = _require_layer(session, args["layer"])
    try:
        node = ET.fromstring(args["xml"])
    except ET.ParseError as error:
        raise ToolError(f"invalid effect xml: {error}") from error
    session["stack"].append(("addeffect", layer.get("id"), copy.deepcopy(layer.attrib), copy.deepcopy(session["root"])))
    layer.append(node)
    return {"added": node.get("id", node.tag), "effects": len(layer.findall("effect"))}


@REGISTRY.register("live.undo", "live", "Undo the last live-session mutation.",
                   properties={"session": s_string("Session id")}, required=["session"], idempotent=False, tags=["live"])
def live_undo(root, args):
    session = _session(args["session"])
    if not session["stack"]:
        return {"undone": False}
    kind, layer_id, attrib, snapshot = session["stack"].pop()
    session["redo"].append((kind, layer_id, snapshot))
    session["root"] = snapshot
    return {"undone": True, "kind": kind, "layer": layer_id, "undo_depth": len(session["stack"])}


@REGISTRY.register("live.redo", "live", "Redo the last undone live-session mutation.",
                   properties={"session": s_string("Session id")}, required=["session"], idempotent=False, tags=["live"])
def live_redo(root, args):
    session = _session(args["session"])
    if not session["redo"]:
        return {"redone": False}
    kind, layer_id, snapshot = session["redo"].pop()
    session["stack"].append((kind, layer_id, {}, copy.deepcopy(session["root"])))
    session["root"] = snapshot
    return {"redone": True, "kind": kind, "layer": layer_id}


@REGISTRY.register("live.diff", "live", "Diff the live session against the scene file on disk.",
                   properties={"session": s_string("Session id")}, required=["session"], read_only=True, tags=["live"])
def live_diff(root, args):
    session = _session(args["session"])
    on_disk = parse_scene(session["path"]).getroot()
    import difflib
    a = serialize(on_disk).splitlines()
    b = serialize(session["root"]).splitlines()
    diff = [line for line in difflib.unified_diff(a, b, fromfile="disk", tofile="live", n=1)]
    return {"changed": bool(diff), "lines": diff[:200]}


@REGISTRY.register("live.save", "live", "Write the live session back to the scene file.",
                   properties={"session": s_string("Session id"), "out": s_string("Save to a different path instead of the original")},
                   required=["session"], idempotent=False, tags=["live"])
def live_save(root, args):
    session = _session(args["session"])
    target = resolve(root, args["out"], allow_dir=False) if args.get("out") else session["path"]
    text = serialize(session["root"])
    changed = not target.exists() or target.read_text(encoding="utf-8", errors="replace") != text
    if changed:
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text, encoding="utf-8")
    return {"saved": target.as_posix(), "changed": changed, "bytes": len(text.encode("utf-8"))}


@REGISTRY.register("live.set_layer_visible", "live", "Show or hide a layer in a live session; omit visible to flip the current state.",
                   properties={"session": s_string("Session id"), "layer": s_string("Layer id"),
                               "visible": s_bool("True shows the layer, false hides it", default=None)},
                   required=["session", "layer"], idempotent=False, tags=["live", "scene", "layer"])
def live_set_layer_visible(root, args):
    session = _session(args["session"])
    layer = _require_layer(session, args["layer"])
    session["stack"].append(("attr", layer.get("id"), copy.deepcopy(layer.attrib), copy.deepcopy(session["root"])))
    session["redo"].clear()
    visible = args.get("visible")
    hidden = visible is False or (visible is None and layer.get("hidden") != "true")
    if hidden:
        layer.set("hidden", "true")
    else:
        layer.attrib.pop("hidden", None)
    return {"layer": layer.get("id"), "hidden": hidden, "visible": not hidden, "undo_depth": len(session["stack"])}


@REGISTRY.register("live.close", "live", "Close a live session (unsaved changes are lost unless saved first).",
                   properties={"session": s_string("Session id"), "force": s_bool("Close even with unsaved changes")},
                   required=["session"], idempotent=False, tags=["live"])
def live_close(root, args):
    session = _session(args["session"])
    if session["stack"] and not args.get("force"):
        raise ToolError(f"{len(session['stack'])} unsaved mutations; pass force=true to discard")
    SESSIONS.pop(session["id"], None)
    return {"closed": args["session"]}
