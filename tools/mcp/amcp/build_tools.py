import json
import os
import platform
import re
import shlex
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

from .core import (REGISTRY, ToolError, cache_dir, git, read_json, read_text, rel, resolve, run_process, s_array,
                   s_bool, s_int, s_string, write_json)

CHECK_SCRIPTS = [
    "comment_check", "ui_contract_check", "remaining_contract_check", "effect_lint", "format_check", "blend_check",
    "easing_check", "interp_check", "crop_check", "crossing_check", "text_effect_check", "video_color_check",
    "sound_check", "voice_check", "engine_check", "export_check", "check", "smoke_check", "alight_compat",
    "apk_check", "site_test", "site_help_test",
]

TARGETS = {
    "foss-apk": {"workflow": "build.yml", "job": "foss-apk", "command": "./gradlew :app:assembleFossRelease --no-daemon"},
    "compat-apk": {"workflow": "build.yml", "job": "compat-apk", "command": "./gradlew :app:assembleCompatRelease --no-daemon"},
    "x86_64-apk": {"workflow": "build.yml", "job": "x86_64-apk", "command": "./gradlew :app:assembleX86_64Release --no-daemon"},
    "windows": {"workflow": "windows-app.yml", "job": "windows", "command": "powershell -File windows/ci_build.ps1"},
    "checks": {"workflow": "build.yml", "job": "verify", "command": "python tools/comment_check.py && python tools/ui_contract_check.py && python tools/remaining_contract_check.py && python tools/effect_lint.py"},
    "desktop": {"workflow": "build.yml", "job": "verify", "command": "./gradlew :pc:run"},
}


def workflows_dir(root):
    return root / ".github" / "workflows"


def load_yaml(text):
    try:
        import yaml
        return yaml.safe_load(text) or {}
    except Exception:
        return None


@REGISTRY.register("build.workflows", "build", "List CI workflow files with name, trigger and job count.",
                   raw={}, tags=["build", "ci"], read_only=True)
def build_workflows(root, args):
    found = []
    directory = workflows_dir(root)
    if not directory.is_dir():
        return {"workflows": []}
    for path in sorted(directory.glob("*.y*ml")):
        text = read_text(path)
        data = load_yaml(text) or {}
        triggers = data.get("on") or data.get(True) or []
        if isinstance(triggers, dict):
            triggers = list(triggers)
        jobs = data.get("jobs") or {}
        found.append({"file": rel(root, path), "name": data.get("name", path.stem), "triggers": triggers,
                      "jobs": list(jobs) if isinstance(jobs, dict) else []})
    return {"count": len(found), "workflows": found}


@REGISTRY.register("build.workflow_jobs", "build", "Show jobs, runs-on and steps of one workflow.",
                   raw={"workflow": s_string("Workflow file name, e.g. build.yml")}, required=["workflow"],
                   tags=["build", "ci"], read_only=True)
def build_workflow_jobs(root, args):
    name = Path(args["workflow"]).name
    path = workflows_dir(root) / name
    if not path.exists():
        raise ToolError(f"workflow not found: {name}")
    data = load_yaml(read_text(path)) or {}
    jobs = {}
    for job_id, job in (data.get("jobs") or {}).items():
        steps = []
        for step in (job.get("steps") or []):
            if isinstance(step, dict):
                steps.append({"name": step.get("name") or step.get("uses") or "", "uses": step.get("uses"),
                              "run": (step.get("run") or "").strip()[:800]})
        jobs[job_id] = {"runs_on": job.get("runs-on"), "timeout": job.get("timeout-minutes"), "steps": steps,
                        "needs": job.get("needs")}
    return {"workflow": name, "name": data.get("name", name), "jobs": jobs}


@REGISTRY.register("build.plan", "build", "Return the concrete CI or local command plan for a target.",
                   raw={"target": s_string("Build target", enum=sorted(TARGETS)),
                        "platform": s_string("Host platform", enum=["windows", "linux", "macos"], default="windows")},
                   required=["target"], tags=["build", "ci"], read_only=True)
def build_plan(root, args):
    target = args["target"]
    info = dict(TARGETS[target])
    is_windows = args.get("platform", "windows") == "windows"
    info["target"] = target
    if target in ("foss-apk", "compat-apk", "x86_64-apk"):
        gradle = "gradlew.bat" if is_windows else "./gradlew"
        info["command"] = info["command"].replace("./gradlew", gradle)
    info["workflow_present"] = (workflows_dir(root) / info["workflow"]).exists()
    info["notes"] = ["no local Gradle/clang/ninja/app builds in this workspace; CI is the verification path"]
    if target == "windows":
        info["artifact"] = "AbsentMotion-windows-x64.zip"
    elif target.endswith("-apk"):
        info["artifact"] = "*.apk"
    return info


@REGISTRY.register("build.run_check", "build", "Run an allowlisted repository check script and capture exit code and output.",
                   raw={"check": s_string("Check script base name", enum=CHECK_SCRIPTS),
                        "timeout": s_int("Timeout in seconds", minimum=5, maximum=600, default=180),
                        "args": s_array("Extra arguments", items=s_string("Argument"), default=[])},
                   required=["check"], tags=["build", "checks"], idempotent=True)
def build_run_check(root, args):
    name = args["check"]
    path = root / "tools" / (name if name.endswith(".py") else name + ".py")
    if not path.exists():
        raise ToolError(f"check script not found: tools/{path.name}")
    command = [sys.executable, rel(root, path)] + list(args.get("args", []))
    result = run_process(command, root, timeout=int(args.get("timeout", 180)))
    tail = (result["stdout"] + result["stderr"]).strip().splitlines()[-20:]
    return {"check": name, "passed": result["returncode"] == 0, "returncode": result["returncode"], "tail": tail}


@REGISTRY.register("build.parse_gradle_log", "build", "Parse Gradle output for failures, test totals and build result.",
                   raw={"path": s_string("Log file path"), "text": s_string("Log text instead of a file", default="")},
                   tags=["build", "logs"], read_only=True)
def build_parse_gradle_log(root, args):
    text = args.get("text") or ""
    if not text:
        path = resolve(root, args["path"], must_exist=True, allow_dir=False)
        text = read_text(path)
    failures = re.findall(r"^.*(?:FAILURE:|FAILED|error:|e: ).*$", text, re.M)[:40]
    tasks = re.findall(r"^> Task (:\S+)", text, re.M)
    tests = re.findall(r"(\d+) tests completed(?:, (\d+) failed)?", text)
    build_result = "failed" if ("BUILD FAILED" in text or failures) else ("success" if "BUILD SUCCESSFUL" in text else "unknown")
    return {"result": build_result, "tasks": len(tasks), "unique_tasks": sorted(set(tasks))[:30], "failures": failures,
            "test_summaries": [{"completed": int(a), "failed": int(b or 0)} for a, b in tests]}


@REGISTRY.register("build.parse_cmake_log", "build", "Parse CMake or native compiler output for errors and warnings.",
                   raw={"path": s_string("Log file path"), "text": s_string("Log text instead of a file", default="")},
                   tags=["build", "logs"], read_only=True)
def build_parse_cmake_log(root, args):
    text = args.get("text") or ""
    if not text:
        text = read_text(resolve(root, args["path"], must_exist=True, allow_dir=False))
    errors = [line for line in text.splitlines() if ": error:" in line or line.startswith("CMake Error")][:40]
    warnings = [line for line in text.splitlines() if ": warning:" in line or line.startswith("CMake Warning")][:40]
    return {"result": "failed" if errors else ("success" if "Built target" in text or "ninja: build stopped" not in text else "unknown"),
            "errors": errors, "warnings": warnings, "warning_count": len(warnings), "error_count": len(errors)}


@REGISTRY.register("build.parse_junit", "build", "Parse JUnit XML test reports into totals and failures.",
                   raw={"path": s_string("JUnit XML file or directory")}, required=["path"],
                   tags=["build", "tests"], read_only=True)
def build_parse_junit(root, args):
    target = resolve(root, args["path"], must_exist=True)
    files = [target] if target.is_file() else sorted(target.rglob("TEST-*.xml"))
    total = failed = skipped = 0
    failures = []
    suites = []
    for path in files:
        tree = ET.parse(path)
        root_node = tree.getroot()
        cases = root_node.findall(".//testcase")
        suites.append({"file": rel(root, path), "name": root_node.attrib.get("name", path.stem), "tests": len(cases)})
        total += len(cases)
        for case in cases:
            if case.find("failure") is not None or case.find("error") is not None:
                failed += 1
                failures.append({"class": case.attrib.get("classname"), "name": case.attrib.get("name")})
            elif case.find("skipped") is not None:
                skipped += 1
    return {"files": len(files), "tests": total, "failed": failed, "skipped": skipped, "passed": total - failed - skipped,
            "failures": failures[:50], "suites": suites[:50]}


@REGISTRY.register("build.tool_checks", "build", "Discover check scripts in tools and their doc-free status.",
                   raw={"filter": s_string("Optional substring filter", default="")},
                   tags=["build", "checks"], read_only=True)
def build_tool_checks(root, args):
    directory = root / "tools"
    found = []
    if directory.is_dir():
        for path in sorted(directory.glob("*.py")):
            stem = path.stem
            if not any(token in stem for token in ("check", "lint", "test", "verify", "compat")):
                continue
            if args.get("filter") and args["filter"] not in stem:
                continue
            text = read_text(path)
            found.append({"check": stem, "path": rel(root, path), "bytes": path.stat().st_size,
                          "in_allowlist": stem in CHECK_SCRIPTS, "imports_unittest": "unittest" in text})
    return {"count": len(found), "checks": found}


@REGISTRY.register("build.cpp_sources", "build", "List C++ sources and headers with sizes and whether CMake references them.",
                   raw={"filter": s_string("Optional path substring", default="")}, tags=["build", "native"], read_only=True)
def build_cpp_sources(root, args):
    directory = root / "shared" / "cpp"
    cmake = []
    for candidate in (root / "shared" / "CMakeLists.txt", root / "shared" / "cpp" / "CMakeLists.txt"):
        if candidate.exists():
            cmake.append(read_text(candidate))
    cmake_text = "\n".join(cmake)
    found = []
    if directory.is_dir():
        for path in sorted(list(directory.rglob("*.cpp")) + list(directory.rglob("*.h")) + list(directory.rglob("*.hpp"))):
            relative = rel(root, path)
            if args.get("filter") and args["filter"] not in relative:
                continue
            found.append({"path": relative, "bytes": path.stat().st_size, "lines": read_text(path).count("\n") + 1,
                          "in_cmake": path.name in cmake_text})
    return {"count": len(found), "sources": found}


@REGISTRY.register("build.cmake_targets", "build", "Extract add_library and add_executable targets from CMake files.",
                   raw={"path": s_string("CMake file or directory", default="shared")}, tags=["build", "native"], read_only=True)
def build_cmake_targets(root, args):
    target = resolve(root, args.get("path", "shared"), must_exist=True)
    files = [target] if target.is_file() else sorted(target.rglob("CMakeLists.txt")) + sorted(target.rglob("*.cmake"))
    targets = []
    for path in files:
        text = read_text(path)
        for match in re.finditer(r"add_(library|executable)\(\s*([A-Za-z0-9_.-]+)([^)]*)\)", text, re.S):
            targets.append({"kind": match.group(1), "name": match.group(2), "source_file": rel(root, path),
                            "args": " ".join(match.group(3).split())[:300]})
    return {"count": len(targets), "targets": targets}


@REGISTRY.register("build.kt_sources", "build", "Summarize Kotlin source and test files by module.",
                   raw={"tests": s_bool("Only list test files", default=False), "limit": s_int("Maximum files", minimum=1, maximum=1000, default=200)},
                   tags=["build", "kotlin"], read_only=True)
def build_kt_sources(root, args):
    all_files = []
    for base in ("shared/kotlin", "android/src", "pc/src", "shared/kotlin"):
        directory = root / base
        if directory.is_dir():
            for path in directory.rglob("*.kt"):
                all_files.append(path)
    unique = sorted(set(all_files))
    rows = []
    for path in unique:
        relative = rel(root, path)
        is_test = "/test/" in relative or relative.endswith("Test.kt")
        if args.get("tests") and not is_test:
            continue
        text = read_text(path)
        rows.append({"path": relative, "test": is_test, "lines": text.count("\n") + 1,
                     "tests": len(re.findall(r"@Test\b", text)), "classes": len(re.findall(r"\bclass\s+\w+", text))})
        if len(rows) >= int(args.get("limit", 200)):
            break
    return {"count": len(rows), "files": rows}


@REGISTRY.register("build.dependency_versions", "build", "Parse pinned dependency versions from libs.versions.toml and gradle.properties.",
                   raw={}, tags=["build", "deps"], read_only=True)
def build_dependency_versions(root, args):
    versions = {}
    catalog = root / "gradle" / "libs.versions.toml"
    if catalog.exists():
        section = ""
        for line in read_text(catalog).splitlines():
            stripped = line.strip()
            if stripped.startswith("["):
                section = stripped.strip("[]")
            elif "=" in stripped and not stripped.startswith("#"):
                key, _, value = stripped.partition("=")
                versions[f"{section}.{key.strip().replace('-', '_')}"] = value.strip().strip('"')
    props = root / "gradle.properties"
    if props.exists():
        for line in read_text(props).splitlines():
            if "=" in line and not line.strip().startswith("#"):
                key, _, value = line.partition("=")
                versions["gradle." + key.strip()] = value.strip()
    return {"count": len(versions), "versions": versions}


@REGISTRY.register("build.sdk_versions", "build", "Read compileSdk, minSdk, targetSdk and NDK settings from Gradle files.",
                   raw={}, tags=["build", "deps"], read_only=True)
def build_sdk_versions(root, args):
    result = {}
    patterns = {"compileSdk": r"compileSdk\s*=?\s*(\d+)", "minSdk": r"minSdk\s*=?\s*(\d+)", "targetSdk": r"targetSdk\s*=?\s*(\d+)",
                "ndkVersion": r'ndkVersion\s*=?\s*"([^"]+)"', "cmakeVersion": r'version\s*=\s*"([0-9.]+)"'}
    for path in list(root.glob("android/build.gradle.kts")) + list(root.glob("*.gradle.kts")) + list(root.glob("build.gradle.kts")):
        text = read_text(path)
        for key, pattern in patterns.items():
            match = re.search(pattern, text)
            if match and key not in result:
                result[key] = match.group(1)
    return result


@REGISTRY.register("build.artifacts", "build", "Find build artifacts such as APKs, zips, dlls and libraries under the repo.",
                   raw={"limit": s_int("Maximum artifacts", minimum=1, maximum=500, default=100)}, tags=["build", "artifacts"], read_only=True)
def build_artifacts(root, args):
    suffixes = (".apk", ".aab", ".zip", ".dll", ".so", ".dylib", ".exe", ".jar", ".wasm")
    found = []
    for directory, dirs, files in os.walk(root):
        dirs[:] = [d for d in dirs if d not in {".git", ".gradle", ".gradle-user", ".cxx", "third_party", "node_modules"}]
        for name in files:
            if name.lower().endswith(suffixes):
                path = Path(directory) / name
                try:
                    stat = path.stat()
                except OSError:
                    continue
                found.append({"path": rel(root, path), "bytes": stat.st_size, "mtime": int(stat.st_mtime)})
                if len(found) >= int(args.get("limit", 100)):
                    break
        if len(found) >= int(args.get("limit", 100)):
            break
    return {"count": len(found), "artifacts": found}


@REGISTRY.register("build.log_tail", "build", "Read the last lines of a log file.",
                   raw={"path": s_string("Log file path"), "lines": s_int("Line count", minimum=1, maximum=2000, default=60)},
                   required=["path"], tags=["build", "logs"], read_only=True)
def build_log_tail(root, args):
    path = resolve(root, args["path"], must_exist=True, allow_dir=False)
    all_lines = read_text(path).splitlines()
    count = int(args.get("lines", 60))
    return {"path": rel(root, path), "total_lines": len(all_lines), "lines": all_lines[-count:]}


@REGISTRY.register("build.error_summary", "build", "Extract and group errors from any build or test log.",
                   raw={"path": s_string("Log file path"), "limit": s_int("Maximum error groups", minimum=1, maximum=200, default=40)},
                   required=["path"], tags=["build", "logs"], read_only=True)
def build_error_summary(root, args):
    path = resolve(root, args["path"], must_exist=True, allow_dir=False)
    lines = read_text(path).splitlines()
    pattern = re.compile(r"(?:\berror\b|\bFAILED\b|\bFAILURE\b|\bException\b|^\s*e: )", re.IGNORECASE)
    hits = [line.strip() for line in lines if pattern.search(line)]
    grouped = {}
    for hit in hits:
        key = re.sub(r"\d+", "N", hit)[:160]
        grouped[key] = grouped.get(key, 0) + 1
    return {"total": len(hits), "groups": [{"pattern": k, "count": v} for k, v in sorted(grouped.items(), key=lambda p: -p[1])[:int(args.get("limit", 40))]]}


@REGISTRY.register("build.test_count", "build", "Count unit tests in Kotlin, JS and Python test sources.",
                   raw={"filter": s_string("Optional path substring", default="")}, tags=["build", "tests"], read_only=True)
def build_test_count(root, args):
    rows = []
    for directory, dirs, files in os.walk(root):
        dirs[:] = [d for d in dirs if d not in {".git", "build", ".gradle", "third_party", "node_modules"}]
        for name in files:
            if not (name.endswith("Test.kt") or name.endswith("_test.py") or name.endswith(".test.js") or name.endswith(".test.ts")):
                continue
            path = Path(directory) / name
            relative = rel(root, path)
            if args.get("filter") and args["filter"] not in relative:
                continue
            text = read_text(path)
            count = len(re.findall(r"@Test\b", text)) if name.endswith(".kt") else len(re.findall(r"\b(?:def test_|it\(|test\()", text))
            rows.append({"path": relative, "tests": count})
    return {"files": len(rows), "tests": sum(row["tests"] for row in rows), "breakdown": rows}


@REGISTRY.register("build.windows_steps", "build", "Summarize steps in windows/ci_build.ps1 by function name and command.",
                   raw={}, tags=["build", "windows"], read_only=True)
def build_windows_steps(root, args):
    path = root / "windows" / "ci_build.ps1"
    if not path.exists():
        return {"exists": False, "steps": []}
    text = read_text(path)
    steps = []
    for match in re.finditer(r"^\s*(?:function\s+)?([A-Z][A-Za-z0-9_]+)\s*\{|^\s*Step\s+['\"]([^'\"]+)['\"]|^\s*Write-Host\s+['\"]([^'\"]+)['\"]", text, re.M):
        label = next((group for group in match.groups() if group), "")
        if label:
            steps.append({"label": label, "line": text.count("\n", 0, match.start()) + 1})
    return {"exists": True, "bytes": path.stat().st_size, "steps": steps[:80]}


@REGISTRY.register("build.check_suite", "build", "Run the quick repository checks and return a single pass/fail report.",
                   raw={"checks": s_array("Checks to run", items=s_string("Check"), default=["comment_check", "ui_contract_check", "remaining_contract_check", "effect_lint"]),
                        "store": s_bool("Store the result in build/mcp/cache", default=True)},
                   tags=["build", "checks"], idempotent=True)
def build_check_suite(root, args):
    results = []
    for check in args.get("checks") or []:
        if check not in CHECK_SCRIPTS:
            raise ToolError(f"check not allowlisted: {check}")
        script = root / "tools" / (check + ".py")
        if not script.exists():
            results.append({"check": check, "passed": False, "tail": ["script missing"]})
            continue
        run = run_process([sys.executable, rel(root, script)], root, timeout=300)
        tail = (run["stdout"] + run["stderr"]).strip().splitlines()[-3:]
        results.append({"check": check, "passed": run["returncode"] == 0, "returncode": run["returncode"], "tail": tail})
    report = {"passed": all(item["passed"] for item in results), "checks": results}
    if args.get("store", True):
        write_json(cache_dir(root) / "check-suite.json", {**report, "time": int(__import__("time").time())})
    return report


@REGISTRY.register("build.gradle_modules", "build", "List Gradle modules from settings.gradle.kts and their build files.",
                   raw={}, tags=["build", "gradle"], read_only=True)
def build_gradle_modules(root, args):
    settings = root / "settings.gradle.kts"
    modules = []
    if settings.exists():
        text = read_text(settings)
        for match in re.finditer(r'include\(([^)]+)\)', text):
            for item in re.findall(r'"([^"]+)"', match.group(1)):
                modules.append(item)
        for match in re.finditer(r'include\s+"([^"]+)"', text):
            modules.append(match.group(1))
    rows = []
    for module in sorted(set(modules)):
        folder = root / module.replace(":", "/")
        rows.append({"module": module, "folder": rel(root, folder) if folder.exists() else module.replace(":", "/"),
                     "has_build": (folder / "build.gradle.kts").exists() or (folder / "build.gradle").exists()})
    return {"count": len(rows), "modules": rows}


@REGISTRY.register("build.native_libs", "build", "Inventory native C/C++ source counts and CMake configuration.",
                   raw={}, tags=["build", "native"], read_only=True)
def build_native_libs(root, args):
    shared = root / "shared"
    counts = {"cpp": 0, "headers": 0, "cmake_files": 0}
    names = []
    if shared.is_dir():
        for path in shared.rglob("*"):
            if path.is_file():
                if path.suffix == ".cpp":
                    counts["cpp"] += 1
                elif path.suffix in (".h", ".hpp"):
                    counts["headers"] += 1
                elif path.name == "CMakeLists.txt":
                    counts["cmake_files"] += 1
                    names.append(rel(root, path))
    return {"counts": counts, "cmake_files": names[:20], "architecture": "Skia Graphite/Vulkan and Ganesh/GL"}


@REGISTRY.register("build.python_env", "build", "Report Python, platform and optional tool availability for the MCP host.",
                   raw={}, tags=["build", "env"], read_only=True)
def build_python_env(root, args):
    modules = {}
    for name in ("PIL", "numpy", "cv2", "skia", "yaml"):
        try:
            module = __import__(name)
            modules[name] = getattr(module, "__version__", "present")
        except Exception:
            modules[name] = None
    return {"python": sys.version.split()[0], "executable": sys.executable, "platform": platform.platform(),
            "machine": platform.machine(), "modules": modules, "cwd": str(Path.cwd())}
