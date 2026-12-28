import json
import re
from pathlib import Path

from .core import (REGISTRY, ToolError, cache_dir, read_json, read_text, rel, resolve, run_process, s_array, s_bool,
                   s_int, s_string, sha256_file, write_json)
from .effects_lib import (EFFECT_DIR, default_value, effect_dir, get_effect, is_native, load_all, param_schema,
                          shader_digest, validate_effect)


@REGISTRY.register("effects.list", "effects", "List effects with key, name, category and shader status.",
                   raw={"category": s_string("Optional category filter", default=""),
                        "vendor": s_string("Optional vendor filter, e.g. sapphire, ae, cycore", default=""),
                        "offset": s_int("Pagination offset", minimum=0, default=0),
                        "limit": s_int("Page size", minimum=1, maximum=1000, default=200)},
                   tags=["effects", "registry"], read_only=True)
def effects_list(root, args):
    data = load_all(root)
    order = [key for key in data["order"] if key in data["rows"]] + sorted(set(data["rows"]) - set(data["order"]))
    rows = []
    for key in order:
        effect = data["rows"][key]
        if args.get("category") and effect.get("category") != args["category"]:
            continue
        if args.get("vendor") and effect.get("vendor") != args["vendor"]:
            continue
        rows.append({"key": key, "id": effect.get("id"), "name": effect.get("name"), "category": effect.get("category"),
                     "vendor": effect.get("vendor"), "native": is_native(effect), "params": len(effect.get("params", []))})
    offset = int(args.get("offset", 0))
    limit = int(args.get("limit", 200))
    return {"total": len(rows), "offset": offset, "count": len(rows[offset:offset + limit]), "effects": rows[offset:offset + limit]}


@REGISTRY.register("effects.get", "effects", "Get the full definition of one effect by key, id or name.",
                   raw={"key": s_string("Effect key, id or name")}, required=["key"], tags=["effects", "registry"], read_only=True)
def effects_get(root, args):
    effect = get_effect(root, args["key"])
    summary = {k: v for k, v in effect.items() if k not in ("sksl", "_key", "_file")}
    summary["key"] = effect["_key"]
    summary["native"] = is_native(effect)
    summary["shader_bytes"] = len(effect.get("sksl") or "")
    summary["shader_hash"] = shader_digest(effect)
    return summary


@REGISTRY.register("effects.search", "effects", "Search effects by name, description, id or param label.",
                   raw={"query": s_string("Search text"), "limit": s_int("Maximum hits", minimum=1, maximum=200, default=30),
                        "category": s_string("Optional category filter", default="")},
                   required=["query"], tags=["effects", "search"], read_only=True)
def effects_search(root, args):
    needle = args["query"].lower()
    data = load_all(root)
    hits = []
    for key, effect in data["rows"].items():
        if args.get("category") and effect.get("category") != args["category"]:
            continue
        haystack = " ".join([key, effect.get("id", ""), effect.get("name", ""), effect.get("description", ""),
                             " ".join(p.get("label", "") for p in effect.get("params", []))]).lower()
        if needle in haystack:
            score = 3 if needle in effect.get("name", "").lower() else (2 if needle in key.lower() else 1)
            hits.append((score, {"key": key, "name": effect.get("name"), "category": effect.get("category"), "vendor": effect.get("vendor")}))
    hits.sort(key=lambda pair: (-pair[0], pair[1]["key"]))
    limit = int(args.get("limit", 30))
    return {"query": args["query"], "count": len(hits[:limit]), "total": len(hits), "effects": [item for _, item in hits[:limit]]}


@REGISTRY.register("effects.categories", "effects", "Count effects per category and per vendor.",
                   raw={}, tags=["effects", "registry"], read_only=True)
def effects_categories(root, args):
    data = load_all(root)
    categories = {}
    vendors = {}
    native = 0
    for effect in data["rows"].values():
        category = effect.get("category", "other")
        categories[category] = categories.get(category, 0) + 1
        vendor = effect.get("vendor") or ("native" if is_native(effect) else "builtin")
        vendors[vendor] = vendors.get(vendor, 0) + 1
        if is_native(effect):
            native += 1
    return {"total": len(data["rows"]), "native": native, "shader": len(data["rows"]) - native,
            "categories": dict(sorted(categories.items())), "vendors": dict(sorted(vendors.items()))}


@REGISTRY.register("effects.params", "effects", "List parameters of an effect with type, range, defaults and options.",
                   raw={"key": s_string("Effect key, id or name")}, required=["key"], tags=["effects", "schema"], read_only=True)
def effects_params(root, args):
    effect = get_effect(root, args["key"])
    params = []
    for param in effect.get("params", []):
        params.append({"id": param.get("id"), "label": param.get("label"), "type": param.get("type"),
                       "default": param.get("default"), "min": param.get("min"), "max": param.get("max"),
                       "step": param.get("step"), "options": param.get("options"), "unit": param.get("unit"),
                       "section": param.get("section")})
    return {"key": effect["_key"], "count": len(params), "params": params}


@REGISTRY.register("effects.param_schema", "effects", "Return a JSON schema describing valid parameter values for an effect.",
                   raw={"key": s_string("Effect key, id or name")}, required=["key"], tags=["effects", "schema"], read_only=True)
def effects_param_schema(root, args):
    effect = get_effect(root, args["key"])
    properties = {}
    required = []
    for param in effect.get("params", []):
        pid = param.get("id")
        if not pid:
            continue
        properties[pid] = param_schema(param)
        if "default" not in param:
            required.append(pid)
    return {"key": effect["_key"], "title": effect.get("name"),
            "schema": {"type": "object", "properties": properties, "additionalProperties": False,
                       **({"required": required} if required else {})}}


@REGISTRY.register("effects.validate", "effects", "Validate one effect definition against the pack contract.",
                   raw={"key": s_string("Effect key, id or name"), "compile_shader": s_bool("Compile SkSL with Skia", default=False)},
                   required=["key"], tags=["effects", "validate"], read_only=True)
def effects_validate(root, args):
    effect = get_effect(root, args["key"])
    report = validate_effect(effect, bool(args.get("compile_shader", False)))
    report["valid"] = not report["errors"]
    return report


@REGISTRY.register("effects.registry", "effects", "Return the effect key to id and category registry map.",
                   raw={"limit": s_int("Maximum rows", minimum=1, maximum=1000, default=1000)}, tags=["effects", "registry"], read_only=True)
def effects_registry(root, args):
    data = load_all(root)
    rows = [{"key": key, "id": effect.get("id"), "category": effect.get("category"), "vendor": effect.get("vendor")}
            for key, effect in sorted(data["rows"].items())[:int(args.get("limit", 1000))]]
    return {"count": len(rows), "registry": rows}


@REGISTRY.register("effects.compat_matrix", "effects", "Summarize Alight Motion compatibility measurements from tools/alight_compat.json.",
                   raw={"status": s_string("Optional status filter", default=""), "limit": s_int("Maximum rows", minimum=1, maximum=1000, default=100)},
                   tags=["effects", "compat"], read_only=True)
def effects_compat_matrix(root, args):
    path = root / "tools" / "alight_compat.json"
    if not path.exists():
        return {"exists": False, "total": 0, "statuses": {}, "rows": []}
    rows = read_json(path)
    statuses = {}
    for row in rows:
        status = row.get("measured", "unknown")
        statuses[status] = statuses.get(status, 0) + 1
    filtered = [row for row in rows if not args.get("status") or row.get("measured") == args["status"]]
    return {"exists": True, "total": len(rows), "statuses": statuses, "count": len(filtered),
            "rows": filtered[:int(args.get("limit", 100))]}


@REGISTRY.register("effects.compat_missing", "effects", "Find Alight Motion compatibility names whose id is absent from the effect pack.",
                   raw={"limit": s_int("Maximum rows", minimum=1, maximum=500, default=50)}, tags=["effects", "compat"], read_only=True)
def effects_compat_missing(root, args):
    path = root / "tools" / "alight_compat.json"
    if not path.exists():
        return {"missing": [], "count": 0}
    data = load_all(root)
    known = set(data["rows"])
    for effect in data["rows"].values():
        known.add(effect.get("id"))
        for alias in effect.get("aliases", []) or []:
            known.add(alias)
    missing = []
    for row in read_json(path):
        if row.get("id") not in known:
            missing.append(row)
    return {"count": len(missing), "missing": missing[:int(args.get("limit", 50))]}


@REGISTRY.register("effects.vendor_summary", "effects", "Break down generated and real effects by vendor and family.",
                   raw={}, tags=["effects", "stats"], read_only=True)
def effects_vendor_summary(root, args):
    data = load_all(root)
    vendors = {}
    for key, effect in data["rows"].items():
        vendor = effect.get("vendor") or ("native" if is_native(effect) else "builtin")
        bucket = vendors.setdefault(vendor, {"count": 0, "with_shader": 0, "families": {}, "categories": {}})
        bucket["count"] += 1
        if effect.get("sksl"):
            bucket["with_shader"] += 1
        group = effect.get("group") or "default"
        bucket["families"][group] = bucket["families"].get(group, 0) + 1
        category = effect.get("category", "other")
        bucket["categories"][category] = bucket["categories"].get(category, 0) + 1
    return {"total": len(data["rows"]), "vendors": vendors}


@REGISTRY.register("effects.shader_stats", "effects", "Analyze SkSL source uniqueness and size across the effect pack.",
                   raw={"check_unique": s_bool("Report duplicate shader sources", default=True)}, tags=["effects", "stats"], read_only=True)
def effects_shader_stats(root, args):
    data = load_all(root)
    digests = {}
    sizes = []
    total = 0
    for key, effect in data["rows"].items():
        source = effect.get("sksl")
        if not source:
            continue
        total += 1
        sizes.append(len(source))
        digests.setdefault(shader_digest(effect), []).append(key)
    duplicates = {digest: keys for digest, keys in digests.items() if len(keys) > 1}
    return {"shader_effects": total, "distinct_shaders": len(digests), "duplicate_groups": len(duplicates),
            "duplicate_keys": sorted(key for keys in duplicates.values() for key in keys)[:50] if args.get("check_unique", True) else [],
            "min_bytes": min(sizes) if sizes else 0, "max_bytes": max(sizes) if sizes else 0,
            "avg_bytes": round(sum(sizes) / len(sizes), 1) if sizes else 0}


@REGISTRY.register("effects.shader_compile", "effects", "Compile an effect's SkSL shader with the Skia runtime compiler.",
                   raw={"key": s_string("Effect key, id or name")}, required=["key"], tags=["effects", "shader"], read_only=True)
def effects_shader_compile(root, args):
    effect = get_effect(root, args["key"])
    source = effect.get("sksl")
    if not source:
        raise ToolError(f"{effect['_key']} is a native effect without SkSL")
    try:
        import skia
    except ImportError as error:
        raise ToolError("skia-python is required for shader compilation") from error
    runtime = skia.RuntimeEffect.MakeForShader(source)
    if runtime is None:
        raise ToolError(f"{effect['_key']}: shader does not compile")
    uniforms = []
    for uniform in runtime.uniforms():
        uniforms.append({"name": uniform.name, "type": str(uniform.type)})
    return {"key": effect["_key"], "compiled": True, "uniforms": uniforms, "children": [child.name for child in runtime.children()]}


@REGISTRY.register("effects.set_param", "effects", "Update a parameter default in an effect JSON, validating the value first.",
                   raw={"key": s_string("Effect key"), "param": s_string("Parameter id"), "value": {}, "dry_run": s_bool("Do not write the file", default=False)},
                   required=["key", "param", "value"], tags=["effects", "write"], idempotent=True)
def effects_set_param(root, args):
    effect = get_effect(root, args["key"])
    param = next((item for item in effect.get("params", []) if item.get("id") == args["param"]), None)
    if param is None:
        raise ToolError(f"{effect['_key']}: unknown param {args['param']}")
    value = args["value"]
    kind = param.get("type")
    if kind in ("float", "angle"):
        if isinstance(value, bool) or not isinstance(value, (int, float)):
            raise ToolError("value must be a number")
        if "min" in param and value < param["min"] or "max" in param and value > param["max"]:
            raise ToolError("value outside parameter range")
    elif kind == "switch":
        if not isinstance(value, bool):
            raise ToolError("value must be a boolean")
    elif kind == "choice":
        if not isinstance(value, int) or isinstance(value, bool) or not (0 <= value < len(param.get("options", []))):
            raise ToolError("choice value must index the options")
    elif kind == "color":
        if not isinstance(value, str) or not re.match(r"^#[0-9a-fA-F]{8}$", value):
            raise ToolError("color must be #aarrggbb")
    else:
        raise ToolError(f"setting {kind} parameters is not supported by this tool")
    path = effect_dir(root) / f"{effect['_key']}.json"
    data = read_json(path)
    changed = False
    for item in data.get("params", []):
        if item.get("id") == args["param"] and item.get("default") != value:
            item["default"] = value
            changed = True
    if changed and not args.get("dry_run", False):
        text = json.dumps(data, ensure_ascii=False, indent=1)
        path.write_text(text + "\n", encoding="utf-8")
    return {"key": effect["_key"], "param": args["param"], "value": value, "changed": changed, "dry_run": bool(args.get("dry_run", False))}


@REGISTRY.register("effects.find_by_param", "effects", "Find effects that declare a parameter id, optionally within a range constraint.",
                   raw={"param": s_string("Parameter id"), "min": s_int("Minimum param count", minimum=0, default=None),
                        "limit": s_int("Maximum effects", minimum=1, maximum=500, default=60)},
                   required=["param"], tags=["effects", "search"], read_only=True)
def effects_find_by_param(root, args):
    data = load_all(root)
    hits = []
    for key, effect in data["rows"].items():
        params = effect.get("params", [])
        match = next((p for p in params if p.get("id") == args["param"]), None)
        if match is None:
            continue
        hits.append({"key": key, "name": effect.get("name"), "param_type": match.get("type"),
                     "default": match.get("default"), "min": match.get("min"), "max": match.get("max")})
        if len(hits) >= int(args.get("limit", 60)):
            break
    return {"param": args["param"], "count": len(hits), "effects": hits}


@REGISTRY.register("effects.alias_lookup", "effects", "Resolve an Alight Motion name or id to pack effects and compatibility rows.",
                   raw={"query": s_string("Name or id")}, required=["query"], tags=["effects", "compat"], read_only=True)
def effects_alias_lookup(root, args):
    needle = args["query"].strip().lower()
    data = load_all(root)
    matches = []
    for key, effect in data["rows"].items():
        names = [key, effect.get("id", ""), effect.get("name", "")] + list(effect.get("aliases", []) or [])
        if any(str(name).lower() == needle for name in names):
            matches.append({"key": key, "name": effect.get("name"), "match": "pack"})
    compat = root / "tools" / "alight_compat.json"
    compat_hits = []
    if compat.exists():
        for row in read_json(compat):
            if str(row.get("name", "")).lower() == needle or str(row.get("id", "")).lower() == needle:
                compat_hits.append(row)
    return {"query": args["query"], "matches": matches, "compat": compat_hits[:20]}


@REGISTRY.register("effects.new_template", "effects", "Render a starter effect definition JSON for a new custom effect.",
                   raw={"key": s_string("New effect key"), "name": s_string("Display name"), "category": s_string("Category", default="color"),
                        "family": s_string("Shader family", enum=["color", "blur", "glow", "paint", "transition", "distort", "damage"], default="color")},
                   required=["key", "name"], tags=["effects", "codegen"], idempotent=True)
def effects_new_template(root, args):
    key = args["key"]
    if not re.match(r"^[a-z][a-z0-9_]*$", key):
        raise ToolError("key must be snake_case")
    family = args.get("family", "color")
    templates = {
        "color": ("amount", "Amount", 0.5, 0.0, 1.0),
        "blur": ("radius", "Radius", 8.0, 0.0, 64.0),
        "glow": ("intensity", "Intensity", 1.0, 0.0, 4.0),
        "paint": ("amount", "Amount", 0.6, 0.0, 1.0),
        "transition": ("progress", "Progress", 0.5, 0.0, 1.0),
        "distort": ("strength", "Strength", 0.3, 0.0, 1.0),
        "damage": ("amount", "Amount", 0.4, 0.0, 1.0),
    }
    pid, label, default, low, high = templates[family]
    tint = "#ffffffff"
    accent = "#ff7fd9ff"
    shader = (
        f"uniform shader image;\nuniform float2 size;\nuniform float {pid};\nuniform float time;\n"
        f"half4 main(float2 p) {{\n"
        f"    half4 c = image.eval(p);\n"
        f"    float2 uv = p / max(size, float2(1.0));\n"
        f"    float w = 0.5 + 0.5 * sin((uv.x + uv.y) * 6.28318 + time);\n"
        f"    half3 tint = half3(0.5, 0.85, 1.0);\n"
        f"    c.rgb = mix(c.rgb, c.rgb * tint + half3(0.15) * w, half(clamp({pid}, 0.0, 1.0)));\n"
        f"    return half4(c.rgb, c.a);\n"
        f"}}\n"
    )
    effect = {"id": key, "name": args["name"], "category": args.get("category", "color"), "vendor": "custom",
              "description": f"{args['name']} custom effect.",
              "params": [{"id": pid, "label": label, "type": "float", "default": default, "min": low, "max": high, "step": 0.01},
                         {"id": "tint", "label": "Tint", "type": "color", "default": tint}],
              "sksl": shader}
    return {"key": key, "family": family, "definition": effect}


@REGISTRY.register("effects.lint", "effects", "Validate the whole effect pack and report schema errors and warnings.",
                   raw={"limit": s_int("Maximum reported issues", minimum=1, maximum=500, default=100)}, tags=["effects", "validate"], read_only=True)
def effects_lint(root, args):
    data = load_all(root)
    errors = []
    warnings = []
    for key in sorted(data["rows"]):
        report = validate_effect(data["rows"][key])
        errors.extend(report["errors"])
        warnings.extend(report["warnings"])
    return {"effects": len(data["rows"]), "errors": len(errors), "warnings": len(warnings),
            "error_samples": errors[:int(args.get("limit", 100))], "warning_samples": warnings[:int(args.get("limit", 100))],
            "valid": not errors}


@REGISTRY.register("effects.thumb_info", "effects", "Inspect an effect's preview thumbnail file.",
                   raw={"key": s_string("Effect key")}, required=["key"], tags=["effects", "preview"], read_only=True)
def effects_thumb_info(root, args):
    effect = get_effect(root, args["key"])
    path = effect_dir(root) / "thumb" / f"{effect['_key']}.webp"
    if not path.exists():
        return {"key": effect["_key"], "exists": False}
    return {"key": effect["_key"], "exists": True, "path": rel(root, path), "bytes": path.stat().st_size,
            "sha256": sha256_file(path)}


@REGISTRY.register("effects.groups", "effects", "List vendor families and the effects inside each group.",
                   raw={"group": s_string("Optional group filter", default="")}, tags=["effects", "registry"], read_only=True)
def effects_groups(root, args):
    data = load_all(root)
    groups = {}
    for key, effect in data["rows"].items():
        group = effect.get("group") or "default"
        if args.get("group") and group != args["group"]:
            continue
        groups.setdefault(group, []).append(key)
    return {"count": len(groups), "groups": {name: keys[:200] for name, keys in sorted(groups.items())}}


@REGISTRY.register("effects.index_check", "effects", "Check index.json against the effect files on disk.",
                   raw={}, tags=["effects", "validate"], read_only=True)
def effects_index_check(root, args):
    data = load_all(root)
    disk = sorted(data["rows"])
    index = list(data["order"])
    missing = sorted(set(disk) - set(index))
    extra = sorted(set(index) - set(disk))
    duplicates = sorted({key for key in index if index.count(key) > 1})
    return {"files": len(disk), "index": len(index), "missing_from_index": missing, "missing_files": extra,
            "duplicates": duplicates, "consistent": not missing and not extra and not duplicates}


@REGISTRY.register("effects.similar", "effects", "Find effects most similar to one effect by parameter ids and category.",
                   raw={"key": s_string("Reference effect"), "limit": s_int("Maximum matches", minimum=1, maximum=50, default=10)},
                   required=["key"], tags=["effects", "search"], read_only=True)
def effects_similar(root, args):
    data = load_all(root)
    base = get_effect(root, args["key"])
    base_params = {p.get("id") for p in base.get("params", [])}
    scored = []
    for key, effect in data["rows"].items():
        if key == base["_key"]:
            continue
        params = {p.get("id") for p in effect.get("params", [])}
        shared = len(base_params & params)
        union = max(1, len(base_params | params))
        score = shared / union + (0.25 if effect.get("category") == base.get("category") else 0)
        if shared:
            scored.append({"key": key, "name": effect.get("name"), "score": round(score, 4), "shared_params": shared})
    scored.sort(key=lambda row: (-row["score"], row["key"]))
    return {"key": base["_key"], "count": len(scored[:int(args.get("limit", 10))]), "similar": scored[:int(args.get("limit", 10))]}


@REGISTRY.register("effects.schema_bundle", "effects", "Emit JSON schemas for a list of effects in one bundle.",
                   raw={"keys": s_array("Effect keys", items=s_string("Effect key"), default=[]),
                        "limit": s_int("Limit when keys empty", minimum=1, maximum=50, default=10)},
                   tags=["effects", "schema"], read_only=True)
def effects_schema_bundle(root, args):
    data = load_all(root)
    keys = args.get("keys") or sorted(data["rows"])[:int(args.get("limit", 10))]
    bundle = {}
    for key in keys:
        effect = get_effect(root, key)
        properties = {p["id"]: param_schema(p) for p in effect.get("params", []) if p.get("id")}
        bundle[effect["_key"]] = {"title": effect.get("name"), "type": "object", "properties": properties}
    return {"count": len(bundle), "schemas": bundle}
