import re
from pathlib import Path
from xml.etree import ElementTree as ET

from .core import REGISTRY, ToolError, list_files, read_text, rel, resolve, s_array, s_bool, s_int, s_number, s_object, s_string

KOTLIN_DIRS = ["shared/kotlin"]


def _kt_files(root, base="shared/kotlin", glob="*.kt", max_files=3000):
    base_path = resolve(root, base, must_exist=True)
    out = []
    for f in sorted(base_path.rglob(glob)):
        if f.is_file() and "build" not in f.parts:
            out.append(f)
            if len(out) >= max_files:
                break
    return out


def _package_of(text):
    m = re.search(r"(?m)^\s*package\s+([\w.]+)", text)
    return m.group(1) if m else ""


@REGISTRY.register("project.kotlin_inventory", "project", "Counts of classes, objects, interfaces, enums and funs across shared/kotlin.",
                   read_only=True, tags=["project"])
def project_kotlin_inventory(root, args):
    stats = {"class": 0, "object": 0, "interface": 0, "enum class": 0, "fun": 0, "files": 0, "lines": 0}
    for f in _kt_files(root):
        text = read_text(f)
        stats["files"] += 1
        stats["lines"] += text.count("\n") + 1
        stats["class"] += len(re.findall(r"(?m)^\s*(?:[\w:<>()\[\]\s]+\s+)?class\s+\w+", text))
        stats["object"] += len(re.findall(r"(?m)^\s*object\s+\w+", text))
        stats["interface"] += len(re.findall(r"(?m)^\s*interface\s+\w+", text))
        stats["enum class"] += len(re.findall(r"(?m)^\s*enum class\s+\w+", text))
        stats["fun"] += len(re.findall(r"(?m)^\s*(?:@\w+\s+)*fun\s+\w+", text))
    return stats


@REGISTRY.register("project.compose_screens", "project", "List @Composable functions with file and package.",
                   properties={"base": s_string("Base dir", default="shared/kotlin"), "max": s_int("Value", minimum=1, maximum=1000, default=300)},
                   read_only=True, tags=["project"])
def project_compose_screens(root, args):
    base = args.get("base") or "shared/kotlin"
    screens = []
    for f in _kt_files(root, base, max_files=4000):
        text = read_text(f)
        package = _package_of(text)
        for m in re.finditer(r"(?m)^@Composable\s*\n\s*fun\s+(\w+)", text):
            screens.append({"fun": m.group(1), "package": package, "file": rel(root, f), "line": text[:m.start()].count("\n") + 1})
            if len(screens) >= args.get("max", 300):
                return {"count": len(screens), "screens": screens}
    return {"count": len(screens), "screens": screens}


@REGISTRY.register("project.kotlin_packages", "project", "Package tree of shared/kotlin with file counts.",
                   read_only=True, tags=["project"])
def project_kotlin_packages(root, args):
    tree = {}
    for f in _kt_files(root):
        package = _package_of(read_text(f))
        if not package:
            continue
        parts = package.split(".")
        node = tree
        for part in parts:
            node = node.setdefault(part, {})
        node.setdefault("__files__", 0)
        node["__files__"] += 1
    return {"packages": len(tree), "tree": tree}


@REGISTRY.register("project.enum_values", "project", "Extract enum entries of a named Kotlin enum class.",
                   properties={"name": s_string("Enum name"), "path": s_string("Optional specific file")},
                   required=["name"], read_only=True, tags=["project"])
def project_enum_values(root, args):
    files = [resolve(root, args["path"], must_exist=True, allow_dir=False)] if args.get("path") else _kt_files(root)
    for f in files:
        text = read_text(f)
        m = re.search(rf"enum class {re.escape(args['name'])}\b[^{{]*\{{(.*?)\}}", text, re.S)
        if m:
            entries = re.findall(r"(?m)^\s*([A-Z]\w+)\s*(?:[,({]|$)", m.group(1))
            return {"enum": args["name"], "file": rel(root, f), "entries": entries, "count": len(entries)}
    raise ToolError(f"enum not found: {args['name']}")


@REGISTRY.register("project.sealed_children", "project", "List children of a Kotlin sealed class/interface.",
                   properties={"name": s_string("Sealed type name")}, required=["name"], read_only=True, tags=["project"])
def project_sealed_children(root, args):
    for f in _kt_files(root):
        text = read_text(f)
        if not re.search(rf"sealed (?:class|interface) {re.escape(args['name'])}\b", text):
            continue
        children = re.findall(rf"(?m)^\s*(?:data object|data class|object|class)\s+(\w+)[^:]*:\s*{re.escape(args['name'])}", text)
        return {"sealed": args["name"], "file": rel(root, f), "children": children, "count": len(children)}
    raise ToolError(f"sealed type not found: {args['name']}")


@REGISTRY.register("project.function_signatures", "project", "Top-level and class fun signatures of one Kotlin file.",
                   properties={"path": s_string("Kotlin file"), "max": s_int("Value", minimum=1, maximum=500, default=120)},
                   required=["path"], read_only=True, tags=["project"])
def project_function_signatures(root, args):
    text = read_text(resolve(root, args["path"], must_exist=True, allow_dir=False))
    signatures = []
    for m in re.finditer(r"(?m)^\s*(?:@\w+(?:\([^)]*\))?\s+)*(?:public |private |internal |protected )*(?:suspend |inline |operator |infix |override )*(?:fun|constructor)\s+[^=\n{]+", text):
        signatures.append({"line": text[:m.start()].count("\n") + 1, "signature": re.sub(r"\s+", " ", m.group(0).strip())[:160]})
        if len(signatures) >= args.get("max", 120):
            break
    return {"file": args["path"], "count": len(signatures), "signatures": signatures}


@REGISTRY.register("project.imports_map", "project", "Import statements of a file or the import graph of a dir.",
                   properties={"path": s_string("File or dir"), "max_files": s_int("Value", minimum=1, maximum=500, default=60)},
                   read_only=True, tags=["project"])
def project_imports_map(root, args):
    target = resolve(root, args.get("path") or "shared/kotlin", must_exist=True)
    files = [target] if target.is_file() else []
    if not files:
        for f in sorted(target.rglob("*.kt")):
            if f.is_file():
                files.append(f)
            if len(files) >= args.get("max_files", 60):
                break
    graph = []
    for f in files:
        imports = re.findall(r"(?m)^\s*import\s+([\w.*]+)", read_text(f))
        graph.append({"file": rel(root, f), "imports": imports, "count": len(imports)})
    return {"files": len(graph), "graph": graph}


@REGISTRY.register("project.string_usages", "project", "Find where a string resource key is referenced in code.",
                   properties={"key": s_string("Resource key"), "base": s_string("Search base", default=".")},
                   required=["key"], read_only=True, tags=["project", "i18n"])
def project_string_usages(root, args):
    base = resolve(root, args.get("base") or ".", must_exist=True)
    usages, files_scanned = [], 0
    patterns = [f'R.string.{args["key"]}\\b', f'"{args["key"]}"', f'@string/{args["key"]}\\b']
    for f in sorted(base.rglob("*")):
        if f.suffix not in (".kt", ".java", ".xml") or not f.is_file() or ".git" in f.parts or "build" in f.parts:
            continue
        if "shared/res" in f.parts:
            continue
        text = read_text(f)
        files_scanned += 1
        for i, line in enumerate(text.splitlines()):
            if any(re.search(pattern, line) for pattern in patterns):
                usages.append({"file": rel(root, f), "line": i + 1, "text": line.strip()[:160]})
    return {"key": args["key"], "files_scanned": files_scanned, "usages": usages[:100], "count": len(usages)}


@REGISTRY.register("project.drawables", "project", "Inventory drawable resources with sizes.",
                   read_only=True, tags=["project"])
def project_drawables(root, args):
    base = resolve(root, "shared/res", must_exist=True)
    out = []
    for f in sorted(base.rglob("*")):
        if f.is_file() and (f.suffix in (".xml", ".png", ".webp", ".jpg") and "drawable" in str(f.parent.name) or "drawable" in f.parent.name):
            out.append({"file": rel(root, f), "bytes": f.stat().st_size})
    return {"count": len(out), "drawables": out[:200]}


@REGISTRY.register("project.colors", "project", "Color resources defined in values/colors.xml.",
                   read_only=True, tags=["project"])
def project_colors(root, args):
    path = resolve(root, "shared/res/values/colors.xml", allow_dir=False)
    if not Path(path).exists():
        return {"present": False}
    nodes = ET.parse(path).getroot().findall("color")
    return {"present": True, "count": len(nodes),
            "colors": {node.get("name"): (node.text or "").strip() for node in nodes[:100]}}


@REGISTRY.register("project.themes_scan", "project", "Scan XML resources for Theme references and dark/light variants.",
                   read_only=True, tags=["project"])
def project_themes_scan(root, args):
    themes = set()
    for f in list_files(root, "shared/res", "*.xml", max_results=500):
        text = read_text(f)
        themes.update(re.findall(r"(?i)([\w.]+Theme[\w.]*)", text))
    return {"themes": sorted(themes)[:60], "count": len(themes)}


@REGISTRY.register("project.tests_inventory", "project", "List test classes per module with test method counts.",
                   properties={"base": s_string("Base dir", default="."), "max": s_int("Value", minimum=1, maximum=300, default=100)},
                   read_only=True, tags=["project"])
def project_tests_inventory(root, args):
    base = resolve(root, args.get("base") or ".", must_exist=True)
    tests = []
    for f in sorted(base.rglob("*.kt")):
        name = f.name.lower()
        if "build" in f.parts or not ("test" in name or "androidtest" in str(f.parent).lower()):
            continue
        text = read_text(f)
        methods = re.findall(r"(?m)^\s*(?:@\w+\s+)*fun\s+(\w+)\s*\(", text)
        tests.append({"file": rel(root, f), "funs": len(methods),
                      "annotations": sorted(set(re.findall(r"(?m)^@(\w+)", text)))[:6]})
        if len(tests) >= args.get("max", 100):
            break
    return {"count": len(tests), "tests": tests}


@REGISTRY.register("project.manifest_tools_scan", "project", "Tools-related manifest entries: queries, providers, activities exported.",
                   read_only=True, tags=["project", "android"])
def project_manifest_tools_scan(root, args):
    target = resolve(root, "android/src/main/AndroidManifest.xml", must_exist=True, allow_dir=False)
    text = read_text(target)
    return {"queries": re.findall(r"<(package|intent)[^>]*android:name=\"([^\"]+)\"[^>]*>", text)[:20],
            "providers": re.findall(r"<provider[^>]*android:name=\"([^\"]+)\"", text),
            "exported": re.findall(r"android:name=\"([^\"]+)\"[^>]*android:exported=\"(true)\"", text)[:20],
            "usesCleartextTraffic": "usesCleartextTraffic" in text}


@REGISTRY.register("project.loc_by_package", "project", "Lines of Kotlin per top-level package segment.",
                   read_only=True, tags=["project"])
def project_loc_by_package(root, args):
    packages = {}
    for f in _kt_files(root):
        package = _package_of(read_text(f))
        top = ".".join(package.split(".")[:4]) or "unknown"
        slot = packages.setdefault(top, {"files": 0, "lines": 0})
        slot["files"] += 1
        slot["lines"] += read_text(f).count("\n") + 1
    return {"packages": len(packages),
            "top": sorted(packages.items(), key=lambda kv: -kv[1]["lines"])[:20]}


@REGISTRY.register("project.unreferenced_funs", "project", "Top-level Kotlin funs whose names never appear in other files.",
                   properties={"base": s_string("Value", default="shared/kotlin"), "max": s_int("Value", minimum=1, maximum=200, default=50)},
                   read_only=True, tags=["project"])
def project_unreferenced_funs(root, args):
    base = args.get("base") or "shared/kotlin"
    files = _kt_files(root, base, max_files=4000)
    texts = [(f, read_text(f)) for f in files]
    candidates = []
    for f, text in texts:
        for m in re.finditer(r"(?m)^fun\s+(\w+)", text):
            name = m.group(1)
            hits = sum(1 for other_f, other in texts if other_f != f and re.search(rf"\b{re.escape(name)}\b", other))
            if hits == 0:
                candidates.append({"fun": name, "file": rel(root, f), "line": text[:m.start()].count("\n") + 1})
                if len(candidates) >= args.get("max", 50):
                    return {"count": len(candidates), "candidates": candidates}
    return {"count": len(candidates), "candidates": candidates}


@REGISTRY.register("project.cpp_inventory", "project", "C++ classes/structs and file counts under shared/cpp.",
                   read_only=True, tags=["project", "cpp"])
def project_cpp_inventory(root, args):
    base = resolve(root, "shared/cpp", must_exist=True)
    stats = {"headers": 0, "sources": 0, "classes": 0, "structs": 0, "namespaces": 0, "lines": 0}
    names = []
    for f in sorted(base.rglob("*")):
        if f.suffix in (".h", ".hpp"):
            stats["headers"] += 1
        elif f.suffix in (".cpp", ".cc", ".c"):
            stats["sources"] += 1
        else:
            continue
        text = read_text(f)
        stats["lines"] += text.count("\n") + 1
        stats["classes"] += len(re.findall(r"(?m)^\s*class\s+(\w+)", text))
        stats["structs"] += len(re.findall(r"(?m)^\s*struct\s+(\w+)", text))
        stats["namespaces"] += len(re.findall(r"(?m)^\s*namespace\s+(\w+)", text))
        names += re.findall(r"(?m)^\s*(?:class|struct)\s+(\w+)", text)
    return {**stats, "types_sample": names[:60]}


@REGISTRY.register("project.media_assets", "project", "Audio/video/font assets under shared/assets with sizes.",
                   read_only=True, tags=["project"])
def project_media_assets(root, args):
    base = resolve(root, "shared/assets", must_exist=True)
    out = []
    for f in sorted(base.rglob("*")):
        if f.is_file() and f.suffix in (".mp3", ".wav", ".ogg", ".mp4", ".ttf", ".otf", ".webm"):
            out.append({"file": rel(root, f), "kb": round(f.stat().st_size / 1024, 1)})
    return {"count": len(out), "assets": sorted(out, key=lambda a: -a["kb"])[:100]}


@REGISTRY.register("project.ios_targets", "project", "iOS project files and plist bundle values.",
                   read_only=True, tags=["project", "ios"])
def project_ios_targets(root, args):
    base = resolve(root, "ios", must_exist=True)
    files = [rel(root, f) for f in base.rglob("*") if f.is_file() and f.suffix in (".plist", ".swift", ".storyboard", ".xib")]
    import plistlib
    bundle = {}
    plist_path = Path(root) / "ios/App/AbsentMotion/Info.plist"
    if plist_path.exists():
        with open(plist_path, "rb") as handle:
            data = plistlib.load(handle)
        bundle = {k: data.get(k) for k in ("CFBundleIdentifier", "CFBundleShortVersionString", "CFBundleVersion", "CFBundleDisplayName")}
    return {"files": files[:40], "count": len(files), "bundle": bundle}


@REGISTRY.register("project.desktop_entry", "project", "Desktop shells: windows/linux/macos packaging scripts found.",
                   read_only=True, tags=["project"])
def project_desktop_entry(root, args):
    out = {}
    for name in ("windows", "linux", "macos", "pc"):
        base = Path(root) / name
        if base.exists():
            out[name] = [rel(root, f) for f in sorted(base.rglob("*")) if f.is_file()][:15]
    return {"shells": out}


@REGISTRY.register("project.kotlin_version_refs", "project", "Find hardcoded version strings inside kotlin sources.",
                   read_only=True, tags=["project"])
def project_kotlin_version_refs(root, args):
    hits = []
    for f in _kt_files(root):
        text = read_text(f)
        for m in re.finditer(r"(?i)\"(v?\d+\.\d+\.\d+)\"", text):
            hits.append({"file": rel(root, f), "line": text[:m.start()].count("\n") + 1, "version": m.group(1)})
            if len(hits) >= 50:
                return {"count": len(hits), "hits": hits}
    return {"count": len(hits), "hits": hits}


@REGISTRY.register("project.api_usage_scan", "project", "Scan Kotlin for usage of a given symbol (class or fun).",
                   properties={"symbol": s_string("Symbol name"), "base": s_string("Value", default="shared/kotlin")},
                   required=["symbol"], read_only=True, tags=["project"])
def project_api_usage_scan(root, args):
    base = args.get("base") or "shared/kotlin"
    rx = re.compile(rf"\b{re.escape(args['symbol'])}\b")
    usages = []
    for f in _kt_files(root, base, max_files=4000):
        text = read_text(f)
        count = len(rx.findall(text))
        if count:
            first = rx.search(text)
            usages.append({"file": rel(root, f), "count": count,
                           "first_line": text[:first.start()].count("\n") + 1})
    return {"symbol": args["symbol"], "files": len(usages), "total_hits": sum(u["count"] for u in usages), "usages": usages[:80]}
