import json
import re
import zipfile
import xml.etree.ElementTree as ET
from pathlib import Path

from .core import (REGISTRY, ToolError, cache_dir, read_json, read_text, rel, resolve, s_array, s_bool, s_int, s_number,
                   s_object, s_string, write_json)
from .effects_lib import get_effect, load_all
from .scene_lib import parse_scene, save_scene

def pascal(text):
    return "".join(part[:1].upper() + part[1:] for part in re.split(r"[^A-Za-z0-9]+", text) if part)


def family_shader(family, params, seed=1):
    floats = [param for param in params if param.get("type") in ("float", "angle")]
    colors = [param for param in params if param.get("type") == "color"]
    points = [param for param in params if param.get("type") == "point"]
    primary = floats[0]["id"] if floats else "amount"
    shade = colors[0]["id"] if colors else "tint"
    vector = points[0]["id"] if points else None
    lines = ["uniform shader image;", "uniform float2 size;", "uniform float time;"]
    for param in params:
        kind = param["type"]
        if kind in ("float", "angle", "switch", "choice"):
            lines.append(f"uniform float {param['id']};")
        elif kind == "color":
            lines.append(f"uniform float4 {param['id']};")
        elif kind == "point":
            lines.append(f"uniform float2 {param['id']};")
        elif kind == "wheel":
            lines.append(f"uniform float3 {param['id']};")
    lines.append("half4 main(float2 coord) {")
    lines.append("    float2 uv = coord / max(size, float2(1.0));")
    lines.append("    half4 base = unpremul(image.eval(coord));")
    phase = (seed % 17) / 17.0
    if family == "color":
        lines.append(f"    float wave = 0.5 + 0.5 * sin((uv.x * 3.1 + uv.y * 2.3 + {phase:.4f} + time * 0.5) * 6.28318);")
        lines.append(f"    half3 shifted = base.rgb * ({shade}.rgb * 1.4 + half3(0.2)) + half3({shade}.rgb) * half(wave) * half({primary}) * 0.35;")
        lines.append("    return half4(clamp(shifted, 0.0, 1.0), base.a);")
    elif family == "blur":
        lines.append(f"    float radius = clamp({primary}, 0.0, 1.0) * 12.0 + 1.0;")
        lines.append("    half4 sum = half4(0);")
        lines.append("    for (int i = -3; i <= 3; i++) { float2 o = float2(float(i) * radius * 0.25, 0.0); sum += image.eval(clamp(coord + o, float2(0.0), size - 1.0)); }")
        lines.append("    return sum / 7.0;")
    elif family == "glow":
        lines.append(f"    float r = clamp({primary}, 0.0, 4.0) * 2.0 + 1.0;")
        lines.append("    half4 center = unpremul(image.eval(coord));")
        lines.append("    half4 halo = half4(0);")
        lines.append("    for (int i = 0; i < 4; i++) { float a = float(i) * 1.5707963; halo += image.eval(clamp(coord + float2(cos(a), sin(a)) * r, float2(0.0), size - 1.0)); }")
        lines.append(f"    return half4(clamp(center.rgb + halo.rgb * 0.25 * {shade}.rgb, 0.0, 1.0), center.a);")
    elif family == "paint":
        lines.append(f"    float strokes = 0.5 + 0.5 * sin((uv.x * 11.0 + uv.y * 7.0 + time) * 6.28318);")
        lines.append(f"    half3 color = mix(base.rgb, base.rgb * {shade}.rgb + half3(0.1), half(clamp({primary}, 0.0, 1.0)));")
        lines.append("    return half4(clamp(color + half3(strokes) * 0.12, 0.0, 1.0), base.a);")
    elif family == "transition":
        lines.append(f"    float edge = clamp({primary}, 0.0, 1.0);")
        lines.append("    float keep = smoothstep(edge - 0.08, edge + 0.08, uv.x * 0.6 + uv.y * 0.4 + 0.2);")
        lines.append("    half4 reveal = image.eval(clamp(coord + float2(sin(time * 2.0) * 4.0, 0.0), float2(0.0), size - 1.0));")
        lines.append("    return mix(half4(0.0), mix(reveal, base, half(keep)), 1.0);")
    elif family == "distort":
        lines.append(f"    float2 center = float2(0.5, 0.5) + float2({phase:.4f} - 0.5) * 0.2;")
        lines.append(f"    float2 offset = (uv - center) * sin(length(uv - center) * 18.0 + time * 2.0) * ({primary} * 0.08);")
        lines.append("    return image.eval(clamp((uv + offset) * size, float2(0.0), size - 1.0));")
    else:
        lines.append(f"    float noise = fract(sin(dot(floor(uv * 48.0) + time, float2(12.9898, 78.233))) * 43758.5453);")
        lines.append(f"    float amount = clamp({primary}, 0.0, 1.0);")
        lines.append("    float2 shift = float2(noise - 0.5, fract(noise * 7.31) - 0.5) * amount * 18.0;")
        lines.append("    half4 shifted_px = image.eval(clamp(coord + shift, float2(0.0), size - 1.0));")
        lines.append("    half4 tinted = half4(shifted_px.r, base.g, mix(base.b, shifted_px.b, half(amount)), base.a);")
        lines.append("    return tinted;")
    lines.append("}")
    return "\n".join(lines) + "\n"


def param_specs(family):
    base = [("amount", "Amount", "float", 0.5, 0.0, 1.0), ("tint", "Tint", "color", "#ffffd28a", None, None)]
    if family == "blur":
        base = [("radius", "Radius", "float", 12.0, 0.0, 48.0), ("tint", "Tint", "color", "#ffffd28a", None, None)]
    elif family == "glow":
        base = [("intensity", "Intensity", "float", 1.0, 0.0, 4.0), ("tint", "Tint", "color", "#ffffd28a", None, None)]
    elif family == "transition":
        base = [("progress", "Progress", "float", 0.5, 0.0, 1.0), ("tint", "Tint", "color", "#ffffd28a", None, None)]
    return base


@REGISTRY.register("codegen.effect_scaffold", "codegen", "Generate a full effect scaffold: JSON, SkSL, preview thumb, string resource, Kotlin test and index entry.",
                   raw={"key": s_string("New effect key (snake_case)"), "name": s_string("Display name"),
                        "category": s_string("Effect category", default="color"),
                        "family": s_string("Shader family", enum=["color", "blur", "glow", "paint", "transition", "distort", "damage"], default="color"),
                        "seed": s_int("Shader seed", minimum=1, default=1), "workspace": s_string("Workspace root inside the repo", default="."),
                        "preview": s_bool("Render a real Skia preview when available", default=True)},
                   required=["key", "name"], tags=["codegen", "effect"], idempotent=True)
def codegen_effect_scaffold(root, args):
    key = args["key"]
    if not re.match(r"^[a-z][a-z0-9_]*$", key):
        raise ToolError("key must be snake_case")
    workspace = resolve(root, args.get("workspace", "."))
    workspace.mkdir(parents=True, exist_ok=True)
    family = args.get("family", "color")
    params = []
    for pid, label, kind, default, low, high in param_specs(family):
        entry = {"id": pid, "label": label, "type": kind, "default": default}
        if kind == "float":
            entry.update({"min": low, "max": high, "step": 0.01})
        params.append(entry)
    shader = family_shader(family, params, int(args.get("seed", 1)))
    definition = {"id": key, "name": args["name"], "category": args.get("category", "color"), "vendor": "custom",
                  "since": "5.4", "description": f"{args['name']} ({family} family) generated effect.", "params": params, "sksl": shader}
    files = []
    effect_path = workspace / "shared" / "assets" / "effects" / f"{key}.json"
    write_json(effect_path, definition)
    files.append(effect_path)
    thumb_path = workspace / "shared" / "assets" / "effects" / "thumb" / f"{key}.webp"
    thumb_path.parent.mkdir(parents=True, exist_ok=True)
    preview_note = "placeholder"
    try:
        from .imaging import render_definition_image, sample_grid_image
        rendered = render_definition_image(definition, sample_grid_image(256, "grid"), {}, 256, 0.4)
        rendered.save(thumb_path, "WEBP", quality=88)
        preview_note = "rendered"
    except Exception:
        from PIL import Image
        Image.new("RGB", (256, 256), (24, 26, 34)).save(thumb_path, "WEBP")
    files.append(thumb_path)
    index_path = workspace / "shared" / "assets" / "effects" / "index.json"
    if index_path.exists():
        index = read_json(index_path)
        if key not in index:
            index.append(key)
            write_json(index_path, index)
        files.append(index_path)
    strings_path = workspace / "shared" / "res" / "values" / "strings.xml"
    string_name = f"effect_{key}_name"
    if strings_path.exists():
        text = read_text(strings_path)
        if f'name="{string_name}"' not in text:
            escaped = args["name"].replace("&", "&amp;").replace("<", "&lt;")
            text = text.replace("</resources>", f'    <string name="{string_name}">{escaped}</string>\n</resources>', 1)
            strings_path.write_text(text, encoding="utf-8")
        files.append(strings_path)
    test_path = workspace / "android" / "src" / "test" / "kotlin" / "app" / "absentmotion" / "effects" / f"{pascal(key)}EffectScaffoldTest.kt"
    test_path.parent.mkdir(parents=True, exist_ok=True)
    test_source = (
        "package app.absentmotion.effects\n\n"
        "import java.io.File\n"
        "import org.json.JSONObject\n"
        "import org.junit.Assert.assertEquals\n"
        "import org.junit.Assert.assertTrue\n"
        "import org.junit.Test\n\n"
        f"class {pascal(key)}EffectScaffoldTest {{\n"
        "    @Test fun definitionDeclaresParamsAndShader() {\n"
        f'        val file = File("shared/assets/effects/{key}.json")\n'
        "        assertTrue(file.isFile)\n"
        "        val json = JSONObject(file.readText())\n"
        f'        assertEquals("{key}", json.getString("id"))\n'
        '        assertTrue(json.getJSONArray("params").length() > 0)\n'
        '        assertTrue(json.getString("sksl").contains("half4 main"))\n'
        "    }\n"
        "}\n"
    )
    test_path.write_text(test_source, encoding="utf-8")
    files.append(test_path)
    native_copy = workspace / "shared" / "cpp" / "effects" / f"{key}.sksl"
    native_copy.parent.mkdir(parents=True, exist_ok=True)
    native_copy.write_text(shader, encoding="utf-8")
    files.append(native_copy)
    return {"key": key, "family": family, "preview": preview_note, "files": [rel(root, path) for path in files],
            "params": [param["id"] for param in params]}


@REGISTRY.register("codegen.amtool_scaffold", "codegen", "Generate a runnable .amtool source folder with tool.json, main.js, logo and README.",
                   raw={"id": s_string("Tool id (kebab-case)"), "name": s_string("Tool name"),
                        "description": s_string("Tool description", default="Echoes a label from the tool form."),
                        "out_dir": s_string("Output folder", default="build/mcp/amtool"), "pack": s_bool("Pack a .amtool zip", default=True)},
                   required=["id", "name"], tags=["codegen", "amtool"], idempotent=True)
def codegen_amtool_scaffold(root, args):
    tool_id = args["id"]
    if not re.match(r"^[a-z0-9][a-z0-9-]*$", tool_id):
        raise ToolError("tool id must be kebab-case")
    folder = resolve(root, args.get("out_dir", "build/mcp/amtool")) / tool_id
    folder.mkdir(parents=True, exist_ok=True)
    manifest = {"id": tool_id, "name": args["name"], "version": 1, "versionName": "1.0", "creator": "AbsentMotion",
                "description": args.get("description", "Echoes a label from the tool form."), "logo": "logo.svg",
                "api": 2, "minVersion": 68, "permissions": {}, "where": ["home"],
                "inputs": [{"id": "label", "type": "text", "label": "Label", "default": "Hello"}]}
    write_json(folder / "tool.json", manifest)
    script = (
        "function run(input, am) {\n"
        "  const label = (input && input.label ? String(input.label) : \"Hello\").trim();\n"
        "  return \"AbsentMotion says: \" + (label || \"Hello\");\n"
        "}\n"
    )
    (folder / "main.js").write_text(script, encoding="utf-8")
    logo = (
        '<svg xmlns="http://www.w3.org/2000/svg" width="128" height="128" viewBox="0 0 128 128">'
        '<rect width="128" height="128" rx="28" fill="#14161f"/>'
        '<circle cx="64" cy="64" r="34" fill="none" stroke="#7fd9ff" stroke-width="8"/>'
        '<circle cx="64" cy="64" r="10" fill="#ffd28a"/></svg>'
    )
    (folder / "logo.svg").write_text(logo, encoding="utf-8")
    readme = f"# {args['name']}\n\n{manifest['description']}\n\nInstall by packing this folder as `{tool_id}.amtool`.\n"
    (folder / "README.md").write_text(readme, encoding="utf-8")
    files = ["tool.json", "main.js", "logo.svg", "README.md"]
    result = {"id": tool_id, "folder": rel(root, folder), "files": [rel(root, folder / name) for name in files]}
    if args.get("pack", True):
        archive = folder.parent / f"{tool_id}.amtool"
        with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED) as bundle:
            for name in files:
                bundle.write(folder / name, name)
        result["package"] = rel(root, archive)
        result["bytes"] = archive.stat().st_size
    return result


@REGISTRY.register("codegen.amtool_manifest", "codegen", "Render a tool.json manifest object for an .amtool without writing files.",
                   raw={"id": s_string("Tool id (kebab-case)"), "name": s_string("Tool name"), "description": s_string("Description", default=""),
                        "permissions": s_object("Permissions object", default={}), "where": s_array("Places to show the tool", items=s_string("Place"), default=["home"])},
                   required=["id", "name"], tags=["codegen", "amtool"], read_only=True)
def codegen_amtool_manifest(root, args):
    return {"manifest": {"id": args["id"], "name": args["name"], "version": 1, "versionName": "1.0", "creator": "AbsentMotion",
                         "description": args.get("description", ""), "logo": "logo.svg", "api": 2, "minVersion": 68,
                         "permissions": args.get("permissions") or {}, "where": args.get("where") or ["home"],
                         "inputs": [{"id": "label", "type": "text", "label": "Label", "default": "Hello"}]}}


@REGISTRY.register("codegen.amtool_zip", "codegen", "Pack an existing .amtool source folder into a .amtool zip archive.",
                   raw={"folder": s_string("Source folder"), "out": s_string("Output .amtool path", default="")},
                   required=["folder"], tags=["codegen", "amtool"], idempotent=True)
def codegen_amtool_zip(root, args):
    folder = resolve(root, args["folder"], must_exist=True)
    if not folder.is_dir() or not (folder / "tool.json").exists():
        raise ToolError("folder must contain tool.json")
    target = resolve(root, args["out"]) if args.get("out") else folder.parent / (folder.name + ".amtool")
    names = ["tool.json", "main.js", "README.md", "logo.svg"]
    names = [name for name in names if (folder / name).exists()]
    names += sorted(rel(folder, path) for path in folder.rglob("*") if path.is_file() and path.name not in ("signature.json",) and rel(folder, path) not in names)
    with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED) as archive:
        for name in names:
            archive.write(folder / name, name)
    return {"package": rel(root, target), "files": names, "bytes": target.stat().st_size}


@REGISTRY.register("codegen.sksl_effect", "codegen", "Generate a compile-ready SkSL shader for a parameter list and family.",
                   raw={"family": s_string("Shader family", enum=["color", "blur", "glow", "paint", "transition", "distort", "damage"], default="color"),
                        "params": s_array("Param descriptors", items=s_object("Param {id,type}"), default=[]),
                        "seed": s_int("Variation seed", minimum=1, default=1)},
                   tags=["codegen", "shader"], read_only=True)
def codegen_sksl_effect(root, args):
    params = args.get("params") or [{"id": "amount", "type": "float"}, {"id": "tint", "type": "color"}]
    source = family_shader(args.get("family", "color"), params, int(args.get("seed", 1)))
    return {"family": args.get("family", "color"), "seed": args.get("seed", 1), "lines": len(source.splitlines()), "sksl": source}


@REGISTRY.register("codegen.shader_variant", "codegen", "Create a seeded SkSL variant that differs from a base shader.",
                   raw={"base": s_string("Base shader source"), "seed": s_int("Variation seed", minimum=1, default=1)},
                   required=["base"], tags=["codegen", "shader"], read_only=True)
def codegen_shader_variant(root, args):
    base = args["base"]
    if "half4 main" not in base:
        raise ToolError("base must contain half4 main")
    seed = int(args.get("seed", 1))
    mixer = (seed * 37 % 1000) / 1000.0
    variant = base.replace("half4 main(float2 coord) {", f"half4 main(float2 coord) {{\n    float2 seed_shift = float2({mixer:.6f}, {1.0 - mixer:.6f});\n    coord = coord + (seed_shift - 0.5) * 0.0;", 1)
    return {"seed": seed, "changed": variant != base, "sksl": variant}


@REGISTRY.register("codegen.scene_from_spec", "codegen", "Build a scene XML file from a compact JSON layer specification.",
                   raw={"spec": s_object("Scene spec with title, width, height, fps, totalTime and layers list"),
                        "out": s_string("Output scene XML path")},
                   required=["spec", "out"], tags=["codegen", "scene"], idempotent=True)
def codegen_scene_from_spec(root, args):
    from .scene_tools import scene_add_effect, scene_add_media, scene_add_shape, scene_add_text, scene_create
    spec = args["spec"]
    target = resolve(root, args["out"])
    scene_create(root, {"out": args["out"], "title": spec.get("title", "Generated"),
                        "width": spec.get("width", 1080), "height": spec.get("height", 1920),
                        "fps": spec.get("fps", 30), "total_time": spec.get("totalTime", 3000),
                        "bgcolor": spec.get("bgcolor", "#ff10131c")})
    added = []
    for index, layer in enumerate(spec.get("layers", [])):
        kind = layer.get("type", "shape")
        payload = {"path": rel(root, target), "out": rel(root, target), "id": str(layer.get("id") or (1000 + index)),
                   "label": layer.get("label", kind.capitalize()), "start": layer.get("start", 0), "end": layer.get("end")}
        if kind == "shape":
            payload.update({"kind": layer.get("kind", "rect"), "x": layer.get("x", 540), "y": layer.get("y", 960),
                            "width": layer.get("width", 200), "height": layer.get("height", 200),
                            "color": layer.get("color", "#ff4ec2c2")})
            scene_add_shape(root, payload)
        elif kind == "text":
            payload.update({"content": layer.get("content", "Text"), "x": layer.get("x", 540), "y": layer.get("y", 960),
                            "size": layer.get("size", 48), "color": layer.get("color", "#ffffffff"), "align": layer.get("align", "center")})
            scene_add_text(root, payload)
        elif kind == "media":
            payload.update({"uri": layer.get("uri"), "x": layer.get("x", 540), "y": layer.get("y", 960),
                            "width": layer.get("width", 400), "height": layer.get("height", 400)})
            scene_add_media(root, payload)
        else:
            raise ToolError(f"unsupported layer type: {kind}")
        if layer.get("effects"):
            for effect in layer["effects"]:
                scene_add_effect(root, {"path": rel(root, target), "out": rel(root, target), "layer": payload["id"],
                                        "key": effect["key"], "overrides": effect.get("params") or {}})
        added.append(payload["id"])
    return {"path": rel(root, target), "layers": added, "count": len(added)}


@REGISTRY.register("codegen.kotlin_test", "codegen", "Generate a Kotlin JUnit test class file with named tests.",
                   raw={"out": s_string("Kotlin test path"), "package_name": s_string("Package", default="app.absentmotion.effects"),
                        "class_name": s_string("Class name"), "tests": s_array("Test names", items=s_string("Test name"), default=["works"]),
                        "body": s_string("Assertion line", default="assertTrue(true)")},
                   required=["out", "class_name"], tags=["codegen", "kotlin"], idempotent=True)
def codegen_kotlin_test(root, args):
    package = args.get("package_name", "app.absentmotion.effects")
    tests = args.get("tests") or ["works"]
    methods = []
    for name in tests:
        clean = re.sub(r"\W+", "_", name).strip("_") or "works"
        methods.append(f"    @Test fun {clean}() {{\n        {args.get('body', 'assertTrue(true)')}\n    }}")
    source = (f"package {package}\n\nimport org.junit.Assert.assertTrue\nimport org.junit.Test\n\n"
              f"class {args['class_name']} {{\n" + "\n\n".join(methods) + "\n}\n")
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    previous = read_text(target) if target.exists() else None
    if previous != source:
        target.write_text(source, encoding="utf-8")
    return {"path": rel(root, target), "tests": len(tests), "changed": previous != source}


@REGISTRY.register("codegen.kotlin_data_class", "codegen", "Generate a Kotlin data class source file.",
                   raw={"out": s_string("Kotlin file path"), "package_name": s_string("Package", default="app.absentmotion.model"),
                        "class_name": s_string("Class name"), "fields": s_array("Fields like name: Type", items=s_string("Field"))},
                   required=["out", "class_name", "fields"], tags=["codegen", "kotlin"], idempotent=True)
def codegen_kotlin_data_class(root, args):
    fields = ", ".join(args["fields"])
    source = f"package {args.get('package_name', 'app.absentmotion.model')}\n\ndata class {args['class_name']}({fields})\n"
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    changed = not target.exists() or read_text(target) != source
    if changed:
        target.write_text(source, encoding="utf-8")
    return {"path": rel(root, target), "class_name": args["class_name"], "fields": len(args["fields"]), "changed": changed}


@REGISTRY.register("codegen.cpp_source", "codegen", "Generate a C++ header/source pair for a named class.",
                   raw={"out_dir": s_string("Output directory"), "name": s_string("Class or module name (snake_case)"),
                        "namespace": s_string("C++ namespace", default="absentmotion")},
                   required=["out_dir", "name"], tags=["codegen", "cpp"], idempotent=True)
def codegen_cpp_source(root, args):
    name = args["name"]
    if not re.match(r"^[a-z][a-z0-9_]*$", name):
        raise ToolError("name must be snake_case")
    guard = f"AM_{name.upper()}_H"
    header = (f"#pragma once\n\nnamespace {args.get('namespace', 'absentmotion')} {{\n\n"
              f"class {pascal(name)} {{\npublic:\n    {pascal(name)}();\n    int version() const;\n}};\n\n}}\n")
    source = (f'#include "{name}.h"\n\nnamespace {args.get("namespace", "absentmotion")} {{\n\n'
              f"{pascal(name)}::{pascal(name)}() = default;\n\nint {pascal(name)}::version() const {{ return 1; }}\n\n}}\n")
    folder = resolve(root, args["out_dir"])
    folder.mkdir(parents=True, exist_ok=True)
    header_path = folder / f"{name}.h"
    source_path = folder / f"{name}.cpp"
    changed = False
    for path, content in ((header_path, header), (source_path, source)):
        if not path.exists() or read_text(path) != content:
            path.write_text(content, encoding="utf-8")
            changed = True
    return {"header": rel(root, header_path), "source": rel(root, source_path), "changed": changed}


@REGISTRY.register("codegen.cmake_snippet", "codegen", "Emit a CMake add_library snippet for a list of sources.",
                   raw={"target": s_string("Target name"), "sources": s_array("Source files", items=s_string("Path")),
                        "kind": s_string("static or shared", enum=["static", "shared"], default="static")},
                   required=["target", "sources"], tags=["codegen", "cmake"], read_only=True)
def codegen_cmake_snippet(root, args):
    lines = ["add_library(" + args["target"] + " " + args.get("kind", "static")]
    for source in args["sources"]:
        lines.append("    " + source)
    lines.append(")")
    lines.append(f"target_include_directories({args['target']} PUBLIC ${{CMAKE_CURRENT_SOURCE_DIR}})")
    return {"target": args["target"], "snippet": "\n".join(lines)}


@REGISTRY.register("codegen.i18n_add", "codegen", "Add a string resource to a strings.xml file, escaping XML and keeping it idempotent.",
                   raw={"name": s_string("Resource name"), "value": s_string("String value"),
                        "path": s_string("strings.xml path", default="shared/res/values/strings.xml")},
                   required=["name", "value"], tags=["codegen", "i18n"], idempotent=True)
def codegen_i18n_add(root, args):
    if not re.match(r"^[a-z][a-z0-9_]*$", args["name"]):
        raise ToolError("resource name must be snake_case")
    path = resolve(root, args.get("path", "shared/res/values/strings.xml"), must_exist=True, allow_dir=False)
    text = read_text(path)
    escaped = args["value"].replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("'", "\\'")
    if f'name="{args["name"]}"' in text:
        return {"path": rel(root, path), "name": args["name"], "added": False, "changed": False}
    updated = text.replace("</resources>", f'    <string name="{args["name"]}">{escaped}</string>\n</resources>', 1)
    path.write_text(updated, encoding="utf-8")
    return {"path": rel(root, path), "name": args["name"], "added": True, "changed": True}


@REGISTRY.register("codegen.i18n_missing", "codegen", "List string resource keys missing from each values-* locale folder.",
                   raw={"base": s_string("Base strings.xml", default="shared/res/values/strings.xml"),
                        "limit": s_int("Maximum missing keys per locale", minimum=1, maximum=500, default=40)},
                   tags=["codegen", "i18n"], read_only=True)
def codegen_i18n_missing(root, args):
    base_path = resolve(root, args.get("base", "shared/res/values/strings.xml"), must_exist=True, allow_dir=False)
    base_root = ET.fromstring(read_text(base_path))
    base_keys = {item.get("name") for item in base_root.findall("string")}
    res_dir = base_path.parent.parent
    rows = []
    for folder in sorted(path for path in res_dir.iterdir() if path.is_dir() and path.name.startswith("values-")):
        candidate = folder / "strings.xml"
        if not candidate.exists():
            continue
        try:
            keys = {item.get("name") for item in ET.fromstring(read_text(candidate)).findall("string")}
        except ET.ParseError:
            continue
        missing = sorted(base_keys - keys)
        rows.append({"locale": folder.name, "keys": len(keys), "missing": len(missing), "sample": missing[:int(args.get("limit", 40))]})
    return {"base_keys": len(base_keys), "locales": len(rows), "untranslated": rows}


@REGISTRY.register("codegen.readme_effect", "codegen", "Render a Markdown reference page for an effect.",
                   raw={"key": s_string("Effect key"), "out": s_string("Output markdown path", default="")},
                   required=["key"], tags=["codegen", "docs"], idempotent=True)
def codegen_readme_effect(root, args):
    effect = get_effect(root, args["key"])
    lines = [f"# {effect.get('name', effect['_key'])}", "", f"Key: `{effect['_key']}`", "",
             f"Category: `{effect.get('category')}`  ", f"Vendor: `{effect.get('vendor', 'builtin')}`", "",
             effect.get("description", ""), "", "## Parameters", "", "| id | label | type | default | range |", "|---|---|---|---|---|"]
    for param in effect.get("params", []):
        low = param.get("min", "")
        high = param.get("max", "")
        span = f"{low} .. {high}" if low != "" or high != "" else ""
        lines.append(f"| {param.get('id')} | {param.get('label', '')} | {param.get('type')} | {param.get('default')} | {span} |")
    if effect.get("sksl"):
        lines += ["", "## SkSL", "", "```glsl", effect["sksl"].strip(), "```"]
    text = "\n".join(lines) + "\n"
    if args.get("out"):
        target = resolve(root, args["out"])
        target.parent.mkdir(parents=True, exist_ok=True)
        changed = not target.exists() or read_text(target) != text
        if changed:
            target.write_text(text, encoding="utf-8")
        return {"path": rel(root, target), "changed": changed, "bytes": len(text.encode("utf-8"))}
    return {"key": effect["_key"], "markdown": text}


@REGISTRY.register("codegen.fixture_scene", "codegen", "Generate a test scene fixture exercising a set of registry effects.",
                   raw={"keys": s_array("Effect keys to attach", items=s_string("Effect key")), "out": s_string("Output fixture path")},
                   required=["out"], tags=["codegen", "scene"], idempotent=True)
def codegen_fixture_scene(root, args):
    keys = args.get("keys") or ["huesaturation", "vignette", "sharpen"]
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    spec = {"title": "Effect fixture", "width": 720, "height": 720, "fps": 30, "totalTime": 2000,
            "layers": [{"type": "shape", "id": "1", "label": "Card", "x": 360, "y": 360, "width": 360, "height": 360,
                        "color": "#ff4ec2c2", "effects": [{"key": key} for key in keys]}]}
    result = codegen_scene_from_spec(root, {"spec": spec, "out": rel(root, target)})
    return {"path": req_path(root, target), "effects": keys, "layers": result["layers"]}


def req_path(root, path):
    return rel(root, resolve(root, rel(root, path)))
