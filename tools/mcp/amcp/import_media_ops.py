import re
import xml.etree.ElementTree as ET
from pathlib import Path

from .core import REGISTRY, ToolError, rel, resolve, s_array, s_bool, s_string

VIDEO = {"mp4", "mov", "webm", "mkv", "3gp"}
IMAGE = {"png", "jpg", "jpeg", "webp", "gif", "bmp", "heic", "heif", "svg"}
AUDIO = {"mp3", "m4a", "wav", "ogg", "flac", "aac"}
ALL_KINDS = VIDEO | IMAGE | AUDIO


def kind_of(name: str) -> str | None:
    ext = name.rsplit(".", 1)[-1].lower()
    return "video" if ext in VIDEO else "image" if ext in IMAGE else "audio" if ext in AUDIO else None


def media_uris(xml_text: str) -> list[str]:
    uris = re.findall(r'<media\b[^>]*\buri="([^"]+)"', xml_text)
    uris += re.findall(r'\buri="([^"]+)"', xml_text)
    return list(dict.fromkeys(u for u in uris if u and not u.startswith(("amproj:", "settings"))))


def lookup_name(uri: str) -> str:
    import html
    return html.unescape(uri.split("/")[-1].split("\\")[-1].split("?")[0])


def match_score(candidate: Path, original: str) -> int:
    folder = original.replace("\\", "/").split("/")[-2:-1]
    rel = str(candidate.parent).replace("\\", "/")
    score = 3 if candidate.name.lower() == lookup_name(original).lower() else 0
    if folder and rel.lower().endswith(folder[0].lower()):
        score += 2
    return score


def check_media(root, args) -> dict:
    xml_path = resolve(root, args["xml"], must_exist=True, allow_dir=False)
    text = xml_path.read_text(encoding="utf-8", errors="replace")
    folders = [xml_path.parent]
    for extra in args.get("folders") or []:
        folders.append(resolve(root, extra, must_exist=True))
    declared_sizes = {}
    try:
        for node in ET.fromstring(text).iter("media"):
            uri = node.get("uri") or ""
            declared_sizes[uri] = int(node.get("size") or 0)
    except ET.ParseError:
        pass
    report = []
    for uri in media_uris(text):
        name = lookup_name(uri)
        kind = kind_of(name)
        candidates = []
        for folder in folders:
            if not folder.is_dir():
                continue
            for f in folder.rglob(name if name else "*"):
                if f.is_file() and (kind is None or f.suffix.lstrip(".").lower() in ALL_KINDS):
                    candidates.append(f)
        candidates = sorted(set(candidates), key=lambda f: -match_score(f, uri))
        wanted = declared_sizes.get(uri, 0)
        exact = [f for f in candidates if wanted <= 0 or f.stat().st_size == wanted]
        picked = (exact or candidates)[:1]
        if picked:
            f = picked[0]
            rule = "name+size+path" if exact and len(candidates) > 1 else "name+size" if exact else "name-only"
            report.append({"uri": uri[:120], "name": name, "kind": kind or "?", "status": "found",
                           "rule": rule, "file": rel(root, f), "size": f.stat().st_size,
                           "candidates": len(candidates)})
        else:
            report.append({"uri": uri[:120], "name": name, "kind": kind or "?", "status": "missing", "rule": "none"})
    missing = [r for r in report if r["status"] == "missing"]
    return {"checked": len(report), "found": len(report) - len(missing), "missing": len(missing), "report": report[:200]}


@REGISTRY.register("import.check_media", "import", "Diagnose which media files of an XML scene would resolve on-device and by which rule.",
                   properties={"xml": s_string("Scene XML file"), "folders": s_array("Extra folders to search besides the XML folder"),
                               "strict": s_bool("Require exact size match when available", default=True)},
                   required=["xml"], read_only=True, tags=["import", "media"])
def import_check_media(root, args):
    return check_media(root, args)


@REGISTRY.register("import.relink_simulate", "import", "Simulate the on-device relink rules over a folder of scenes and produce a markdown report.",
                   properties={"scenes": s_array("Scene XML files"), "folders": s_array("Media folders"), "out": s_string("Report path", default="build/mcp/work/import_report.md")},
                   required=["scenes"], idempotent=False, tags=["import"])
def import_relink_simulate(root, args):
    lines = ["# Import relink simulation", ""]
    total = {"found": 0, "missing": 0}
    for scene in args["scenes"]:
        result = check_media(root, {"xml": scene, "folders": args.get("folders") or []})
        total["found"] += result["found"]
        total["missing"] += result["missing"]
        lines += [f"## {rel(root, resolve(root, scene, must_exist=True, allow_dir=False))}",
                  f"found: {result['found']}, missing: {result['missing']}", ""]
        for row in result["report"]:
            lines.append(f"- `{row['name']}` — {row['status']} ({row['rule']})")
        lines.append("")
    out = resolve(root, args.get("out") or "build/mcp/work/import_report.md", allow_dir=False)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text("\n".join(lines), encoding="utf-8")
    return {"total": total, "out": rel(root, out)}
