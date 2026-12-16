import json
import re
import zipfile
from pathlib import Path
from xml.etree import ElementTree as ET

from .core import REGISTRY, ToolError, git, list_files, read_json, read_text, rel, resolve, s_array, s_bool, s_int, s_number, s_object, s_string, work_dir
from .effects_lib import load_all

DECL = {
    ".kt": re.compile(r"(?m)^\s*(?:@\w+\s+)*(?:public |private |internal |open |abstract |sealed |data |enum class |fun |class |object |interface )\s*(?:fun\s+)?([A-Za-z_]\w*)"),
    ".py": re.compile(r"(?m)^\s*(?:def|class)\s+([A-Za-z_]\w*)"),
    ".cpp": re.compile(r"(?m)^\s*(?:class|struct)\s+([A-Za-z_]\w*)"),
}


@REGISTRY.register("search.everything", "search", "One query across repo text, docs, effect names and recipes.",
                   properties={"query": s_string("Needle"), "max_per_source": s_int("Count", minimum=1, maximum=100, default=10)},
                   required=["query"], read_only=True, tags=["search"])
def search_everything(root, args):
    needle = args["query"].lower()
    max_each = args.get("max_per_source", 10)
    sources = {}
    from .core import list_files
    hits = []
    for f in list_files(root, ".", "*.md", max_results=800):
        text = read_text(f)
        for i, line in enumerate(text.splitlines()):
            if needle in line.lower():
                hits.append({"path": rel(root, f), "line": i + 1, "text": line.strip()[:200]})
                if len(hits) >= max_each:
                    break
        if len(hits) >= max_each:
            break
    sources["docs"] = hits
    effect_hits = []
    from .effects_lib import load_all
    for key, row in load_all(root).get("rows", {}).items():
        if needle in key.lower() or needle in str(row.get("name", "")).lower() or needle in str(row.get("description", "")).lower():
            effect_hits.append({"key": key, "name": row.get("name"), "category": row.get("category")})
        if len(effect_hits) >= max_each:
            break
    sources["effects"] = effect_hits
    code_hits = []
    for f in list_files(root, "shared/kotlin", "*.kt", max_results=1500):
        text = read_text(f)
        for i, line in enumerate(text.splitlines()):
            if needle in line.lower():
                code_hits.append({"path": rel(root, f), "line": i + 1})
                if len(code_hits) >= max_each:
                    break
        if len(code_hits) >= max_each:
            break
    sources["code"] = code_hits
    return {"query": args["query"], "sources": {k: len(v) for k, v in sources.items()}, "results": sources}


@REGISTRY.register("search.files_by_name", "search", "Find repo files whose name contains a substring.",
                   properties={"needle": s_string("Name substring"), "glob": s_string("Value", default="*"), "max": s_int("Count", minimum=1, maximum=200, default=50)},
                   required=["needle"], read_only=True, tags=["search"])
def search_files_by_name(root, args):
    from .core import list_files
    out = []
    for f in list_files(root, ".", args.get("glob") or "*", max_results=6000):
        if args["needle"].lower() in f.name.lower():
            out.append({"path": rel(root, f), "bytes": f.stat().st_size})
        if len(out) >= args.get("max", 50):
            break
    return {"count": len(out), "files": out}


@REGISTRY.register("search.symbols", "search", "Search declarations (fun/class/def/struct) by name across code.",
                   properties={"name": s_string("Symbol substring"), "ext": s_array("Extensions", default=[".kt", ".py", ".cpp", ".h"])},
                   required=["name"], read_only=True, tags=["search"])
def search_symbols(root, args):
    exts = set(args.get("ext") or [".kt", ".py", ".cpp", ".h"])
    matches = []
    for f in Path(root).rglob("*"):
        if not f.is_file() or f.suffix not in exts or ".git" in f.parts or "build" in f.parts:
            continue
        pattern = DECL.get(f.suffix) or DECL[".kt"]
        text = read_text(f)
        for m in pattern.finditer(text):
            if args["name"].lower() in m.group(1).lower():
                matches.append({"symbol": m.group(1), "file": rel(root, f), "line": text[:m.start()].count("\n") + 1})
                if len(matches) >= 100:
                    return {"count": len(matches), "matches": matches}
    return {"count": len(matches), "matches": matches}


@REGISTRY.register("repo.git_head", "repo", "Current HEAD hash, branch and upstream.",
                   read_only=True, tags=["repo", "git"])
def repo_git_head(root, args):
    head = git(root, "rev-parse", "HEAD")["stdout"].strip()
    branch = git(root, "rev-parse", "--abbrev-ref", "HEAD")["stdout"].strip()
    upstream = git(root, "rev-parse", "--abbrev-ref", "--symbolic-full-name", "@{upstream}")
    return {"head": head, "short": head[:9], "branch": branch,
            "upstream": upstream["stdout"].strip() if upstream["returncode"] == 0 else None}


@REGISTRY.register("repo.git_remote_list", "repo", "Configured git remotes with urls.",
                   read_only=True, tags=["repo", "git"])
def repo_git_remote_list(root, args):
    raw = git(root, "remote", "-v")["stdout"]
    remotes = {}
    for line in raw.splitlines():
        name, _, url = line.partition("\t")
        if name:
            remotes.setdefault(name.strip(), []).append(url.split(" ")[0].strip())
    return {"remotes": remotes}


@REGISTRY.register("repo.git_fetch", "repo", "Fetch a remote (or --all) into local refs.",
                   properties={"remote": s_string("Value", default="origin"), "all": s_bool("Flag", default=False)},
                   idempotent=False, tags=["repo", "git"])
def repo_git_fetch(root, args):
    cmd = ["fetch", "--all"] if args.get("all") else ["fetch", args.get("remote") or "origin"]
    result = git(root, *cmd, timeout=180)
    if result["returncode"] != 0:
        raise ToolError(f"fetch failed: {result['stderr'].strip()[:300]}")
    return {"fetched": "all" if args.get("all") else args.get("remote") or "origin", "output": result["stdout"].strip()[-500:]}


@REGISTRY.register("repo.git_pull", "repo", "Pull the current branch with fast-forward only.",
                   idempotent=False, tags=["repo", "git"])
def repo_git_pull(root, args):
    result = git(root, "pull", "--ff-only", timeout=180)
    if result["returncode"] != 0:
        raise ToolError(f"pull failed: {(result['stderr'] or result['stdout']).strip()[:300]}")
    return {"output": (result["stdout"] + result["stderr"]).strip()[-600:]}


@REGISTRY.register("repo.git_checkout", "repo", "Switch branches or detach to a ref.",
                   properties={"ref": s_string("Branch or hash"), "create": s_bool("Use -c to create", default=False)},
                   required=["ref"], idempotent=False, tags=["repo", "git"])
def repo_git_checkout(root, args):
    cmd = ["switch"]
    if args.get("create"):
        cmd.append("-c")
    cmd.append(args["ref"])
    result = git(root, *cmd)
    if result["returncode"] != 0:
        raise ToolError(f"checkout failed: {result['stderr'].strip()[:300]}")
    return {"ref": args["ref"], "output": result["stdout"].strip()[-300:]}


@REGISTRY.register("repo.git_restore", "repo", "Discard working-tree changes for paths (destructive).",
                   properties={"paths": s_array("Paths, empty = all"), "hard": s_bool("Also unstage", default=False)},
                   idempotent=False, tags=["repo", "git"])
def repo_git_restore(root, args):
    if args.get("hard"):
        git(root, "reset", "--hard")
    cmd = ["restore"]
    if args.get("hard"):
        cmd.append("--staged")
    if args.get("paths"):
        cmd += ["--"] + args["paths"]
    else:
        cmd += ["--", "."]
    result = git(root, *cmd)
    if result["returncode"] != 0:
        raise ToolError(f"restore failed: {result['stderr'].strip()[:300]}")
    return {"restored": args.get("paths") or ["."]}


@REGISTRY.register("repo.git_clean_list", "repo", "List untracked files clean would remove (dry-run).",
                   properties={"include_dirs": s_bool("Flag", default=True)}, read_only=True, tags=["repo", "git"])
def repo_git_clean_list(root, args):
    cmd = ["clean", "-nd"]
    if args.get("include_dirs", True):
        cmd.append("-d")
    raw = git(root, *cmd)["stdout"]
    return {"would_remove": [line.replace("Would remove ", "").strip() for line in raw.splitlines() if line.strip()]}


@REGISTRY.register("repo.commit_lint", "repo", "Check a commit message against conventional prefixes used in this repo.",
                   properties={"message": s_string("Commit message")}, required=["message"], read_only=True, tags=["repo"])
def repo_commit_lint(root, args):
    allowed = ["Optimization", "MCP", "Fix", "Feature", "Docs", "CI", "Effects", "Timeline", "Release", "Build",
               "Graph editor", "3D", "Audio", "Export", "Merge", "Lint", "Tests", "Tools"]
    subject = args["message"].split("\n")[0].strip()
    prefix = subject.split(":")[0].strip() if ":" in subject else ""
    return {"subject": subject, "prefix": prefix, "allowed_prefix": prefix in allowed,
            "length": len(subject), "too_long": len(subject) > 72}


@REGISTRY.register("repo.pr_draft", "repo", "Draft a PR body from the diff against a base ref.",
                   properties={"base": s_string("Value", default="origin/main"), "title": s_string("Value", default=None)},
                   read_only=True, tags=["repo", "git"])
def repo_pr_draft(root, args):
    base = args.get("base") or "origin/main"
    stat = git(root, "diff", "--stat", base, "HEAD")["stdout"]
    files = [line.split("|")[0].strip() for line in stat.splitlines() if "|" in line]
    raw = git(root, "log", "--oneline", f"{base}..HEAD")
    commits = [line for line in raw["stdout"].splitlines() if line.strip()]
    title = args.get("title") or (commits[0].split(" ", 1)[1] if commits else "MCP updates")
    body = ["## Summary", "", f"- {len(files)} files changed, {len(commits)} commits", "",
            "## Commits", ""] + [f"- {c}" for c in commits[:20]] + ["", "## Files", ""] + [f"- {f}" for f in files[:40]]
    return {"title": title, "body": "\n".join(body), "files": len(files), "commits": len(commits)}


@REGISTRY.register("repo.review_checklist", "repo", "Auto review checklist for the current diff.",
                   properties={"base": s_string("Value", default="origin/main")}, read_only=True, tags=["repo"])
def repo_review_checklist(root, args):
    base = args.get("base") or "origin/main"
    raw = git(root, "diff", "--name-only", base, "HEAD")
    changed = [line for line in raw["stdout"].splitlines() if line.strip()]
    checks = []
    for path in changed[:200]:
        if path.endswith(".py"):
            checks.append({"path": path, "check": "python zero-comment policy (tools/comment_check.py)"})
        elif path.endswith(".kt"):
            checks.append({"path": path, "check": "compile + unit tests via CI"})
        elif path.endswith(".json"):
            checks.append({"path": path, "check": "json validity + effect_lint if assets/effects"})
    return {"changed": len(changed), "checks": checks[:60]}


@REGISTRY.register("docs.glossary", "docs", "Extract **bold terms** with following definitions from docs.",
                   properties={"path": s_string("Doc file or dir", default="docs")}, required=None, read_only=True, tags=["docs"])
def docs_glossary(root, args):
    base = resolve(root, args.get("path") or "docs", must_exist=True)
    files = [base] if base.is_file() else [f for f in base.rglob("*.md") if f.is_file()][:60]
    terms = {}
    for f in files:
        for m in re.finditer(r"\*\*([A-Z][^*\n]{2,60})\*\*\s*[:\-–]\s*([^\n]{0,160})", read_text(f)):
            terms.setdefault(m.group(1).strip(), []).append({"file": rel(root, f), "definition": m.group(2).strip()})
    return {"terms": len(terms), "glossary": {k: v[0] for k, v in list(terms.items())[:60]}}


@REGISTRY.register("docs.numbering_check", "docs", "Verify numbered lists are monotonic in a markdown file.",
                   properties={"path": s_string("Markdown file")}, required=["path"], read_only=True, tags=["docs"])
def docs_numbering_check(root, args):
    text = read_text(resolve(root, args["path"], must_exist=True, allow_dir=False))
    issues = []
    expected = 1
    for i, line in enumerate(text.splitlines()):
        m = re.match(r"^\s*(\d+)\.\s", line)
        if m:
            value = int(m.group(1))
            if value != expected:
                issues.append({"line": i + 1, "expected": expected, "found": value, "text": line.strip()[:80]})
            expected = value + 1
        elif not line.strip():
            expected = 1
    return {"issues": issues, "count": len(issues), "clean": not issues}


@REGISTRY.register("text.whitespace_scan", "text", "Files with trailing whitespace or tabs in indentation.",
                   properties={"path": s_string("Value", default="."), "glob": s_string("Value", default="*.kt"), "max": s_int("Count", minimum=1, maximum=200, default=60)},
                   required=None, read_only=True, tags=["text"])
def text_whitespace_scan(root, args):
    base = resolve(root, args.get("path") or ".", must_exist=True)
    findings = []
    for f in sorted(base.rglob(args.get("glob") or "*.kt")):
        if not f.is_file() or "build" in f.parts:
            continue
        text = read_text(f)
        trailing = sum(1 for line in text.splitlines() if line != line.rstrip())
        tabs = sum(1 for line in text.splitlines() if line.startswith("\t"))
        if trailing or tabs:
            findings.append({"path": rel(root, f), "trailing": trailing, "tab_indent_lines": tabs})
        if len(findings) >= args.get("max", 60):
            break
    return {"flagged": len(findings), "findings": findings}


@REGISTRY.register("text.long_lines", "text", "Files with lines over a width limit.",
                   properties={"path": s_string("Value", default="."), "glob": s_string("Value", default="*.kt"), "width": s_int("Count", minimum=40, maximum=500, default=160),
                               "max": s_int("Count", minimum=1, maximum=100, default=40)},
                   required=None, read_only=True, tags=["text"])
def text_long_lines(root, args):
    base = resolve(root, args.get("path") or ".", must_exist=True)
    findings = []
    for f in sorted(base.rglob(args.get("glob") or "*.kt")):
        if not f.is_file() or "build" in f.parts:
            continue
        lines = read_text(f).splitlines()
        long_lines = [i + 1 for i, line in enumerate(lines) if len(line) > args.get("width", 160)]
        if long_lines:
            findings.append({"path": rel(root, f), "over": len(long_lines), "worst": max(len(lines[i - 1]) for i in long_lines)})
        if len(findings) >= args.get("max", 40):
            break
    return {"flagged": len(findings), "findings": findings}


@REGISTRY.register("kotlin.fun_name_dupes", "kotlin", "Top-level fun names declared more than once across shared/kotlin.",
                   read_only=True, tags=["kotlin"])
def kotlin_fun_name_dupes(root, args):
    from collections import Counter
    names = Counter()
    for f in Path(root).rglob("*.kt"):
        if not f.is_file() or ".git" in f.parts or "build" in f.parts:
            continue
        for m in re.finditer(r"(?m)^fun\s+(\w+)", read_text(f)):
            names[m.group(1)] += 1
    dupes = {k: v for k, v in names.items() if v > 1}
    return {"dupes": dict(sorted(dupes.items(), key=lambda kv: -kv[1])[:50]), "count": len(dupes)}


@REGISTRY.register("xml.parse_check", "xml", "Parse every XML under a base dir and report failures.",
                   properties={"path": s_string("Value", default="."), "glob": s_string("Value", default="*.xml"), "max": s_int("Count", minimum=1, maximum=100, default=40)},
                   required=None, read_only=True, tags=["xml"])
def xml_parse_check(root, args):
    base = resolve(root, args.get("path") or ".", must_exist=True)
    broken = []
    scanned = 0
    for f in sorted(base.rglob(args.get("glob") or "*.xml")):
        if not f.is_file() or ".git" in f.parts or "build" in f.parts:
            continue
        scanned += 1
        try:
            ET.parse(f)
        except ET.ParseError as error:
            broken.append({"path": rel(root, f), "error": str(error)[:120]})
            if len(broken) >= args.get("max", 40):
                break
    return {"scanned": scanned, "broken": broken, "count": len(broken), "ok": not broken}


@REGISTRY.register("yaml.parse_check", "yaml", "Parse every YAML under a base dir and report failures.",
                   properties={"path": s_string("Value", default=".github")}, required=None, read_only=True, tags=["yaml"])
def yaml_parse_check(root, args):
    import yaml
    base = resolve(root, args.get("path") or ".github", must_exist=True)
    broken, scanned = [], 0
    for f in sorted(base.rglob("*")):
        if not f.is_file() or f.suffix not in (".yml", ".yaml") or ".git" in f.parts:
            continue
        scanned += 1
        try:
            yaml.safe_load(read_text(f))
        except Exception as error:
            broken.append({"path": rel(root, f), "error": str(error)[:120]})
    return {"scanned": scanned, "broken": broken, "count": len(broken), "ok": not broken}


@REGISTRY.register("toml.parse_check", "toml", "Parse .toml files under a base dir.",
                   properties={"path": s_string("Value", default=".")}, required=None, read_only=True, tags=["toml"])
def toml_parse_check(root, args):
    import tomllib
    base = resolve(root, args.get("path") or ".", must_exist=True)
    broken, scanned = [], 0
    for f in sorted(base.rglob("*.toml")):
        if not f.is_file() or ".git" in f.parts or "build" in f.parts:
            continue
        scanned += 1
        try:
            tomllib.loads(f.read_text(encoding="utf-8"))
        except Exception as error:
            broken.append({"path": rel(root, f), "error": str(error)[:120]})
    return {"scanned": scanned, "broken": broken, "count": len(broken), "ok": not broken}


@REGISTRY.register("json.count_files", "json", "Count JSON files per directory with total bytes.",
                   properties={"path": s_string("Value", default=".")}, required=None, read_only=True, tags=["json"])
def json_count_files(root, args):
    base = resolve(root, args.get("path") or ".", must_exist=True)
    per_dir = {}
    for f in base.rglob("*.json"):
        if not f.is_file() or ".git" in f.parts:
            continue
        slot = per_dir.setdefault(str(f.parent.relative_to(base)), {"files": 0, "kb": 0})
        slot["files"] += 1
        slot["kb"] += round(f.stat().st_size / 1024, 1)
    return {"dirs": len(per_dir), "total_kb": round(sum(v["kb"] for v in per_dir.values()), 1), "per_dir": per_dir}


@REGISTRY.register("effects.suggest", "effects", "Suggest effect keys by intent keywords with category ranking.",
                   properties={"intent": s_string("e.g. glow, blur, shake, glitch"), "limit": s_int("Count", minimum=1, maximum=30, default=10)},
                   required=["intent"], read_only=True, tags=["effects"])
def effects_suggest(root, args):
    words = args["intent"].lower().split()
    scored = []
    for key, row in load_all(root).get("rows", {}).items():
        haystack = f"{key} {row.get('name', '')} {row.get('description', '')}".lower()
        score = sum(3 for w in words if w in key.lower()) + sum(2 for w in words if w in haystack)
        if score:
            scored.append({"key": key, "name": row.get("name"), "category": row.get("category"), "score": score})
    scored.sort(key=lambda item: -item["score"])
    return {"intent": args["intent"], "count": len(scored), "top": scored[:args.get("limit", 10)]}


@REGISTRY.register("scene.duration_info", "scene", "Scene duration, fps, frame count and layer span summary.",
                   properties={"path": s_string("Scene file")}, required=["path"], read_only=True, tags=["scene"])
def scene_duration_info(root, args):
    from .scene_lib import layers, parse_scene
    tree = parse_scene(resolve(root, args["path"], must_exist=True, allow_dir=False))
    scene_root = tree.getroot()
    fps = int(float(scene_root.get("fps", "30") or 30))
    total = int(float(scene_root.get("totalTime", "0") or 0))
    spans = []
    for layer in layers(scene_root):
        try:
            spans.append((float(layer.get("startTime", "0") or 0), float(layer.get("endTime", "0") or 0)))
        except ValueError:
            continue
    return {"fps": fps, "total_ms": total, "frames": int(total * fps / 1000),
            "width": int(float(scene_root.get("width", "1080") or 1080)),
            "height": int(float(scene_root.get("height", "1920") or 1920)),
            "layer_span": [min(s[0] for s in spans), max(s[1] for s in spans)] if spans else None,
            "layers": len(spans)}


@REGISTRY.register("runtime.tool_floor", "runtime", "Guard that the registry has at least a minimum tool count.",
                   properties={"minimum": s_int("Count", minimum=1, default=500)}, required=None, read_only=True, tags=["runtime"])
def runtime_tool_floor(root, args):
    total = len(REGISTRY.tools)
    return {"tools": total, "minimum": args.get("minimum", 500), "ok": total >= args.get("minimum", 500)}


@REGISTRY.register("runtime.manifest_groups", "runtime", "Group manifest with first tools as previews.",
                   read_only=True, tags=["runtime"])
def runtime_manifest_groups(root, args):
    groups = {}
    for tool in REGISTRY.list():
        slot = groups.setdefault(tool.group, {"count": 0, "preview": []})
        slot["count"] += 1
        if slot["count"] <= 6:
            slot["preview"].append(tool.name)
    return {"groups": groups, "total": len(REGISTRY.tools)}


@REGISTRY.register("build.apk_history", "build", "Find apk artifacts and report newest with dates.",
                   read_only=True, tags=["build"])
def build_apk_history(root, args):
    found = []
    for f in Path(root).rglob("*.apk"):
        if ".git" in f.parts:
            continue
        stat = f.stat()
        found.append({"path": rel(root, f), "mb": round(stat.st_size / 1048576, 2), "modified": int(stat.st_mtime)})
    found.sort(key=lambda a: -a["modified"])
    return {"apks": found[:20], "count": len(found)}


@REGISTRY.register("docs.dead_files", "docs", "Markdown files no other doc links to.",
                   properties={"path": s_string("Value", default="docs")}, required=None, read_only=True, tags=["docs"])
def docs_dead_files(root, args):
    base = resolve(root, args.get("path") or "docs", must_exist=True)
    files = [f for f in base.rglob("*.md") if f.is_file()]
    linked = set()
    for f in files:
        for m in re.finditer(r"\]\(([^)#\s]+)", read_text(f)):
            clean = m.group(1)
            if clean and not clean.startswith(("http", "mailto")):
                resolved = (f.parent / clean).resolve()
                for target in files:
                    if target.resolve() == resolved:
                        linked.add(target)
    dead = [rel(root, f) for f in files if f not in linked and f.name != "README.md"]
    return {"files": len(files), "linked": len(files) - len(dead), "dead": dead[:60], "count": len(dead)}
