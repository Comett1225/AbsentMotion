import copy
import csv as csv_mod
import io
import json
import re
from pathlib import Path

from .core import REGISTRY, ToolError, read_json, read_text, rel, resolve, s_array, s_bool, s_int, s_object, s_string, write_json


def _load_file(root, path):
    return read_json(resolve(root, path, must_exist=True, allow_dir=False))


def _save(root, path, data):
    write_json(resolve(root, path, allow_dir=False), data)


def _dig(data, dotted):
    node = data
    for part in [seg for seg in dotted.split(".") if seg]:
        if isinstance(node, list):
            node = node[int(part)]
        elif isinstance(node, dict):
            if part not in node:
                raise ToolError(f"missing key {part} in {dotted}")
            node = node[part]
        else:
            raise ToolError(f"cannot descend into {part}")
    return node


def _put(data, dotted, value):
    parts = [seg for seg in dotted.split(".") if seg]
    if not parts:
        raise ToolError("empty path")
    node = data
    for part in parts[:-1]:
        if isinstance(node, dict):
            node = node.setdefault(part, {})
        elif isinstance(node, list):
            node = node[int(part)]
        else:
            raise ToolError(f"cannot descend into {part}")
    last = parts[-1]
    if isinstance(node, list):
        node[int(last)] = value
    else:
        node[last] = value
    return data


@REGISTRY.register("json.read", "json", "Read a JSON file, optionally a dotted sub-path.",
                   properties={"path": s_string("File path"), "query": s_string("Dotted path like a.b.0.c")},
                   required=["path"], read_only=True, tags=["json"])
def json_read(root, args):
    data = _load_file(root, args["path"])
    if args.get("query"):
        data = _dig(data, args["query"])
    return {"data": data}


@REGISTRY.register("json.write", "json", "Write data to a JSON file (pretty, sorted, no-op when unchanged).",
                   properties={"path": s_string("File path"), "query": s_string("Dotted path to set inside the existing file"),
                               "data": {"description": "Any JSON value to write"}},
                   required=["path"], idempotent=False, tags=["json"])
def json_write(root, args):
    target = resolve(root, args["path"], allow_dir=False)
    if args.get("query"):
        if args.get("data") is None:
            raise ToolError("query needs data")
        payload = _put(copy.deepcopy(_load_file(root, args["path"])), args["query"], args["data"])
    else:
        if args.get("data") is None:
            raise ToolError("provide data, or query with data")
        payload = args["data"]
    changed = write_json(target, payload)
    return {"changed": changed, "path": rel(root, target)}


@REGISTRY.register("json.delete_key", "json", "Remove a key or list index at a dotted path.",
                   properties={"path": s_string("File path"), "query": s_string("Dotted path to delete")},
                   required=["path", "query"], idempotent=False, tags=["json"])
def json_delete_key(root, args):
    data = _load_file(root, args["path"])
    parts = args["query"].split(".")
    parent = _dig(data, ".".join(parts[:-1])) if len(parts) > 1 else data
    key = parts[-1]
    if isinstance(parent, dict):
        if key not in parent:
            raise ToolError(f"missing key {key}")
        parent.pop(key)
    elif isinstance(parent, list):
        parent.pop(int(key))
    _save(root, args["path"], data)
    return {"deleted": args["query"]}


@REGISTRY.register("json.merge", "json", "Deep-merge one JSON file into another and write the result.",
                   properties={"target": s_string("File to update"), "source": s_string("File providing overrides"),
                               "dry_run": s_bool("Flag", default=False)},
                   required=["target", "source"], idempotent=False, tags=["json"])
def json_merge(root, args):
    base = _load_file(root, args["target"])
    overlay = _load_file(root, args["source"])

    def deep(a, b):
        for key, value in b.items():
            if isinstance(value, dict) and isinstance(a.get(key), dict):
                deep(a[key], value)
            else:
                a[key] = value
        return a

    merged = deep(copy.deepcopy(base), copy.deepcopy(overlay))
    changed = False if args.get("dry_run") else _save(root, args["target"], merged)
    return {"changed": changed, "keys_added": len(set(_paths(overlay)) - set(_paths(base)))}


def _paths(data, prefix=""):
    if isinstance(data, dict):
        for k, v in data.items():
            yield from _paths(v, f"{prefix}.{k}" if prefix else k)
    elif isinstance(data, list):
        for i, v in enumerate(data):
            yield from _paths(v, f"{prefix}.{i}" if prefix else str(i))
    else:
        yield prefix


@REGISTRY.register("json.paths", "json", "List every leaf path of a JSON file with values.",
                   properties={"path": s_string("File path"), "max": s_int("Max leaves", minimum=1, maximum=5000, default=500)},
                   required=["path"], read_only=True, tags=["json"])
def json_paths(root, args):
    leaves = list(_paths(_load_file(root, args["path"])))
    return {"count": len(leaves), "paths": leaves[:args.get("max", 500)]}


@REGISTRY.register("json.validate", "json", "Parse and report the shape of a JSON file.",
                   properties={"path": s_string("File path")}, required=["path"], read_only=True, tags=["json"])
def json_validate(root, args):
    try:
        data = _load_file(root, args["path"])
    except json.JSONDecodeError as error:
        return {"ok": False, "error": str(error)}
    kinds = {}

    def walk(node):
        kind = type(node).__name__
        kinds[kind] = kinds.get(kind, 0) + 1
        if isinstance(node, dict):
            for v in node.values():
                walk(v)
        elif isinstance(node, list):
            for v in node:
                walk(v)

    walk(data)
    return {"ok": True, "types": kinds, "depth": _depth(data)}


def _depth(node, level=0):
    if isinstance(node, dict) and node:
        return 1 + max(_depth(v, level + 1) for v in node.values())
    if isinstance(node, list) and node:
        return 1 + max(_depth(v, level + 1) for v in node)
    return level


@REGISTRY.register("json.format", "json", "Re-serialize JSON with chosen indent or minified.",
                   properties={"path": s_string("File path"), "indent": s_int("Spaces, 0 minifies", minimum=0, maximum=8, default=1)},
                   required=["path"], idempotent=False, tags=["json"])
def json_format(root, args):
    data = _load_file(root, args["path"])
    target = resolve(root, args["path"], allow_dir=False)
    indent = args.get("indent", 1)
    text = json.dumps(data, ensure_ascii=False, indent=None if indent == 0 else indent, separators=(",", ":") if indent == 0 else None)
    old = target.read_text(encoding="utf-8")
    if old != text and (old != text + "\n"):
        target.write_text(text + "\n" if indent else text, encoding="utf-8")
        return {"changed": True, "bytes": len(text.encode("utf-8"))}
    return {"changed": False}


@REGISTRY.register("json.to_yaml", "json", "Convert a JSON file to YAML.",
                   properties={"path": s_string("JSON file"), "out": s_string("Output .yml path")},
                   required=["path", "out"], idempotent=False, tags=["json"])
def json_to_yaml(root, args):
    import yaml
    data = _load_file(root, args["path"])
    target = resolve(root, args["out"], allow_dir=False)
    text = yaml.safe_dump(data, allow_unicode=True, sort_keys=True)
    changed = bool(target.exists() and target.read_text(encoding="utf-8") == text)
    if not changed:
        target.write_text(text, encoding="utf-8")
    return {"out": rel(root, target), "changed": not changed}


@REGISTRY.register("json.from_yaml", "json", "Convert a YAML file to JSON.",
                   properties={"path": s_string("YAML file"), "out": s_string("Output .json path")},
                   required=["path", "out"], idempotent=False, tags=["json"])
def json_from_yaml(root, args):
    import yaml
    data = yaml.safe_load(read_text(resolve(root, args["path"], must_exist=True, allow_dir=False)))
    target = resolve(root, args["out"], allow_dir=False)
    changed = write_json(target, data)
    return {"out": rel(root, target), "changed": changed}


@REGISTRY.register("json.to_csv", "json", "Serialize an array of flat objects to CSV.",
                   properties={"path": s_string("JSON file with an array"), "out": s_string("Output CSV path"), "delimiter": s_string("Value", default=",")},
                   required=["path", "out"], idempotent=False, tags=["json"])
def json_to_csv(root, args):
    data = _load_file(root, args["path"])
    if not isinstance(data, list) or not all(isinstance(x, dict) for x in data):
        raise ToolError("expected an array of objects")
    fields = sorted({k for row in data for k in row})
    out = resolve(root, args["out"], allow_dir=False)
    with open(out, "w", encoding="utf-8", newline="") as handle:
        writer = csv_mod.DictWriter(handle, fieldnames=fields, delimiter=args.get("delimiter") or ",")
        writer.writeheader()
        writer.writerows(data)
    return {"out": rel(root, out), "rows": len(data), "fields": fields}


@REGISTRY.register("json.from_csv", "json", "Parse CSV into an array of objects and store as JSON.",
                   properties={"path": s_string("CSV file"), "out": s_string("Output JSON path"), "delimiter": s_string("Value", default=","),
                               "header": s_bool("First row is header", default=True)},
                   required=["path", "out"], idempotent=False, tags=["json"])
def json_from_csv(root, args):
    rows = list(csv_mod.reader(io.StringIO(read_text(resolve(root, args["path"], must_exist=True, allow_dir=False))),
                              delimiter=args.get("delimiter") or ","))
    if not rows:
        raise ToolError("empty csv")
    if args.get("header", True):
        header, body = rows[0], rows[1:]
    else:
        header, body = [f"col{i}" for i in range(len(rows[0]))], rows
    data = [dict(zip(header, row)) for row in body]
    return {"out": rel(root, resolve(root, args["out"], allow_dir=False)), "changed": write_json(resolve(root, args["out"], allow_dir=False), data), "rows": len(data)}


@REGISTRY.register("json.array_ops", "json", "Slice, sort, unique, reverse or sample a top-level array.",
                   properties={"path": s_string("JSON file"), "op": s_string("slice | sort | unique | reverse | keys | count",
                               enum=["slice", "sort", "unique", "reverse", "keys", "count"]),
                               "key": s_string("Object key to sort/unique by"), "offset": s_int("Limit", default=0), "limit": s_int("Limit", default=100)},
                   required=["path", "op"], idempotent=False, tags=["json"])
def json_array_ops(root, args):
    data = _load_file(root, args["path"])
    if not isinstance(data, list):
        raise ToolError("expected an array")
    op = args["op"]
    if op == "count":
        return {"count": len(data)}
    if op == "keys":
        return {"keys": sorted({k for row in data if isinstance(row, dict) for k in row})}
    out = copy.deepcopy(data)
    if op == "reverse":
        out = out[::-1]
    elif op == "sort":
        out = sorted(out, key=lambda x: (x.get(args["key"]) if isinstance(x, dict) else x) if args.get("key") else x)
    elif op == "unique":
        seen, uniq = set(), []
        for item in out:
            marker = json.dumps(item.get(args["key"]) if args.get("key") and isinstance(item, dict) else item, sort_keys=True)
            if marker not in seen:
                seen.add(marker)
                uniq.append(item)
        out = uniq
    elif op == "slice":
        out = out[args.get("offset", 0):args.get("offset", 0) + args.get("limit", 100)]
    _save(root, args["path"], out)
    return {"count": len(out)}


@REGISTRY.register("json.find", "json", "Find objects whose any field matches a value or regex.",
                   properties={"path": s_string("File path"), "value": s_string("Regex to match values"), "key": s_string("Optional key filter"),
                               "max": s_int("Max hits", minimum=1, maximum=500, default=50)},
                   required=["path", "value"], read_only=True, tags=["json"])
def json_find(root, args):
    rx = re.compile(args["value"])
    hits = []

    def walk(node, path):
        if len(hits) >= args.get("max", 50):
            return
        if isinstance(node, dict):
            for k, v in node.items():
                if args.get("key") and k != args["key"]:
                    walk(v, f"{path}.{k}")
                    continue
                if isinstance(v, str) and rx.search(v):
                    hits.append({"path": f"{path}.{k}", "value": v[:200]})
                else:
                    walk(v, f"{path}.{k}")
        elif isinstance(node, list):
            for i, v in enumerate(node):
                walk(v, f"{path}.{i}")

    walk(_load_file(root, args["path"]), "")
    return {"count": len(hits), "hits": hits}


@REGISTRY.register("json.diff", "json", "Deep diff of two JSON files: added, removed and changed leaves.",
                   properties={"a": s_string("Left file"), "b": s_string("Right file"), "max": s_int("Max entries", minimum=1, maximum=1000, default=200)},
                   required=["a", "b"], read_only=True, tags=["json"])
def json_diff(root, args):
    left, right = _load_file(root, args["a"]), _load_file(root, args["b"])
    la, lb = dict.fromkeys(_paths(left)), dict.fromkeys(_paths(right))
    added = sorted(set(lb) - set(la))
    removed = sorted(set(la) - set(lb))
    changed = []
    for p in sorted(set(la) & set(lb)):
        va, vb = _dig(left, p), _dig(right, p)
        if json.dumps(va, sort_keys=True) != json.dumps(vb, sort_keys=True):
            changed.append({"path": p, "a": va, "b": vb})
        if len(changed) >= args.get("max", 200):
            break
    return {"added": added[:args.get("max", 200)], "removed": removed[:args.get("max", 200)], "changed": changed}


@REGISTRY.register("json.schema_infer", "json", "Infer a lightweight schema: field names, types and optionality.",
                   properties={"path": s_string("JSON file with an array of objects")}, required=["path"], read_only=True, tags=["json"])
def json_schema_infer(root, args):
    data = _load_file(root, args["path"])
    if not isinstance(data, list) or not data:
        raise ToolError("expected a non-empty array")
    fields = {}
    for row in data:
        if isinstance(row, dict):
            for k, v in row.items():
                slot = fields.setdefault(k, {"types": set(), "present": 0})
                slot["types"].add(type(v).__name__)
                slot["present"] += 1
    schema = {k: {"types": sorted(v["types"]), "nullable": v["present"] < len(data)} for k, v in sorted(fields.items())}
    return {"rows": len(data), "schema": schema}
