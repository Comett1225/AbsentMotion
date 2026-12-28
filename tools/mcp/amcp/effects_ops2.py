import csv as csv_mod
import gzip
import json
import re
from pathlib import Path

from .core import REGISTRY, ToolError, list_files, read_json, read_text, rel, resolve, s_array, s_bool, s_int, s_number, s_object, s_string, write_json
from .effects_lib import effect_dir, get_effect, load_all

UNIFORM = re.compile(r"uniform\s+(\w+)\s+(\w+)\s*;")


def _load_effect_file(root, key):
    path = effect_dir(root) / f"{key}.json"
    if not path.exists():
        raise ToolError(f"effect file not found: {key}.json")
    return path, read_json(path)


def _resolve_key(root, effect_id):
    data = load_all(root, True)
    if effect_id in data["rows"]:
        return effect_id
    for key, row in data["rows"].items():
        if row.get("id") == effect_id or row.get("name", "").lower() == effect_id.lower():
            return key
    raise ToolError(f"effect not found: {effect_id}")


@REGISTRY.register("effects.get_shader", "effects", "Return the SkSL source of an effect.",
                   properties={"effect": s_string("Effect key or id")}, required=["effect"], read_only=True, tags=["effects"])
def effects_get_shader(root, args):
    key = _resolve_key(root, args["effect"])
    _, data = _load_effect_file(root, key)
    return {"key": key, "sksl": data.get("sksl") or "", "bytes": len((data.get("sksl") or "").encode("utf-8"))}


@REGISTRY.register("effects.set_shader", "effects", "Replace the SkSL source of an effect with syntax sanity checks.",
                   properties={"effect": s_string("Effect key or id"), "sksl": s_string("New shader source"),
                               "force": s_bool("Skip balance checks", default=False)},
                   required=["effect", "sksl"], idempotent=False, tags=["effects"])
def effects_set_shader(root, args):
    key = _resolve_key(root, args["effect"])
    path, data = _load_effect_file(root, key)
    source = args["sksl"]
    if not args.get("force"):
        if source.count("{") != source.count("}"):
            raise ToolError(f"unbalanced braces: {source.count('{')} open vs {source.count('}')} close")
        if source.count("(") != source.count(")"):
            raise ToolError("unbalanced parentheses")
        if "half4 main(" not in source and "main(float2" not in source:
            raise ToolError("missing half4 main entry point")
    data["sksl"] = source
    write_json(path, data)
    return {"key": key, "bytes": len(source.encode("utf-8")), "uniforms": [u[1] for u in UNIFORM.findall(source)]}


@REGISTRY.register("effects.uniform_list", "effects", "List uniforms declared in an effect shader with types.",
                   properties={"effect": s_string("Effect key or id")}, required=["effect"], read_only=True, tags=["effects"])
def effects_uniform_list(root, args):
    key = _resolve_key(root, args["effect"])
    _, data = _load_effect_file(root, key)
    uniforms = [{"type": kind, "name": name} for kind, name in UNIFORM.findall(data.get("sksl") or "")]
    return {"key": key, "count": len(uniforms), "uniforms": uniforms}


@REGISTRY.register("effects.params_uniform_check", "effects", "Cross-check catalog params against shader uniforms.",
                   properties={"effect": s_string("Effect key or id")}, required=["effect"], read_only=True, tags=["effects"])
def effects_params_uniform_check(root, args):
    key = _resolve_key(root, args["effect"])
    _, data = _load_effect_file(root, key)
    uniforms = {name for _, name in UNIFORM.findall(data.get("sksl") or "")}
    params = {param.get("id") for param in data.get("params", [])}
    return {"key": key, "params_without_uniform": sorted(params - uniforms),
            "uniforms_without_params": sorted(uniforms - params), "ok": not (params - uniforms)}


@REGISTRY.register("effects.set_default", "effects", "Change the default value of one catalog parameter.",
                   properties={"effect": s_string("Effect"), "param": s_string("Param id"), "value": s_string("New default")},
                   required=["effect", "param", "value"], idempotent=False, tags=["effects"])
def effects_set_default(root, args):
    key = _resolve_key(root, args["effect"])
    path, data = _load_effect_file(root, key)
    for param in data.get("params", []):
        if param.get("id") == args["param"]:
            try:
                old = param.get("default")
                if isinstance(old, bool):
                    param["default"] = str(args["value"]).lower() == "true"
                elif isinstance(old, list):
                    param["default"] = [float(x) for x in str(args["value"]).split(",")]
                elif isinstance(old, (int, float)):
                    param["default"] = float(args["value"])
                else:
                    param["default"] = args["value"]
            except ValueError as error:
                raise ToolError(f"cannot coerce {args['value']} for {args['param']}") from error
            write_json(path, data)
            return {"key": key, "param": args["param"], "default": param["default"]}
    raise ToolError(f"param not found: {args['param']}")


@REGISTRY.register("effects.set_range", "effects", "Set min/max/step of a float parameter.",
                   properties={"effect": s_string("Effect"), "param": s_string("Param id"), "min": s_number("Value", default=None),
                               "max": s_number("Value", default=None), "step": s_number("Value", default=None)},
                   required=["effect", "param"], idempotent=False, tags=["effects"])
def effects_set_range(root, args):
    key = _resolve_key(root, args["effect"])
    path, data = _load_effect_file(root, key)
    for param in data.get("params", []):
        if param.get("id") == args["param"]:
            for field in ("min", "max", "step"):
                if args.get(field) is not None:
                    param[field] = args[field]
            if param.get("min") is not None and param.get("max") is not None and param["min"] > param["max"]:
                raise ToolError("min exceeds max")
            write_json(path, data)
            return {"key": key, "param": {k: param.get(k) for k in ("min", "max", "step")}}
    raise ToolError(f"param not found: {args['param']}")


@REGISTRY.register("effects.set_meta", "effects", "Update effect name, description, category or since field.",
                   properties={"effect": s_string("Effect"), "name": s_string("Value", default=None), "description": s_string("Value", default=None),
                               "category": s_string("Value", default=None), "since": s_string("Value", default=None)},
                   required=["effect"], idempotent=False, tags=["effects"])
def effects_set_meta(root, args):
    key = _resolve_key(root, args["effect"])
    path, data = _load_effect_file(root, key)
    changed = []
    for field in ("name", "description", "category", "since"):
        if args.get(field) is not None:
            data[field] = args[field]
            changed.append(field)
    if not changed:
        raise ToolError("nothing to change")
    write_json(path, data)
    return {"key": key, "changed": changed}


@REGISTRY.register("effects.duplicate", "effects", "Clone an effect into a new key with a fresh id and name suffix.",
                   properties={"effect": s_string("Source effect"), "new_key": s_string("New file key"),
                               "name_suffix": s_string("Value", default=" Copy")}, required=["effect", "new_key"], idempotent=False, tags=["effects"])
def effects_duplicate(root, args):
    key = _resolve_key(root, args["effect"])
    source_path, data = _load_effect_file(root, key)
    target = effect_dir(root) / f"{args['new_key']}.json"
    if target.exists():
        raise ToolError(f"target exists: {args['new_key']}")
    clone = json.loads(json.dumps(data, ensure_ascii=False))
    clone["id"] = args["new_key"]
    clone["name"] = f"{data.get('name', key)}{args.get('name_suffix') or ' Copy'}"
    write_json(target, clone)
    index_path = effect_dir(root) / "index.json"
    order = read_json(index_path, default=[])
    if args["new_key"] not in order:
        order.insert(order.index(key) + 1 if key in order else len(order), args["new_key"])
        write_json(index_path, order)
    return {"key": args["new_key"], "cloned_from": key, "index_updated": True}


@REGISTRY.register("effects.diff_params", "effects", "Parameter set diff between two effects.",
                   properties={"a": s_string("First effect"), "b": s_string("Second effect")}, required=["a", "b"], read_only=True, tags=["effects"])
def effects_diff_params(root, args):
    key_a = _resolve_key(root, args["a"])
    key_b = _resolve_key(root, args["b"])
    _, data_a = _load_effect_file(root, key_a)
    _, data_b = _load_effect_file(root, key_b)
    pa = {p.get("id"): p for p in data_a.get("params", [])}
    pb = {p.get("id"): p for p in data_b.get("params", [])}
    only_a = sorted(set(pa) - set(pb))
    only_b = sorted(set(pb) - set(pa))
    changed = []
    for pid in sorted(set(pa) & set(pb)):
        if json.dumps(pa[pid], sort_keys=True) != json.dumps(pb[pid], sort_keys=True):
            changed.append({"param": pid, "a": pa[pid], "b": pb[pid]})
    return {"a": key_a, "b": key_b, "only_a": only_a, "only_b": only_b, "changed": changed}


@REGISTRY.register("effects.copy_params_from", "effects", "Replace target params with donor params (shader untouched).",
                   properties={"effect": s_string("Target effect"), "donor": s_string("Donor effect")},
                   required=["effect", "donor"], idempotent=False, tags=["effects"])
def effects_copy_params_from(root, args):
    key = _resolve_key(root, args["effect"])
    donor_key = _resolve_key(root, args["donor"])
    path, data = _load_effect_file(root, key)
    _, donor = _load_effect_file(root, donor_key)
    data["params"] = json.loads(json.dumps(donor.get("params", []), ensure_ascii=False))
    write_json(path, data)
    return {"key": key, "params": len(data["params"]), "donor": donor_key}


@REGISTRY.register("effects.pack_report", "effects", "Group effects by category with counts and shader coverage.",
                   read_only=True, tags=["effects"])
def effects_pack_report(root, args):
    data = load_all(root, True)
    groups = {}
    for key, row in data["rows"].items():
        cat = row.get("category") or "uncategorized"
        slot = groups.setdefault(cat, {"count": 0, "with_shader": 0, "params": 0})
        slot["count"] += 1
        if row.get("sksl"):
            slot["with_shader"] += 1
        slot["params"] += len(row.get("params", []))
    return {"categories": len(groups), "report": groups}


@REGISTRY.register("effects.param_stats", "effects", "Histogram of param types and most reused param ids.",
                   read_only=True, tags=["effects"])
def effects_param_stats(root, args):
    data = load_all(root, True)
    types, ids, per_effect = {}, {}, []
    for key, row in data["rows"].items():
        params = row.get("params", [])
        per_effect.append({"key": key, "params": len(params)})
        for param in params:
            types[param.get("type", "float")] = types.get(param.get("type", "float"), 0) + 1
            ids[param.get("id")] = ids.get(param.get("id"), 0) + 1
    top_ids = sorted(ids.items(), key=lambda kv: -kv[1])[:20]
    return {"effects": len(per_effect), "types": types,
            "top_ids": [{"id": k, "count": v} for k, v in top_ids],
            "avg_params": round(sum(e["params"] for e in per_effect) / max(1, len(per_effect)), 2)}


@REGISTRY.register("effects.shader_stats_all", "effects", "Shader size stats across the catalog: total, largest, empty.",
                   read_only=True, tags=["effects"])
def effects_shader_stats_all(root, args):
    data = load_all(root, True)
    sizes = []
    for key, row in data["rows"].items():
        source = row.get("sksl") or ""
        sizes.append({"key": key, "bytes": len(source.encode("utf-8")), "lines": source.count("\n") + (1 if source else 0)})
    sized = [s for s in sizes if s["bytes"]]
    largest = sorted(sized, key=lambda s: -s["bytes"])[:15]
    return {"effects": len(sizes), "with_shader": len(sized), "total_kb": round(sum(s["bytes"] for s in sized) / 1024, 1),
            "gzip_kb": round(sum(len(gzip.compress(s.encode("utf-8"))) for s in (row.get("sksl") or "" for row in data["rows"].values()) if s) / 1024, 1),
            "largest": largest, "empty": [s["key"] for s in sizes if not s["bytes"]]}


@REGISTRY.register("effects.shader_scan", "effects", "Scan shaders for risky patterns: unbounded loops, double literals, samplers.",
                   properties={"effect": s_string("Single effect, empty scans all")}, read_only=True, tags=["effects"])
def effects_shader_scan(root, args):
    data = load_all(root, args.get("effect") is None or True)
    keys = [_resolve_key(root, args["effect"])] if args.get("effect") else list(data["rows"])
    findings = []
    for key in keys:
        source = (data["rows"].get(key) or {}).get("sksl") or ""
        issues = []
        for m in re.finditer(r"for\s*\([^)]*;[^)]*\)", source):
            if not re.search(r"(i\s*<|k\s*<)\s*\d", m.group(0)):
                issues.append({"line": source[:m.start()].count("\n") + 1, "issue": "loop without numeric bound", "snippet": m.group(0)[:80]})
        for m in re.finditer(r"\b\d+\.\d+", source):
            issues.append({"line": source[:m.start()].count("\n") + 1, "issue": "double literal, use half suffix", "snippet": m.group(0)})
        if "half4 main" not in source and source:
            issues.append({"line": 0, "issue": "no half4 main", "snippet": ""})
        if issues:
            findings.append({"key": key, "issues": issues})
    return {"scanned": len(keys), "flagged": len(findings), "findings": findings[:100]}


@REGISTRY.register("effects.catalog_csv", "effects", "Export the catalog to CSV (key, id, name, category, params, shader bytes).",
                   properties={"out": s_string("Output CSV path", default="build/mcp/work/effects_catalog.csv")},
                   idempotent=False, tags=["effects"])
def effects_catalog_csv(root, args):
    data = load_all(root, True)
    out = resolve(root, args.get("out") or "build/mcp/work/effects_catalog.csv", allow_dir=False)
    out.parent.mkdir(parents=True, exist_ok=True)
    with open(out, "w", encoding="utf-8", newline="") as handle:
        writer = csv_mod.writer(handle)
        writer.writerow(["key", "id", "name", "category", "params", "shader_bytes", "since"])
        for key, row in sorted(data["rows"].items()):
            writer.writerow([key, row.get("id"), row.get("name"), row.get("category", ""),
                             len(row.get("params", [])), len((row.get("sksl") or "").encode("utf-8")), row.get("since", "")])
    return {"out": rel(root, out), "rows": len(data["rows"])}


@REGISTRY.register("effects.apply_csv", "effects", "Apply a CSV with columns key,param,default to the catalog.",
                   properties={"path": s_string("CSV file"), "dry_run": s_bool("Flag", default=False)}, required=["path"], idempotent=False, tags=["effects"])
def effects_apply_csv(root, args):
    path = resolve(root, args["path"], must_exist=True, allow_dir=False)
    updates, missing = [], []
    with open(path, encoding="utf-8-sig", newline="") as handle:
        for row in csv_mod.DictReader(handle):
            key = row.get("key")
            param, value = row.get("param"), row.get("default")
            if not key or not param:
                continue
            target = effect_dir(root) / f"{key}.json"
            if not target.exists():
                missing.append(key)
                continue
            data = read_json(target)
            hit = next((p for p in data.get("params", []) if p.get("id") == param), None)
            if hit is None:
                missing.append(f"{key}.{param}")
                continue
            if hit.get("default") != value:
                updates.append({"key": key, "param": param, "old": hit.get("default"), "new": value})
                if not args.get("dry_run"):
                    hit["default"] = value
                    write_json(target, data)
    return {"updates": updates, "missing": missing, "dry_run": bool(args.get("dry_run"))}


@REGISTRY.register("effects.rename_uniform", "effects", "Rename a uniform in the shader and matching param id.",
                   properties={"effect": s_string("Effect"), "old": s_string("Uniform name"), "new": s_string("New name")},
                   required=["effect", "old", "new"], idempotent=False, tags=["effects"])
def effects_rename_uniform(root, args):
    key = _resolve_key(root, args["effect"])
    path, data = _load_effect_file(root, key)
    source = data.get("sksl") or ""
    pattern = re.compile(rf"(uniform\s+\w+\s+){args['old']}\s*;")
    new_source, n1 = pattern.subn(lambda m: m.group(1) + args["new"] + ";", source)
    body = re.sub(rf"\b{re.escape(args['old'])}\b", args["new"], new_source)
    data["sksl"] = body
    renamed = 0
    for param in data.get("params", []):
        if param.get("id") == args["old"]:
            param["id"] = args["new"]
            renamed += 1
    write_json(path, data)
    return {"key": key, "uniform_decl_replaced": n1, "param_renamed": renamed}


@REGISTRY.register("effects.usage_in_scenes", "effects", "Find which scene files reference an effect id.",
                   properties={"effect": s_string("Effect key or id"), "path": s_string("Scene dir", default="testdata")},
                   required=["effect"], read_only=True, tags=["effects", "scene"])
def effects_usage_in_scenes(root, args):
    key = _resolve_key(root, args["effect"])
    needles = [f"absent.{key}"]
    data = load_all(root)
    row = data["rows"].get(key) or {}
    if row.get("id"):
        needles.append(str(row["id"]))
    base = resolve(root, args.get("path") or "testdata", must_exist=True)
    hits = []
    for f in sorted(base.rglob("*.xml")):
        if not f.is_file():
            continue
        text = read_text(f)
        found = [needle for needle in needles if needle in text]
        if found:
            hits.append({"path": rel(root, f), "needles": found})
    return {"key": key, "scenes": len(hits), "hits": hits[:200]}


@REGISTRY.register("effects.export_shaders", "effects", "Dump each SkSL shader into <out>/<key>.sksl files.",
                   properties={"out": s_string("Output dir", default="build/mcp/work/shaders"), "filter": s_string("Substring filter")},
                   idempotent=False, tags=["effects"])
def effects_export_shaders(root, args):
    data = load_all(root, True)
    out_dir = resolve(root, args.get("out") or "build/mcp/work/shaders", allow_dir=True)
    out_dir.mkdir(parents=True, exist_ok=True)
    written = []
    for key, row in sorted(data["rows"].items()):
        source = row.get("sksl") or ""
        if not source or (args.get("filter") and args["filter"] not in key):
            continue
        target = out_dir / f"{key}.sksl"
        target.write_text(source, encoding="utf-8")
        written.append({"key": key, "bytes": target.stat().st_size})
    return {"out": rel(root, out_dir), "written": len(written)}


@REGISTRY.register("effects.import_shader", "effects", "Load a .sksl file into an effect (set_shader from disk).",
                   properties={"effect": s_string("Effect"), "path": s_string("Shader file")}, required=["effect", "path"], idempotent=False, tags=["effects"])
def effects_import_shader(root, args):
    source = read_text(resolve(root, args["path"], must_exist=True, allow_dir=False))
    key = _resolve_key(root, args["effect"])
    _, data = _load_effect_file(root, key)
    if source.count("{") != source.count("}"):
        raise ToolError("unbalanced braces in shader file")
    data["sksl"] = source
    write_json(effect_dir(root) / f"{key}.json", data)
    return {"key": key, "bytes": len(source.encode("utf-8"))}


@REGISTRY.register("effects.since_report", "effects", "Effects grouped by their since version field.",
                   read_only=True, tags=["effects", "release"])
def effects_since_report(root, args):
    data = load_all(root, True)
    groups = {}
    for key, row in data["rows"].items():
        groups.setdefault(str(row.get("since") or "unknown"), []).append(key)
    return {"versions": len(groups), "report": {v: {"count": len(keys), "keys": keys[:40]} for v, keys in sorted(groups.items())}}


@REGISTRY.register("effects.validate_full", "effects", "Validate every effect file: JSON, params schema, shader sanity.",
                   read_only=True, tags=["effects"])
def effects_validate_full(root, args):
    data = load_all(root, True)
    problems = {}
    for key, row in sorted(data["rows"].items()):
        issues = []
        if not row.get("id"):
            issues.append("missing id")
        if not row.get("name"):
            issues.append("missing name")
        for param in row.get("params", []):
            if not param.get("id"):
                issues.append("param without id")
            if param.get("type") not in (None, "float", "angle", "choice", "switch", "color", "point", "wheel", "text"):
                issues.append(f"unknown param type {param.get('type')}")
            if param.get("min") is not None and param.get("max") is not None and param["min"] > param["max"]:
                issues.append(f"param {param.get('id')}: min>max")
        source = row.get("sksl") or ""
        if source and source.count("{") != source.count("}"):
            issues.append("shader braces unbalanced")
        if issues:
            problems[key] = issues
    return {"effects": len(data["rows"]), "clean": len(data["rows"]) - len(problems), "problems": problems}
