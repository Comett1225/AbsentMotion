import json
import math
from pathlib import Path

from .core import REGISTRY, ToolError, rel, resolve, s_array, s_int, s_number, s_object, s_string, work_dir
from .effects_lib import get_effect
from .imaging import mean_abs_diff, np, open_image, pil, render_effect_image, sample_grid_image, save_image, ssim, psnr

RECIPES = {
    "recreate_reference": {
        "title": "Recreate a reference effect frame",
        "stages": ["reference", "plan", "render", "diff", "iterate"],
        "tools": ["effects.params", "render.effect_frame", "reference.ssim", "reference.psnr", "reference.diff_heatmap", "render.side_by_side"],
        "description": "Render an effect on a source image, compare to a reference frame with SSIM and search a numeric parameter until the diff is under threshold.",
        "args": ["key", "reference", "source", "param", "threshold", "budget", "size", "out"],
    },
    "video_storyboard": {
        "title": "Turn a reference video into a storyboard",
        "stages": ["reference"],
        "tools": ["reference.video_info", "reference.stills", "reference.shot_list", "reference.keyframes", "reference.contact_sheet"],
        "description": "Inspect a video, extract stills, detect cuts, pull one keyframe per shot and build a contact sheet.",
        "args": ["path", "out", "count", "threshold"],
    },
    "scene_preview": {
        "title": "Render a scene preview sequence and sheet",
        "stages": ["render"],
        "tools": ["scene.parse", "scene.validate", "render.scene_frames"],
        "description": "Validate a scene XML, render a frame sequence with a contact sheet and return timing checks.",
        "args": ["path", "out", "count"],
    },
    "scene_effect_edit": {
        "title": "Add or edit an effect on a scene layer and render it",
        "stages": ["plan", "patches", "render", "diff"],
        "tools": ["scene.layer", "scene.add_effect", "scene.set_effect_property", "scene.validate", "render.scene_frame"],
        "description": "Attach a registry effect to a layer, set parameter overrides, validate the scene and render a frame.",
        "args": ["path", "layer", "key", "overrides", "out", "time_ms"],
    },
    "effect_scaffold": {
        "title": "Scaffold, validate and preview a new effect",
        "stages": ["plan", "patches", "render"],
        "tools": ["codegen.effect_scaffold", "effects.validate", "render.effect_thumb", "repo.file_info"],
        "description": "Generate a complete effect scaffold in a workspace and verify the files and preview exist.",
        "args": ["key", "name", "family", "workspace"],
    },
    "reference_compare": {
        "title": "Compare an effect render against a target image",
        "stages": ["reference", "render", "diff"],
        "tools": ["render.effect_frame", "reference.image_diff", "reference.diff_heatmap", "render.side_by_side"],
        "description": "Render an effect frame and compare it with a reference image, writing a heatmap and side-by-side image.",
        "args": ["key", "reference", "source", "params", "out", "size"],
    },
}


def recipe_plan(name, args):
    if name not in RECIPES:
        raise ToolError(f"unknown recipe: {name}")
    recipe = RECIPES[name]
    steps = []
    if name == "recreate_reference":
        steps = [
            {"stage": "reference", "tool": "effects.params", "args": {"key": args.get("key")}},
            {"stage": "render", "tool": "render.effect_frame", "args": {"key": args.get("key"), "source": args.get("source", "")}},
            {"stage": "diff", "tool": "reference.ssim", "args": {"a": args.get("reference")}},
            {"stage": "iterate", "tool": "render.param_sweep", "args": {"key": args.get("key"), "param": args.get("param", "")}},
        ]
    elif name == "video_storyboard":
        steps = [{"stage": "reference", "tool": tool, "args": {"path": args.get("path")}} for tool in recipe["tools"]]
    elif name == "scene_preview":
        steps = [{"stage": "render", "tool": "scene.validate", "args": {"path": args.get("path")}},
                 {"stage": "render", "tool": "render.scene_frames", "args": {"path": args.get("path"), "out": args.get("out")}}]
    elif name == "scene_effect_edit":
        steps = [{"stage": "plan", "tool": "scene.layer", "args": {"path": args.get("path"), "layer": args.get("layer")}},
                 {"stage": "patches", "tool": "scene.add_effect", "args": {"path": args.get("path"), "layer": args.get("layer"), "key": args.get("key")}},
                 {"stage": "patches", "tool": "scene.set_effect_property", "args": {"path": args.get("path"), "layer": args.get("layer"), "effect": args.get("key")}},
                 {"stage": "render", "tool": "render.scene_frame", "args": {"path": args.get("path")}}]
    elif name == "effect_scaffold":
        steps = [{"stage": "patches", "tool": "codegen.effect_scaffold", "args": {"key": args.get("key"), "name": args.get("name")}},
                 {"stage": "render", "tool": "render.effect_thumb", "args": {"key": args.get("key")}}]
    elif name == "reference_compare":
        steps = [{"stage": "render", "tool": "render.effect_frame", "args": {"key": args.get("key")}},
                 {"stage": "diff", "tool": "reference.image_diff", "args": {"a": args.get("reference")}}]
    return {"recipe": name, "title": recipe["title"], "stages": recipe["stages"], "tools": recipe["tools"],
            "description": recipe["description"], "steps": steps}


def cell(root, name, args):
    response = REGISTRY.call(name, args, root)
    return response["result"]


@REGISTRY.register("recipe.list", "discovery", "List built-in recipes with stages, tools and arguments.",
                   raw={}, tags=["recipe", "discovery"], read_only=True)
def recipe_list(root, args):
    return {"count": len(RECIPES), "recipes": [{"name": name, **{k: v for k, v in recipe.items()}} for name, recipe in RECIPES.items()]}


@REGISTRY.register("recipe.get", "discovery", "Get one recipe definition.",
                   raw={"name": s_string("Recipe name")}, required=["name"], tags=["recipe", "discovery"], read_only=True)
def recipe_get(root, args):
    if args["name"] not in RECIPES:
        raise ToolError(f"unknown recipe: {args['name']}")
    return {"name": args["name"], **RECIPES[args["name"]]}


@REGISTRY.register("recipe.plan", "discovery", "Build a concrete step plan for a recipe and arguments.",
                   raw={"name": s_string("Recipe name"), "args": s_object("Recipe arguments", default={})}, required=["name"],
                   tags=["recipe", "discovery"], read_only=True)
def recipe_plan_tool(root, args):
    return recipe_plan(args["name"], args.get("args") or {})


@REGISTRY.register("recipe.run", "discovery", "Run a built-in recipe end to end and return step results and artifacts.",
                   raw={"name": s_string("Recipe name", enum=sorted(RECIPES)),
                        "args": s_object("Recipe arguments", default={})}, required=["name"], tags=["recipe", "run"], idempotent=True)
def recipe_run(root, args):
    name = args["name"]
    params = args.get("args") or {}
    if name == "video_storyboard":
        path = params.get("path")
        if not path:
            raise ToolError("path is required")
        out = params.get("out") or "build/mcp/recipe/video"
        count = int(params.get("count", 6))
        threshold = float(params.get("threshold", 0.04))
        info = cell(root, "reference.video_info", {"path": path})
        stills = cell(root, "reference.stills", {"path": path, "out": f"{out}/stills", "count": count})
        shots = cell(root, "reference.shot_list", {"path": path, "threshold": threshold})
        keys = cell(root, "reference.keyframes", {"path": path, "out": f"{out}/keyframes", "threshold": threshold})
        sheet = cell(root, "reference.contact_sheet", {"path": f"{out}/stills", "out": f"{out}/sheet.png", "count": count, "columns": min(3, count)})
        return {"recipe": name, "video": info, "stills": stills["count"], "shots": shots["shot_count"],
                "keyframes": keys["keyframes"], "sheet": sheet["path"], "out": out}
    if name == "scene_preview":
        path = params.get("path")
        if not path:
            raise ToolError("path is required")
        out = params.get("out") or "build/mcp/recipe/scene"
        validation = cell(root, "scene.validate", {"path": path})
        frames = cell(root, "render.scene_frames", {"path": path, "out": out, "count": int(params.get("count", 6)), "sheet": f"{out}/sheet.png"})
        return {"recipe": name, "valid": validation["valid"], "errors": validation["errors"], "frames": frames["count"], "sheet": frames.get("sheet"), "out": out}
    if name == "scene_effect_edit":
        path = params.get("path")
        layer = params.get("layer")
        key = params.get("key")
        if not (path and layer and key):
            raise ToolError("path, layer and key are required")
        before = cell(root, "scene.layer", {"path": path, "layer": layer})
        added = cell(root, "scene.add_effect", {"path": path, "layer": layer, "key": key, "overrides": params.get("overrides") or {}})
        changed = []
        for prop, value in (params.get("overrides") or {}).items():
            changed.append(cell(root, "scene.set_effect_property", {"path": path, "layer": layer, "effect": key, "property": prop, "value": value}))
        validation = cell(root, "scene.validate", {"path": path})
        out = params.get("out") or "build/mcp/recipe/scene_effect.png"
        frame = cell(root, "render.scene_frame", {"path": path, "out": out, "time_ms": int(params.get("time_ms", 0))})
        return {"recipe": name, "layer": before["id"], "effect_index": added["effect_index"], "effect_id": added["effect_id"],
                "valid": validation["valid"], "render": frame["path"], "overrides": len(changed)}
    if name == "effect_scaffold":
        key = params.get("key")
        name_text = params.get("name")
        if not (key and name_text):
            raise ToolError("key and name are required")
        workspace = params.get("workspace") or "build/mcp/recipe/scaffold"
        scaffold = cell(root, "codegen.effect_scaffold", {"key": key, "name": name_text, "family": params.get("family", "color"), "workspace": workspace})
        json_path = f"{workspace}/shared/assets/effects/{key}.json"
        info = cell(root, "repo.file_info", {"path": json_path})
        definition = json.loads((root / json_path).read_text(encoding="utf-8"))
        errors = []
        if not definition.get("sksl"):
            errors.append("missing sksl")
        if not definition.get("params"):
            errors.append("missing params")
        return {"recipe": name, "key": key, "files": scaffold["files"], "bytes": info["size"], "preview": scaffold["preview"], "valid": not errors, "errors": errors}
    if name == "reference_compare":
        key = params.get("key")
        reference = params.get("reference")
        if not (key and reference):
            raise ToolError("key and reference are required")
        out = params.get("out") or "build/mcp/recipe/compare"
        size = int(params.get("size", 384))
        frame = cell(root, "render.effect_frame", {"key": key, "out": f"{out}/render.png", "source": params.get("source", ""),
                                                   "size": size, "params": params.get("params") or {}})
        diff = cell(root, "reference.image_diff", {"a": reference, "b": frame["path"]})
        heat = cell(root, "reference.diff_heatmap", {"a": reference, "b": frame["path"], "out": f"{out}/heat.png"})
        side = cell(root, "render.side_by_side", {"a": reference, "b": frame["path"], "out": f"{out}/side.png"})
        return {"recipe": name, "render": frame["path"], "diff": diff, "heatmap": heat["path"], "side_by_side": side["path"]}
    if name == "recreate_reference":
        return recreate_reference(root, params)
    raise ToolError(f"unknown recipe: {name}")


def candidate_values(param, default):
    low = param.get("min")
    high = param.get("max")
    if low is None or high is None:
        base = float(default)
        return [base, base + 0.25, base - 0.25, base + 0.5]
    low = float(low)
    high = float(high)
    span = high - low
    values = [low, low + span * 0.25, low + span * 0.5, low + span * 0.75, high]
    if isinstance(default, (int, float)):
        values.append(float(default))
    unique = []
    for value in sorted(values):
        rounded = round(value, 6)
        if rounded not in unique:
            unique.append(rounded)
    return unique


def recreate_reference(root, params):
    key = params.get("key")
    reference_path = params.get("reference")
    if not (key and reference_path):
        raise ToolError("key and reference are required")
    source_path = params.get("source")
    out = params.get("out") or "build/mcp/recipe/recreate"
    target_dir = resolve(root, out)
    target_dir.mkdir(parents=True, exist_ok=True)
    threshold = float(params.get("threshold", 0.98))
    budget = int(params.get("budget", 12))
    size = int(params.get("size", 128))
    time_value = float(params.get("time", 0.4))
    effect = get_effect(root, key)
    reference = open_image(resolve(root, reference_path, must_exist=True, allow_dir=False))
    if source_path:
        source = open_image(resolve(root, source_path, must_exist=True, allow_dir=False))
    else:
        source = sample_grid_image(512, "gradient")
    if source.size != (size, size):
        source = source.resize((size, size))
    if reference.size != (size, size):
        reference_cmp = reference.resize((size, size))
    else:
        reference_cmp = reference
    numeric = [p for p in effect.get("params", []) if p.get("type") in ("float", "angle")]
    if params.get("param"):
        chosen = next((p for p in numeric if p.get("id") == params["param"]), None)
        if chosen is None:
            raise ToolError(f"{effect['_key']} has no numeric param {params['param']}")
    elif numeric:
        chosen = numeric[0]
    else:
        rendered = render_effect_image(root, effect["_key"], source.copy(), {}, size, time_value)
        score = ssim(reference_cmp, rendered)
        rendered.save(target_dir / "best.png")
        return {"recipe": "recreate_reference", "key": effect["_key"], "param": None, "passed": score >= threshold,
                "ssim": round(score, 6), "initial_ssim": round(score, 6), "best_params": {}, "iterations": 0,
                "render": rel(root, target_dir / "best.png"), "artifacts": {"best": rel(root, target_dir / "best.png")}}
    base_overrides = dict(params.get("params") or {})
    param_id = chosen["id"]
    default_value = chosen.get("default")
    initial_values = dict(base_overrides)
    if param_id not in initial_values:
        initial_values[param_id] = default_value
    initial_render = render_effect_image(root, effect["_key"], source.copy(), initial_values, size, time_value)
    initial_score = ssim(reference_cmp, initial_render)
    best_score = initial_score
    best_value = initial_values[param_id]
    best_image = initial_render
    history = [{"value": best_value, "ssim": round(initial_score, 6)}]
    iterations = 0
    low = float(chosen.get("min", float(default_value) - 1.0))
    high = float(chosen.get("max", float(default_value) + 1.0))
    if not low < high:
        low, high = float(default_value) - 1.0, float(default_value) + 1.0
    span = high - low
    seen = {round(float(best_value), 6): initial_score}

    def evaluate(value):
        nonlocal iterations, best_score, best_value, best_image
        rounded = round(float(value), 6)
        if rounded in seen:
            return seen[rounded]
        trial_overrides = dict(base_overrides)
        trial_overrides[param_id] = rounded
        rendered = render_effect_image(root, effect["_key"], source.copy(), trial_overrides, size, time_value)
        score = ssim(reference_cmp, rendered)
        iterations += 1
        seen[rounded] = score
        history.append({"value": rounded, "ssim": round(score, 6)})
        if score > best_score:
            best_score = score
            best_value = rounded
            best_image = rendered
        return score

    if initial_score < threshold and budget > 0:
        for fraction in (0.5, 0.25, 0.75, 0.0, 1.0):
            if iterations >= budget or best_score >= threshold:
                break
            evaluate(low + span * fraction)
        if iterations < budget and best_score < threshold:
            points = sorted(set([round(low, 6), round(high, 6), round(float(best_value), 6)] +
                                [value for value in seen if low <= value <= high]))
            index = points.index(round(float(best_value), 6))
            left = points[index - 1] if index > 0 else low
            right = points[index + 1] if index + 1 < len(points) else high
            for _ in range(6):
                if iterations >= budget or best_score >= threshold or (right - left) <= max(span * 1e-4, 1e-5):
                    break
                m1 = left + (right - left) / 3.0
                m2 = right - (right - left) / 3.0
                s1 = evaluate(m1)
                if iterations >= budget:
                    break
                s2 = evaluate(m2)
                if s1 < s2:
                    left = m1
                else:
                    right = m2
            if iterations < budget and best_score < threshold:
                probe = (left + right) / 2.0
                if round(probe, 6) not in seen:
                    evaluate(probe)
    best_params = dict(base_overrides)
    best_params[param_id] = best_value
    best_path = target_dir / "best.png"
    best_image.save(best_path)
    best_cmp = reference_cmp if best_image.size == reference_cmp.size else reference_cmp.resize(best_image.size)
    final_ssim = ssim(best_cmp, best_image)
    diff_path = target_dir / "side.png"
    Image, _, _, _, _ = pil()
    combined = Image.new("RGB", (size * 2 + 3, size), (240, 240, 240))
    combined.paste(reference_cmp.convert("RGB"), (0, 0))
    combined.paste(best_image.convert("RGB"), (size + 3, 0))
    combined.save(diff_path)
    failed_only = not (final_ssim >= threshold)
    plan = {"key": effect["_key"], "param": param_id, "threshold": threshold, "final_ssim": round(final_ssim, 6),
            "initial_ssim": round(initial_score, 6), "best_params": best_params, "iterations": iterations,
            "passed": final_ssim >= threshold, "history": history, "render": rel(root, best_path),
            "side_by_side": rel(root, diff_path), "next": None if not failed_only else "raise budget or sweep another numeric param"}
    return plan


@REGISTRY.register("capabilities.search", "discovery", "Search MCP tools by name, group, description or tag.",
                   raw={"query": s_string("Search terms"), "group": s_string("Optional group filter", default=""),
                        "limit": s_int("Maximum results", minimum=1, maximum=200, default=20)},
                   required=["query"], tags=["discovery", "tools"], read_only=True)
def capabilities_search(root, args):
    terms = [term.lower() for term in args["query"].split() if term.strip()]
    scored = []
    for tool in REGISTRY.list():
        if args.get("group") and tool.group != args["group"]:
            continue
        haystack = " ".join([tool.name, tool.group, tool.summary] + tool.tags).lower()
        score = sum(1 for term in terms if term in tool.name) * 3 + sum(1 for term in terms if term in haystack)
        if score:
            scored.append({"name": tool.name, "group": tool.group, "summary": tool.summary, "score": score})
    scored.sort(key=lambda row: (-row["score"], row["name"]))
    return {"query": args["query"], "count": len(scored[:int(args.get("limit", 20))]), "tools": scored[:int(args.get("limit", 20))]}


@REGISTRY.register("capabilities.list", "discovery", "List all registered MCP tools with group and summary.",
                   raw={"group": s_string("Optional group filter", default=""), "limit": s_int("Maximum tools", minimum=1, maximum=500, default=500)},
                   tags=["discovery", "tools"], read_only=True)
def capabilities_list(root, args):
    tools = [{"name": tool.name, "group": tool.group, "summary": tool.summary, "idempotent": tool.idempotent,
              "read_only": tool.read_only} for tool in REGISTRY.list()
             if not args.get("group") or tool.group == args["group"]]
    return {"total": len(REGISTRY.tools), "count": len(tools[:int(args.get("limit", 500))]), "tools": tools[:int(args.get("limit", 500))]}


@REGISTRY.register("capabilities.groups", "discovery", "Summarize tool groups and their tool counts.",
                   raw={}, tags=["discovery", "tools"], read_only=True)
def capabilities_groups(root, args):
    groups = {}
    for tool in REGISTRY.list():
        bucket = groups.setdefault(tool.group, {"group": tool.group, "count": 0, "tools": []})
        bucket["count"] += 1
        bucket["tools"].append(tool.name)
    return {"count": len(groups), "groups": [groups[key] for key in sorted(groups)]}


@REGISTRY.register("capabilities.describe", "discovery", "Describe one tool: schema, annotations, tags and examples.",
                   raw={"name": s_string("Tool name")}, required=["name"], tags=["discovery", "tools"], read_only=True)
def capabilities_describe(root, args):
    tool = REGISTRY.get(args["name"])
    return {**tool.manifest(), "group": tool.group, "tags": tool.tags, "idempotent": tool.idempotent,
            "read_only": tool.read_only, "required": tool.schema.get("required", []),
            "properties": list(tool.schema.get("properties", {}))}


@REGISTRY.register("capabilities.manifest", "discovery", "Return the MCP tools/list payload for every registered tool.",
                   raw={}, tags=["discovery", "tools"], read_only=True)
def capabilities_manifest(root, args):
    return {"tools": [tool.manifest() for tool in REGISTRY.list()]}


@REGISTRY.register("capabilities.for_task", "discovery", "Recommend an ordered tool chain for a free-form task description.",
                   raw={"task": s_string("What the agent wants to do")}, required=["task"], tags=["discovery", "tools"], read_only=True)
def capabilities_for_task(root, args):
    task = args["task"].lower()
    chains = [
        (["reference", "video", "shot", "storyboard", "stills"], ["reference.video_info", "reference.stills", "reference.shot_list", "reference.keyframes", "reference.contact_sheet", "recipe.run"]),
        (["scene", "xml", "amproj", "layer", "keyframe"], ["scene.parse", "scene.validate", "scene.layers", "scene.add_shape", "scene.add_effect", "scene.set_effect_property", "scene.add_keyframe", "render.scene_frame"]),
        (["effect", "shader", "sksl", "scaffold", "new effect"], ["effects.search", "effects.get", "effects.params", "codegen.effect_scaffold", "effects.validate", "render.effect_thumb"]),
        (["recreate", "match", "reference", "diff", "ssim", "iterate"], ["recipe.plan", "recipe.run", "render.effect_frame", "reference.ssim", "render.param_sweep", "reference.diff_heatmap"]),
        (["build", "test", "check", "ci", "log"], ["build.workflow_jobs", "build.plan", "build.run_check", "build.check_suite", "build.parse_gradle_log"]),
        (["tool", "amtool", "plugin", "javascript"], ["codegen.amtool_scaffold", "codegen.amtool_manifest", "codegen.amtool_zip"]),
        (["release", "version", "changelog", "package", "apk", "windows"], ["release.version_info", "release.bump_version", "release.changelog_add", "release.preflight", "release.manifest", "release.zip_dir"]),
        (["symbol", "xref", "call", "search", "repo", "code"], ["repo.index_build", "repo.search_symbol", "repo.definitions", "repo.references", "repo.call_graph", "repo.read_text"]),
    ]
    best = None
    best_score = 0
    for words, chain in chains:
        score = sum(1 for word in words if word in task)
        if score > best_score:
            best_score = score
            best = chain
    if best is None:
        best = ["capabilities.search", "capabilities.groups", "recipe.list"]
    return {"task": args["task"], "score": best_score, "tools": best,
            "recipe": "recreate_reference" if "recreate" in task or "match" in task else ("video_storyboard" if "video" in task else None)}


@REGISTRY.register("capabilities.agents_configs", "discovery", "Return ready MCP client configs for Codex, Claude Code, OpenCode, Cursor and Gemini CLI.",
                   raw={"root": s_string("Repository root path to embed", default=".")}, tags=["discovery", "agents"], read_only=True)
def capabilities_agents_configs(root, args):
    repo = args.get("root", ".")
    if repo == ".":
        repo = str(root)
    command = "python"
    script = "tools/mcp/server.py"
    return {
        "claude_code": {"file": ".mcp.json", "content": {"mcpServers": {"absentmotion": {"command": command, "args": [script, "--root", repo]}}}},
        "cursor": {"file": ".cursor/mcp.json", "content": {"mcpServers": {"absentmotion": {"command": command, "args": [script, "--root", repo]}}}},
        "opencode": {"file": "opencode.json", "content": {"mcp": {"absentmotion": {"type": "local", "command": [command, script, "--root", repo], "enabled": True}}}},
        "codex": {"file": ".codex/config.toml", "content": f'[mcp_servers.absentmotion]\ncommand = "{command}"\nargs = ["{script}", "--root", "{repo}"]\n'},
        "gemini_cli": {"file": ".gemini/settings.json", "content": {"mcpServers": {"absentmotion": {"command": command, "args": [script, "--root", repo]}}}},
        "http": {"url": "http://127.0.0.1:8787/mcp", "transport": "streamable-http"},
    }


@REGISTRY.register("runtime.ping", "discovery", "Health check that returns the server version, root and tool count.",
                   raw={}, tags=["runtime", "health"], read_only=True)
def runtime_ping(root, args):
    return {"pong": True, "version": "1.0.0", "root": str(root), "tools": len(REGISTRY.tools)}


@REGISTRY.register("runtime.info", "discovery", "Describe the MCP server capabilities and recommended workflow.",
                   raw={}, tags=["runtime", "info"], read_only=True)
def runtime_info(root, args):
    return {"name": "absentmotion-mcp", "version": "1.0.0", "root": str(root), "tools": len(REGISTRY.tools),
            "groups": sorted({tool.group for tool in REGISTRY.list()}),
            "recipes": sorted(RECIPES), "transports": ["stdio", "streamable-http"],
            "workflow": ["capabilities.search", "capabilities.for_task", "recipe.plan", "scene.parse",
                         "render.scene_frame", "reference.image_diff", "recipe.run"]}


@REGISTRY.register("runtime.stats", "discovery", "Summarize tool counts, audit log size and cache files.",
                   raw={}, tags=["runtime", "info"], read_only=True)
def runtime_stats(root, args):
    audit_path = root / "build" / "mcp" / "audit.jsonl"
    calls = 0
    tools_used = {}
    if audit_path.exists():
        for line in audit_path.read_text(encoding="utf-8").splitlines():
            try:
                row = json.loads(line)
            except ValueError:
                continue
            calls += 1
            tools_used[row.get("tool")] = tools_used.get(row.get("tool"), 0) + 1
    cache = root / "build" / "mcp" / "cache"
    files = sorted(path.name for path in cache.glob("*")) if cache.exists() else []
    return {"tools": len(REGISTRY.tools), "audit_calls": calls, "top_tools": sorted(tools_used.items(), key=lambda pair: -pair[1])[:10], "cache": files}


@REGISTRY.register("runtime.audit_tail", "discovery", "Read the most recent entries from the tool audit log.",
                   raw={"limit": s_int("Number of rows", minimum=1, maximum=500, default=20)}, tags=["runtime", "audit"], read_only=True)
def runtime_audit_tail(root, args):
    audit_path = root / "build" / "mcp" / "audit.jsonl"
    if not audit_path.exists():
        return {"count": 0, "entries": []}
    lines = audit_path.read_text(encoding="utf-8").splitlines()[-int(args.get("limit", 20)):]
    entries = []
    for line in lines:
        try:
            entries.append(json.loads(line))
        except ValueError:
            continue
    return {"count": len(entries), "entries": entries}
