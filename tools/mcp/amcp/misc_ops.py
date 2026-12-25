import json
import sys
import time
from pathlib import Path

from .core import REGISTRY, ToolError, cache_dir, jsonable, read_text, rel, resolve, s_array, s_bool, s_int, s_object, s_string, work_dir

STARTED = time.time()


@REGISTRY.register("recipe.search", "recipe", "Search recipes by keyword in names and steps.",
                   properties={"query": s_string("Keyword"), "limit": s_int("Value", minimum=1, maximum=50, default=10)},
                   required=["query"], read_only=True, tags=["recipe"])
def recipe_search(root, args):
    from . import discovery_tools
    listing = discovery_tools.REGISTRY.get("recipe.list").handler(Path(root).resolve(), {})
    recipes = listing.get("recipes") if isinstance(listing, dict) else listing
    if recipes is None:
        raise ToolError("recipe.list did not expose recipes")
    if isinstance(recipes, dict):
        recipes = [{"name": k, **v} for k, v in recipes.items()]
    needle = args["query"].lower()
    hits = []
    for recipe in recipes:
        name = str(recipe.get("name") or recipe.get("id") or "")
        blob = json.dumps(jsonable(recipe), ensure_ascii=False).lower()
        if needle in name.lower() or needle in blob:
            hits.append({"name": name, "keys": sorted(set(recipe.keys())) if isinstance(recipe, dict) else []})
        if len(hits) >= args.get("limit", 10):
            break
    return {"query": args["query"], "count": len(hits), "hits": hits}


@REGISTRY.register("capabilities.count", "capabilities", "Exact tool count by group.",
                   read_only=True, tags=["capabilities"])
def capabilities_count(root, args):
    groups = {}
    for tool in REGISTRY.list():
        groups[tool.group] = groups.get(tool.group, 0) + 1
    return {"total": len(REGISTRY.tools), "groups": dict(sorted(groups.items(), key=lambda kv: -kv[1]))}


@REGISTRY.register("capabilities.by_group", "capabilities", "List tool names inside one group.",
                   properties={"group": s_string("Group name"), "limit": s_int("Value", minimum=1, maximum=300, default=100)},
                   required=["group"], read_only=True, tags=["capabilities"])
def capabilities_by_group(root, args):
    names = [tool.name for tool in REGISTRY.list() if tool.group == args["group"]]
    return {"group": args["group"], "count": len(names), "names": names[:args.get("limit", 100)]}


@REGISTRY.register("capabilities.examples", "capabilities", "Example invocations for a group of tools.",
                   properties={"group": s_string("Group name", default="repo")}, required=None, read_only=True, tags=["capabilities"])
def capabilities_examples(root, args):
    group = args.get("group") or "repo"
    examples = []
    for tool in REGISTRY.list():
        if tool.group != group:
            continue
        sample = {}
        for prop, node in tool.schema.get("properties", {}).items():
            kinds = {"string": "value", "integer": 1, "number": 1.0, "boolean": True,
                     "array": ["a", "b"], "object": {"key": "value"}}
            sample[prop] = kinds.get(node.get("type"), "value")
        examples.append({"name": tool.name, "arguments": sample})
        if len(examples) >= 12:
            break
    return {"group": group, "examples": examples}


@REGISTRY.register("runtime.gc_cache", "runtime", "Clear build/mcp/cache contents.",
                   idempotent=False, tags=["runtime"])
def runtime_gc_cache(root, args):
    removed = 0
    base = cache_dir(root)
    for f in base.rglob("*"):
        if f.is_file():
            f.unlink()
            removed += 1
    return {"removed": removed, "cache": base.as_posix()}


@REGISTRY.register("runtime.env_info", "runtime", "Python version, platform and tool availability.",
                   read_only=True, tags=["runtime"])
def runtime_env_info(root, args):
    import platform
    available = {}
    for module in ("yaml", "cv2", "PIL", "numpy", "skia"):
        try:
            __import__(module)
            available[module] = True
        except ImportError:
            available[module] = False
    return {"python": sys.version.split()[0], "platform": platform.platform(),
            "modules": available, "tools_registered": len(REGISTRY.tools)}


@REGISTRY.register("runtime.self_test", "runtime", "Run ping + list + one repo read to validate the server in place.",
                   read_only=True, tags=["runtime"])
def runtime_self_test(root, args):
    checks = {}
    probe = REGISTRY.get("runtime.ping")
    checks["ping"] = bool(probe.handler(Path(root).resolve(), {}))
    listing = REGISTRY.get("capabilities.count")
    checks["count_tools"] = listing.handler(Path(root).resolve(), {})["total"]
    read = REGISTRY.get("repo.path_exists").handler(Path(root).resolve(), {"path": "tools/mcp/server.py"})
    checks["read_server"] = read["exists"]
    return {"ok": all(bool(v) for v in checks.values()), "checks": checks, "uptime_s": round(time.time() - STARTED, 1)}


@REGISTRY.register("runtime.tool_help", "runtime", "Full schema and summary of a single tool.",
                   properties={"name": s_string("Tool name")}, required=["name"], read_only=True, tags=["runtime"])
def runtime_tool_help(root, args):
    tool = REGISTRY.get(args["name"])
    return {"name": tool.name, "group": tool.group, "summary": tool.summary, "tags": tool.tags,
            "read_only": tool.read_only, "schema": tool.schema}


@REGISTRY.register("runtime.report_md", "runtime", "Markdown snapshot: tools per group, audit tail, uptime.",
                   properties={"out": s_string("Value", default="build/mcp/work/server_report.md")}, idempotent=False, tags=["runtime"])
def runtime_report_md(root, args):
    groups = {}
    for tool in REGISTRY.list():
        groups.setdefault(tool.group, []).append(tool.name)
    audit_path = Path(root) / "build/mcp/audit.jsonl"
    tail = []
    if audit_path.exists():
        lines = [line for line in read_text(audit_path).splitlines() if line.strip()]
        tail = lines[-10:]
    lines = ["# MCP server report", "",
             f"- tools: {len(REGISTRY.tools)}", f"- groups: {len(groups)}", f"- uptime_s: {round(time.time() - STARTED, 1)}", ""]
    for group in sorted(groups):
        lines.append(f"## {group} ({len(groups[group])})")
        lines.append(", ".join(f"`{name}`" for name in groups[group][:40]))
        lines.append("")
    out = resolve(root, args.get("out") or "build/mcp/work/server_report.md", allow_dir=False)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text("\n".join(lines), encoding="utf-8")
    return {"out": out.as_posix(), "groups": len(groups), "audit_tail": len(tail)}


@REGISTRY.register("runtime.uptime", "runtime", "Seconds since server module import plus registry size.",
                   read_only=True, tags=["runtime"])
def runtime_uptime(root, args):
    return {"uptime_s": round(time.time() - STARTED, 2), "tools": len(REGISTRY.tools),
            "started": STARTED}


@REGISTRY.register("runtime.audit_clear", "runtime", "Truncate build/mcp/audit.jsonl.",
                   idempotent=False, tags=["runtime"])
def runtime_audit_clear(root, args):
    audit_path = Path(root) / "build/mcp/audit.jsonl"
    if audit_path.exists():
        audit_path.write_text("", encoding="utf-8")
        return {"cleared": True}
    return {"cleared": False}


@REGISTRY.register("runtime.schema_dump", "runtime", "Dump all tool schemas to a JSON file for offline agents.",
                   properties={"out": s_string("Value", default="build/mcp/work/schemas.json")}, idempotent=False, tags=["runtime"])
def runtime_schema_dump(root, args):
    schemas = {tool.name: {"summary": tool.summary, "schema": tool.schema, "group": tool.group}
               for tool in REGISTRY.list()}
    target = resolve(root, args.get("out") or "build/mcp/work/schemas.json", allow_dir=False)
    from .core import write_json
    write_json(target, schemas)
    return {"out": target.as_posix(), "tools": len(schemas), "bytes": target.stat().st_size}
