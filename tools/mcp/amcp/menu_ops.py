import json
import subprocess
import xml.etree.ElementTree as ET
from pathlib import Path

from .core import REGISTRY, ToolError, s_array, s_int, s_number, s_string

ICON_SIZES = (48, 72, 96, 144, 192, 512)


def _scene_map(path):
    root_el = ET.parse(path).getroot()
    layers = {}
    for el in root_el:
        if el.tag in ("shape", "media", "text", "nullobj", "audio", "camera", "group"):
            lid = el.attrib.get("id") or ""
            layers[lid] = {
                "tag": el.tag,
                "label": el.attrib.get("label", ""),
                "startTime": el.attrib.get("startTime", ""),
                "endTime": el.attrib.get("endTime", ""),
                "hidden": el.attrib.get("hidden", "false"),
                "keyframes": len(el.findall(".//kf")),
            }
    return layers


@REGISTRY.register(
    "effects.autotest",
    "effects",
    "Compare effect render outputs against golden frames via reference.ssim.",
    properties={
        "effects": s_array("Effect IDs to check"),
        "golden_dir": s_string("Directory with golden PNGs", default="build/mcp/work/golden"),
        "actual_dir": s_string("Directory with rendered PNGs", default="build/mcp/work/effects"),
        "threshold": s_number("Minimum SSIM to pass", minimum=0.0, maximum=1.0, default=0.95),
    },
    read_only=True,
    tags=["effects", "qa", "ssim"],
)
def effects_autotest(root, args):
    gdir = Path(root) / str(args.get("golden_dir") or "build/mcp/work/golden")
    adir = Path(root) / str(args.get("actual_dir") or "build/mcp/work/effects")
    threshold = float(args.get("threshold", 0.95))
    effects = args.get("effects") or []
    results = []
    for key in effects:
        g = gdir / f"{key}.png"
        a = adir / f"{key}.png"
        if not g.is_file() or not a.is_file():
            results.append({"effect": key, "ok": False, "error": "missing_frame"})
            continue
        score = float(REGISTRY.call("reference.ssim", {"a": str(a), "b": str(g)}, root)["result"].get("ssim", 0.0))
        results.append({"effect": key, "ssim": score, "ok": score >= threshold})
    passed = sum(1 for r in results if r["ok"])
    return {"checked": len(results), "passed": passed, "failed": len(results) - passed, "results": results}


@REGISTRY.register(
    "scene.diff",
    "scene",
    "Compute a semantic diff (added/removed/changed layers and keyframe counts) between two scene XML files.",
    properties={
        "before": s_string("Path to baseline scene XML"),
        "after": s_string("Path to updated scene XML"),
    },
    required=["before", "after"],
    read_only=True,
    tags=["scene", "diff"],
)
def scene_diff(root, args):
    bp = Path(args["before"]) if Path(args["before"]).is_absolute() else Path(root) / args["before"]
    ap = Path(args["after"]) if Path(args["after"]).is_absolute() else Path(root) / args["after"]
    if not bp.is_file() or not ap.is_file():
        raise ToolError("scene file not found")
    b = _scene_map(bp)
    a = _scene_map(ap)
    added = sorted(k for k in a if k not in b)
    removed = sorted(k for k in b if k not in a)
    changed = []
    for k in sorted(set(a) & set(b)):
        if a[k] != b[k]:
            changed.append({"id": k, "before": b[k], "after": a[k]})
    return {"added": added, "removed": removed, "changed": changed, "ok": True}


@REGISTRY.register(
    "scene.undo",
    "scene",
    "Restore a scene XML file from a saved snapshot XML file.",
    properties={
        "snapshot": s_string("Snapshot XML path"),
        "target": s_string("Target scene XML path"),
    },
    required=["snapshot", "target"],
    read_only=False,
    tags=["scene", "undo", "snapshot"],
)
def scene_undo(root, args):
    sp = Path(args["snapshot"]) if Path(args["snapshot"]).is_absolute() else Path(root) / args["snapshot"]
    tp = Path(args["target"]) if Path(args["target"]).is_absolute() else Path(root) / args["target"]
    if not sp.is_file():
        raise ToolError("snapshot file not found")
    data = sp.read_bytes()
    tp.parent.mkdir(parents=True, exist_ok=True)
    tp.write_bytes(data)
    return {"snapshot": str(sp), "target": str(tp), "bytes": len(data)}


@REGISTRY.register(
    "asset.iconset",
    "render",
    "Generate a multi-size PNG store iconset under build/mcp/work/iconset/ from one source image.",
    properties={
        "source": s_string("Source PNG image path"),
        "output_dir": s_string("Output directory", default="build/mcp/work/iconset"),
    },
    required=["source"],
    read_only=False,
    tags=["asset", "icon", "release"],
)
def asset_iconset(root, args):
    from PIL import Image
    src = Path(args["source"]) if Path(args["source"]).is_absolute() else Path(root) / args["source"]
    if not src.is_file():
        raise ToolError(f"source image not found: {args['source']}")
    out_dir = Path(root) / str(args.get("output_dir") or "build/mcp/work/iconset")
    out_dir.mkdir(parents=True, exist_ok=True)
    img = Image.open(src).convert("RGBA")
    files = []
    for size in ICON_SIZES:
        target = out_dir / f"icon_{size}.png"
        img.resize((size, size)).save(target)
        files.append(str(target.relative_to(Path(root))).replace("\\", "/"))
    return {"count": len(files), "files": files}


@REGISTRY.register(
    "runtime.onboarding",
    "runtime",
    "Run a quick self-check for a newly connected agent covering repo root, tools, and group counts.",
    read_only=True,
    tags=["runtime", "onboarding"],
)
def runtime_onboarding(root, args):
    tools = REGISTRY.list()
    groups = {}
    for t in tools:
        groups[t.group] = groups.get(t.group, 0) + 1
    return {
        "root": str(Path(root).resolve()),
        "tools": len(tools),
        "groups": len(groups),
        "group_counts": groups,
        "ready": len(tools) >= 500,
    }


@REGISTRY.register(
    "changelog.check",
    "release",
    "Compare recent git commits against CHANGELOG.md and report potentially missing entries.",
    properties={
        "limit": s_int("Recent commits to inspect", minimum=1, maximum=100, default=15),
    },
    read_only=True,
    tags=["release", "changelog"],
)
def changelog_check(root, args):
    cl_path = Path(root) / "CHANGELOG.md"
    if not cl_path.is_file():
        raise ToolError("CHANGELOG.md not found")
    changelog = cl_path.read_text(encoding="utf-8", errors="replace").lower()
    proc = subprocess.run(
        ["git", "log", f"-n{int(args.get('limit', 15))}", "--pretty=format:%h %s"],
        cwd=str(root),
        capture_output=True,
        text=True,
        timeout=15,
        encoding="utf-8",
    )
    missing = []
    for line in (proc.stdout or "").splitlines():
        parts = line.split(" ", 1)
        if len(parts) == 2:
            sha, msg = parts
            if msg.lower()[:24] not in changelog:
                missing.append({"sha": sha, "subject": msg})
    return {"checked": len((proc.stdout or "").splitlines()), "missing_count": len(missing), "missing": missing}


@REGISTRY.register(
    "github.mirror_status",
    "ci",
    "Summarize open pull requests across upstream and fork via gh CLI in one call.",
    properties={
        "upstream": s_string("Upstream repo", default="Comett1225/AbsentMotion"),
        "fork": s_string("Fork repo", default="krutkrutaya/AbsentMotion"),
    },
    read_only=True,
    tags=["ci", "github", "status"],
)
def github_mirror_status(root, args):
    out = {}
    for label, repo in (("upstream", args.get("upstream") or "Comett1225/AbsentMotion"), ("fork", args.get("fork") or "krutkrutaya/AbsentMotion")):
        proc = subprocess.run(
            ["gh", "pr", "list", "--repo", repo, "--state", "open", "--json", "number,title,headRefName"],
            capture_output=True,
            text=True,
            timeout=20,
            encoding="utf-8",
        )
        out[label] = json.loads(proc.stdout or "[]") if proc.returncode == 0 else []
    return {"upstream_open": len(out["upstream"]), "fork_open": len(out["fork"]), "prs": out}
