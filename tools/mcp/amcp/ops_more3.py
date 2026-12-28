import re
import xml.etree.ElementTree as ET
from pathlib import Path

from .core import REGISTRY, ToolError, git, list_files, read_json, read_text, rel, resolve, s_array, s_bool, s_int, s_number, s_object, s_string, write_json
from .scene_lib import layers as scene_layers, parse_scene, serialize


def _split_layers(root):
    return [child for child in list(root) if child.tag in ("shape", "text", "drawing", "embedScene", "camera", "audio", "nullobj", "model", "light")]


@REGISTRY.register("scene.split_by_layers", "scene", "Write each layer of a scene into its own single-layer scene file.",
                   properties={"path": s_string("Scene file"), "out_dir": s_string("Value", default="build/mcp/work/scene/split")},
                   required=["path"], idempotent=False, tags=["scene"])
def scene_split_by_layers(root, args):
    tree = parse_scene(resolve(root, args["path"], must_exist=True, allow_dir=False))
    source = tree.getroot()
    out_dir = resolve(root, args.get("out_dir") or "build/mcp/work/scene/split", allow_dir=True)
    out_dir.mkdir(parents=True, exist_ok=True)
    written = []
    for layer in _split_layers(source):
        clone = ET.Element("scene", {k: v for k, v in source.attrib.items() if k in ("width", "height", "fps")})
        clone.append(ET.fromstring(serialize(ET.ElementTree(layer)).split("?>", 1)[1].strip() or "<x/>") if False else layer)
        single = ET.ElementTree(clone)
        target = out_dir / f"layer_{layer.get('id')}.xml"
        target.write_text(serialize(single.getroot()), encoding="utf-8")
        written.append(rel(root, target))
    return {"files": written, "count": len(written)}


@REGISTRY.register("scene.merge_two", "scene", "Append all layers of scene B into scene A (keeps A's canvas).",
                   properties={"a": s_string("Base scene"), "b": s_string("Scene to append"), "out": s_string("Output"),
                               "time_shift_b": s_int("Shift B layers by ms", default=0)},
                   required=["a", "b", "out"], idempotent=False, tags=["scene"])
def scene_merge_two(root, args):
    import copy as copy_mod
    ta = parse_scene(resolve(root, args["a"], must_exist=True, allow_dir=False))
    tb = parse_scene(resolve(root, args["b"], must_exist=True, allow_dir=False))
    shift = args.get("time_shift_b") or 0
    ids_used = {l.get("id") for l in _split_layers(ta.getroot())}
    next_id = max([int(l.get("id")) for l in _split_layers(ta.getroot()) if str(l.get("id")).isdigit()] or [0]) + 1
    for layer in _split_layers(tb.getroot()):
        node = copy_mod.deepcopy(layer)
        if shift:
            for attr in ("startTime", "endTime"):
                if node.get(attr):
                    node.set(attr, str(int(float(node.get(attr))) + shift))
        if node.get("id") in ids_used or not str(node.get("id")).isdigit():
            node.set("id", str(next_id))
            next_id += 1
        ta.getroot().append(node)
    out = resolve(root, args["out"], allow_dir=False)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(serialize(ta.getroot()), encoding="utf-8")
    return {"out": rel(root, out), "layers": len(_split_layers(ta.getroot()))}


@REGISTRY.register("scene.deep_stats", "scene", "Deep scene statistics: per-tag timing spans, effect counts, kf density.",
                   properties={"path": s_string("Scene file")}, required=["path"], read_only=True, tags=["scene"])
def scene_deep_stats(root, args):
    tree = parse_scene(resolve(root, args["path"], must_exist=True, allow_dir=False))
    root = tree.getroot()
    per_tag = {}
    kf_total = 0
    for layer in _split_layers(root):
        kfs = len(list(layer.iter("kf")))
        kf_total += kfs
        effects = len(layer.findall("effect"))
        slot = per_tag.setdefault(layer.tag, {"count": 0, "kf": 0, "effects": 0, "max_end": 0})
        slot["count"] += 1
        slot["kf"] += kfs
        slot["effects"] += effects
        try:
            slot["max_end"] = max(slot["max_end"], float(layer.get("endTime") or 0))
        except ValueError:
            pass
    return {"totalTime": root.get("totalTime"), "fps": root.get("fps"), "keyframes": kf_total, "per_tag": per_tag,
            "density_kf_per_layer": round(kf_total / max(1, sum(s["count"] for s in per_tag.values())), 2)}


@REGISTRY.register("scene.replace_media_everywhere", "scene", "Point every declaration of one media uri to a new uri.",
                   properties={"path": s_string("Scene file"), "old": s_string("Old uri or filename"), "new": s_string("New uri"),
                               "out": s_string("Value", default=None)}, required=["path", "old", "new"], idempotent=False, tags=["scene"])
def scene_replace_media_everywhere(root, args):
    target = resolve(root, args["path"], must_exist=True, allow_dir=False)
    text = target.read_text(encoding="utf-8", errors="replace")
    name = args["old"].split("/")[-1]
    pattern = re.compile(r'((?:uri|fillImage|fillVideo)=")[^"]*' + re.escape(name) + r'(")')
    new_text, count = pattern.subn(lambda m: m.group(1) + args["new"] + m.group(2), text)
    if not count:
        raise ToolError(f"no references to {name} found")
    out = resolve(root, args.get("out") or args["path"], allow_dir=False)
    out.write_text(new_text, encoding="utf-8")
    return {"replaced": count, "out": rel(root, out)}


@REGISTRY.register("scene.effects_matrix", "scene", "Matrix of effect ids used per layer across a scene.",
                   properties={"path": s_string("Scene file")}, required=["path"], read_only=True, tags=["scene"])
def scene_effects_matrix(root, args):
    tree = parse_scene(resolve(root, args["path"], must_exist=True, allow_dir=False))
    matrix = {}
    for layer in _split_layers(tree.getroot()):
        matrix[layer.get("id")] = [{"id": e.get("id"), "props": len(e.findall("property"))} for e in layer.findall("effect")]
    return {"layers": matrix}


@REGISTRY.register("scene.range_trim_all", "scene", "Trim every layer to a global start/end window.",
                   properties={"path": s_string("Scene file"), "start": s_int("Count", minimum=0), "end": s_int("Count", minimum=0), "out": s_string("Value", )},
                   required=["path", "start", "end"], idempotent=False, tags=["scene"])
def scene_range_trim_all(root, args):
    if args["end"] <= args["start"]:
        raise ToolError("end must exceed start")
    tree = parse_scene(resolve(root, args["path"], must_exist=True, allow_dir=False))
    for layer in _split_layers(tree.getroot()):
        if layer.get("startTime") is not None:
            layer.set("startTime", str(max(args["start"], int(float(layer.get("startTime") or 0)))))
        if layer.get("endTime") is not None:
            layer.set("endTime", str(min(args["end"], int(float(layer.get("endTime") or args["end"])))))
    tree.getroot().set("totalTime", str(args["end"]))
    out = resolve(root, args.get("out") or args["path"], allow_dir=False)
    out.write_text(serialize(tree.getroot()), encoding="utf-8")
    return {"out": rel(root, out), "window": [args["start"], args["end"]]}


@REGISTRY.register("scene.validate_strict", "scene", "Strict scene validation: dangling parents, unknown tags, time inversions.",
                   properties={"path": s_string("Scene file")}, required=["path"], read_only=True, tags=["scene"])
def scene_validate_strict(root, args):
    tree = parse_scene(resolve(root, args["path"], must_exist=True, allow_dir=False))
    problems = []
    known = {"shape", "text", "drawing", "embedScene", "camera", "audio", "nullobj", "model", "light", "media", "bookmark", "track"}
    ids = {l.get("id") for l in _split_layers(tree.getroot())}
    for layer in _split_layers(tree.getroot()):
        if layer.get("parent") and layer.get("parent") not in ids:
            problems.append(f"layer {layer.get('id')}: dangling parent {layer.get('parent')}")
        try:
            if float(layer.get("endTime") or 0) < float(layer.get("startTime") or 0):
                problems.append(f"layer {layer.get('id')}: endTime < startTime")
        except ValueError:
            problems.append(f"layer {layer.get('id')}: non-numeric timing")
    for node in tree.getroot().iter():
        if node.tag not in known and node.tag not in ("transform", "kf", "property", "effect", "scene"):
            problems.append(f"unknown tag <{node.tag}>")
    return {"problems": problems[:80], "count": len(problems), "ok": not problems}


@REGISTRY.register("project.gradle_flavor_matrix", "project", "Flavors × build types matrix with the resulting variant names.",
                   read_only=True, tags=["project"])
def project_gradle_flavor_matrix(root, args):
    text = read_text(Path(root) / "android/build.gradle.kts")
    flavors = re.findall(r"(?m)^\s{4}(\w+)\s*\{\s*$", text)
    types = re.findall(r"(?m)getByName\(\"(\w+)\"\)", text) or re.findall(r"(?m)^\s{8}(\w+)\s*\{\s*$", text)
    variants = [f"{f}{t.capitalize()}" for f in flavors for t in types]
    return {"flavors": flavors, "build_types": types, "variants": variants}


@REGISTRY.register("project.manifest_permissions", "project", "Permissions requested by the Android manifest, grouped by risk.",
                   read_only=True, tags=["project"])
def project_manifest_permissions(root, args):
    import xml.etree.ElementTree as ET
    target = resolve(root, "android/src/main/AndroidManifest.xml", must_exist=True, allow_dir=False)
    ns = "{http://schemas.android.com/apk/res/android}"
    tree = ET.parse(target)
    perms = [node.get(ns + "name") for node in tree.getroot().findall("uses-permission")]
    risky = [p for p in perms if any(k in (p or "").lower() for k in ("camera", "record_audio", "location", "read_media", "manage_external"))]
    return {"permissions": perms, "count": len(perms), "risky": risky}


@REGISTRY.register("project.resource_duplicates", "project", "Duplicate resource files across density/folders (by sha256).",
                   read_only=True, tags=["project"])
def project_resource_duplicates(root, args):
    from .core import sha256_file
    from collections import defaultdict
    by_hash = defaultdict(list)
    for f in (Path(root) / "shared/res").rglob("*"):
        if f.is_file() and f.suffix in (".png", ".webp", ".jpg"):
            by_hash[sha256_file(f)].append(rel(root, f))
    dupes = {k: v for k, v in by_hash.items() if len(v) > 1}
    return {"groups": len(dupes), "duplicates": dict(list(dupes.items())[:20])}


@REGISTRY.register("project.unused_strings_candidates", "project", "String keys not found in any kotlin/xml source outside shared/res.",
                   properties={"max": s_int("Count", default=80)}, read_only=True, tags=["project"])
def project_unused_strings_candidates(root, args):
    import xml.etree.ElementTree as ET
    keys = [node.get("name") for node in ET.parse(Path(root) / "shared/res/values/strings.xml").getroot().findall("string")]
    blob = []
    for f in (Path(root) / "shared/kotlin").rglob("*.kt"):
        blob.append(read_text(f))
    for f in (Path(root) / "android/src/main").rglob("*.xml"):
        blob.append(read_text(f))
    haystack = "\n".join(blob)
    unused = [k for k in keys if f'R.string.{k}' not in haystack and f'@string/{k}' not in haystack and f'"{k}"' not in haystack]
    return {"keys": len(keys), "unused": unused[:args.get("max", 80)], "count": len(unused)}


@REGISTRY.register("project.kotlin_apply_targets", "project", "Where a given string resource key is set/edited in Kotlin code.",
                   properties={"key": s_string("Resource key")}, required=["key"], read_only=True, tags=["project"])
def project_kotlin_apply_targets(root, args):
    hits = []
    for f in (Path(root) / "shared/kotlin").rglob("*.kt"):
        text = read_text(f)
        for m in re.finditer(rf"R\.string\.{re.escape(args['key'])}\b", text):
            hits.append({"file": rel(root, f), "line": text[:m.start()].count("\n") + 1})
    return {"key": args["key"], "usages": hits[:60], "count": len(hits)}


@REGISTRY.register("codegen.compose_dialog", "codegen", "Scaffold a Compose dialog composable with dismiss handling.",
                   properties={"package": s_string("Package"), "name": s_string("Dialog name"), "out": s_string("Output path")},
                   required=["package", "name", "out"], idempotent=False, tags=["codegen"])
def codegen_compose_dialog(root, args):
    name = args["name"]
    body = [f"package {args['package']}", "",
            "import androidx.compose.material3.AlertDialog",
            "import androidx.compose.material3.Text",
            "import androidx.compose.material3.TextButton",
            "import androidx.compose.runtime.Composable", "",
            "@Composable", f"fun {name}Dialog(onDismiss: () -> Unit, onConfirm: () -> Unit) {{",
            "    AlertDialog(onDismissRequest = onDismiss, confirmButton = { TextButton(onClick = onConfirm) { Text(\"OK\") } },",
            "        dismissButton = { TextButton(onClick = onDismiss) { Text(\"Cancel\") } },",
            f"        title = {{ Text(\"{name}\") }}, text = {{ Text(\"{name} body\") }})", "}"]
    target = resolve(root, args["out"], allow_dir=False)
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text("\n".join(body) + "\n", encoding="utf-8")
    return {"out": rel(root, target)}


@REGISTRY.register("codegen.cpp_header_pair", "codegen", "Generate a minimal C++ struct with a factory header.",
                   properties={"name": s_string("Struct name"), "out_dir": s_string("Value", default="build/mcp/work/cpp")},
                   required=["name"], idempotent=False, tags=["codegen"])
def codegen_cpp_header_pair(root, args):
    name = re.sub(r"[^A-Za-z0-9]", "", args["name"])
    out_dir = resolve(root, args.get("out_dir") or "build/mcp/work/cpp", allow_dir=True)
    out_dir.mkdir(parents=True, exist_ok=True)
    header = out_dir / f"{name}.h"
    body = [f"#pragma once", f"struct {name} {{", "    float x = 0f;".replace("0f", "0.0f"), "    float y = 0.0f;",
            "};", ""]
    header.write_text("\n".join(body), encoding="utf-8")
    return {"out": rel(root, header)}


@REGISTRY.register("codegen.effect_doc_md", "codegen", "Generate a markdown doc page for one effect from its catalog entry.",
                   properties={"effect": s_string("Effect key"), "out": s_string("Value", default=None)}, required=["effect"], idempotent=False, tags=["codegen", "docs"])
def codegen_effect_doc_md(root, args):
    got = REGISTRY.get("effects.get").handler(root, {"effect": args["effect"]})
    effect = got.get("effect", got)
    lines = [f"# {effect.get('name', args['effect'])}", "",
             f"- key: `{args['effect']}`", f"- category: {effect.get('category', '')}",
             f"- description: {effect.get('description', '')}", "",
             "## Params", ""]
    for param in effect.get("params", []):
        lines.append(f"- `{param.get('id')}` ({param.get('type')}): {param.get('label')} — default {param.get('default')}, range [{param.get('min')}..{param.get('max')}]")
    lines += ["", "## Shader", "", "```gls", (effect.get("sksl") or "")[:2000], "```"]
    body = "\n".join(lines) + "\n"
    if args.get("out"):
        target = resolve(root, args["out"], allow_dir=False)
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(body, encoding="utf-8")
        return {"out": rel(root, target)}
    return {"markdown": body}


@REGISTRY.register("codegen.i18n_batch_add", "codegen", "Add many string resources from a JSON {key: value} map in one pass.",
                   properties={"values": s_object("key → default value"), "translations": s_object("locale → {key: value}")},
                   required=["values"], idempotent=False, tags=["codegen", "i18n"])
def codegen_i18n_batch_add(root, args):
    import xml.etree.ElementTree as ET
    target = resolve(root, "shared/res/values/strings.xml", must_exist=True, allow_dir=False)
    tree = ET.parse(target)
    added = []
    for key, value in (args["values"] or {}).items():
        if not re.match(r"^[a-z0-9_]+$", key):
            raise ToolError(f"bad key {key}")
        if tree.getroot().find(f"string[@name='{key}']") is not None:
            continue
        node = ET.SubElement(tree.getroot(), "string", {"name": key})
        node.text = str(value)
        added.append(key)
    tree.write(target, encoding="unicode", xml_declaration=False)
    for locale, mapping in (args.get("translations") or {}).items():
        locale_dir = resolve(root, f"shared/res/{locale}", allow_dir=True)
        locale_dir.mkdir(parents=True, exist_ok=True)
        locale_file = locale_dir / "strings.xml"
        if locale_file.exists():
            ltree = ET.parse(locale_file)
            lroot = ltree.getroot()
        else:
            lroot = ET.Element("resources")
            ltree = ET.ElementTree(lroot)
        for key in added:
            if lroot.find(f"string[@name='{key}']") is None and (mapping or {}).get(key):
                child = ET.SubElement(lroot, "string", {"name": key})
                child.text = str(mapping[key])
        locale_file.parent.mkdir(parents=True, exist_ok=True)
        ltree.write(locale_file, encoding="unicode", xml_declaration=False)
    return {"added": added}


@REGISTRY.register("release.version_enforce", "release", "Enforce that versionName matches x.y.z and versionCode increments monotonically.",
                   properties={"min_code": s_int("Minimum versionCode", default=0)}, read_only=True, tags=["release"])
def release_version_enforce(root, args):
    values = {}
    for line in read_text(Path(root) / "version.properties").splitlines():
        if "=" in line:
            key, value = line.split("=", 1)
            values[key.strip()] = value.strip()
    name = values.get("versionName", "")
    code = int(values.get("versionCode", "0") or 0)
    problems = []
    if not re.match(r"^\d+\.\d+\.\d+$", name):
        problems.append(f"versionName {name} is not x.y.z")
    if code < args.get("min_code", 0):
        problems.append(f"versionCode {code} below minimum {args.get('min_code', 0)}")
    return {"versionName": name, "versionCode": code, "problems": problems, "ok": not problems}


@REGISTRY.register("release.build_number_alloc", "release", "Allocate the next build number: max(versionCode)+1 across gradle/properties.",
                   idempotent=False, tags=["release"])
def release_build_number_alloc(root, args):
    codes = []
    props = Path(root) / "version.properties"
    if props.exists():
        m = re.search(r"versionCode=(\d+)", read_text(props))
        if m:
            codes.append(int(m.group(1)))
    gradle = Path(root) / "android/build.gradle.kts"
    if gradle.exists():
        m = re.search(r"versionCode\s+(\d+)", read_text(gradle))
        if m:
            codes.append(int(m.group(1)))
    if not codes:
        raise ToolError("no versionCode found")
    return {"current_max": max(codes), "next": max(codes) + 1, "sources": codes}


@REGISTRY.register("release.changelog_render_full", "release", "Render the full changelog as release-notes text with bullet grouping.",
                   properties={"max_chars": s_int("Count", minimum=200, maximum=20000, default=4000)}, read_only=True, tags=["release"])
def release_changelog_render_full(root, args):
    text = read_text(Path(root) / "CHANGELOG.md")
    body = re.sub(r"(?m)^#{1,6}\s*", "**", text)
    body = re.sub(r"\*\*$", "**:", body)
    body = re.sub(r"(?m)^- ", "• ", body)
    return {"notes": body[:args.get("max_chars", 4000)], "chars": len(body)}
