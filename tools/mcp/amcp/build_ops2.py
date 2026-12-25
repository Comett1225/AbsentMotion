import json
import re
import zipfile
from pathlib import Path
from xml.etree import ElementTree as ET

from .core import REGISTRY, ToolError, list_files, read_json, read_text, rel, resolve, s_array, s_bool, s_int, s_number, s_object, s_string, write_json

GRADLE_MAIN = "build.gradle.kts"
GRADLE_SETTINGS = "settings.gradle.kts"
MANIFEST = "android/src/main/AndroidManifest.xml"
ANDROID_GRADLE = "android/build.gradle.kts"


def _gradle(root, path):
    return read_text(resolve(root, path, must_exist=True, allow_dir=False))


@REGISTRY.register("build.gradle_root", "build", "Top-level gradle config: plugins, versions, repositories.",
                   read_only=True, tags=["build"])
def build_gradle_root(root, args):
    text = _gradle(root, GRADLE_MAIN)
    return {"file": GRADLE_MAIN, "lines": text.count("\n") + 1,
            "plugins": re.findall(r"(?m)^\s*(?:id|alias)\(([\"'\w\-.]+)\)", text),
            "versions": dict(re.findall(r"(?m)^(?:val|def)\s+(\w*[Vv]ersion\w*)\s*(?:by| =)\s*[\"']?([\w.\-]+)", text)),
            "head": "\n".join(text.splitlines()[:40])}


@REGISTRY.register("build.modules_list", "build", "Included modules from settings.gradle.kts.",
                   read_only=True, tags=["build"])
def build_modules_list(root, args):
    text = _gradle(root, GRADLE_SETTINGS)
    return {"includes": re.findall(r"include\(?\s*[\"']([^\"']+)[\"']", text),
            "rootProject": re.findall(r"rootProject\.name\s*=\s*[\"']([^\"']+)", text)}


@REGISTRY.register("build.android_config", "build", "applicationId, sdk levels and versionName from android/build.gradle.kts.",
                   read_only=True, tags=["build", "android"])
def build_android_config(root, args):
    text = _gradle(root, ANDROID_GRADLE)
    fields = {}
    for key in ("applicationId", "namespace", "minSdk", "targetSdk", "compileSdk", "versionCode", "versionName"):
        m = re.search(rf"{key}\s*=?\s*[\"']?([\w.\-]+)", text)
        if m:
            fields[key] = m.group(1)
    return {"file": ANDROID_GRADLE, "config": fields,
            "buildTypes": re.findall(r"(?m)^\s{8}(\w+)\s*\{", text)[:10]}


@REGISTRY.register("build.manifest_read", "build", "Parsed Android manifest: package, activities, permissions, features.",
                   read_only=True, tags=["build", "android"])
def build_manifest_read(root, args):
    target = resolve(root, args.get("path") or MANIFEST, must_exist=True, allow_dir=False)
    tree = ET.parse(target)
    android_ns = "{http://schemas.android.com/apk/res/android}"
    app = tree.getroot().find("application")
    return {"package": tree.getroot().get("package"),
            "permissions": [item.get(android_ns + "name") for item in tree.getroot().findall("uses-permission")],
            "activities": [node.get(android_ns + "name") for node in app.findall("activity")] if app is not None else [],
            "services": [node.get(android_ns + "name") for node in app.findall("service")] if app is not None else [],
            "app_attrs": {k.replace(android_ns, ""): v for k, v in (app.attrib.items() if app is not None else [])
                          if k.startswith(android_ns) and k.replace(android_ns, "") in ("label", "debuggable", "allowBackup", "theme")}}


@REGISTRY.register("build.manifest_set_version", "build", "Set android:versionCode/versionName in the manifest if present.",
                   properties={"version_code": s_int("Value", minimum=1), "version_name": s_string("Value", )},
                   idempotent=False, tags=["build", "android"])
def build_manifest_set_version(root, args):
    target = resolve(root, MANIFEST, must_exist=True, allow_dir=False)
    tree = ET.parse(target)
    android_ns = "{http://schemas.android.com/apk/res/android}"
    root_node = tree.getroot()
    changed = []
    if args.get("version_code"):
        root_node.set(android_ns + "versionCode", str(args["version_code"]))
        changed.append("versionCode")
    if args.get("version_name"):
        root_node.set(android_ns + "versionName", args["version_name"])
        changed.append("versionName")
    if not changed:
        raise ToolError("nothing to set")
    tree.write(target, encoding="unicode", xml_declaration=True)
    return {"changed": changed, "path": rel(root, target)}


@REGISTRY.register("build.flavors", "build", "Product flavors and build types from the android gradle file.",
                   read_only=True, tags=["build", "android"])
def build_flavors(root, args):
    text = _gradle(root, ANDROID_GRADLE)
    flavor_block = re.search(r"productFlavors\s*\{(.*?)\n    \}", text, re.S)
    flavors = re.findall(r"(?m)^    (\w+)\s*\{", flavor_block.group(1)) if flavor_block else []
    types_block = re.search(r"buildTypes\s*\{(.*?)\n    \}", text, re.S)
    types = re.findall(r"(?m)^    (\w+)\s*\{", types_block.group(1)) if types_block else []
    return {"flavors": flavors, "build_types": types}


@REGISTRY.register("build.abi_filters", "build", "ABI filters (ndk.abiFilters / splits) from gradle files.",
                   read_only=True, tags=["build", "cpp"])
def build_abi_filters(root, args):
    hits = {}
    for f in list_files(root, ".", "*.gradle.kts", max_results=200):
        text = read_text(f)
        found = re.findall(r"abiFilters\s*\+?=\s*(?:setOf|mutableSetOf|listOf)?\(?([^)]*)\)?", text)
        if found:
            abis = sorted({abi.strip().strip("\"'") for chunk in found for abi in chunk.split(",") if abi.strip()})
            hits[rel(root, f)] = abis
    return {"files": hits, "abis": sorted({abi for v in hits.values() for abi in v})}


@REGISTRY.register("build.ios_plist", "build", "Read or patch iOS Info.plist values.",
                   properties={"set": s_object("Key/value pairs to set"), "keys": s_array("Keys to read")},
                   idempotent=False, tags=["build", "ios"])
def build_ios_plist(root, args):
    import plistlib
    target = resolve(root, "ios/App/AbsentMotion/Info.plist", must_exist=True, allow_dir=False)
    with open(target, "rb") as handle:
        data = plistlib.load(handle)
    result = {"current": {k: data.get(k) for k in (args.get("keys") or ["CFBundleShortVersionString", "CFBundleVersion", "CFBundleDisplayName"])}}
    if args.get("set"):
        data.update(args["set"])
        with open(target, "wb") as handle:
            plistlib.dump(data, handle)
        result["written"] = sorted(args["set"].keys())
    return result


@REGISTRY.register("build.loc_stats", "build", "Lines of code per language across the repo.",
                   properties={"path": s_string("Base path", default="."), "max_files": s_int("Value", minimum=1, maximum=20000, default=8000)},
                   read_only=True, tags=["build"])
def build_loc_stats(root, args):
    base = resolve(root, args.get("path") or ".", must_exist=True)
    by_ext = {}
    for f in base.rglob("*"):
        if not f.is_file() or any(part in (".git", "build", ".gradle", "node_modules", "__pycache__") for part in f.parts):
            continue
        try:
            text = read_text(f)
        except OSError:
            continue
        ext = f.suffix or ".none"
        slot = by_ext.setdefault(ext, {"files": 0, "lines": 0})
        slot["files"] += 1
        slot["lines"] += text.count("\n") + 1
        if sum(v["files"] for v in by_ext.values()) > args.get("max_files", 8000):
            break
    return {"languages": sorted(by_ext.items(), key=lambda kv: -kv[1]["lines"])[:25],
            "total_lines": sum(v["lines"] for v in by_ext.values())}


@REGISTRY.register("build.todo_scan", "build", "Find TODO/FIXME/XXX/HACK markers in tracked sources.",
                   properties={"path": s_string("Base path", default="."), "glob": s_string("Value", default="*.kt"),
                               "max": s_int("Value", minimum=1, maximum=500, default=100)},
                   read_only=True, tags=["build"])
def build_todo_scan(root, args):
    base = resolve(root, args.get("path") or ".", must_exist=True)
    rx = re.compile(r"(?i)\b(TODO|FIXME|XXX|HACK)\b[:\s]?(.{0,120})")
    hits = []
    for f in sorted(base.rglob(args.get("glob") or "*.kt")):
        if not f.is_file() or "build" in f.parts:
            continue
        for i, line in enumerate(read_text(f).splitlines()):
            m = rx.search(line)
            if m:
                hits.append({"path": rel(root, f), "line": i + 1, "tag": m.group(1), "text": m.group(2).strip()})
                if len(hits) >= args.get("max", 100):
                    return {"count": len(hits), "hits": hits}
    return {"count": len(hits), "hits": hits}


@REGISTRY.register("build.workflows_yaml", "build", "Parse CI workflows: jobs, triggers and runner images.",
                   read_only=True, tags=["build", "ci"])
def build_workflows_yaml(root, args):
    import yaml
    out = []
    for f in sorted(list_files(root, ".github/workflows", "*.y*ml", max_results=50)):
        try:
            data = yaml.safe_load(read_text(f))
        except Exception as error:
            out.append({"file": rel(root, f), "error": str(error)})
            continue
        jobs = data.get("jobs") or {}
        out.append({"file": rel(root, f), "name": data.get("name"),
                    "triggers": sorted(k for k in (data.get(True) or data.get("on") or {}) if k != "strategy") if isinstance(data.get(True) or data.get("on"), dict) else str(data.get(True) or data.get("on")),
                    "jobs": [{"name": name, "runs_on": job.get("runs-on"), "steps": len(job.get("steps") or [])}
                             for name, job in jobs.items() if isinstance(job, dict)]})
    return {"workflows": out}


@REGISTRY.register("build.java_deps", "build", "List gradle dependencies per module file.",
                   properties={"path": s_string("Gradle file", default="android/build.gradle.kts"), "config": s_string("implementation/api/testImplementation", default="implementation")},
                   required=None, read_only=True, tags=["build"])
def build_java_deps(root, args):
    text = _gradle(root, args.get("path") or ANDROID_GRADLE)
    config = args.get("config") or "implementation"
    deps = re.findall(rf"(?m)^\s*{re.escape(config)}\(?\s*[\"']([^\"']+)[\"']", text)
    return {"file": args.get("path") or ANDROID_GRADLE, "config": config, "dependencies": deps}


@REGISTRY.register("build.python_deps", "build", "Parse requirements*.txt or import-based inventory of python deps.",
                   read_only=True, tags=["build", "tools"])
def build_python_deps(root, args):
    reqs = list(list_files(root, ".", "requirements*.txt", max_results=20))
    declared = {}
    for f in reqs:
        for line in read_text(f).splitlines():
            line = line.strip()
            if line and not line.startswith("#"):
                declared.setdefault(rel(root, f), []).append(line.split("==")[0])
    return {"files": declared, "pip_freeze_sample": []}


@REGISTRY.register("build.artifact_sizes", "build", "Sizes of apk/artifact files found under build/ dirs.",
                   read_only=True, tags=["build"])
def build_artifact_sizes(root, args):
    found = []
    for pattern in ("*.apk", "*.aab", "*.jar", "*.so", "*.dll"):
        for f in Path(root).rglob(pattern):
            if ".git" in f.parts:
                continue
            found.append({"path": rel(root, f), "mb": round(f.stat().st_size / 1048576, 2)})
    return {"artifacts": sorted(found, key=lambda a: -a["mb"])[:50], "count": len(found)}


@REGISTRY.register("build.proguard_read", "build", "Show proguard rules files referenced and their line counts.",
                   read_only=True, tags=["build", "android"])
def build_proguard_read(root, args):
    text = _gradle(root, ANDROID_GRADLE)
    files = re.findall(r"proguardFiles?\s*\(?([^)]*)\)?", text)
    names = sorted({name.strip().strip("\"'") for chunk in files for name in chunk.split(",") if name.strip()})
    out = []
    for name in names:
        path = Path(root) / name
        if path.exists():
            out.append({"file": name, "lines": read_text(path).count("\n") + 1})
        else:
            out.append({"file": name, "lines": None})
    return {"referenced": out}


@REGISTRY.register("build.cmake_options", "build", "Extract option()/set() flags from CMakeLists files.",
                   properties={"path": s_string("CMakeLists path", default="shared/cpp/CMakeLists.txt")},
                   read_only=True, tags=["build", "cpp"])
def build_cmake_options(root, args):
    text = _gradle(root, args.get("path") or "shared/cpp/CMakeLists.txt")
    options = dict(re.findall(r"(?m)^\s*option\s*\(\s*(\w+)[^\"']*\"([^\"]*)\"", text))
    sets = re.findall(r"(?m)^\s*set\s*\(\s*(\w+)\s+([^)\n]+)\)", text)
    return {"options": options, "sets": dict(sets[:40]), "lines": text.count("\n") + 1}


@REGISTRY.register("build.ndk_matrix", "build", "NDK/SDK versions used by workflows and gradle.",
                   read_only=True, tags=["build", "ci"])
def build_ndk_matrix(root, args):
    versions = {}
    for f in list_files(root, ".github/workflows", "*.yml", max_results=20):
        text = read_text(f)
        for m in re.finditer(r"(ANDROID_NDK|ANDROID_HOME|ndkVersion)\s*[:=]?\s*[\"'\s]?([\w.\-/]+)", text):
            versions.setdefault(m.group(1), set()).add(m.group(2).strip("\"'"))
    gradle = read_text(Path(root) / ANDROID_GRADLE) if (Path(root) / ANDROID_GRADLE).exists() else ""
    m = re.search(r"ndkVersion\s*[\"']([^\"']+)", gradle)
    if m:
        versions.setdefault("gradle_ndk", set()).add(m.group(1))
    return {"matrix": {k: sorted(v) for k, v in versions.items()}}


@REGISTRY.register("build.clean_cache", "build", "Delete build/mcp cache and work artifacts.",
                   idempotent=False, tags=["build"])
def build_clean_cache(root, args):
    removed = 0
    base = Path(root) / "build" / "mcp"
    if base.exists():
        for f in base.rglob("*"):
            if f.is_file() and "test" not in f.relative_to(base).parts:
                f.unlink()
                removed += 1
    return {"removed_files": removed, "base": base.as_posix()}


@REGISTRY.register("build.gradle_module_files", "build", "Every build.gradle.kts with its project dir and plugin lines.",
                   read_only=True, tags=["build"])
def build_gradle_module_files(root, args):
    out = []
    for f in sorted(list_files(root, ".", "build.gradle.kts", max_results=60)):
        text = read_text(f)
        out.append({"dir": str(f.parent.name if f.parent.name != root.name else "."), "path": rel(root, f),
                    "plugins": re.findall(r"(?m)^\s*(?:id|alias)\(([\"'\w\-.]+)\)", text)[:8],
                    "lines": text.count("\n") + 1})
    return {"modules": out}


@REGISTRY.register("build.version_catalog", "build", "Read gradle/libs.versions.toml entries.",
                   read_only=True, tags=["build"])
def build_version_catalog(root, args):
    path = Path(root) / "gradle" / "libs.versions.toml"
    if not path.exists():
        return {"present": False}
    text = read_text(path)
    versions = re.findall(r"(?m)^(\w[\w-]*)\s*=\s*\"([^\"]+)\"", text)
    libraries = re.findall(r"(?m)^([\w-]+)\s*=\s*\{[^}]*version\s*=\s*\"?([\w.\-]+)", text)
    return {"present": True, "versions": dict(versions), "sample_libraries": dict(libraries[:30])}
