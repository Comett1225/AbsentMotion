import json
import os
import re
import zipfile
from pathlib import Path

from .core import (REGISTRY, ToolError, cache_dir, git, read_text, rel, resolve, s_array, s_bool, s_int, s_object, s_string,
                   sha256_file, write_json)
from .build_tools import CHECK_SCRIPTS


def parse_version_properties(root):
    path = root / "version.properties"
    if not path.exists():
        raise ToolError("version.properties not found")
    values = {}
    for line in read_text(path).splitlines():
        if "=" in line and not line.strip().startswith("#"):
            key, _, value = line.partition("=")
            values[key.strip()] = value.strip()
    return values


def version_tuple(name):
    parts = [int(part) for part in re.findall(r"\d+", name)[:3]]
    while len(parts) < 3:
        parts.append(0)
    return tuple(parts)


@REGISTRY.register("release.version_info", "release", "Read app versionName and versionCode from version.properties.",
                   raw={}, tags=["release", "version"], read_only=True)
def release_version_info(root, args):
    values = parse_version_properties(root)
    name = values.get("versionName", "0.0.0")
    code = int(values.get("versionCode", "0") or 0)
    return {"versionName": name, "versionNameParts": list(version_tuple(name)), "versionCode": code,
            "path": "version.properties"}


@REGISTRY.register("release.bump_version", "release", "Bump the versionName major/minor/patch or to an explicit value, and optionally versionCode.",
                   raw={"part": s_string("Part to bump", enum=["major", "minor", "patch"], default="patch"),
                        "version_name": s_string("Explicit versionName, overrides part", default=""),
                        "version_code": s_int("Explicit versionCode, 0 to leave unchanged", minimum=0, default=0),
                        "bump_code": s_bool("Increment versionCode by one", default=False),
                        "dry_run": s_bool("Report without writing", default=False)},
                   tags=["release", "version"], idempotent=True)
def release_bump_version(root, args):
    values = parse_version_properties(root)
    old_name = values.get("versionName", "0.0.0")
    old_code = int(values.get("versionCode", "0") or 0)
    if args.get("version_name"):
        new_name = args["version_name"]
        if not re.match(r"^\d+\.\d+\.\d+$", new_name):
            raise ToolError("version_name must be major.minor.patch")
    else:
        major, minor, patch = version_tuple(old_name)
        part = args.get("part", "patch")
        if part == "major":
            major, minor, patch = major + 1, 0, 0
        elif part == "minor":
            minor, patch = minor + 1, 0
        else:
            patch += 1
        new_name = f"{major}.{minor}.{patch}"
    new_code = int(args.get("version_code", 0) or 0)
    if new_code == 0 and args.get("bump_code", False):
        new_code = old_code + 1
    if new_code == 0:
        new_code = old_code
    changed = new_name != old_name or new_code != old_code
    if changed and not args.get("dry_run", False):
        path = root / "version.properties"
        path.write_text(f"versionName={new_name}\nversionCode={new_code}\n", encoding="utf-8")
    return {"old": {"versionName": old_name, "versionCode": old_code}, "new": {"versionName": new_name, "versionCode": new_code},
            "changed": changed, "dry_run": bool(args.get("dry_run", False))}


@REGISTRY.register("release.changelog_head", "release", "Parse the changelog into version sections with headings and bullets.",
                   raw={"limit": s_int("Maximum versions", minimum=1, maximum=50, default=5)}, tags=["release", "changelog"], read_only=True)
def release_changelog_head(root, args):
    path = root / "CHANGELOG.md"
    if not path.exists():
        return {"exists": False, "sections": []}
    lines = read_text(path).splitlines()
    sections = []
    current = None
    group = None
    for line in lines:
        match = re.match(r"^## \[([^\]]+)\](?: - (.+))?\s*$", line)
        if match:
            current = {"version": match.group(1), "date": match.group(2), "groups": {}, "lines": 0}
            sections.append(current)
            group = None
            continue
        if current is None:
            continue
        heading = re.match(r"^### (.+?)\s*$", line)
        if heading:
            group = heading.group(1)
            current["groups"].setdefault(group, [])
            continue
        if line.startswith("- ") and group:
            current["groups"][group].append(line[2:].strip())
            current["lines"] += 1
    limit = int(args.get("limit", 5))
    return {"exists": True, "count": len(sections), "sections": sections[:limit]}


@REGISTRY.register("release.changelog_add", "release", "Add a bullet to the Unreleased section of CHANGELOG.md, creating the group if needed.",
                   raw={"group": s_string("Group", enum=["Added", "Changed", "Fixed", "Removed"], default="Added"),
                        "text": s_string("Bullet text")}, required=["text"], tags=["release", "changelog"], idempotent=True)
def release_changelog_add(root, args):
    path = root / "CHANGELOG.md"
    if not path.exists():
        raise ToolError("CHANGELOG.md not found")
    text = read_text(path)
    bullet = f"- {args['text'].strip()}"
    if bullet in text:
        return {"path": "CHANGELOG.md", "added": False, "changed": False}
    lines = text.splitlines()
    unreleased = next((i for i, line in enumerate(lines) if line.strip() == "## [Unreleased]"), None)
    if unreleased is None:
        insert = next((i for i, line in enumerate(lines) if line.startswith("## [")), len(lines))
        block = ["## [Unreleased]", "", f"### {args.get('group', 'Added')}", bullet, ""]
        lines[insert:insert] = block
    else:
        end = next((i for i in range(unreleased + 1, len(lines)) if lines[i].startswith("## [")), len(lines))
        heading = f"### {args.get('group', 'Added')}"
        group_index = next((i for i in range(unreleased + 1, end) if lines[i].strip() == heading), None)
        if group_index is None:
            insert = unreleased + 1
            while insert < end and not lines[insert].strip():
                insert += 1
            lines[insert:insert] = [heading, bullet, ""]
        else:
            insert = group_index + 1
            while insert < end and lines[insert].startswith("- "):
                insert += 1
            lines.insert(insert, bullet)
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return {"path": "CHANGELOG.md", "added": True, "changed": True, "group": args.get("group", "Added")}


@REGISTRY.register("release.notes", "release", "Compose release notes for a version from CHANGELOG.md.",
                   raw={"version": s_string("Version name, empty for latest", default="")}, tags=["release", "notes"], read_only=True)
def release_notes(root, args):
    head = release_changelog_head(root, {"limit": 50})
    if not head.get("exists"):
        raise ToolError("CHANGELOG.md not found")
    sections = head["sections"]
    chosen = None
    if args.get("version"):
        chosen = next((section for section in sections if section["version"] == args["version"]), None)
    else:
        chosen = next((section for section in sections if section["version"] != "Unreleased"), sections[0] if sections else None)
    if chosen is None:
        raise ToolError("version not found in changelog")
    lines = [f"## {chosen['version']}" + (f" - {chosen['date']}" if chosen.get("date") else ""), ""]
    for group, items in chosen["groups"].items():
        lines.append(f"### {group}")
        lines.extend(f"- {item}" for item in items)
        lines.append("")
    return {"version": chosen["version"], "date": chosen.get("date"), "bullets": chosen["lines"], "markdown": "\n".join(lines).strip() + "\n"}


@REGISTRY.register("release.manifest", "release", "Create a release manifest with version, git commit, artifacts and checks.",
                   raw={"out": s_string("Optional JSON output path", default=""), "artifacts": s_array("Artifact paths to include", items=s_string("Path"), default=[])},
                   tags=["release", "manifest"], idempotent=True)
def release_manifest(root, args):
    version = release_version_info(root, {})
    head = git(root, "rev-parse", "HEAD")
    status = git(root, "status", "--porcelain")
    entries = []
    for item in args.get("artifacts") or []:
        path = resolve(root, item, must_exist=True, allow_dir=False)
        entries.append({"path": rel(root, path), "bytes": path.stat().st_size, "sha256": sha256_file(path)})
    check_file = cache_dir(root) / "check-suite.json"
    checks = json.loads(read_text(check_file)) if check_file.exists() else None
    manifest = {"versionName": version["versionName"], "versionCode": version["versionCode"],
                "commit": head["stdout"].strip() if head["returncode"] == 0 else "", "dirty": bool(status["stdout"].strip()),
                "artifacts": entries, "checks": checks}
    if args.get("out"):
        target = resolve(root, args["out"])
        write_json(target, manifest)
        manifest["path"] = rel(root, target)
    return manifest


@REGISTRY.register("release.checksums", "release", "Write a sorted SHA-256 checksum manifest for a directory.",
                   raw={"path": s_string("Directory"), "out": s_string("Output manifest path")}, required=["path", "out"],
                   tags=["release", "checksums"], idempotent=True)
def release_checksums(root, args):
    source = resolve(root, args["path"], must_exist=True)
    if not source.is_dir():
        raise ToolError("path must be a directory")
    rows = []
    for path in sorted(source.rglob("*")):
        if path.is_file():
            rows.append((sha256_file(path), path.relative_to(source).as_posix()))
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    text = "\n".join(f"{digest}  {name}" for digest, name in rows) + ("\n" if rows else "")
    changed = not target.exists() or read_text(target) != text
    if changed:
        target.write_text(text, encoding="utf-8")
    return {"path": rel(root, target), "files": len(rows), "changed": changed}


@REGISTRY.register("release.zip_dir", "release", "Zip a directory into an artifact archive with deterministic entry order.",
                   raw={"path": s_string("Source directory"), "out": s_string("Output zip path"), "prefix": s_string("Folder prefix inside zip", default="")},
                   required=["path", "out"], tags=["release", "package"], idempotent=True)
def release_zip_dir(root, args):
    source = resolve(root, args["path"], must_exist=True)
    if not source.is_dir():
        raise ToolError("path must be a directory")
    target = resolve(root, args["out"])
    target.parent.mkdir(parents=True, exist_ok=True)
    prefix = args.get("prefix", "").strip("/")
    files = sorted(path for path in source.rglob("*") if path.is_file())
    with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED) as archive:
        for path in files:
            arcname = path.relative_to(source).as_posix()
            if prefix:
                arcname = f"{prefix}/{arcname}"
            archive.write(path, arcname)
    return {"path": rel(root, target), "files": len(files), "bytes": target.stat().st_size}


@REGISTRY.register("release.package_windows", "release", "Package an AbsentMotion app folder into AbsentMotion-windows-x64.zip.",
                   raw={"app_dir": s_string("Path to the app folder containing AbsentMotion.exe"), "out": s_string("Output zip path")},
                   required=["app_dir", "out"], tags=["release", "package"], idempotent=True)
def release_package_windows(root, args):
    source = resolve(root, args["app_dir"], must_exist=True)
    if not source.is_dir():
        raise ToolError("app_dir must be a directory")
    has_exe = (source / "AbsentMotion.exe").exists() or any(path.name == "AbsentMotion.exe" for path in source.rglob("AbsentMotion.exe"))
    if not has_exe:
        raise ToolError("AbsentMotion.exe not found inside app_dir")
    return {**release_zip_dir(root, {"path": args["app_dir"], "out": args["out"]}), "exe": True}


@REGISTRY.register("release.apk_info", "release", "Inspect an APK archive for manifest, dex, native libraries and size.",
                   raw={"path": s_string("APK file")}, required=["path"], tags=["release", "apk"], read_only=True)
def release_apk_info(root, args):
    path = resolve(root, args["path"], must_exist=True, allow_dir=False)
    try:
        with zipfile.ZipFile(path) as archive:
            names = archive.namelist()
    except zipfile.BadZipFile as error:
        raise ToolError("not a valid APK archive") from error
    libs = sorted({name.split("/")[1] for name in names if name.startswith("lib/") and name.count("/") >= 3})
    return {"path": rel(root, path), "bytes": path.stat().st_size, "entries": len(names), "has_manifest": "AndroidManifest.xml" in names,
            "dex_files": sum(1 for name in names if name.endswith(".dex")), "abis": libs,
            "native_libs": [name for name in names if name.startswith("lib/") and name.endswith(".so")][:40]}


@REGISTRY.register("release.publish_plan", "release", "Return publishing steps for apk, windows or site artifacts.",
                   raw={"target": s_string("Publishing target", enum=["apk", "windows", "site", "all"], default="all")},
                   tags=["release", "publish"], read_only=True)
def release_publish_plan(root, args):
    version = release_version_info(root, {})
    plans = {
        "apk": ["run the build workflow to produce foss-apk, compat-apk and x86_64-apk", "verify apk_check.py and api_floor.py output",
                "attach APKs to the GitHub release and update the F-Droid metadata"],
        "windows": ["run windows-app.yml on the win-build branch", "download AbsentMotion-windows-x64 artifact",
                    "publish the zip and its SHA-256 checksum"],
        "site": ["update CHANGELOG.md", "run site build tools", "publish site files"],
    }
    target = args.get("target", "all")
    chosen = plans if target == "all" else {target: plans[target]}
    steps = []
    for key, items in chosen.items():
        steps.append({"target": key, "steps": items})
    return {"version": version, "plans": steps}


@REGISTRY.register("release.whats_new", "release", "List what's-new pages and report whether one exists for the current version.",
                   raw={}, tags=["release", "content"], read_only=True)
def release_whats_new(root, args):
    version = parse_version_properties(root)["versionName"]
    directory = root / "shared" / "assets" / "whats-new"
    files = sorted(path.name for path in directory.glob("*.md")) if directory.is_dir() else []
    return {"version": version, "current_page": f"{version}.md" if f"{version}.md" in files else None, "pages": files}


@REGISTRY.register("release.license_inventory", "release", "Inventory license and notice files in the repository.",
                   raw={}, tags=["release", "compliance"], read_only=True)
def release_license_inventory(root, args):
    names = ["LICENSE", "NOTICE", "PRIVACY.md", "THIRD_PARTY_NOTICES.md", "COMMUNITY_GUIDELINES.md"]
    rows = []
    for name in names:
        path = root / name
        rows.append({"name": name, "exists": path.exists(), "bytes": path.stat().st_size if path.exists() else 0})
    compressed = root / "shared" / "assets" / "licenses.txt.gz"
    return {"files": rows, "licenses_gz": compressed.exists(), "complete": all(row["exists"] for row in rows if row["name"] in ("LICENSE", "NOTICE"))}


@REGISTRY.register("release.preflight", "release", "Aggregate version, changelog, git state and stored check results before release.",
                   raw={"run_checks": s_bool("Run quick checks now", default=False)},
                   tags=["release", "verify"], idempotent=True)
def release_preflight(root, args):
    version = release_version_info(root, {})
    status = git(root, "status", "--porcelain")
    head = release_changelog_head(root, {"limit": 2})
    unreleased = next((section for section in head.get("sections", []) if section["version"] == "Unreleased"), None)
    checks = None
    if args.get("run_checks", False):
        from .build_tools import build_check_suite
        checks = build_check_suite(root, {"checks": ["comment_check", "ui_contract_check", "remaining_contract_check", "effect_lint"], "store": True})
    else:
        stored = cache_dir(root) / "check-suite.json"
        if stored.exists():
            checks = json.loads(read_text(stored))
    problems = []
    if status["stdout"].strip():
        problems.append("worktree is dirty")
    if unreleased and unreleased["lines"] == 0:
        problems.append("Unreleased changelog section is empty")
    if checks is not None and not checks.get("passed"):
        problems.append("check suite failed")
    return {"version": version, "dirty": bool(status["stdout"].strip()), "unreleased_bullets": unreleased["lines"] if unreleased else 0,
            "checks": checks, "problems": problems, "ready": not problems}


@REGISTRY.register("release.tag_plan", "release", "Suggest a release tag, commit message and commands for the current version.",
                   raw={}, tags=["release", "publish"], read_only=True)
def release_tag_plan(root, args):
    version = release_version_info(root, {})
    tags = git(root, "tag", "--sort=-creatordate")
    latest = tags["stdout"].splitlines()[0] if tags["returncode"] == 0 and tags["stdout"].strip() else ""
    since = git(root, "log", f"{latest}..HEAD", "--oneline") if latest else git(root, "log", "-5", "--oneline")
    commits = [line for line in since["stdout"].splitlines() if line.strip()]
    tag = "v" + version["versionName"]
    return {"tag": tag, "version": version, "previous_tag": latest, "commits_since": commits[:30],
            "commands": [f"git tag -a {tag} -m \"AbsentMotion {version['versionName']}\"", f"git push origin {tag}"]}


@REGISTRY.register("release.preflight_checks", "release", "Report which release checks are available and their allowlist status.",
                   raw={}, tags=["release", "verify"], read_only=True)
def release_preflight_checks(root, args):
    rows = []
    for name in CHECK_SCRIPTS:
        path = root / "tools" / (name + ".py")
        rows.append({"check": name, "exists": path.exists()})
    return {"checks": rows, "available": sum(1 for row in rows if row["exists"])}


@REGISTRY.register("release.store_result", "release", "Store a tool or check result under build/mcp/cache for later preflight.",
                   raw={"name": s_string("Result name"), "result": s_object("JSON result object")},
                   required=["name", "result"], tags=["release", "state"], idempotent=True)
def release_store_result(root, args):
    if not re.match(r"^[a-z0-9][a-z0-9_-]*$", args["name"]):
        raise ToolError("name must be a simple identifier")
    path = cache_dir(root) / f"{args['name']}.json"
    changed = write_json(path, args["result"])
    return {"path": rel(root, path), "changed": changed}
