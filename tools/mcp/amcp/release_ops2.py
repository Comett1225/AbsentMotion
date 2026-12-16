import json
import re
from pathlib import Path

from .core import REGISTRY, ToolError, git, list_files, read_json, read_text, rel, resolve, s_array, s_bool, s_int, s_number, s_object, s_string, write_json


def _version(root):
    path = Path(root) / "version.properties"
    if not path.exists():
        raise ToolError("version.properties not found")
    values = {}
    for line in read_text(path).splitlines():
        if "=" in line:
            key, value = line.split("=", 1)
            values[key.strip()] = value.strip()
    return path, values


def _changelog_path(root):
    for name in ("CHANGELOG.md", "docs/CHANGELOG.md"):
        path = Path(root) / name
        if path.exists():
            return path
    raise ToolError("changelog not found")


@REGISTRY.register("release.changelog_versions", "release", "All versions in the changelog with entry counts.",
                   read_only=True, tags=["release"])
def release_changelog_versions(root, args):
    text = read_text(_changelog_path(root))
    sections = re.findall(r"(?m)^#{2,3}\s+v?([\d.]+)\b[^\n]*", text)
    counts = re.findall(r"(?m)^#{2,3}\s+v?([\d.]+)\b[^\n]*\n(?:(?!#{2,3}).*\n?)*", text)
    return {"versions": sections[:60], "count": len(sections),
            "entry_counts": {m[0]: len(re.findall(r"(?m)^[-*]\s", m[1])) for m in
                             re.findall(r"(?m)^#{2,3}\s+v?([\d.]+)\b[^\n]*\n((?:(?!#{2,3}).*\n?)*)", text)[:40]}}


@REGISTRY.register("release.changelog_untagged", "release", "Commits since the last changelog version, grouped by prefix.",
                   properties={"count": s_int("Value", minimum=1, maximum=200, default=30)}, read_only=True, tags=["release"])
def release_changelog_untagged(root, args):
    _, values = _version(root)
    current = values.get("versionName", "0.0.0")
    text = read_text(_changelog_path(root))
    logged = current in text
    raw = git(root, "log", f"-{args.get('count', 30)}", "--format=%s", "--no-merges")
    subjects = [line for line in raw["stdout"].splitlines() if line.strip()]
    groups = {}
    for subject in subjects:
        prefix = subject.split(":")[0].strip() if ":" in subject else "misc"
        groups.setdefault(prefix, []).append(subject)
    return {"current_version": current, "already_logged": logged, "commits": len(subjects), "groups": groups}


@REGISTRY.register("release.notes_draft", "release", "Draft release notes from changelog head or recent commits.",
                   properties={"source": s_string("changelog | commits", enum=["changelog", "commits"], default="changelog"),
                               "limit": s_int("Value", minimum=1, maximum=30, default=10)},
                   read_only=True, tags=["release"])
def release_notes_draft(root, args):
    if args.get("source") == "commits":
        raw = git(root, "log", f"-{args.get('limit', 10)}", "--format=%s", "--no-merges")
        bullets = [f"- {line}" for line in raw["stdout"].splitlines() if line.strip()]
    else:
        text = read_text(_changelog_path(root))
        section = re.search(r"(?m)^#{2,3}\s+v?[\d.]+[^\n]*\n((?:(?!#{2,3}).*\n?)*)", text)
        bullets = [f"- {line.strip('-* ')}" for line in (section.group(1).splitlines() if section else [])
                   if line.strip().startswith(("-", "*"))][:args.get("limit", 10)]
    return {"bullets": bullets, "count": len(bullets)}


@REGISTRY.register("release.version_suggest", "release", "Preview major/minor/patch bumps without writing.",
                   read_only=True, tags=["release"])
def release_version_suggest(root, args):
    _, values = _version(root)
    name = values.get("versionName", "0.0.0")
    parts = [int(x) if x.isdigit() else 0 for x in name.split(".")]
    while len(parts) < 3:
        parts.append(0)
    return {"current": name, "major": f"{parts[0] + 1}.0.0", "minor": f"{parts[0]}.{parts[1] + 1}.0",
            "patch": f"{parts[0]}.{parts[1]}.{parts[2] + 1}", "code": values.get("versionCode")}


@REGISTRY.register("release.version_set", "release", "Write an explicit versionName (and optional versionCode) to version.properties.",
                   properties={"version_name": s_string("Value", ), "version_code": s_int("Value", minimum=1)},
                   required=["version_name"], idempotent=False, tags=["release"])
def release_version_set(root, args):
    if not re.match(r"^\d+\.\d+\.\d+$", args["version_name"]):
        raise ToolError("versionName must be x.y.z")
    path, values = _version(root)
    code = args.get("version_code") or int(values.get("versionCode", "1") or 1)
    path.write_text(f"versionName={args['version_name']}\nversionCode={code}\n", encoding="utf-8")
    return {"versionName": args["version_name"], "versionCode": code, "path": "version.properties"}


@REGISTRY.register("release.consistency_check", "release", "Cross-check version.properties, gradle and changelog agreement.",
                   read_only=True, tags=["release"])
def release_consistency_check(root, args):
    _, values = _version(root)
    current = values.get("versionName", "0.0.0")
    checks = []
    gradle_path = Path(root) / "android/build.gradle.kts"
    if gradle_path.exists():
        text = read_text(gradle_path)
        gradle_version = re.search(r"versionName\s*[\"']([^\"']+)", text)
        checks.append({"source": "android/build.gradle.kts", "value": gradle_version.group(1) if gradle_version else None,
                       "match": bool(gradle_version and gradle_version.group(1) == current)})
    changelog = read_text(_changelog_path(root))
    checks.append({"source": "changelog", "value": current, "match": current in changelog})
    store_files = list_files(root, ".", "*store*", max_results=40)
    checks.append({"source": "store_files_found", "value": [rel(root, f) for f in store_files][:5], "match": True})
    return {"versionName": current, "versionCode": values.get("versionCode"), "checks": checks,
            "all_match": all(c["match"] for c in checks)}


@REGISTRY.register("release.branch_status", "release", "Release readiness: uncommitted files, unpushed commits, open items.",
                   read_only=True, tags=["release"])
def release_branch_status(root, args):
    status = git(root, "status", "--porcelain")
    branch = git(root, "rev-parse", "--abbrev-ref", "HEAD")["stdout"].strip()
    unpushed = git(root, "rev-list", "--count", "@{upstream}..HEAD")
    todo = git(root, "log", "--oneline", "-5", "--format=%s")
    return {"branch": branch, "dirty_files": len([l for l in status["stdout"].splitlines() if l.strip()]),
            "unpushed": unpushed["stdout"].strip() if unpushed["returncode"] == 0 else "no-upstream",
            "recent": [line for line in todo["stdout"].splitlines() if line.strip()]}


@REGISTRY.register("release.hotfix_plan", "release", "Print a hotfix checklist for the current version.",
                   read_only=True, tags=["release"])
def release_hotfix_plan(root, args):
    _, values = _version(root)
    name = values.get("versionName", "0.0.0")
    parts = name.split(".")
    patch = f"{parts[0]}.{parts[1]}.{int(parts[2]) + 1}" if len(parts) == 3 and parts[2].isdigit() else name
    return {"version": name, "next_patch": patch,
            "steps": ["branch from the release tag", "apply the fix", "bump patch version",
                      "update the changelog", "run build.run_check", "tag and push", "open the PR"]}


@REGISTRY.register("release.rollout_plan", "release", "Staged rollout percentages and pause criteria.",
                   properties={"stages": s_array("Percentages", default=["10", "50", "100"])},
                   read_only=True, tags=["release"])
def release_rollout_plan(root, args):
    stages = args.get("stages") or ["10", "50", "100"]
    plan = []
    previous = 0
    for stage in stages:
        plan.append({"percent": stage, "delta": int(stage) - previous,
                     "gate": "crash-free >= 99.5% and no new top crashers for 24h"})
        previous = int(stage)
    return {"plan": plan, "total": previous}


@REGISTRY.register("release.store_assets_check", "release", "Verify store asset files exist (icons, screenshots, notes).",
                   read_only=True, tags=["release"])
def release_store_assets_check(root, args):
    candidates = []
    for f in Path(root).rglob("*"):
        if ".git" in f.parts or "build" in f.parts:
            continue
        lowered = f.name.lower()
        if lowered.endswith((".png", ".jpg", ".webp")) and any(tag in lowered for tag in ("icon", "feature", "screenshot", "phone")):
            candidates.append(rel(root, f))
        if lowered.startswith("whatsnew") or lowered == "release_notes.txt":
            candidates.append(rel(root, f))
    return {"found": candidates[:40], "count": len(candidates),
            "missing_common": [name for name in ("ic_launcher-playstore.png",) if name not in {c.split("/")[-1] for c in candidates}]}


@REGISTRY.register("release.license_report_md", "release", "Markdown license report from release.license_inventory data.",
                   properties={"out": s_string("Value", default="build/mcp/work/licenses.md")}, idempotent=False, tags=["release"])
def release_license_report_md(root, args):
    from . import release_tools
    inventory = release_tools.REGISTRY.get("release.license_inventory").handler(Path(root).resolve(), {})
    lines = ["# Licenses", ""]
    entries = inventory.get("licenses") if isinstance(inventory, dict) else inventory
    if isinstance(entries, dict):
        entries = [{"name": k, **v} if isinstance(v, dict) else {"name": k, "value": v} for k, v in entries.items()]
    for entry in (entries or [])[:100]:
        lines.append(f"- {entry.get('name')}: {entry.get('license') or entry.get('value') or 'unknown'}")
    out = resolve(root, args.get("out") or "build/mcp/work/licenses.md", allow_dir=False)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return {"out": rel(root, out), "entries": len(entries or [])}


@REGISTRY.register("release.whats_new_strings", "release", "Locate and read the whats-new string resources per locale.",
                   properties={"max": s_int("Value", minimum=1, maximum=60, default=25)}, read_only=True, tags=["release", "i18n"])
def release_whats_new_strings(root, args):
    import xml.etree.ElementTree as ET
    hits = []
    for f in list_files(root, "shared/res", "strings.xml", max_results=60):
        tree = ET.parse(f)
        nodes = [node for node in tree.getroot().findall("string") if "whats" in (node.get("name") or "").lower()]
        if nodes:
            hits.append({"locale": f.parent.name, "keys": {node.get("name"): (node.text or "")[:160] for node in nodes}})
        if len(hits) >= args.get("max", 25):
            break
    return {"locales": len(hits), "hits": hits}


@REGISTRY.register("release.changelog_append", "release", "Add a bullet under the current version section of the changelog.",
                   properties={"text": s_string("Bullet text without the dash"), "version": s_string("Target version, default current")},
                   required=["text"], idempotent=False, tags=["release"])
def release_changelog_append(root, args):
    _, values = _version(root)
    version = args.get("version") or values.get("versionName", "0.0.0")
    path = _changelog_path(root)
    lines = read_text(path).splitlines()
    target = None
    for i, line in enumerate(lines):
        if re.match(rf"(?m)^#{2,3}\s+v?{re.escape(version)}\b", line):
            target = i
            break
    if target is None:
        insert = [f"## {version}", "", f"- {args['text']}", ""]
        anchor = 0
        for i, line in enumerate(lines):
            if line.startswith("# ") and i > 0:
                anchor = i
                break
        lines[anchor:anchor] = insert
        inserted = True
    else:
        end = target + 1
        while end < len(lines) and lines[end].strip().startswith(("-", "*")):
            end += 1
        lines.insert(end, f"- {args['text']}")
        inserted = False
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return {"changelog": path.name, "created_section": inserted, "version": version}


@REGISTRY.register("release.tag_preview", "release", "Preview the git tag name and message for the current version.",
                   read_only=True, tags=["release"])
def release_tag_preview(root, args):
    _, values = _version(root)
    name = values.get("versionName", "0.0.0")
    raw = git(root, "tag", "-l", f"v{name}")
    return {"tag": f"v{name}", "exists": bool(raw["stdout"].strip()), "code": values.get("versionCode"),
            "message": f"Release {name}"}
