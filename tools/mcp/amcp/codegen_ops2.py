import json
import re
from pathlib import Path
from xml.etree import ElementTree as ET

from .core import REGISTRY, ToolError, list_files, read_json, read_text, rel, resolve, s_array, s_bool, s_int, s_number, s_object, s_string, write_json

RES_MAIN = "shared/res/values/strings.xml"


def _strings_tree(root):
    target = resolve(root, RES_MAIN, must_exist=True, allow_dir=False)
    return target, ET.parse(target)


def _find_strings_files(root):
    return sorted(list_files(root, "shared/res", "strings.xml", max_results=60))


@REGISTRY.register("codegen.kotlin_enum", "codegen", "Generate a Kotlin enum class file with entries and optional methods.",
                   properties={"package": s_string("Package"), "name": s_string("Type name"), "out": s_string("Output file path"),
                               "entries": s_array("Entry names"), "values_property": s_bool("Add companion values()", default=True)},
                   required=["package", "name", "out", "entries"], idempotent=False, tags=["codegen"])
def codegen_kotlin_enum(root, args):
    body = []
    body.append(f"package {args['package']}")
    body.append("")
    body.append(f"enum class {args['name']}(val id: String) {{")
    for entry in args["entries"]:
        body.append(f"    {entry}(\"{entry.lower()}\"),")
    body.append("}")
    if args.get("values_property", True):
        body.append("")
        body.append(f"fun {args['name']}.byId(value: String): {args['name']}? = entries.firstOrNull {{ it.id == value }}")
    text = "\n".join(body) + "\n"
    target = resolve(root, args["out"], allow_dir=False)
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(text, encoding="utf-8")
    return {"out": rel(root, target), "lines": len(body)}


@REGISTRY.register("codegen.kotlin_sealed", "codegen", "Generate a sealed interface with data object children.",
                   properties={"package": s_string("Package"), "name": s_string("Interface name"), "out": s_string("Output path"),
                               "children": s_array("Child names")},
                   required=["package", "name", "out", "children"], idempotent=False, tags=["codegen"])
def codegen_kotlin_sealed(root, args):
    body = [f"package {args['package']}", "", f"sealed interface {args['name']} {{"]
    for child in args["children"]:
        body.append(f"    data object {child} : {args['name']}")
    body.append("}")
    text = "\n".join(body) + "\n"
    target = resolve(root, args["out"], allow_dir=False)
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(text, encoding="utf-8")
    return {"out": rel(root, target), "children": len(args["children"])}


@REGISTRY.register("codegen.kotlin_object", "codegen", "Generate an object with typed constants from JSON.",
                   properties={"package": s_string("Package"), "name": s_string("Object name"), "out": s_string("Output path"),
                               "constants": s_object("Map of name to string/number/bool")},
                   required=["package", "name", "out", "constants"], idempotent=False, tags=["codegen"])
def codegen_kotlin_object(root, args):
    body = [f"package {args['package']}", "", f"object {args['name']} {{"]
    for key, value in args["constants"].items():
        if isinstance(value, bool):
            literal = "true" if value else "false"
        elif isinstance(value, (int, float)):
            literal = str(value)
        else:
            literal = "\"" + str(value).replace("\"", "\\\"") + "\""
        body.append(f"    const val {key}: {type(value).__name__.replace('str', 'String').replace('int', 'Int').replace('float', 'Double').replace('bool', 'Boolean')} = {literal}")
    body.append("}")
    text = "\n".join(body) + "\n"
    target = resolve(root, args["out"], allow_dir=False)
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(text, encoding="utf-8")
    return {"out": rel(root, target), "constants": len(args["constants"])}


@REGISTRY.register("codegen.compose_screen", "codegen", "Scaffold a Composable screen with state holder and preview.",
                   properties={"package": s_string("Package"), "name": s_string("Screen name, e.g. Settings"), "out": s_string("Output path"),
                               "with_viewmodel": s_bool("Flag", default=False)},
                   required=["package", "name", "out"], idempotent=False, tags=["codegen"])
def codegen_compose_screen(root, args):
    name = args["name"]
    vm = args.get("with_viewmodel", False)
    body = [f"package {args['package']}", "",
            "import androidx.compose.foundation.layout.Column",
            "import androidx.compose.foundation.layout.fillMaxSize",
            "import androidx.compose.material3.Text",
            "import androidx.compose.runtime.Composable",
            "import androidx.compose.ui.Modifier", ""]
    if vm:
        body += [f"class {name}ViewModel {{", "    var ready by mutableStateOf(false)", "}", ""]
    body += [f"@Composable", f"fun {name}Screen(modifier: Modifier = Modifier) {{",
             "    Column(Modifier.fillMaxSize().then(modifier)) {",
             f"        Text(\"{name}\")",
             "    }", "}", "",
             f"@Composable", f"fun {name}Preview() {{", f"    {name}Screen()", "}"]
    text = "\n".join(body) + "\n"
    target = resolve(root, args["out"], allow_dir=False)
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(text, encoding="utf-8")
    return {"out": rel(root, target), "lines": len(body)}


@REGISTRY.register("codegen.string_add", "codegen", "Add a string resource to values/strings.xml and optional locales.",
                   properties={"key": s_string("Resource key"), "value": s_string("Default language value"),
                               "translations": s_object("Locale dir name to value, e.g. values-ru")},
                   required=["key", "value"], idempotent=False, tags=["codegen", "i18n"])
def codegen_string_add(root, args):
    key = args["key"]
    if not re.match(r"^[a-z0-9_]+$", key):
        raise ToolError("key must be snake_case")
    target, tree = _strings_tree(root)
    existing = tree.getroot().findall(f"string[@name='{key}']")
    if existing:
        raise ToolError(f"key already exists: {key}")
    node = ET.SubElement(tree.getroot(), "string", {"name": key})
    node.text = args["value"]
    tree.write(target, encoding="unicode", xml_declaration=False)
    written = [rel(root, target)]
    for locale, value in (args.get("translations") or {}).items():
        locale_dir = resolve(root, f"shared/res/{locale}", allow_dir=True)
        locale_dir.mkdir(parents=True, exist_ok=True)
        locale_file = locale_dir / "strings.xml"
        if locale_file.exists():
            locale_tree = ET.parse(locale_file)
            locale_root = locale_tree.getroot()
        else:
            locale_tree = ET.ElementTree(ET.Element("resources"))
            locale_root = locale_tree.getroot()
        if locale_root.find(f"string[@name='{key}']") is None:
            child = ET.SubElement(locale_root, "string", {"name": key})
            child.text = value
        locale_tree.write(locale_file, encoding="unicode", xml_declaration=False)
        written.append(rel(root, locale_file))
    return {"written": written, "key": key}


@REGISTRY.register("codegen.string_remove", "codegen", "Remove a string resource from every locale file.",
                   properties={"key": s_string("Resource key")}, required=["key"], idempotent=False, tags=["codegen", "i18n"])
def codegen_string_remove(root, args):
    removed = []
    for f in _find_strings_files(root):
        tree = ET.parse(f)
        node = tree.getroot().find(f"string[@name='{args['key']}']")
        if node is not None:
            tree.getroot().remove(node)
            tree.write(f, encoding="unicode", xml_declaration=False)
            removed.append(rel(root, f))
    if not removed:
        raise ToolError(f"key not found anywhere: {args['key']}")
    return {"removed_from": removed}


@REGISTRY.register("codegen.strings_report", "codegen", "Translation status per locale: missing and extra keys.",
                   read_only=True, tags=["codegen", "i18n"])
def codegen_strings_report(root, args):
    base_keys = None
    report = {}
    for f in _find_strings_files(root):
        locale = f.parent.name
        keys = {node.get("name") for node in ET.parse(f).getroot().findall("string")}
        if locale == "values":
            base_keys = keys
            report[locale] = {"count": len(keys)}
        else:
            report[locale] = {"count": len(keys)}
    if base_keys is None:
        raise ToolError("no base strings.xml")
    for f in _find_strings_files(root):
        locale = f.parent.name
        if locale == "values":
            continue
        keys = {node.get("name") for node in ET.parse(f).getroot().findall("string")}
        report[locale]["missing"] = sorted(base_keys - keys)[:40]
        report[locale]["extra"] = sorted(keys - base_keys)[:20]
        report[locale]["coverage"] = round(100 * len(keys & base_keys) / max(1, len(base_keys)), 1)
    return {"locales": len(report), "report": report}


@REGISTRY.register("codegen.strings_export_csv", "codegen", "Export all string resources to CSV: key,base,<locales>.",
                   properties={"out": s_string("Value", default="build/mcp/work/strings.csv")}, idempotent=False, tags=["codegen", "i18n"])
def codegen_strings_export_csv(root, args):
    import csv as csv_mod
    files = _find_strings_files(root)
    locales = [f.parent.name for f in files]
    data = {}
    for f, locale in zip(files, locales):
        for node in ET.parse(f).getroot().findall("string"):
            data.setdefault(node.get("name"), {})[locale] = node.text or ""
    header = ["key"] + locales
    out = resolve(root, args.get("out") or "build/mcp/work/strings.csv", allow_dir=False)
    out.parent.mkdir(parents=True, exist_ok=True)
    with open(out, "w", encoding="utf-8", newline="") as handle:
        writer = csv_mod.writer(handle)
        writer.writerow(header)
        for key in sorted(data):
            writer.writerow([key] + [data[key].get(locale, "") for locale in locales])
    return {"out": rel(root, out), "keys": len(data), "locales": locales}


@REGISTRY.register("codegen.vector_icon", "codegen", "Scaffold a simple Android vector drawable.",
                   properties={"name": s_string("Icon name, snake_case"), "path_data": s_string("SVG-like path", default="M12,12m-8,0a8,8 0 1,1 16,0a8,8 0 1,1 -16,0"),
                               "color": s_string("Value", default="#FF000000")}, required=["name"], idempotent=False, tags=["codegen"])
def codegen_vector_icon(root, args):
    name = args["name"]
    if not re.match(r"^[a-z0-9_]+$", name):
        raise ToolError("icon name must be snake_case")
    target = resolve(root, f"shared/res/drawable/ic_{name}.xml", allow_dir=False)
    target.parent.mkdir(parents=True, exist_ok=True)
    body = ["<vector xmlns:android=\"http://schemas.android.com/apk/res/android\"",
            "    android:width=\"24dp\" android:height=\"24dp\"",
            "    android:viewportWidth=\"24\" android:viewportHeight=\"24\">",
            f"    <path android:fillColor=\"{args.get('color')}\" android:pathData=\"{args.get('path_data')}\"/>",
            "</vector>"]
    text = "\n".join(body) + "\n"
    if target.exists():
        raise ToolError(f"icon exists: {target.name}")
    target.write_text(text, encoding="utf-8")
    return {"out": rel(root, target)}


@REGISTRY.register("codegen.cpp_class", "codegen", "Generate a .h/.cpp pair with include guards and namespace.",
                   properties={"name": s_string("Class name"), "namespace": s_string("Value", default="am"), "out_dir": s_string("Value", default="shared/cpp"),
                               "header_only": s_bool("Flag", default=False)},
                   required=["name"], idempotent=False, tags=["codegen"])
def codegen_cpp_class(root, args):
    name, ns = args["name"], args.get("namespace") or "am"
    guard = re.sub(r"[^A-Z0-9]", "_", f"{ns}_{name}".upper())
    out_dir = resolve(root, args.get("out_dir") or "shared/cpp", allow_dir=True)
    out_dir.mkdir(parents=True, exist_ok=True)
    header = out_dir / f"{name}.h"
    body = [f"#ifndef {guard}", f"#define {guard}", "", f"namespace {ns} {{", "", f"class {name} {{",
            "public:", f"    {name}() = default;", f"    ~{name}() = default;", "",
            "private:", "};", "", f"}}  // namespace {ns}", "", f"#endif  // {guard}", ""]
    if header.exists():
        raise ToolError(f"header exists: {header.name}")
    header.write_text("\n".join(body), encoding="utf-8")
    written = [rel(root, header)]
    if not args.get("header_only", False):
        source = out_dir / f"{name}.cpp"
        if source.exists():
            raise ToolError(f"source exists: {source.name}")
        source.write_text(f"#include \"{name}.h\"\n\nnamespace {ns} {{\n\n}}  // namespace {ns}\n", encoding="utf-8")
        written.append(rel(root, source))
    return {"written": written}


@REGISTRY.register("codegen.py_tool", "codegen", "Scaffold a zero-comment argparse python tool matching repo policy.",
                   properties={"name": s_string("Tool file name, e.g. my_check"), "out_dir": s_string("Value", default="tools"),
                               "flags": s_array("Flag names")},
                   required=["name"], idempotent=False, tags=["codegen"])
def codegen_py_tool(root, args):
    name = args["name"].replace(".py", "")
    if not re.match(r"^[a-z0-9_]+$", name):
        raise ToolError("name must be snake_case")
    target = resolve(root, f"{args.get('out_dir') or 'tools'}/{name}.py", allow_dir=False)
    if target.exists():
        raise ToolError(f"exists: {target.name}")
    flags = args.get("flags") or ["path"]
    body = ["import argparse", "import json", "import sys", "",
            "def run(args):", "    return {\"ok\": True, \"args\": vars(args)}", "",
            "def main(argv=None):", "    parser = argparse.ArgumentParser(description=\"" + name + "\")"]
    for flag in flags:
        body.append(f"    parser.add_argument(\"--{flag}\", required=True)")
    body += ["    args = parser.parse_args(argv)", "    print(json.dumps(run(args), indent=1))",
             "    return 0", "", 'if __name__ == "__main__":', "    raise SystemExit(main())", ""]
    target.write_text("\n".join(body), encoding="utf-8")
    return {"out": rel(root, target), "flags": flags}


@REGISTRY.register("codegen.py_test", "codegen", "Scaffold a unittest file for a tools/ module.",
                   properties={"module": s_string("Module to test, e.g. tools/my_check"), "out": s_string("Test file path", default=None)},
                   required=["module"], idempotent=False, tags=["codegen"])
def codegen_py_test(root, args):
    module_path = args["module"].replace("\\", "/").replace("/", ".").removesuffix(".py")
    name = module_path.split(".")[-1]
    out = args.get("out") or f"tools/tests/test_{name}.py"
    target = resolve(root, out, allow_dir=False)
    if target.exists():
        raise ToolError(f"exists: {out}")
    body = ["import importlib", "import unittest", "",
            f"module = importlib.import_module(\"{module_path}\")", "",
            f"class {name.capitalize()}Test(unittest.TestCase):", "",
            "    def test_module_loads(self):", "        self.assertIsNotNone(module)", "",
            'if __name__ == "__main__":', "    unittest.main()", ""]
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text("\n".join(body), encoding="utf-8")
    return {"out": rel(root, target)}


@REGISTRY.register("codegen.mcp_tool", "codegen", "Print a ready-to-paste MCP tool skeleton for this registry.",
                   properties={"name": s_string("Tool name like group.name"), "group": s_string("Value", default="repo"),
                               "summary": s_string("Value", default="One-line summary")}, required=["name"], read_only=True, tags=["codegen"])
def codegen_mcp_tool(root, args):
    name = args["name"]
    group = args.get("group") or name.split(".")[0]
    summary = args.get("summary") or "Summary"
    template = f'''@REGISTRY.register("{name}", "{group}", "{summary}",
                   properties={{"path": s_string("Repo-relative path")}},
                   required=["path"], read_only=True, tags=["{group}"])
def {name.replace(".", "_")}(root, args):
    target = resolve(root, args["path"], must_exist=True, allow_dir=False)
    return {{"path": rel(root, target), "bytes": target.stat().st_size}}
'''
    return {"template": template}


@REGISTRY.register("codegen.cmake_add_source", "codegen", "Append a source file to a CMake target's source list.",
                   properties={"cmake": s_string("CMakeLists path", default="shared/cpp/CMakeLists.txt"),
                               "target": s_string("Source list variable, e.g. ENGINE_SOURCES"), "source": s_string("New source path")},
                   required=["target", "source"], idempotent=False, tags=["codegen"])
def codegen_cmake_add_source(root, args):
    cmake_path = args.get("cmake") or "shared/cpp/CMakeLists.txt"
    target_file = resolve(root, cmake_path, must_exist=True, allow_dir=False)
    text = read_text(target_file)
    pattern = re.compile(rf"(set\s*\(\s*{re.escape(args['target'])}\b[^)]*)\)", re.S)
    m = pattern.search(text)
    if not m:
        raise ToolError(f"source list not found: {args['target']}")
    if args["source"] in m.group(1):
        return {"changed": False, "already_present": True}
    updated = text[:m.start()] + m.group(1) + "\n    " + args["source"] + ")" + text[m.end():]
    target_file.write_text(updated, encoding="utf-8")
    return {"changed": True, "cmake": cmake_path, "list": args["target"]}


@REGISTRY.register("codegen.fixture_json", "codegen", "Write a fixture JSON with generated content.",
                   properties={"out": s_string("Output path"), "data": s_object("Fixture data", default={})},
                   required=["out"], idempotent=False, tags=["codegen"])
def codegen_fixture_json(root, args):
    target = resolve(root, args["out"], allow_dir=False)
    changed = write_json(target, args.get("data") or {})
    return {"out": rel(root, target), "changed": changed}


@REGISTRY.register("codegen.doc_from_code", "codegen", "Generate a markdown stub describing a Kotlin/Python/C++ file's declarations.",
                   properties={"path": s_string("Source file"), "out": s_string("Output markdown path", default=None)},
                   required=["path"], idempotent=False, tags=["codegen", "docs"])
def codegen_doc_from_code(root, args):
    source = resolve(root, args["path"], must_exist=True, allow_dir=False)
    text = read_text(source)
    patterns = [r"(?m)^\s*(?:public |private |internal )*(?:data |sealed |open |abstract )*class\s+(\w+)",
                r"(?m)^\s*(?:public |private |internal )*(?:suspend |inline |operator )*fun\s+(?:<[^>]+>\s*)?(\w+)",
                r"(?m)^\s*def\s+(\w+)",
                r"(?m)^\s*(?:struct|class)\s+(\w+)"]
    found = []
    for pattern in patterns:
        found += re.findall(pattern, text)
    ordered = list(dict.fromkeys(found))
    lines = [f"# {source.stem}", "", f"Source: `{rel(root, source)}`, {text.count(chr(10)) + 1} lines, {len(ordered)} declarations.", ""]
    for name in ordered[:80]:
        lines.append(f"- `{name}`")
    body = "\n".join(lines) + "\n"
    if args.get("out"):
        target = resolve(root, args["out"], allow_dir=False)
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(body, encoding="utf-8")
        return {"out": rel(root, target), "declarations": len(ordered)}
    return {"markdown": body, "declarations": len(ordered)}


@REGISTRY.register("codegen.gradle_module", "codegen", "Register a new module include in settings.gradle.kts.",
                   properties={"dir": s_string("Module dir, e.g. feature-new")}, required=["dir"], idempotent=False, tags=["codegen"])
def codegen_gradle_module(root, args):
    settings_file = resolve(root, "settings.gradle.kts", must_exist=True, allow_dir=False)
    text = read_text(settings_file)
    if f"\"{args['dir']}\"" in text:
        return {"changed": False, "already_included": True}
    if not (Path(root) / args["dir"]).exists():
        raise ToolError(f"module dir missing: {args['dir']}")
    updated = re.sub(r"(?m)^(include\([^)]*)\)", lambda m: m.group(1) + f"\n    \"{args['dir']}\")", text, count=1) \
        if "include(" in text else text + f"\ninclude(\"{args['dir']}\")\n"
    settings_file.write_text(updated, encoding="utf-8")
    return {"changed": True, "module": args["dir"]}
