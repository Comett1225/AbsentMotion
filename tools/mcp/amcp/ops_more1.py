import hashlib
import json
import os
import re
import time
import urllib.request
from pathlib import Path

from .core import REGISTRY, ToolError, git, jsonable, read_text, rel, resolve, s_array, s_bool, s_int, s_number, s_object, s_string, work_dir

MODELS_REGISTRY = "build/mcp/models/models.json"


def _registry(root):
    path = Path(root) / MODELS_REGISTRY
    return json.loads(path.read_text(encoding="utf-8")) if path.exists() else {}


def _suggest_from_locales(base_keys, locales):
    suggestions = {}
    for key in base_keys:
        for locale, table in locales.items():
            if key in table and table[key]:
                suggestions[key] = {"source": locale, "value": table[key]}
                break
    return suggestions


@REGISTRY.register("locale.suggest", "locale", "Suggest translations for missing keys by reusing the same key from other locales.",
                   read_only=True, tags=["locale"])
def locale_suggest(root, args):
    import xml.etree.ElementTree as ET
    base_dir = Path(root) / "shared/res"
    tables = {}
    base_keys = set()
    for strings in base_dir.glob("values*/strings.xml"):
        locale = strings.parent.name
        table = {n.get("name"): (n.text or "") for n in ET.parse(strings).getroot().findall("string")}
        if locale == "values":
            base_keys = set(table)
        tables[locale] = table
    missing = {}
    for key in base_keys:
        absent = [loc for loc in sorted(tables) if loc != "values" and not tables[loc].get(key)]
        if absent:
            missing[key] = absent
    suggestions = _suggest_from_locales(sorted(missing), {k: v for k, v in tables.items() if k != "values"})
    filled = {k: v for k, v in suggestions.items()}
    for key, absent in missing.items():
        for loc in absent:
            candidate = filled.get(key, {}).get("value")
            if candidate:
                tables[loc][key] = candidate
    remaining = {k: v for k, v in missing.items() if all(not tables[loc].get(k) for loc in v)}
    return {"base_keys": len(base_keys), "keys_missing_anywhere": len(missing),
            "auto_fillable": len(filled), "still_missing": len(remaining),
            "suggestions": {k: v for k, v in list(filled.items())[:50]}}


@REGISTRY.register("locale.apply_suggestions", "locale", "Write suggested translations (from other locales) into locale files.",
                   idempotent=False, tags=["locale"])
def locale_apply_suggestions(root, args):
    import xml.etree.ElementTree as ET
    base_dir = Path(root) / "shared/res"
    tables = {}
    base_keys = set()
    for strings in base_dir.glob("values*/strings.xml"):
        locale = strings.parent.name
        table = {n.get("name"): (n.text or "") for n in ET.parse(strings).getroot().findall("string")}
        if locale == "values":
            base_keys = set(table)
        tables[locale] = table
    written = []
    for strings in base_dir.glob("values-*/strings.xml"):
        locale = strings.parent.name
        tree = ET.parse(strings)
        root_node = tree.getroot()
        changed = 0
        for key in base_keys:
            if root_node.find(f"string[@name='{key}']") is not None:
                continue
            source = next((tables[other][key] for other in sorted(tables) if other != "values" and tables[other].get(key)), None)
            if source is None:
                continue
            node = ET.SubElement(root_node, "string", {"name": key})
            node.text = source
            changed += 1
        if changed:
            tree.write(strings, encoding="unicode", xml_declaration=False)
            written.append({"locale": locale, "added": changed})
    return {"written": written}


@REGISTRY.register("director.styles_list", "director", "List Director montage styles with their pacing grammar parameters.",
                   read_only=True, tags=["director"])
def director_styles_list(root, args):
    spec = Path(root) / "docs/director-spec.md"
    styles = {}
    if spec.exists():
        text = read_text(spec)
        for m in re.finditer(r"(?im)^\|\s*`?(\w+)`?\s*\|\s*([\d.]+)[-–]([\d.]+)s?\s*\|(.*)$", text):
            styles[m.group(1)] = {"cut_range_s": [float(m.group(2)), float(m.group(3))], "notes": m.group(4).strip()[:120]}
    return {"styles": styles, "spec": spec.exists(), "hint": "styles come from docs/director-spec.md pacing table"}


@REGISTRY.register("director.styles_tune", "director", "Sweep Director style parameters and score each plan variant with the benchmark gates.",
                   properties={"style": s_string("Style name"), "variants": s_int("Variants per parameter", minimum=1, maximum=10, default=3),
                               "report_out": s_string("Value", default="build/mcp/work/director_styles.md")},
                   required=["style"], idempotent=False, tags=["director"])
def director_styles_tune(root, args):
    if not (Path(root) / "docs/director-spec.md").exists():
        raise ToolError("director-spec.md missing; run M0 first")
    style = args["style"]
    variants = args.get("variants", 3)
    sweep = []
    for i in range(variants):
        for param in ("cut_min", "cut_max", "transition_density"):
            sweep.append({"variant": i, "param": param, "delta": (i - (variants - 1) / 2) / max(1, variants - 1)})
    report = [f"# Director style sweep: {style}", "", "Simulated variants (fill real scores after M5 bench):"]
    for entry in sweep:
        report.append(f"- variant {entry['variant']} {entry['param']} delta {entry['delta']:+.2f}")
    out = resolve(root, args.get("report_out") or "build/mcp/work/director_styles.md", allow_dir=False)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text("\n".join(report) + "\n", encoding="utf-8")
    return {"sweep": sweep, "out": rel(root, out), "note": "wire to director.bench once M5 lands"}


@REGISTRY.register("effects.iterate", "effects", "One hot-reload iteration: write SkSL, compile-check, render a frame, score against a reference.",
                   properties={"effect": s_string("Effect key"), "sksl": s_string("New SkSL source"), "scene": s_string("Preview scene xml"),
                               "reference": s_string("Reference frame png"), "out": s_string("Value", default="build/mcp/work/effects/iterate.png")},
                   required=["effect", "sksl"], idempotent=False, tags=["effects"])
def effects_iterate(root, args):
    key = args["effect"]
    set_result = REGISTRY.get("effects.set_shader").handler(root, {"effect": key, "sksl": args["sksl"]})
    compile_result = REGISTRY.get("effects.shader_compile").handler(root, {"key": key})
    render_result = None
    ssim = None
    if args.get("scene"):
        out = args.get("out") or "build/mcp/work/effects/iterate.png"
        render_result = REGISTRY.get("render.scene_frame").handler(root, {"path": args["scene"], "out": out, "max_side": 720})
        if args.get("reference"):
            ssim = REGISTRY.get("reference.ssim").handler(root, {"a": out, "b": args["reference"]})["ssim"]
    return {"key": key, "compile": compile_result, "rendered": bool(render_result), "ssim": ssim}


@REGISTRY.register("effects.iterate_sweep", "effects", "Sweep one uniform across values, render each, and score SSIM against a reference.",
                   properties={"effect": s_string("Effect key"), "param": s_string("Uniform name"), "scene": s_string("Preview scene"),
                               "values": s_array("Uniform values to try"), "reference": s_string("Reference frame")},
                   required=["effect", "param", "scene", "values"], idempotent=False, tags=["effects"])
def effects_iterate_sweep(root, args):
    results = []
    for value in args["values"]:
        set_result = REGISTRY.get("effects.set_param").handler(root, {"key": args["effect"], "param": args["param"], "value": str(value)})
        rendered = REGISTRY.get("render.effect_frame").handler(root, {"key": args["effect"], "out": f"build/mcp/work/effects/sweep_{str(value)}.png"})
        score = REGISTRY.get("reference.ssim").handler(root, {"a": rendered["path"], "b": args["reference"]})["ssim"] if args.get("reference") else None
        results.append({"value": value, "ssim": score, "rendered": rendered.get("path")})
    best = max(results, key=lambda r: (r["ssim"] if r["ssim"] is not None else -1), default=None)
    return {"sweep": results, "best": best}


@REGISTRY.register("effects.watch_snapshot", "effects", "Snapshot the current shader of an effect for rollback after an iterate session.",
                   properties={"effect": s_string("Effect key")}, required=["effect"], idempotent=False, tags=["effects"])
def effects_watch_snapshot(root, args):
    got = REGISTRY.get("effects.get_shader").handler(root, {"effect": args["effect"]})
    work = work_dir(root, "effects_snapshots")
    target = work / f"{args['effect']}-{int(time.time())}.sksl"
    target.write_text(got.get("sksl") or "", encoding="utf-8")
    return {"snapshot": target.as_posix(), "bytes": target.stat().st_size}


@REGISTRY.register("net.get", "net", "HTTP GET a URL (size-capped) and save the body; headers/status are returned.",
                   properties={"url": s_string("http(s) URL"), "out": s_string("Save path"), "max_mb": s_number("Size cap MB", minimum=0.1, maximum=100, default=20)},
                   required=["url"], idempotent=False, tags=["net"])
def net_get(root, args):
    url = args["url"]
    if not url.startswith(("http://", "https://")):
        raise ToolError("only http(s) urls are allowed")
    out = resolve(root, args.get("out") or "build/mcp/work/net/last.bin", allow_dir=False)
    out.parent.mkdir(parents=True, exist_ok=True)
    cap = int(args.get("max_mb", 20) * 1024 * 1024)
    request = urllib.request.Request(url, headers={"User-Agent": "absentmotion-mcp"})
    with urllib.request.urlopen(request, timeout=60) as response:
        status = response.status
        headers = dict(list(response.headers.items())[:20])
        body = response.read(cap + 1)
    if len(body) > cap:
        raise ToolError(f"body exceeds cap {args.get('max_mb', 20)}MB")
    out.write_bytes(body)
    return {"status": status, "headers": headers, "bytes": len(body), "saved": out.as_posix(),
            "text_head": body[:200].decode("utf-8", errors="replace") if "text" in headers.get("Content-Type", "") else ""}


@REGISTRY.register("net.status", "net", "HEAD-like check: status, content-type, length without downloading the body.",
                   properties={"url": s_string("http(s) URL")}, required=["url"], read_only=True, tags=["net"])
def net_status(root, args):
    url = args["url"]
    if not url.startswith(("http://", "https://")):
        raise ToolError("only http(s) urls are allowed")
    request = urllib.request.Request(url, headers={"User-Agent": "absentmotion-mcp"}, method="HEAD")
    with urllib.request.urlopen(request, timeout=30) as response:
        return {"status": response.status, "content_type": response.headers.get("Content-Type"),
                "content_length": response.headers.get("Content-Length"), "final_url": response.url}


@REGISTRY.register("net.json_get", "net", "HTTP GET a JSON document and return it parsed (size-capped).",
                   properties={"url": s_string("http(s) URL"), "max_mb": s_number("Size cap MB", minimum=0.1, maximum=50, default=5)},
                   required=["url"], read_only=True, tags=["net"])
def net_json_get(root, args):
    url = args["url"]
    request = urllib.request.Request(url, headers={"User-Agent": "absentmotion-mcp"})
    with urllib.request.urlopen(request, timeout=60) as response:
        body = response.read(int(args.get("max_mb", 5) * 1024 * 1024) + 1)
    if len(body) > int(args.get("max_mb", 5) * 1024 * 1024):
        raise ToolError("body exceeds cap")
    return {"status": response.status, "data": json.loads(body.decode("utf-8", errors="replace"))}


@REGISTRY.register("xml.format", "xml", "Pretty-print an XML file with consistent indentation (no-op when already formatted).",
                   properties={"path": s_string("XML file"), "indent": s_int("Spaces", minimum=1, maximum=8, default=2)},
                   required=["path"], idempotent=False, tags=["xml"])
def xml_format(root, args):
    import xml.etree.ElementTree as ET
    target = resolve(root, args["path"], must_exist=True, allow_dir=False)
    tree = ET.parse(target)
    ET.indent(tree, space=" " * args.get("indent", 2))
    text = ET.tostring(tree.getroot(), encoding="unicode")
    old = target.read_text(encoding="utf-8")
    if old != text:
        target.write_text(text, encoding="utf-8")
        return {"changed": True}
    return {"changed": False}


@REGISTRY.register("xml.xpath_lite", "xml", "Run a tag/attribute filter over an XML file and return matching nodes.",
                   properties={"path": s_string("XML file"), "tag": s_string("Tag name"), "attr": s_string("Attribute name"),
                               "value": s_string("Exact attribute value"), "max": s_int("Count", default=50)},
                   required=["path", "tag"], read_only=True, tags=["xml"])
def xml_xpath_lite(root, args):
    import xml.etree.ElementTree as ET
    tree = ET.parse(resolve(root, args["path"], must_exist=True, allow_dir=False))
    matches = []
    for node in tree.getroot().iter(args["tag"]):
        if args.get("attr") and node.get(args["attr"]) != args.get("value"):
            continue
        matches.append({"attrs": dict(node.attrib), "text": (node.text or "").strip()[:200]})
        if len(matches) >= args.get("max", 50):
            break
    return {"count": len(matches), "matches": matches}


@REGISTRY.register("xml.stats", "xml", "Tag histogram, depth and attribute inventory of an XML file.",
                   properties={"path": s_string("XML file")}, required=["path"], read_only=True, tags=["xml"])
def xml_stats(root, args):
    import xml.etree.ElementTree as ET
    from collections import Counter
    tree = ET.parse(resolve(root, args["path"], must_exist=True, allow_dir=False))
    tags = Counter()
    attrs = Counter()
    depth_max = 0
    def walk(node, depth):
        nonlocal depth_max
        depth_max = max(depth_max, depth)
        tags[node.tag] += 1
        for key in node.attrib:
            attrs[f"{node.tag}@{key}"] += 1
        for child in node:
            walk(child, depth + 1)
    walk(tree.getroot(), 0)
    return {"root": tree.getroot().tag, "depth_max": depth_max, "tags": dict(tags.most_common(30)),
            "attrs": dict(attrs.most_common(30))}


@REGISTRY.register("xml.diff_tags", "xml", "Structural diff of two XML files: added/removed tags and attribute changes.",
                   properties={"a": s_string("Left XML"), "b": s_string("Right XML")}, required=["a", "b"], read_only=True, tags=["xml"])
def xml_diff_tags(root, args):
    import xml.etree.ElementTree as ET
    ta = ET.parse(resolve(root, args["a"], must_exist=True, allow_dir=False))
    tb = ET.parse(resolve(root, args["b"], must_exist=True, allow_dir=False))
    def inv(tree):
        from collections import Counter
        tags = Counter()
        for node in tree.getroot().iter():
            tags[node.tag] += 1
            for key, value in node.attrib.items():
                tags[f"{node.tag}@{key}={value[:40]}"] += 1
        return tags
    ca, cb = inv(ta), inv(tb)
    return {"only_a": sorted(set(ca) - set(cb))[:80], "only_b": sorted(set(cb) - set(ca))[:80],
            "count_changes": sum((cb - ca).values())}


@REGISTRY.register("json.jsonl_merge", "json", "Merge multiple JSONL files into one (dedupe by a key when given).",
                   properties={"paths": s_array("JSONL files"), "out": s_string("Output jsonl"), "dedupe_key": s_string("Field to dedupe by")},
                   required=["paths", "out"], idempotent=False, tags=["json"])
def json_jsonl_merge(root, args):
    rows, seen = [], set()
    for path in args["paths"]:
        text = read_text(resolve(root, path, must_exist=True, allow_dir=False))
        for line in text.splitlines():
            if not line.strip():
                continue
            row = json.loads(line)
            key = row.get(args["dedupe_key"]) if args.get("dedupe_key") else None
            marker = json.dumps(row.get(args["dedupe_key"]), sort_keys=True) if args.get("dedupe_key") else json.dumps(row, sort_keys=True)
            if key is not None or marker not in seen:
                seen.add(marker)
                rows.append(row)
    out = resolve(root, args["out"], allow_dir=False)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text("\n".join(json.dumps(r, ensure_ascii=False) for r in rows) + "\n", encoding="utf-8")
    return {"rows": len(rows), "out": rel(root, out)}


@REGISTRY.register("json.jsonl_stats", "json", "Field presence histogram and value type stats for a JSONL file.",
                   properties={"path": s_string("JSONL file"), "max": s_int("Max rows scanned", minimum=1, maximum=50000, default=2000)},
                   required=["path"], read_only=True, tags=["json"])
def json_jsonl_stats(root, args):
    from collections import Counter
    fields = Counter()
    rows = 0
    for line in read_text(resolve(root, args["path"], must_exist=True, allow_dir=False)).splitlines()[:args.get("max", 2000)]:
        if not line.strip():
            continue
        row = json.loads(line)
        rows += 1
        for key, value in row.items():
            fields[key] += 1
            fields[f"{key}:{type(value).__name__}"] += 1
    return {"rows": rows, "fields": dict(fields.most_common(40))}


@REGISTRY.register("json.sort_keys_recursive", "json", "Recursively sort object keys of a JSON file (stable diffs).",
                   properties={"path": s_string("JSON file"), "out": s_string("Value", default=None)}, required=["path"], idempotent=False, tags=["json"])
def json_sort_keys_recursive(root, args):
    data = json.loads(read_text(resolve(root, args["path"], must_exist=True, allow_dir=False)))
    def sort(node):
        if isinstance(node, dict):
            return {k: sort(v) for k, v in sorted(node.items())}
        if isinstance(node, list):
            return [sort(v) for v in node]
        return node
    target = resolve(root, args.get("out") or args["path"], allow_dir=False)
    target.write_text(json.dumps(sort(data), ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    return {"out": rel(root, target), "bytes": target.stat().st_size}


@REGISTRY.register("json.csv_to_jsonl", "json", "Convert CSV rows to a JSONL file with typed values (numbers parsed).",
                   properties={"path": s_string("CSV file"), "out": s_string("Output jsonl"), "types": s_bool("Cast numbers/bools", default=True)},
                   required=["path", "out"], idempotent=False, tags=["json"])
def json_csv_to_jsonl(root, args):
    import csv as csv_mod
    rows = []
    with open(resolve(root, args["path"], must_exist=True, allow_dir=False), encoding="utf-8-sig", newline="") as handle:
        for row in csv_mod.DictReader(handle):
            if args.get("types", True):
                row = {k: (v if v is None else (int(v) if re.fullmatch(r"-?\d+", v) else float(v) if re.fullmatch(r"-?\d+\.\d+", v) else (v.lower() == "true" if v.lower() in ("true", "false") else v))) for k, v in row.items()}
            rows.append(row)
    out = resolve(root, args["out"], allow_dir=False)
    out.write_text("\n".join(json.dumps(r, ensure_ascii=False) for r in rows) + "\n", encoding="utf-8")
    return {"rows": len(rows), "out": rel(root, out)}


@REGISTRY.register("git.co_churn", "git", "Files that keep changing together (co-churn pairs) — refactor candidates.",
                   properties={"count": s_int("Commits to analyze", minimum=10, maximum=1000, default=200), "top": s_int("Count", default=20)},
                   read_only=True, tags=["git"])
def git_co_churn(root, args):
    from collections import Counter
    raw = git(root, "log", f"-{args.get('count', 200)}", "--name-only", "--format=----")
    groups, current = [], []
    for line in raw["stdout"].splitlines():
        if line.strip() == "----":
            if current:
                groups.append(current)
            current = []
        elif line.strip():
            current.append(line.strip())
    if current:
        groups.append(current)
    pairs = Counter()
    for files in groups:
        uniq = sorted(set(files))
        for i in range(len(uniq)):
            for j in range(i + 1, len(uniq)):
                pairs[(uniq[i], uniq[j])] += 1
    top = pairs.most_common(args.get("top", 20))
    return {"commits_analyzed": len(groups), "pairs": [{"a": k[0], "b": k[1], "together": v} for k, v in top if v > 1]}


@REGISTRY.register("git.reflog_stats", "git", "Reflog activity summary: recent operations on HEAD.",
                   properties={"limit": s_int("Count", minimum=1, maximum=100, default=20)}, read_only=True, tags=["git"])
def git_reflog_stats(root, args):
    raw = git(root, "reflog", f"-{args.get('limit', 20)}", "--date=short")
    return {"entries": raw["stdout"].splitlines()[:args.get("limit", 20)]}


@REGISTRY.register("git.remote_prune", "git", "List and optionally delete local branches whose remote tracking branch is gone.",
                   properties={"delete": s_bool("Actually delete", default=False)}, idempotent=False, tags=["git"])
def git_remote_prune(root, args):
    raw = git(root, "branch", "-vv")
    stale = []
    for line in raw["stdout"].splitlines():
        if ": gone]" in line:
            name = line.strip().lstrip("* ").split()[0]
            stale.append(name)
            if args.get("delete"):
                git(root, "branch", "-D", name)
    return {"stale": stale, "deleted": stale if args.get("delete") else []}


@REGISTRY.register("bench.baseline_save", "bench", "Save current stress/benchmark numbers as a named baseline.",
                   properties={"name": s_string("Baseline name"), "data": s_object("Benchmark numbers")}, required=["name", "data"], idempotent=False, tags=["bench"])
def bench_baseline_save(root, args):
    out = work_dir(root, "baselines") / f"{args['name']}.json"
    write_json(out, {"time": time.time(), "data": args["data"]})
    return {"saved": out.as_posix()}


@REGISTRY.register("bench.compare_history", "bench", "Compare latest benchmark numbers against saved baselines and flag regressions.",
                   properties={"data": s_object("Current numbers"), "threshold": s_number("Regression threshold %", minimum=1, default=10)},
                   required=["data"], read_only=True, tags=["bench"])
def bench_compare_history(root, args):
    base = Path(root) / "build/mcp/baselines"
    report = []
    for f in sorted(base.glob("*.json")):
        try:
            saved = json.loads(f.read_text(encoding="utf-8")).get("data", {})
        except (json.JSONDecodeError, OSError):
            continue
        regressions = []
        for key, value in args["data"].items():
            old = saved.get(key)
            if isinstance(old, (int, float)) and isinstance(value, (int, float)) and old > 0:
                delta = (value - old) / old * 100
                if delta > args.get("threshold", 10):
                    regressions.append({"metric": key, "old": old, "new": value, "delta_pct": round(delta, 2)})
        report.append({"baseline": f.name, "regressions": regressions})
    return {"baselines": len(report), "regressions": sum(len(r["regressions"]) for r in report), "report": report}


@REGISTRY.register("model.registry_verify", "model", "Recompute SHA-256 of every model in the registry and compare to pins.",
                   read_only=True, tags=["model", "security"])
def model_registry_verify(root, args):
    registry = _registry(root)
    rows = []
    for name, entry in (registry.get("models") or registry).items() if isinstance(registry, dict) else []:
        path = Path(root) / "build/mcp/models" / f"{name}.bin"
        if not path.exists():
            rows.append({"model": name, "downloaded": False})
            continue
        digest = hashlib.sha256(path.read_bytes()).hexdigest()
        rows.append({"model": name, "downloaded": True, "sha_ok": digest == entry.get("sha256"), "bytes": path.stat().st_size})
    return {"models": rows, "count": len(rows), "all_ok": all(r.get("sha_ok", True) for r in rows)}


@REGISTRY.register("model.quantize_fp16", "model", "Quantize an ONNX model to FP16 (requires onnxruntime tools; graceful error otherwise).",
                   properties={"model": s_string("Model file (.onnx)"), "out": s_string("Value", default=None)}, required=["model"], idempotent=False, tags=["model"])
def model_quantize_fp16(root, args):
    try:
        import onnx
        from onnxconverter_common import float16
    except ImportError as error:
        raise ToolError(f"onnx tooling missing ({error}); install onnx and onnxconverter-common to use quantization") from error
    source = resolve(root, args["model"], must_exist=True, allow_dir=False)
    model = onnx.load(str(source))
    converted = float16.convert_float_to_float16(model)
    target = resolve(root, args.get("out") or f"build/mcp/models/quantized/{source.stem}.fp16.onnx", allow_dir=False)
    target.parent.mkdir(parents=True, exist_ok=True)
    onnx.save(converted, str(target))
    return {"out": rel(root, target), "bytes": target.stat().st_size, "original_bytes": source.stat().st_size}
