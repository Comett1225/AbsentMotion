import hashlib
import json
import shutil
import zipfile
from collections import Counter
from pathlib import Path

from .core import REGISTRY, ToolError, git, list_files, read_text, rel, resolve, s_array, s_bool, s_int, s_number, s_object, s_string, work_dir

BINARY_EXTS = {".png", ".jpg", ".jpeg", ".webp", ".gif", ".mp3", ".wav", ".mp4", ".ttf", ".otf", ".zip", ".jar", ".so", ".dll", ".apk"}


@REGISTRY.register("repo.copy_file", "repo", "Copy a file inside the repo (overwrite=false refuses existing targets).",
                   properties={"from": s_string("Source"), "to": s_string("Target"), "overwrite": s_bool("Flag", default=False)},
                   required=["from", "to"], idempotent=False, tags=["repo"])
def repo_copy_file(root, args):
    source = resolve(root, args["from"], must_exist=True, allow_dir=False)
    target = resolve(root, args["to"], allow_dir=False)
    if target.exists() and not args.get("overwrite"):
        raise ToolError(f"target exists: {args['to']}")
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(source, target)
    return {"from": rel(root, source), "to": rel(root, target), "bytes": target.stat().st_size}


@REGISTRY.register("repo.move_file", "repo", "Move/rename a file inside the repo.",
                   properties={"from": s_string("Source"), "to": s_string("Target"), "overwrite": s_bool("Flag", default=False)},
                   required=["from", "to"], idempotent=False, tags=["repo"])
def repo_move_file(root, args):
    source = resolve(root, args["from"], must_exist=True, allow_dir=False)
    target = resolve(root, args["to"], allow_dir=False)
    if target.exists() and not args.get("overwrite"):
        raise ToolError(f"target exists: {args['to']}")
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.move(str(source), str(target))
    return {"from": args["from"], "to": rel(root, target)}


@REGISTRY.register("repo.delete_file", "repo", "Delete a file (git tracks the deletion).",
                   properties={"path": s_string("File to delete")}, required=["path"], idempotent=False, tags=["repo"])
def repo_delete_file(root, args):
    target = resolve(root, args["path"], must_exist=True, allow_dir=False)
    size = target.stat().st_size
    target.unlink()
    return {"deleted": rel(root, target), "bytes": size}


@REGISTRY.register("repo.ensure_dir", "repo", "Create a directory if missing.",
                   properties={"path": s_string("Directory")}, required=["path"], idempotent=False, tags=["repo"])
def repo_ensure_dir(root, args):
    target = resolve(root, args["path"], allow_dir=True)
    target.mkdir(parents=True, exist_ok=True)
    return {"path": rel(root, target), "created": True}


@REGISTRY.register("repo.tree_ascii", "repo", "ASCII tree of a directory, depth-limited.",
                   properties={"path": s_string("Base dir", default="."), "depth": s_int("Value", minimum=1, maximum=6, default=3)},
                   read_only=True, tags=["repo"])
def repo_tree_ascii(root, args):
    base = resolve(root, args.get("path") or ".", must_exist=True)
    depth = args.get("depth", 3)
    lines = [base.name]

    def walk(node, level):
        if level > depth:
            return
        children = sorted([c for c in node.iterdir() if c.name not in (".git", "build")], key=lambda c: (c.is_file(), c.name.lower()))
        for i, child in enumerate(children[:40]):
            connector = "└── " if i == len(children[:40]) - 1 else "├── "
            lines.append("    " * (level - 1) + connector + child.name + ("/" if child.is_dir() else ""))
            if child.is_dir():
                walk(child, level + 1)

    walk(base, 1)
    return {"tree": "\n".join(lines[:120]), "lines": min(len(lines), 120)}


@REGISTRY.register("repo.path_exists", "repo", "Existence, type and size of a path.",
                   properties={"path": s_string("Repo path")}, required=["path"], read_only=True, tags=["repo"])
def repo_path_exists(root, args):
    target = resolve(root, args["path"], allow_dir=True)
    if not target.exists():
        return {"exists": False}
    if target.is_dir():
        children = list(target.iterdir())
        return {"exists": True, "type": "dir", "children": len(children)}
    return {"exists": True, "type": "file", "bytes": target.stat().st_size}


@REGISTRY.register("repo.long_files", "repo", "Files with the most lines matching a glob.",
                   properties={"glob": s_string("Value", default="*.kt"), "path": s_string("Value", default="."), "top": s_int("Value", minimum=1, maximum=50, default=20)},
                   read_only=True, tags=["repo"])
def repo_long_files(root, args):
    base = resolve(root, args.get("path") or ".", must_exist=True)
    rows = []
    for f in sorted(base.rglob(args.get("glob") or "*.kt")):
        if not f.is_file() or ".git" in f.parts or "build" in f.parts:
            continue
        lines = read_text(f).count("\n") + 1
        rows.append({"path": rel(root, f), "lines": lines})
    rows.sort(key=lambda r: -r["lines"])
    return {"top": rows[:args.get("top", 20)], "scanned": len(rows)}


@REGISTRY.register("repo.big_files", "repo", "Largest files by bytes, binary-aware.",
                   properties={"path": s_string("Value", default="."), "top": s_int("Value", minimum=1, maximum=50, default=20), "min_kb": s_number("Value", minimum=0, default=100)},
                   read_only=True, tags=["repo"])
def repo_big_files(root, args):
    base = resolve(root, args.get("path") or ".", must_exist=True)
    rows = []
    for f in base.rglob("*"):
        if not f.is_file() or ".git" in f.parts or "build" in f.parts:
            continue
        size = f.stat().st_size
        if size < (args.get("min_kb", 100) * 1024):
            continue
        rows.append({"path": rel(root, f), "kb": round(size / 1024, 1),
                     "binary": f.suffix.lower() in BINARY_EXTS})
    rows.sort(key=lambda r: -r["kb"])
    return {"top": rows[:args.get("top", 20)], "scanned": len(rows)}


@REGISTRY.register("repo.authors_stats", "repo", "Commit counts and last activity per author.",
                   properties={"count": s_int("Value", minimum=10, maximum=2000, default=300)},
                   read_only=True, tags=["repo", "git"])
def repo_authors_stats(root, args):
    raw = git(root, "log", f"-{args.get('count', 300)}", "--format=%an|%at")
    authors = {}
    for line in raw["stdout"].splitlines():
        if "|" not in line:
            continue
        name, at = line.rsplit("|", 1)
        slot = authors.setdefault(name, {"commits": 0, "last": 0})
        slot["commits"] += 1
        slot["last"] = max(slot["last"], int(at or 0))
    return {"authors": len(authors),
            "top": sorted([{"author": k, **v} for k, v in authors.items()], key=lambda a: -a["commits"])[:20]}


@REGISTRY.register("repo.commit_frequency", "repo", "Commits per day over recent history.",
                   properties={"days": s_int("Value", minimum=1, maximum=365, default=30)},
                   read_only=True, tags=["repo", "git"])
def repo_commit_frequency(root, args):
    raw = git(root, "log", f"--since={args.get('days', 30)}.days", "--date=short", "--format=%ad")
    counts = Counter(line for line in raw["stdout"].splitlines() if line.strip())
    return {"days": args.get("days", 30), "commits": sum(counts.values()),
            "per_day": dict(sorted(counts.items()))}


@REGISTRY.register("repo.ref_changed_files", "repo", "Files changed between two refs with numstat.",
                   properties={"base": s_string("Value", default="origin/main"), "target": s_string("Value", default="HEAD")},
                   read_only=True, tags=["repo", "git"])
def repo_ref_changed_files(root, args):
    raw = git(root, "diff", "--numstat", args.get("base") or "origin/main", args.get("target") or "HEAD")
    files = []
    for line in raw["stdout"].splitlines():
        bits = line.split("\t")
        if len(bits) >= 3:
            files.append({"added": bits[0], "deleted": bits[1], "path": bits[2]})
    return {"count": len(files), "files": files[:300]}


@REGISTRY.register("repo.conflict_scan", "repo", "Find unresolved merge conflict markers in tracked text files.",
                   read_only=True, tags=["repo", "git"])
def repo_conflict_scan(root, args):
    conflicts = []
    for f in list_files(root, ".", "*", max_results=4000):
        if f.suffix in BINARY_EXTS or ".git" in f.parts:
            continue
        try:
            text = read_text(f)
        except OSError:
            continue
        if text.count("\n<<<<<<<") or text.count("\n>>>>>>>") or "\n=======" in text and "<<<<<<<" in text:
            conflicts.append({"path": rel(root, f), "start_markers": text.count("<<<<<<<")})
    return {"conflicts": conflicts, "count": len(conflicts), "clean": not conflicts}


@REGISTRY.register("repo.line_endings_scan", "repo", "Files with CRLF or mixed line endings.",
                   properties={"path": s_string("Value", default="."), "glob": s_string("Value", default="*.kt")},
                   read_only=True, tags=["repo"])
def repo_line_endings_scan(root, args):
    base = resolve(root, args.get("path") or ".", must_exist=True)
    findings = []
    for f in sorted(base.rglob(args.get("glob") or "*.kt")):
        if not f.is_file() or "build" in f.parts:
            continue
        raw = f.read_bytes()
        crlf = raw.count(b"\r\n")
        lf = raw.count(b"\n") - crlf
        if crlf and lf:
            findings.append({"path": rel(root, f), "crlf": crlf, "lf": lf, "mixed": True})
        elif crlf and not lf:
            findings.append({"path": rel(root, f), "crlf": crlf, "lf": 0, "mixed": False})
        if len(findings) >= 100:
            break
    return {"flagged": len(findings), "findings": findings}


@REGISTRY.register("repo.encoding_scan", "repo", "Files that fail strict UTF-8 decode.",
                   properties={"path": s_string("Value", default="."), "max": s_int("Value", minimum=1, maximum=200, default=50)},
                   read_only=True, tags=["repo"])
def repo_encoding_scan(root, args):
    base = resolve(root, args.get("path") or ".", must_exist=True)
    bad = []
    for f in base.rglob("*"):
        if not f.is_file() or f.suffix in BINARY_EXTS or ".git" in f.parts or "build" in f.parts:
            continue
        try:
            f.read_bytes().decode("utf-8", errors="strict")
        except UnicodeDecodeError as error:
            bad.append({"path": rel(root, f), "error": str(error)[:100]})
            if len(bad) >= args.get("max", 50):
                break
    return {"bad": bad, "count": len(bad)}


@REGISTRY.register("repo.empty_dirs", "repo", "Directories without any files (recursively).",
                   read_only=True, tags=["repo"])
def repo_empty_dirs(root, args):
    empty = []
    for d in sorted(Path(root).rglob("*")):
        if not d.is_dir() or ".git" in d.parts or "build" in d.parts:
            continue
        if not any(c.is_file() for c in d.rglob("*")):
            empty.append(rel(root, d))
        if len(empty) >= 100:
            break
    return {"count": len(empty), "dirs": empty}


@REGISTRY.register("repo.duplicate_files", "repo", "Files with identical sha256 grouped together.",
                   properties={"path": s_string("Value", default="."), "min_kb": s_number("Value", minimum=0, default=1), "max": s_int("Value", minimum=1, maximum=100, default=40)},
                   read_only=True, tags=["repo"])
def repo_duplicate_files(root, args):
    from .core import sha256_file
    base = resolve(root, args.get("path") or ".", must_exist=True)
    by_hash = {}
    for f in base.rglob("*"):
        if not f.is_file() or ".git" in f.parts or "build" in f.parts:
            continue
        if f.stat().st_size < args.get("min_kb", 1) * 1024:
            continue
        digest = sha256_file(f)
        by_hash.setdefault(digest, []).append(rel(root, f))
    dupes = {k: v for k, v in by_hash.items() if len(v) > 1}
    return {"groups": len(dupes), "duplicates": dict(list(dupes.items())[:args.get("max", 40)])}


@REGISTRY.register("repo.snapshot_zip", "repo", "Zip a directory into build/mcp/work for safe experimentation.",
                   properties={"path": s_string("Dir to snapshot"), "name": s_string("Zip name")},
                   required=["path"], idempotent=False, tags=["repo"])
def repo_snapshot_zip(root, args):
    source = resolve(root, args["path"], must_exist=True)
    name = args.get("name") or source.name + ".zip"
    target = work_dir(root) / name
    with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED) as archive:
        for f in source.rglob("*"):
            if f.is_file() and ".git" not in f.parts:
                archive.write(f, f.relative_to(source))
    return {"zip": target.as_posix(), "files": sum(1 for _ in zipfile.ZipFile(target).namelist()), "bytes": target.stat().st_size}


@REGISTRY.register("repo.jsonl_append", "repo", "Append a JSON record to a .jsonl file under build/mcp.",
                   properties={"file": s_string("jsonl path, build/mcp relative or repo relative"), "record": s_object("Record")},
                   required=["record"], idempotent=False, tags=["repo"])
def repo_jsonl_append(root, args):
    name = args.get("file") or "notes.jsonl"
    target = Path(root) / name if name.startswith("build/") else work_dir(root) / name
    target.parent.mkdir(parents=True, exist_ok=True)
    with open(target, "a", encoding="utf-8") as handle:
        handle.write(json.dumps(args["record"], ensure_ascii=False) + "\n")
    return {"file": target.as_posix(), "lines": read_text(target).count("\n")}


@REGISTRY.register("repo.jsonl_tail", "repo", "Read the last N records of a jsonl file.",
                   properties={"path": s_string("jsonl file"), "count": s_int("Value", minimum=1, maximum=200, default=10)},
                   required=["path"], read_only=True, tags=["repo"])
def repo_jsonl_tail(root, args):
    target = resolve(root, args["path"], must_exist=True, allow_dir=False)
    lines = [line for line in read_text(target).splitlines() if line.strip()]
    records = []
    for line in lines[-args.get("count", 10):]:
        try:
            records.append(json.loads(line))
        except json.JSONDecodeError:
            records.append({"raw": line[:200]})
    return {"count": len(records), "records": records, "total_lines": len(lines)}
