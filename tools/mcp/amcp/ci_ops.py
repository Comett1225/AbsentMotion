import html
import json
import re
import subprocess
from pathlib import Path
from xml.etree import ElementTree as ET

from .core import REGISTRY, ToolError, s_array, s_int, s_object, s_string

DEFAULT_REPO = "Comett1225/AbsentMotion"


def _run_gh(args, cwd=None, timeout=60):
    try:
        proc = subprocess.run(
            ["gh"] + list(args),
            cwd=str(cwd) if cwd else None,
            capture_output=True,
            text=True,
            timeout=timeout,
            encoding="utf-8",
        )
    except FileNotFoundError:
        raise ToolError("gh CLI is not installed or not on PATH")
    except subprocess.TimeoutExpired:
        raise ToolError(f"gh command timed out after {timeout}s")
    if proc.returncode != 0:
        raise ToolError(f"gh error ({proc.returncode}): {(proc.stderr or proc.stdout).strip()[:300]}")
    return proc.stdout.strip()


def _work_sub(root, *parts):
    p = Path(root).joinpath("build", "mcp", "work", *parts)
    p.mkdir(parents=True, exist_ok=True)
    return p


def _rel(root, path):
    return str(Path(path).resolve().relative_to(Path(root).resolve())).replace("\\", "/")


@REGISTRY.register(
    "ci.trigger",
    "ci",
    "Trigger a GitHub Actions workflow_dispatch run via gh CLI.",
    properties={
        "workflow": s_string("Workflow file name", default="build.yml"),
        "ref": s_string("Git ref/branch"),
        "repo": s_string("GitHub repo owner/name", default=DEFAULT_REPO),
        "inputs": s_object("Optional workflow_dispatch inputs"),
    },
    read_only=False,
    tags=["ci", "github", "actions"],
)
def ci_trigger(root, args):
    workflow = str(args.get("workflow") or "build.yml").strip()
    repo = str(args.get("repo") or DEFAULT_REPO).strip()
    cmd = ["workflow", "run", workflow, "--repo", repo]
    if args.get("ref"):
        cmd.extend(["--ref", str(args["ref"])])
    for k, v in (args.get("inputs") or {}).items():
        cmd.extend(["-f", f"{k}={v}"])
    out = _run_gh(cmd, cwd=root)
    return {"workflow": workflow, "repo": repo, "output": out}


@REGISTRY.register(
    "ci.status",
    "ci",
    "List recent GitHub Actions runs or inspect a specific run via gh CLI.",
    properties={
        "repo": s_string("GitHub repo owner/name", default=DEFAULT_REPO),
        "branch": s_string("Optional branch filter"),
        "run_id": s_string("Optional specific run ID"),
        "limit": s_int("Maximum runs to list", minimum=1, maximum=50, default=10),
    },
    read_only=True,
    tags=["ci", "github", "status"],
)
def ci_status(root, args):
    repo = str(args.get("repo") or DEFAULT_REPO).strip()
    if args.get("run_id"):
        raw = _run_gh(["run", "view", str(args["run_id"]), "--repo", repo, "--json", "databaseId,status,conclusion,headBranch,displayTitle,url"], cwd=root)
        return {"repo": repo, "run": json.loads(raw or "{}")}
    cmd = ["run", "list", "--repo", repo, "--limit", str(int(args.get("limit", 10))), "--json", "databaseId,status,conclusion,headBranch,displayTitle,workflowName,createdAt,url"]
    if args.get("branch"):
        cmd.extend(["--branch", str(args["branch"])])
    raw = _run_gh(cmd, cwd=root)
    runs = json.loads(raw or "[]")
    return {"repo": repo, "count": len(runs), "runs": runs}


@REGISTRY.register(
    "ci.pr_checks",
    "ci",
    "Inspect CI check statuses for a pull request via gh CLI.",
    properties={
        "pr": s_string("PR number or branch"),
        "repo": s_string("GitHub repo owner/name", default=DEFAULT_REPO),
    },
    required=["pr"],
    read_only=True,
    tags=["ci", "github", "pr"],
)
def ci_pr_checks(root, args):
    repo = str(args.get("repo") or DEFAULT_REPO).strip()
    raw = _run_gh(["pr", "checks", str(args["pr"]), "--repo", repo, "--json", "name,state,conclusion,link"], cwd=root)
    checks = json.loads(raw or "[]")
    return {"repo": repo, "pr": str(args["pr"]), "count": len(checks), "checks": checks}


@REGISTRY.register(
    "ci.artifacts",
    "ci",
    "List artifacts attached to a GitHub Actions run via gh api.",
    properties={
        "run_id": s_string("GitHub Actions run ID"),
        "repo": s_string("GitHub repo owner/name", default=DEFAULT_REPO),
    },
    required=["run_id"],
    read_only=True,
    tags=["ci", "github", "artifacts"],
)
def ci_artifacts(root, args):
    repo = str(args.get("repo") or DEFAULT_REPO).strip()
    raw = _run_gh(["api", f"repos/{repo}/actions/runs/{args['run_id']}/artifacts"], cwd=root)
    data = json.loads(raw or "{}")
    arts = data.get("artifacts") if isinstance(data, dict) else []
    return {"repo": repo, "run_id": str(args["run_id"]), "count": len(arts), "artifacts": arts}


@REGISTRY.register(
    "release.artifacts",
    "release",
    "Download the latest release artifact matching a pattern into build/mcp/work/releases/ via gh CLI.",
    properties={
        "repo": s_string("GitHub repo owner/name", default=DEFAULT_REPO),
        "tag": s_string("Release tag (empty for latest)", default=""),
        "pattern": s_string("Asset glob pattern", default="*.apk"),
    },
    read_only=False,
    tags=["release", "download", "artifacts"],
)
def release_artifacts(root, args):
    repo = str(args.get("repo") or DEFAULT_REPO).strip()
    pattern = str(args.get("pattern") or "*.apk").strip()
    dest = _work_sub(root, "releases")
    cmd = ["release", "download"]
    if args.get("tag"):
        cmd.append(str(args["tag"]))
    cmd.extend(["--repo", repo, "--pattern", pattern, "--dir", str(dest), "--clobber"])
    out = _run_gh(cmd, cwd=root, timeout=180)
    files = sorted(_rel(root, p) for p in dest.glob("*") if p.is_file())
    return {"repo": repo, "pattern": pattern, "dir": _rel(root, dest), "files": files, "output": out}


@REGISTRY.register(
    "repo.git_pr",
    "repo",
    "Create or edit a GitHub pull request via gh CLI with base/title validation.",
    properties={
        "action": s_string("Operation", enum=["create", "edit"], default="create"),
        "repo": s_string("Target repo owner/name", default=DEFAULT_REPO),
        "base": s_string("Base branch for create", default="main"),
        "head": s_string("Head branch for create"),
        "pr": s_string("PR number for edit"),
        "title": s_string("PR title"),
        "body": s_string("PR body"),
    },
    required=["title"],
    read_only=False,
    tags=["repo", "git", "pr"],
)
def repo_git_pr(root, args):
    action = args.get("action") or "create"
    title = str(args["title"]).strip()
    if not title:
        raise ToolError("title must not be empty")
    repo = str(args.get("repo") or DEFAULT_REPO).strip()
    if action == "edit":
        if not args.get("pr"):
            raise ToolError("pr is required for edit")
        cmd = ["pr", "edit", str(args["pr"]), "--repo", repo, "--title", title]
        if args.get("body") is not None:
            cmd.extend(["--body", str(args["body"])])
        out = _run_gh(cmd, cwd=root)
        return {"action": "edit", "repo": repo, "pr": str(args["pr"]), "output": out}
    base = str(args.get("base") or "main").strip()
    if not base:
        raise ToolError("base branch must not be empty")
    cmd = ["pr", "create", "--repo", repo, "--base", base, "--title", title, "--body", str(args.get("body") or "")]
    if args.get("head"):
        cmd.extend(["--head", str(args["head"])])
    out = _run_gh(cmd, cwd=root)
    return {"action": "create", "repo": repo, "base": base, "url": out}


def _parse_scene_layers(root, scene_path):
    p = Path(scene_path)
    if not p.is_absolute():
        p = Path(root) / scene_path
    if not p.is_file():
        raise ToolError(f"scene file not found: {scene_path}")
    tree = ET.parse(p)
    node = tree.getroot()
    total_time = int(node.attrib.get("totalTime") or "0")
    layers = []
    for child in node:
        if child.tag in ("shape", "media", "text", "nullobj", "audio", "camera", "embedScene", "group"):
            layers.append({
                "tag": child.tag,
                "id": child.attrib.get("id", ""),
                "label": child.attrib.get("label", child.tag),
                "startTime": int(child.attrib.get("startTime") or "0"),
                "endTime": int(child.attrib.get("endTime") or str(total_time)),
            })
    return p, total_time, layers


@REGISTRY.register(
    "scene.preview",
    "scene",
    "Write a self-contained HTML preview page for a scene XML under build/mcp/work/previews/.",
    properties={
        "path": s_string("Path to scene XML"),
        "output": s_string("Optional output HTML filename", default="scene_preview.html"),
    },
    required=["path"],
    read_only=False,
    tags=["scene", "preview"],
)
def scene_preview(root, args):
    scene_file, total_time, layers = _parse_scene_layers(root, args["path"])
    rows = []
    span = max(1, total_time)
    for layer in layers:
        left = max(0.0, min(100.0, layer["startTime"] * 100.0 / span))
        width = max(1.0, min(100.0 - left, (layer["endTime"] - layer["startTime"]) * 100.0 / span))
        rows.append(
            f"<div class='row'><span>{html.escape(layer['label'])} ({html.escape(layer['tag'])})</span>"
            f"<div class='track'><div class='bar' style='left:{left:.1f}%;width:{width:.1f}%'></div></div></div>"
        )
    doc = (
        "<!doctype html><html><head><meta charset='utf-8'><title>Scene Preview</title>"
        "<style>body{font-family:sans-serif;background:#111;color:#eee;padding:16px}"
        ".row{margin:8px 0}.track{position:relative;height:18px;background:#222;border-radius:4px}"
        ".bar{position:absolute;top:0;bottom:0;background:#4ea1ff;border-radius:4px}</style></head>"
        f"<body><h2>{html.escape(scene_file.name)} ({total_time} ms, {len(layers)} layers)</h2>"
        + "".join(rows)
        + "</body></html>\n"
    )
    out = _work_sub(root, "previews") / Path(args.get("output") or "scene_preview.html").name
    out.write_text(doc, encoding="utf-8")
    return {"scene": _rel(root, scene_file), "output": _rel(root, out), "layers": len(layers), "total_time": total_time}


@REGISTRY.register(
    "scene.timeline_sheet",
    "scene",
    "Generate a storyboard SVG timeline sheet for a scene XML under build/mcp/work/previews/.",
    properties={
        "path": s_string("Path to scene XML"),
        "output": s_string("Optional output SVG filename", default="timeline_sheet.svg"),
    },
    required=["path"],
    read_only=False,
    tags=["scene", "timeline", "preview"],
)
def scene_timeline_sheet(root, args):
    scene_file, total_time, layers = _parse_scene_layers(root, args["path"])
    width = 960
    row_h = 26
    height = max(80, 40 + len(layers) * row_h)
    span = max(1, total_time)
    bars = []
    for idx, layer in enumerate(layers):
        y = 32 + idx * row_h
        x = 200 + layer["startTime"] * (width - 220) / span
        bw = max(4.0, (layer["endTime"] - layer["startTime"]) * (width - 220) / span)
        bars.append(
            f"<text x='8' y='{y + 15}' fill='#eee' font-size='12'>{html.escape(layer['label'][:24])}</text>"
            f"<rect x='{x:.1f}' y='{y + 2}' width='{bw:.1f}' height='18' rx='3' fill='#4ea1ff'/>"
        )
    svg = (
        f"<svg xmlns='http://www.w3.org/2000/svg' width='{width}' height='{height}' viewBox='0 0 {width} {height}'>"
        f"<rect width='{width}' height='{height}' fill='#111'/>"
        f"<text x='8' y='20' fill='#fff' font-size='14'>{html.escape(scene_file.name)} — {total_time}ms</text>"
        + "".join(bars)
        + "</svg>\n"
    )
    out = _work_sub(root, "previews") / Path(args.get("output") or "timeline_sheet.svg").name
    out.write_text(svg, encoding="utf-8")
    return {"scene": _rel(root, scene_file), "output": _rel(root, out), "layers": len(layers)}


@REGISTRY.register(
    "effects.preview_pack",
    "effects",
    "Generate a batch contact-sheet HTML manifest for a list of effects under build/mcp/work/effects_pack/.",
    properties={
        "effects": s_array("Effect IDs to include"),
        "output": s_string("Output HTML filename", default="index.html"),
    },
    read_only=False,
    tags=["effects", "preview", "pack"],
)
def effects_preview_pack(root, args):
    from .effects_lib import load_all
    catalog = load_all(root).get("rows", {})
    requested = args.get("effects") or list(catalog.keys())[:24]
    items = []
    for key in requested:
        row = catalog.get(key) or {"name": key, "category": ""}
        items.append({"id": key, "name": row.get("name", key), "category": row.get("category", "")})
    cards = "".join(
        f"<div class='card'><b>{html.escape(str(i['name']))}</b><br><small>{html.escape(str(i['id']))}</small></div>"
        for i in items
    )
    doc = (
        "<!doctype html><html><head><meta charset='utf-8'><title>Effects Pack</title>"
        "<style>body{font-family:sans-serif;background:#111;color:#eee;padding:16px}"
        ".grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(180px,1fr));gap:10px}"
        ".card{background:#1e1e1e;padding:12px;border-radius:6px}</style></head>"
        f"<body><h2>Effects preview pack ({len(items)})</h2><div class='grid'>{cards}</div></body></html>\n"
    )
    out_dir = _work_sub(root, "effects_pack")
    out = out_dir / Path(args.get("output") or "index.html").name
    out.write_text(doc, encoding="utf-8")
    return {"count": len(items), "output": _rel(root, out), "items": items}


@REGISTRY.register(
    "settings.schema",
    "project",
    "Scan Kotlin Settings/SharedPreferences definitions and export discovered keys as JSON.",
    properties={
        "max_files": s_int("Maximum Kotlin files to scan", minimum=1, maximum=500, default=120),
    },
    read_only=True,
    tags=["project", "settings", "schema"],
)
def settings_schema(root, args):
    base = Path(root) / "shared" / "kotlin"
    key_re = re.compile(r'const\s+val\s+([A-Z0-9_]+)\s*=\s*"([^"]+)"')
    pref_re = re.compile(r'get(?:Boolean|Int|Long|Float|String)\(\s*"([^"]+)"')
    keys = {}
    scanned = 0
    max_files = int(args.get("max_files", 120))
    if base.is_dir():
        for f in sorted(base.rglob("*.kt")):
            low = f.name.lower()
            if "setting" not in low and "pref" not in low and "choice" not in low:
                continue
            scanned += 1
            text = f.read_text(encoding="utf-8", errors="replace")
            rel_path = _rel(root, f)
            for m in key_re.finditer(text):
                keys.setdefault(m.group(2), {"const": m.group(1), "file": rel_path})
            for m in pref_re.finditer(text):
                keys.setdefault(m.group(1), {"const": None, "file": rel_path})
            if scanned >= max_files:
                break
    return {"files_scanned": scanned, "count": len(keys), "keys": keys}
