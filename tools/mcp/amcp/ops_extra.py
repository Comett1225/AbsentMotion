import hashlib
import json
import re
import shutil
import time
from pathlib import Path

from .core import REGISTRY, ToolError, git, json, rel, resolve, s_array, s_bool, s_int, s_string, sha256_file, work_dir

PATTERNS = {
    "github_pat": re.compile(r"gh[pousr]_[A-Za-z0-9]{20,}"),
    "aws_key": re.compile(r"AKIA[0-9A-Z]{16}"),
    "google_api": re.compile(r"AIza[0-9A-Za-z\-_]{30,}"),
    "slack_token": re.compile(r"xox[bpas]-[A-Za-z0-9\-]{10,}"),
    "discord_token": re.compile(r"[MNO][A-Za-z\d]{23}\.[\w\-]{6}\.[\w\-]{27}"),
    "private_key": re.compile(r"-----BEGIN (RSA |EC |OPENSSH |PGP |DSA )?PRIVATE KEY-----"),
    "generic_api_key": re.compile(r"(?i)(api[_-]?key|apikey|secret)['\"]?\s*[:=]\s*['\"][A-Za-z0-9\-_]{16,}['\"]"),
    "bearer": re.compile(r"(?i)bearer\s+[A-Za-z0-9\-_.]{20,}"),
    "openai_style": re.compile(r"sk-[A-Za-z0-9]{20,}"),
}


@REGISTRY.register("security.scan", "security", "Scan files for accidentally committed secrets and keys.",
                   properties={"path": s_string("Base path", default="."), "glob": s_string("Filename glob", default="*"),
                               "max": s_int("Max findings", minimum=1, maximum=200, default=50)},
                   read_only=True, tags=["security"])
def security_scan(root, args):
    base = resolve(root, args.get("path") or ".", must_exist=True)
    findings = []
    for f in sorted(base.rglob(args.get("glob") or "*")):
        if not f.is_file() or ".git" in f.parts or "build" in f.parts:
            continue
        try:
            text = f.read_text(encoding="utf-8", errors="replace")
        except OSError:
            continue
        for kind, rx in PATTERNS.items():
            for m in rx.finditer(text):
                findings.append({"path": rel(root, f), "line": text[:m.start()].count("\n") + 1,
                                 "kind": kind, "match": m.group(0)[:24] + "…", "file": rel(root, f)})
                if len(findings) >= args.get("max", 50):
                    return {"findings": findings, "count": len(findings), "ok": False}
    return {"findings": findings, "count": len(findings), "ok": not findings}


@REGISTRY.register("security.scan_diff", "security", "Scan the working-tree diff (or a branch range) for secrets before pushing.",
                   properties={"base": s_string("Base revision", default="HEAD"), "target": s_string("Target revision or empty for worktree")},
                   read_only=True, tags=["security"])
def security_scan_diff(root, args):
    from .core import git
    cmd = ["diff", "--unified=0", args.get("base") or "HEAD"]
    if args.get("target"):
        cmd.append(args["target"])
    raw = git(root, *cmd)
    if raw["returncode"] != 0:
        raise ToolError(f"git diff failed: {raw['stderr'].strip()[:200]}")
    findings = []
    for kind, rx in PATTERNS.items():
        for m in rx.finditer(raw["stdout"]):
            line_no = raw["stdout"][:m.start()].count("\n") + 1
            findings.append({"kind": kind, "match": m.group(0)[:24] + "…", "diff_line": line_no})
    return {"findings": findings, "count": len(findings), "ok": not findings}


CHECKPOINT_DIR = "build/mcp/checkpoints"


@REGISTRY.register("repo.checkpoint", "repo", "Snapshot files into an undo checkpoint before risky edits.",
                   properties={"paths": s_array("Files or folders to snapshot"), "note": s_string("Checkpoint note")},
                   required=["paths"], idempotent=False, tags=["repo", "checkpoint"])
def repo_checkpoint(root, args):
    stamp = time.strftime("%Y%m%d-%H%M%S")
    store = Path(root) / CHECKPOINT_DIR / stamp
    saved = []
    for path in args["paths"]:
        target = resolve(root, path, must_exist=True)
        if target.is_file():
            dest = store / rel(root, target)
            dest.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(target, dest)
            saved.append(rel(root, target))
        elif target.is_dir():
            for f in target.rglob("*"):
                if f.is_file():
                    dest = store / rel(root, f)
                    dest.parent.mkdir(parents=True, exist_ok=True)
                    shutil.copy2(f, dest)
                    saved.append(rel(root, f))
    if not saved:
        raise ToolError("nothing to snapshot")
    (store / "meta.json").write_text(json.dumps({"time": stamp, "note": args.get("note") or "", "files": saved}, indent=1), encoding="utf-8")
    return {"checkpoint": stamp, "files": saved, "note": args.get("note") or ""}


@REGISTRY.register("repo.checkpoint_list", "repo", "List saved checkpoints with their notes and file counts.",
                   read_only=True, tags=["repo", "checkpoint"])
def repo_checkpoint_list(root, args):
    base = Path(root) / CHECKPOINT_DIR
    items = []
    for meta in sorted(base.glob("*/meta.json")):
        try:
            data = json.loads(meta.read_text(encoding="utf-8"))
            items.append({"id": meta.parent.name, "note": data.get("note"), "files": len(data.get("files", []))})
        except (json.JSONDecodeError, OSError):
            continue
    return {"checkpoints": items}


@REGISTRY.register("repo.checkpoint_restore", "repo", "Restore files from a checkpoint.",
                   properties={"id": s_string("Checkpoint id (timestamp)"), "dry_run": s_bool("List what would be restored", default=False)},
                   required=["id"], idempotent=False, tags=["repo", "checkpoint"])
def repo_checkpoint_restore(root, args):
    store = Path(root) / CHECKPOINT_DIR / args["id"]
    meta = store / "meta.json"
    if not meta.exists():
        raise ToolError(f"checkpoint not found: {args['id']}")
    data = json.loads(meta.read_text(encoding="utf-8"))
    restored = []
    for file in data.get("files", []):
        src = store / file
        dst = Path(root) / file
        if not src.is_file():
            continue
        if not args.get("dry_run"):
            dst.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(src, dst)
        restored.append(file)
    return {"restored": restored, "dry_run": bool(args.get("dry_run"))}


@REGISTRY.register("runtime.tasks", "runtime", "Aggregate audit-log summary: which tools ran most, failures, average latency.",
                   properties={"last": s_int("Audit rows to summarize", minimum=10, maximum=5000, default=500)},
                   read_only=True, tags=["runtime"])
def runtime_tasks(root, args):
    audit_path = Path(root) / "build/mcp/audit.jsonl"
    rows = []
    if audit_path.exists():
        lines = audit_path.read_text(encoding="utf-8", errors="replace").splitlines()[-args.get("last", 500):]
        for line in lines:
            try:
                rows.append(json.loads(line))
            except json.JSONDecodeError:
                continue
    by_tool, failures = {}, []
    for row in rows:
        slot = by_tool.setdefault(row.get("tool", "?"), {"count": 0, "ms": 0.0, "fail": 0})
        slot["count"] += 1
        slot["ms"] += row.get("ms", 0)
        slot["fail"] += 0 if row.get("ok", True) else 1
    if rows and not all(r.get("ok", True) for r in rows):
        failures = [r for r in rows if not r.get("ok", True)][-10:]
    top = sorted(by_tool.items(), key=lambda kv: -kv[1]["count"])[:15]
    return {"rows": len(rows), "tools_used": len(by_tool),
            "top": [{"tool": k, **v, "avg_ms": round(v["ms"] / v["count"], 1)} for k, v in top],
            "recent_failures": failures}


@REGISTRY.register("runtime.check_update", "runtime", "Compare the local exe version against fork releases.",
                   read_only=True, tags=["runtime"])
def runtime_check_update(root, args):
    from .core import git, run_process
    current = run_process(["git", "log", "-1", "--format=%h"], root)
    r = run_process(["gh", "release", "view", "mcp-exe-v1", "--repo", "krutkrutaya/AbsentMotion",
                     "--json", "tagName,publishedAt"], cwd=str(root))
    release = json.loads(r["stdout"]) if r["returncode"] == 0 and r["stdout"].strip() else {}
    return {"local_head": current["stdout"].strip(), "release_tag": release.get("tagName"),
            "published": release.get("publishedAt"), "note": "exe is rebuilt per release; compare hashes manually"}
