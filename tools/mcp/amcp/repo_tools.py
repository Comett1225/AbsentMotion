import json
import os
import re
import time
from pathlib import Path

from .core import (REGISTRY, ToolError, cache_dir, git, list_files, read_json, read_text, rel, resolve,
                   s_array, s_bool, s_int, s_number, s_object, s_string, sha256_file, write_json)

CODE_SUFFIXES = {".kt", ".kts", ".java", ".cpp", ".cc", ".c", ".h", ".hpp", ".py", ".js", ".ts", ".tsx", ".jsx", ".sh",
                 ".ps1", ".yml", ".yaml", ".json", ".toml", ".md", ".xml", ".gradle", ".gn", ".cmake"}
LANG = {".kt": "kotlin", ".kts": "kotlin", ".java": "java", ".cpp": "cpp", ".cc": "cpp", ".c": "cpp", ".h": "cpp",
        ".hpp": "cpp", ".py": "python", ".js": "javascript", ".ts": "typescript", ".tsx": "typescript", ".jsx": "javascript",
        ".sh": "shell", ".ps1": "powershell", ".yml": "yaml", ".yaml": "yaml", ".json": "json", ".toml": "toml",
        ".md": "markdown", ".xml": "xml", ".gradle": "gradle", ".gn": "gn", ".cmake": "cmake"}
MODULES = [
    ("android", "Android app shell, manifest, resources and tests"),
    ("pc", "Desktop shell and packaging"),
    ("ios", "iOS shell and project files"),
    ("shared/kotlin", "Kotlin/Compose UI, editor, effects catalog and scene model"),
    ("shared/cpp", "C++ Skia engine, Graphite/Vulkan and Ganesh/GL backends"),
    ("shared/assets", "Effect definitions, thumbnails, fonts, help and presets"),
    ("shared/res", "Shared resources and string tables"),
    ("tools", "Developer tooling, checks and the MCP server"),
    ("windows", "Windows build and packaging scripts"),
    ("linux", "Linux build and packaging scripts"),
    ("macos", "macOS build and packaging scripts"),
    ("testdata", "Fixtures for tests and tooling"),
    ("docs", "Documentation and compatibility notes"),
    (".github", "CI workflows"),
]
SKIP_DIRS = {".git", "build", ".gradle", ".gradle-user", ".kotlin", ".idea", ".cxx", "third_party", "node_modules"}

DECL_PATTERNS = [
    ("kotlin", re.compile(r"^\s*(?:public|private|internal|open|data|sealed|abstract|value|inline|suspend|override|operator|infix|tailrec|external|expect|actual|\s)*\b(fun|class|object|interface|enum class|value class|annotation class)\s+(?:<[^>]+>\s*)?(?:[A-Za-z_][\w.<>?]*\.)?([A-Za-z_]\w*)")),
    ("cpp", re.compile(r"^\s*(?:template\s*<[^>]*>\s*)?(?:[A-Za-z_][\w:<>,\s*&~]*\s+)?([A-Za-z_]\w*(?:::[A-Za-z_]\w*)*)\s*\([^;{}]*\)\s*(?:const\s*)?(?:override\s*)?(?:\{|;)?\s*$")),
    ("cpptype", re.compile(r"^\s*(class|struct|enum(?:\s+class)?|namespace)\s+([A-Za-z_]\w*)")),
    ("python", re.compile(r"^\s*(def|class)\s+([A-Za-z_]\w*)")),
    ("js", re.compile(r"^\s*(?:export\s+)?(?:default\s+)?(?:async\s+)?(function\*?|class|const|let|var)\s+([A-Za-z_$][\w$]*)")),
]


def walk_code(root, base=".", max_files=12000):
    found = []
    for directory, dirs, files in os.walk(Path(root) / base):
        dirs[:] = [d for d in dirs if d not in SKIP_DIRS]
        for name in files:
            path = Path(directory) / name
            if path.suffix.lower() in CODE_SUFFIXES or name in ("gradlew", "CMakeLists.txt"):
                found.append(path)
                if len(found) >= max_files:
                    return found
    return found


def language_of(path):
    suffix = Path(path).suffix.lower()
    return LANG.get(suffix, "text")


def extract_symbols(path, text):
    lang = language_of(path)
    symbols = []
    lines = text.splitlines()
    for number, line in enumerate(lines, 1):
        stripped = line.strip()
        if not stripped or stripped.startswith(("//", "#", "*", "/*")):
            continue
        if lang == "kotlin":
            match = DECL_PATTERNS[0][1].match(line)
            if match:
                kind = match.group(1)
                symbols.append({"name": match.group(2), "kind": kind, "line": number})
        elif lang in ("cpp",):
            match = DECL_PATTERNS[2][1].match(line)
            if match and match.group(1) not in ("namespace",):
                symbols.append({"name": match.group(2), "kind": match.group(1), "line": number})
                continue
            match = DECL_PATTERNS[1][1].match(line)
            if match and match.group(1) not in ("if", "for", "while", "switch", "return", "catch", "sizeof", "defined"):
                name = match.group(1).split("::")[-1]
                if name and not line.strip().startswith(("if", "for", "while")):
                    symbols.append({"name": name, "kind": "function", "line": number})
        elif lang == "python":
            match = DECL_PATTERNS[3][1].match(line)
            if match:
                symbols.append({"name": match.group(2), "kind": match.group(1), "line": number})
        elif lang in ("javascript", "typescript"):
            match = DECL_PATTERNS[4][1].match(line)
            if match:
                symbols.append({"name": match.group(2), "kind": match.group(1), "line": number})
        elif lang == "java":
            match = re.match(r"^\s*(?:public|private|protected|static|final|abstract|\s)*\b(class|interface|enum|record)\s+(\w+)", line)
            if match:
                symbols.append({"name": match.group(2), "kind": match.group(1), "line": number})
            match = re.match(r"^\s*(?:public|private|protected|static|final|abstract|synchronized|native|\s)+[\w<>\[\], ?]+\s+(\w+)\s*\([^;]*\)\s*(?:throws [\w, ]+)?\{", line)
            if match:
                symbols.append({"name": match.group(1), "kind": "method", "line": number})
    return symbols


def imports_of(path, text):
    lang = language_of(path)
    found = []
    for line in text.splitlines():
        stripped = line.strip()
        if lang == "kotlin" and stripped.startswith("import "):
            found.append(stripped[7:].strip())
        elif lang == "python" and (stripped.startswith("import ") or stripped.startswith("from ")):
            found.append(stripped)
        elif lang in ("javascript", "typescript") and stripped.startswith("import "):
            found.append(stripped[:200])
        elif lang == "cpp" and stripped.startswith("#include"):
            found.append(stripped)
        elif lang == "java" and stripped.startswith("import "):
            found.append(stripped[7:].rstrip(";").strip())
    return found


def index_fingerprint(root):
    result = git(root, "rev-parse", "HEAD", timeout=20)
    return result["stdout"].strip() if result["returncode"] == 0 else ""


def build_index(root, force=False):
    root = Path(root).resolve()
    target = cache_dir(root) / "repo-index.json"
    fingerprint = index_fingerprint(root)
    if target.exists() and not force:
        data = read_json(target)
        if data.get("version") == 1 and data.get("fingerprint") == fingerprint:
            return data
    files = []
    symbols = []
    started = time.time()
    for path in walk_code(root):
        relative = rel(root, path)
        try:
            stat = path.stat()
            text = read_text(path)
        except (OSError, UnicodeError):
            continue
        file_symbols = extract_symbols(path, text)
        row = {"path": relative, "language": language_of(path), "size": stat.st_size, "mtime": int(stat.st_mtime),
               "lines": text.count("\n") + 1 if text else 0, "imports": imports_of(path, text),
               "symbols": file_symbols[:400]}
        files.append(row)
        for symbol in file_symbols:
            symbols.append({"name": symbol["name"], "kind": symbol["kind"], "line": symbol["line"], "path": relative,
                            "language": row["language"]})
    data = {"version": 1, "fingerprint": fingerprint, "built": int(time.time()), "elapsed_s": round(time.time() - started, 2),
            "files": files, "symbols": symbols}
    write_json(target, data)
    return data


def load_index(root, refresh=False):
    if refresh:
        return build_index(root, force=True)
    target = cache_dir(root) / "repo-index.json"
    if not target.exists():
        return build_index(root, force=True)
    data = read_json(target)
    if data.get("version") != 1 or data.get("fingerprint") != index_fingerprint(root):
        return build_index(root, force=True)
    return data


def module_of_path(relative):
    normalized = relative.replace("\\", "/")
    for prefix, description in MODULES:
        if normalized == prefix or normalized.startswith(prefix + "/"):
            return {"module": prefix, "description": description}
    top = normalized.split("/")[0] if "/" in normalized else "."
    return {"module": top, "description": "top-level files"}


@REGISTRY.register("repo.root", "repo", "Show the repository root, git state and top-level layout.",
                   raw={"verbose": s_bool("Include tracked file count and branch", default=False)},
                   tags=["repo", "info"], read_only=True)
def repo_root(root, args):
    result = {"root": str(root), "exists": root.exists()}
    head = git(root, "rev-parse", "--short", "HEAD")
    branch = git(root, "branch", "--show-current")
    result["head"] = head["stdout"].strip() if head["returncode"] == 0 else ""
    result["branch"] = branch["stdout"].strip() if branch["returncode"] == 0 else ""
    if args.get("verbose"):
        files = git(root, "ls-files")
        result["tracked_files"] = len(files["stdout"].splitlines()) if files["returncode"] == 0 else 0
        result["top_level"] = sorted(item.name for item in root.iterdir() if not item.name.startswith(".git"))
    return result


@REGISTRY.register("repo.list_files", "repo", "List repository files matching a glob under a base path.",
                   raw={"base": s_string("Directory relative to the repo root", default="."),
                        "pattern": s_string("Glob pattern", default="*"),
                        "recursive": s_bool("Walk subdirectories", default=True),
                        "limit": s_int("Maximum number of files", minimum=1, maximum=5000, default=200)},
                   tags=["repo", "search"], read_only=True)
def repo_list_files(root, args):
    files = list_files(root, args.get("base", "."), args.get("pattern", "*"), args.get("recursive", True),
                       int(args.get("limit", 200)))
    items = []
    for path in files:
        stat = path.stat()
        items.append({"path": rel(root, path), "size": stat.st_size})
    return {"count": len(items), "files": items}


@REGISTRY.register("repo.read_text", "repo", "Read a text file with line numbers and an optional range.",
                   raw={"path": s_string("File path relative to the repo root"),
                        "offset": s_int("1-based first line", minimum=1, default=1),
                        "limit": s_int("Maximum lines to return", minimum=1, maximum=2000, default=200)},
                   required=["path"], tags=["repo", "read"], read_only=True)
def repo_read_text(root, args):
    path = resolve(root, args["path"], must_exist=True, allow_dir=False)
    text = read_text(path)
    lines = text.splitlines()
    offset = int(args.get("offset", 1))
    limit = int(args.get("limit", 200))
    chunk = lines[offset - 1:offset - 1 + limit]
    return {"path": rel(root, path), "total_lines": len(lines), "offset": offset,
            "lines": [{"line": offset + i, "text": line} for i, line in enumerate(chunk)], "text": "\n".join(chunk)}


@REGISTRY.register("repo.write_text", "repo", "Write a UTF-8 text file inside the repository; no-op when unchanged.",
                   raw={"path": s_string("File path relative to the repo root"),
                        "content": s_string("Full file content")},
                   required=["path", "content"], tags=["repo", "write"], idempotent=True)
def repo_write_text(root, args):
    path = resolve(root, args["path"])
    if path.exists() and path.is_dir():
        raise ToolError(f"path is a directory: {args['path']}")
    content = args["content"]
    changed = not path.exists() or read_text(path) != content
    if changed:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")
    return {"path": rel(root, path), "changed": changed, "bytes": len(content.encode("utf-8"))}


@REGISTRY.register("repo.apply_patch", "repo", "Apply exact string replacements to a file; fails if an old string is missing or ambiguous.",
                   raw={"path": s_string("File to patch"),
                        "edits": {"type": "array", "description": "Replacements applied in order", "items": {
                            "type": "object", "properties": {"old": s_string("Exact text to find"),
                                                             "new": s_string("Replacement text"),
                                                             "all": s_bool("Replace every occurrence", default=False)},
                            "required": ["old", "new"], "additionalProperties": False}}},
                   required=["path", "edits"], tags=["repo", "write"], idempotent=False)
def repo_apply_patch(root, args):
    path = resolve(root, args["path"], must_exist=True, allow_dir=False)
    text = read_text(path)
    applied = 0
    for edit in args["edits"]:
        old = edit["old"]
        new = edit["new"]
        count = text.count(old)
        if count == 0:
            raise ToolError(f"old text not found in {args['path']}")
        if count > 1 and not edit.get("all"):
            raise ToolError(f"old text matched {count} places in {args['path']}")
        text = text.replace(old, new) if edit.get("all") else text.replace(old, new, 1)
        applied += 1
    path.write_text(text, encoding="utf-8")
    return {"path": rel(root, path), "applied": applied, "lines": text.count("\n") + 1}


@REGISTRY.register("repo.search_text", "repo", "Search tracked and untracked files with a regular expression.",
                   raw={"query": s_string("Regular expression"),
                        "path": s_string("Subdirectory or file to search", default="."),
                        "include": s_string("Optional suffix filter, e.g. .kt", default=""),
                        "limit": s_int("Maximum matches", minimum=1, maximum=500, default=50),
                        "case_sensitive": s_bool("Match case", default=True)},
                   required=["query"], tags=["repo", "search"], read_only=True)
def repo_search_text(root, args):
    flags = 0 if args.get("case_sensitive", True) else re.IGNORECASE
    try:
        pattern = re.compile(args["query"], flags)
    except re.error as error:
        raise ToolError(f"invalid regex: {error}")
    base = resolve(root, args.get("path", "."), must_exist=True)
    suffix = args.get("include", "")
    files = [base] if base.is_file() else list_files(root, rel(root, base), "*", True, 8000)
    matches = []
    limit = int(args.get("limit", 50))
    for path in files:
        if suffix and not path.name.endswith(suffix):
            continue
        if path.suffix.lower() in {".png", ".jpg", ".jpeg", ".webp", ".zip", ".wasm", ".ttf", ".woff2", ".apk", ".so", ".dll", ".exe"}:
            continue
        try:
            text = read_text(path)
        except OSError:
            continue
        for number, line in enumerate(text.splitlines(), 1):
            if pattern.search(line):
                matches.append({"path": rel(root, path), "line": number, "text": line[:300]})
                if len(matches) >= limit:
                    return {"count": len(matches), "truncated": True, "matches": matches}
    return {"count": len(matches), "truncated": False, "matches": matches}


@REGISTRY.register("repo.search_symbol", "repo", "Find symbol declarations whose name matches a substring or regex.",
                   raw={"query": s_string("Symbol name or regex"),
                        "kind": s_string("Optional declaration kind filter", default=""),
                        "limit": s_int("Maximum results", minimum=1, maximum=300, default=40),
                        "refresh": s_bool("Rebuild the index first", default=False)},
                   required=["query"], tags=["repo", "symbols"], read_only=True)
def repo_search_symbol(root, args):
    data = load_index(root, bool(args.get("refresh")))
    try:
        pattern = re.compile(args["query"])
    except re.error:
        pattern = re.compile(re.escape(args["query"]))
    kind = args.get("kind", "")
    found = [item for item in data["symbols"] if pattern.search(item["name"]) and (not kind or item["kind"] == kind)]
    return {"count": len(found), "symbols": found[:int(args.get("limit", 40))]}


@REGISTRY.register("repo.index_build", "repo", "Build or rebuild the repository file and symbol index in build/mcp/cache.",
                   raw={"force": s_bool("Ignore any cached index", default=True)},
                   tags=["repo", "index"], idempotent=True)
def repo_index_build(root, args):
    data = build_index(root, force=bool(args.get("force", True)))
    return {"version": data["version"], "files": len(data["files"]), "symbols": len(data["symbols"]),
            "elapsed_s": data["elapsed_s"], "cache": rel(root, cache_dir(root) / "repo-index.json")}


@REGISTRY.register("repo.index_status", "repo", "Report whether the cached repository index exists and how fresh it is.",
                   raw={}, tags=["repo", "index"], read_only=True)
def repo_index_status(root, args):
    target = cache_dir(root) / "repo-index.json"
    if not target.exists():
        return {"exists": False}
    data = read_json(target)
    return {"exists": True, "version": data.get("version"), "files": len(data.get("files", [])),
            "symbols": len(data.get("symbols", [])), "built": data.get("built"), "age_s": int(time.time() - data.get("built", 0))}


@REGISTRY.register("repo.symbol_index", "repo", "List symbols filtered by language, kind and path prefix.",
                   raw={"language": s_string("Language filter", default=""),
                        "kind": s_string("Kind filter", default=""),
                        "prefix": s_string("Path prefix filter", default=""),
                        "limit": s_int("Maximum symbols", minimum=1, maximum=1000, default=100)},
                   tags=["repo", "symbols"], read_only=True)
def repo_symbol_index(root, args):
    data = load_index(root)
    found = []
    for item in data["symbols"]:
        if args.get("language") and item["language"] != args["language"]:
            continue
        if args.get("kind") and item["kind"] != args["kind"]:
            continue
        if args.get("prefix") and not item["path"].startswith(args["prefix"]):
            continue
        found.append(item)
        if len(found) >= int(args.get("limit", 100)):
            break
    return {"count": len(found), "total_indexed": len(data["symbols"]), "symbols": found}


@REGISTRY.register("repo.definitions", "repo", "Find exact definition sites for a symbol name.",
                   raw={"name": s_string("Exact symbol name"),
                        "refresh": s_bool("Rebuild the index first", default=False)},
                   required=["name"], tags=["repo", "symbols"], read_only=True)
def repo_definitions(root, args):
    data = load_index(root, bool(args.get("refresh")))
    found = [item for item in data["symbols"] if item["name"] == args["name"]]
    return {"name": args["name"], "count": len(found), "definitions": found}


@REGISTRY.register("repo.references", "repo", "Find word-boundary occurrences of a symbol outside its definition line.",
                   raw={"name": s_string("Symbol name"),
                        "limit": s_int("Maximum references", minimum=1, maximum=500, default=60),
                        "exclude_definition": s_bool("Skip lines declared as this symbol", default=True)},
                   required=["name"], tags=["repo", "symbols"], read_only=True)
def repo_references(root, args):
    name = args["name"]
    if not re.match(r"^[A-Za-z_][\w$]*$", name):
        raise ToolError("symbol name must be an identifier")
    pattern = re.compile(r"\b" + re.escape(name) + r"\b")
    defs = {(item["path"], item["line"]) for item in load_index(root)["symbols"] if item["name"] == name}
    found = []
    for path in walk_code(root):
        suffix = path.suffix.lower()
        if suffix not in {".kt", ".kts", ".java", ".cpp", ".cc", ".c", ".h", ".hpp", ".py", ".js", ".ts", ".tsx"}:
            continue
        relative = rel(root, path)
        try:
            text = read_text(path)
        except OSError:
            continue
        for number, line in enumerate(text.splitlines(), 1):
            if not pattern.search(line):
                continue
            if args.get("exclude_definition", True) and (relative, number) in defs:
                continue
            found.append({"path": relative, "line": number, "text": line.strip()[:240]})
            if len(found) >= int(args.get("limit", 60)):
                return {"name": name, "count": len(found), "truncated": True, "references": found}
    return {"name": name, "count": len(found), "truncated": False, "references": found}


@REGISTRY.register("repo.call_graph", "repo", "Approximate callers and callees of a function using identifier analysis.",
                   raw={"name": s_string("Function or symbol name"),
                        "direction": s_string("callers, callees or both", enum=["callers", "callees", "both"], default="both"),
                        "limit": s_int("Maximum edges", minimum=1, maximum=200, default=40)},
                   required=["name"], tags=["repo", "symbols"], read_only=True)
def repo_call_graph(root, args):
    name = args["name"]
    if not re.match(r"^[A-Za-z_][\w$]*$", name):
        raise ToolError("symbol must be an identifier")
    data = load_index(root)
    by_file = {}
    for item in data["symbols"]:
        by_file.setdefault(item["path"], []).append(item)
    defs = [item for item in data["symbols"] if item["name"] == name]
    callers = []
    callees = set()
    for definition in defs:
        path = root / definition["path"]
        lines = read_text(path).splitlines()
        start = definition["line"] - 1
        end = len(lines)
        for other in by_file.get(definition["path"], []):
            if other["line"] > definition["line"] and other["kind"] in ("function", "fun", "method", "def"):
                end = min(end, other["line"] - 1)
        block = "\n".join(lines[start:end])
        known = {item["name"] for item in by_file.get(definition["path"], [])}
        for token in re.findall(r"\b([A-Za-z_]\w*)\s*\(", block):
            if token != name and token in known:
                callees.add(token)
    if args.get("direction", "both") in ("callers", "both"):
        for path in walk_code(root):
            if path.suffix.lower() not in {".kt", ".kts", ".java", ".cpp", ".cc", ".c", ".h", ".hpp", ".py", ".js", ".ts", ".tsx"}:
                continue
            relative = rel(root, path)
            symbols = by_file.get(relative, [])
            lines = read_text(path).splitlines()
            for number, line in enumerate(lines, 1):
                if re.search(r"\b" + re.escape(name) + r"\b\s*\(", line) and not re.search(r"\b(fun|function|def|class|struct)\b[^(]*\b" + re.escape(name) + r"\b", line):
                    owner = None
                    for symbol in symbols:
                        if symbol["line"] <= number and symbol["kind"] in ("function", "fun", "method", "def"):
                            owner = symbol["name"]
                    callers.append({"path": relative, "line": number, "caller": owner, "text": line.strip()[:200]})
                    if len(callers) >= int(args.get("limit", 40)):
                        break
            if len(callers) >= int(args.get("limit", 40)):
                break
    return {"name": name, "definitions": defs, "callers": callers if args.get("direction", "both") != "callees" else [],
            "callees": sorted(callees)[:int(args.get("limit", 40))] if args.get("direction", "both") != "callers" else []}


@REGISTRY.register("repo.module_of", "repo", "Map a repository path to its owning module.",
                   raw={"path": s_string("Path relative to the repo root")}, required=["path"],
                   tags=["repo", "ownership"], read_only=True)
def repo_module_of(root, args):
    target = resolve(root, args["path"])
    relative = rel(root, target)
    info = module_of_path(relative)
    info["path"] = relative
    return info


@REGISTRY.register("repo.modules", "repo", "List modules with file counts and total bytes.",
                   raw={"refresh": s_bool("Refresh the cached index", default=False)},
                   tags=["repo", "ownership"], read_only=True)
def repo_modules(root, args):
    data = load_index(root, bool(args.get("refresh")))
    stats = {}
    for item in data["files"]:
        module = module_of_path(item["path"])["module"]
        bucket = stats.setdefault(module, {"module": module, "files": 0, "bytes": 0, "languages": {}})
        bucket["files"] += 1
        bucket["bytes"] += item["size"]
        bucket["languages"][item["language"]] = bucket["languages"].get(item["language"], 0) + 1
    known = [{"module": prefix, "description": description} for prefix, description in MODULES]
    for item in known:
        item.update(stats.pop(item["module"], {"files": 0, "bytes": 0, "languages": {}}))
    return {"modules": known, "other": sorted(stats.values(), key=lambda x: -x["files"])[:20]}


@REGISTRY.register("repo.owners", "repo", "Return the ownership table or resolve owners for a set of paths.",
                   raw={"paths": s_array("Optional list of paths to map", items=s_string("Path")), "refresh": s_bool("Refresh index", default=False)},
                   tags=["repo", "ownership"], read_only=True)
def repo_owners(root, args):
    owners = [{"prefix": prefix, "description": description} for prefix, description in MODULES]
    if not args.get("paths"):
        return {"owners": owners}
    data = load_index(root, bool(args.get("refresh")))
    sizes = {item["path"]: item["size"] for item in data["files"]}
    mapped = []
    for path in args["paths"]:
        target = resolve(root, path)
        relative = rel(root, target)
        info = module_of_path(relative)
        mapped.append({"path": relative, "module": info["module"], "description": info["description"],
                       "exists": target.exists(), "size": sizes.get(relative)})
    return {"paths": mapped}


@REGISTRY.register("repo.tree", "repo", "Print a directory tree up to a depth limit.",
                   raw={"base": s_string("Directory relative to the repo root", default="."),
                        "depth": s_int("Maximum depth", minimum=1, maximum=6, default=2),
                        "limit": s_int("Maximum entries", minimum=1, maximum=1000, default=200)},
                   tags=["repo", "info"], read_only=True)
def repo_tree(root, args):
    start = resolve(root, args.get("base", "."), must_exist=True)
    if not start.is_dir():
        raise ToolError(f"not a directory: {args.get('base', '.')}")
    depth = int(args.get("depth", 2))
    limit = int(args.get("limit", 200))
    entries = []

    def walk(directory, level):
        if level > depth or len(entries) >= limit:
            return
        for child in sorted(directory.iterdir(), key=lambda p: (p.is_file(), p.name.lower())):
            if child.name in SKIP_DIRS or child.name == ".git":
                continue
            entries.append({"path": rel(root, child), "type": "dir" if child.is_dir() else "file", "depth": level})
            if len(entries) >= limit:
                return
            if child.is_dir():
                walk(child, level + 1)

    walk(start, 1)
    return {"base": rel(root, start), "count": len(entries), "entries": entries}


@REGISTRY.register("repo.file_info", "repo", "Return size, language, hash and line count for a file.",
                   raw={"path": s_string("File path relative to the repo root")}, required=["path"],
                   tags=["repo", "info"], read_only=True)
def repo_file_info(root, args):
    path = resolve(root, args["path"], must_exist=True, allow_dir=False)
    text = ""
    if path.suffix.lower() in CODE_SUFFIXES or path.stat().st_size < 2_000_000:
        try:
            text = read_text(path)
        except OSError:
            text = ""
    return {"path": rel(root, path), "size": path.stat().st_size, "language": language_of(path),
            "sha256": sha256_file(path), "lines": text.count("\n") + 1 if text else 0,
            "module": module_of_path(rel(root, path))["module"]}


@REGISTRY.register("repo.diff", "repo", "Show working tree status and a diff stat.",
                   raw={"stat_only": s_bool("Skip the unified diff body", default=True), "path": s_string("Optional path filter", default="")},
                   tags=["repo", "git"], read_only=True)
def repo_diff(root, args):
    status = git(root, "status", "--porcelain")
    result = {"status": [line for line in status["stdout"].splitlines() if line.strip()]}
    name_args = ["diff", "--stat"] + (["--", args["path"]] if args.get("path") else [])
    stat = git(root, *name_args)
    result["stat"] = stat["stdout"]
    if not args.get("stat_only", True):
        body_args = ["diff"] + (["--", args["path"]] if args.get("path") else [])
        result["diff"] = git(root, *body_args)["stdout"][:20000]
    return result


@REGISTRY.register("repo.log", "repo", "Show recent git commits.",
                   raw={"count": s_int("Number of commits", minimum=1, maximum=100, default=10),
                        "path": s_string("Optional path filter", default="")},
                   tags=["repo", "git"], read_only=True)
def repo_log(root, args):
    command = ["log", f"-{int(args.get('count', 10))}", "--pretty=format:%h%x09%an%x09%ad%x09%s", "--date=short"]
    if args.get("path"):
        command += ["--", args["path"]]
    result = git(root, *command)
    rows = []
    for line in result["stdout"].splitlines():
        parts = line.split("\t")
        if len(parts) == 4:
            rows.append({"hash": parts[0], "author": parts[1], "date": parts[2], "subject": parts[3]})
    return {"count": len(rows), "commits": rows}


@REGISTRY.register("repo.status", "repo", "Structured git status with changed, modified and untracked files.",
                   raw={}, tags=["repo", "git"], read_only=True)
def repo_status(root, args):
    result = git(root, "status", "--porcelain=v1", "-b")
    branch = ""
    changes = []
    for line in result["stdout"].splitlines():
        if line.startswith("## "):
            branch = line[3:]
        elif line.strip():
            changes.append({"status": line[:2], "path": line[3:]})
    return {"branch": branch, "clean": not changes, "changes": changes}


@REGISTRY.register("repo.dependencies", "repo", "List imports or includes of a source file, optionally grouped.",
                   raw={"path": s_string("Source file path"), "group": s_bool("Group by first package segment", default=True)},
                   required=["path"], tags=["repo", "symbols"], read_only=True)
def repo_dependencies(root, args):
    path = resolve(root, args["path"], must_exist=True, allow_dir=False)
    imports = imports_of(path, read_text(path))
    if args.get("group", True):
        grouped = {}
        for item in imports:
            key = item.split()[1].split(".")[0].split("/")[0] if len(item.split()) > 1 else item
            grouped.setdefault(key, []).append(item)
        return {"path": rel(root, path), "count": len(imports), "groups": grouped}
    return {"path": rel(root, path), "count": len(imports), "imports": imports}


@REGISTRY.register("repo.markers", "repo", "Scan source files for marker text such as TODO, FIXME or placeholder stubs.",
                   raw={"markers": s_array("Marker tokens", items=s_string("Token"), default=["TODO", "FIXME", "XXX", "HACK"]),
                        "path": s_string("Subdirectory to scan", default="."),
                        "limit": s_int("Maximum hits", minimum=1, maximum=500, default=100)},
                   tags=["repo", "search"], read_only=True)
def repo_markers(root, args):
    base = resolve(root, args.get("path", "."), must_exist=True)
    tokens = args.get("markers") or ["TODO", "FIXME", "XXX", "HACK"]
    pattern = re.compile(r"\b(" + "|".join(re.escape(token) for token in tokens) + r")\b")
    files = [base] if base.is_file() else list_files(root, rel(root, base), "*", True, 9000)
    hits = []
    for path in files:
        if path.suffix.lower() not in {".kt", ".kts", ".java", ".cpp", ".cc", ".c", ".h", ".hpp", ".py", ".js", ".ts", ".tsx", ".json", ".xml"}:
            continue
        if "assets/effects" in path.as_posix() and path.suffix == ".json":
            continue
        try:
            text = read_text(path)
        except OSError:
            continue
        for number, line in enumerate(text.splitlines(), 1):
            match = pattern.search(line)
            if match:
                hits.append({"path": rel(root, path), "line": number, "marker": match.group(1), "text": line.strip()[:200]})
                if len(hits) >= int(args.get("limit", 100)):
                    return {"count": len(hits), "truncated": True, "hits": hits}
    return {"count": len(hits), "truncated": False, "hits": hits}


@REGISTRY.register("repo.capabilities_summary", "repo", "Summarize the repository by extension, language and size.",
                   raw={"refresh": s_bool("Refresh index", default=False)}, tags=["repo", "stats"], read_only=True)
def repo_capabilities_summary(root, args):
    data = load_index(root, bool(args.get("refresh")))
    by_language = {}
    total_bytes = 0
    for item in data["files"]:
        bucket = by_language.setdefault(item["language"], {"files": 0, "bytes": 0, "lines": 0, "symbols": 0})
        bucket["files"] += 1
        bucket["bytes"] += item["size"]
        bucket["lines"] += item["lines"]
        bucket["symbols"] += len(item["symbols"])
        total_bytes += item["size"]
    return {"files": len(data["files"]), "symbols": len(data["symbols"]), "bytes": total_bytes,
            "languages": dict(sorted(by_language.items(), key=lambda pair: -pair[1]["files"]))}


@REGISTRY.register("repo.checksum", "repo", "Compute SHA-256 checksums for files or a directory listing.",
                   raw={"path": s_string("File or directory"),
                        "pattern": s_string("Glob pattern for directories", default="*")},
                   required=["path"], tags=["repo", "info"], read_only=True)
def repo_checksum(root, args):
    target = resolve(root, args["path"], must_exist=True)
    if target.is_file():
        return {"path": rel(root, target), "sha256": sha256_file(target), "files": []}
    files = list_files(root, rel(root, target), args.get("pattern", "*"), True, 2000)
    rows = [{"path": rel(root, path), "sha256": sha256_file(path), "size": path.stat().st_size} for path in files]
    return {"path": rel(root, target), "count": len(rows), "files": rows}


@REGISTRY.register("repo.symbol_at", "repo", "Find the enclosing symbol at a file and line.",
                   raw={"path": s_string("File path"), "line": s_int("1-based line number", minimum=1)},
                   required=["path", "line"], tags=["repo", "symbols"], read_only=True)
def repo_symbol_at(root, args):
    path = resolve(root, args["path"], must_exist=True, allow_dir=False)
    relative = rel(root, path)
    data = load_index(root)
    symbols = [item for item in data["symbols"] if item["path"] == relative and item["line"] <= int(args["line"])]
    symbol = max(symbols, key=lambda item: item["line"]) if symbols else None
    return {"path": relative, "line": int(args["line"]), "symbol": symbol}
