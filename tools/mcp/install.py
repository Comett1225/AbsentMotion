import argparse
import json
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))


def config_payloads():
    command = "python"
    script = "tools/mcp/server.py"
    return {
        ".mcp.json": {"mcpServers": {"absentmotion": {"command": command, "args": [script]}}},
        ".cursor/mcp.json": {"mcpServers": {"absentmotion": {"command": command, "args": [script]}}},
        "opencode.json": {"mcp": {"absentmotion": {"type": "local", "command": [command, script], "enabled": True}}},
        ".gemini/settings.json": {"mcpServers": {"absentmotion": {"command": command, "args": [script]}}},
    }


def codex_toml():
    return '[mcp_servers.absentmotion]\ncommand = "python"\nargs = ["tools/mcp/server.py"]\n'


def global_opencode_path():
    home = Path.home()
    for candidate in (home / ".config" / "opencode" / "opencode.json", home / "AppData" / "Roaming" / "opencode" / "opencode.json"):
        if candidate.exists():
            return candidate
    return home / ".config" / "opencode" / "opencode.json"


def write_global_opencode(root):
    path = global_opencode_path()
    data = {}
    if path.exists():
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
        except json.JSONDecodeError:
            raise SystemExit(f"cannot parse {path}")
    servers = data.setdefault("mcp", {}).setdefault("servers", {})
    entry = {"type": "local",
             "command": ["python", str(HERE / "server.py")],
             "args": ["--root", str(root)],
             "enabled": True}
    entry["command"] = entry["command"] + entry.pop("args")
    existed = servers.get("absentmotion")
    servers["absentmotion"] = entry
    if existed == entry:
        return {"path": str(path), "changed": False}
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    return {"path": str(path), "changed": True, "entry": entry}


def write_configs(root):
    written = []
    for relative, payload in config_payloads().items():
        path = root / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        text = json.dumps(payload, indent=2, ensure_ascii=False) + "\n"
        if path.exists() and path.read_text(encoding="utf-8") == text:
            written.append({"path": relative, "changed": False})
            continue
        path.write_text(text, encoding="utf-8")
        written.append({"path": relative, "changed": True})
    codex = root / ".codex" / "config.toml"
    codex.parent.mkdir(parents=True, exist_ok=True)
    text = codex_toml()
    if codex.exists() and codex.read_text(encoding="utf-8") == text:
        written.append({"path": ".codex/config.toml", "changed": False})
    else:
        codex.write_text(text, encoding="utf-8")
        written.append({"path": ".codex/config.toml", "changed": True})
    return written


def verify(root, deep=False):
    from amcp import REGISTRY, VERSION
    from amcp.server import Server
    tools = REGISTRY.list()
    problems = []
    if len(tools) < 500:
        problems.append(f"only {len(tools)} tools registered")
    names = [tool.name for tool in tools]
    if len(set(names)) != len(names):
        problems.append("duplicate tool names")
    for tool in tools:
        schema = tool.schema
        if schema.get("type") != "object" or not isinstance(schema.get("properties"), dict):
            problems.append(f"{tool.name}: invalid schema")
        if not tool.summary:
            problems.append(f"{tool.name}: missing summary")
        if not callable(tool.handler):
            problems.append(f"{tool.name}: missing handler")
    server = Server(root)
    init = server.handle({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {}})
    if "error" in init:
        problems.append("initialize failed")
    listed = server.handle({"jsonrpc": "2.0", "id": 2, "method": "tools/list", "params": {}})
    listed_count = len(listed.get("result", {}).get("tools", []))
    if listed_count != len(tools):
        problems.append(f"tools/list returned {listed_count} of {len(tools)}")
    ping = server.handle({"jsonrpc": "2.0", "id": 3, "method": "tools/call", "params": {"name": "runtime.ping", "arguments": {}}})
    if ping.get("result", {}).get("isError"):
        problems.append("runtime.ping failed")
    if deep:
        script = HERE / "tests" / "test_tools.py"
        result = subprocess.run([sys.executable, "-m", "unittest", "discover", "-s", str(HERE / "tests"), "-p", "test_*.py", "-v"],
                                cwd=str(root), capture_output=True, text=True, encoding="utf-8", errors="replace")
        if result.returncode != 0:
            problems.append("deep test suite failed")
            sys.stderr.write(result.stdout[-4000:])
            sys.stderr.write(result.stderr[-4000:])
    groups = {}
    for tool in tools:
        groups[tool.group] = groups.get(tool.group, 0) + 1
    return {"version": VERSION, "tools": len(tools), "groups": groups, "listed": listed_count,
            "problems": problems, "ok": not problems}


def main(argv=None):
    parser = argparse.ArgumentParser(description="Install AbsentMotion MCP configs and verify the server")
    parser.add_argument("--root", default=str(REPO))
    parser.add_argument("--no-verify", action="store_true")
    parser.add_argument("--verify", action="store_true", help="also run the full tool test suite")
    parser.add_argument("--check", action="store_true", help="verify only, do not write configs")
    parser.add_argument("--opencode-global", action="store_true", help="also register the server in the user-level OpenCode config")
    args = parser.parse_args(argv)
    root = Path(args.root).resolve()
    if str(HERE) not in sys.path:
        sys.path.insert(0, str(HERE))
    written = [] if args.check else write_configs(root)
    if args.opencode_global and not args.check:
        written.append(write_global_opencode(root))
    report = {"root": str(root), "configs": written}
    if not args.no_verify:
        report["verify"] = verify(root, deep=bool(args.verify))
    print(json.dumps(report, indent=2, ensure_ascii=False))
    if not args.no_verify and not report["verify"]["ok"]:
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
