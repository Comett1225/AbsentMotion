import argparse
import json
import os
import shutil
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

from amcp import REGISTRY, VERSION
from amcp.server import Server, serve_http, serve_stdio


def exe_path():
    if getattr(sys, "frozen", False):
        return str(Path(sys.executable).resolve())
    return str(Path(__file__).resolve())


def is_repo_root(path):
    p = Path(path)
    return p.is_dir() and (p / "tools" / "mcp" / "server.py").is_file()


def find_root(explicit=None):
    if explicit:
        candidate = Path(explicit).expanduser().resolve()
        return candidate if candidate.is_dir() else None
    candidates = [Path.cwd()]
    parent = Path.cwd().parent
    if parent.is_dir():
        candidates.extend(sorted(parent.glob("AbsentMotion*")))
    home = os.environ.get("USERPROFILE") or os.environ.get("HOME")
    if home:
        candidates.append(Path(home) / "AbsentMotion")
    for c in candidates:
        if is_repo_root(c):
            return c.resolve()
    return None


def build_agent_configs(command, root_dir, agent="all"):
    args = ["serve", "--root", str(Path(root_dir).resolve())]
    entry = {"command": command, "args": args}
    mapping = {
        "claude": (".mcp.json", json.dumps({"mcpServers": {"absentmotion": entry}}, indent=2)),
        "cursor": (".cursor/mcp.json", json.dumps({"mcpServers": {"absentmotion": entry}}, indent=2)),
        "opencode": ("opencode.json", json.dumps({"mcp": {"absentmotion": {"type": "local", "command": [command] + args, "enabled": True}}}, indent=2)),
        "gemini": (".gemini/settings.json", json.dumps({"mcpServers": {"absentmotion": entry}}, indent=2)),
        "codex": (".codex/config.toml", "\n".join([
            "[mcp_servers.absentmotion]",
            f'command = "{command.replace(chr(92), "/")}"',
            "args = [" + ", ".join(f'"{a.replace(chr(92), "/")}"' for a in args) + "]",
        ]) + "\n"),
    }
    if agent == "all":
        return mapping
    if agent not in mapping:
        raise ValueError(f"unknown agent: {agent}")
    return {agent: mapping[agent]}


def write_configs(root_dir, command, agent="all"):
    root = Path(root_dir).resolve()
    written = []
    for key, (rel_path, content) in build_agent_configs(command, root, agent).items():
        target = root / rel_path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(content + ("\n" if not content.endswith("\n") else ""), encoding="utf-8")
        written.append({"agent": key, "path": str(target)})
    return written


def verify_registry():
    tools = REGISTRY.list()
    groups = {}
    for tool in tools:
        groups[tool.group] = groups.get(tool.group, 0) + 1
    problems = []
    if len(tools) < 500:
        problems.append(f"expected >= 500 tools, found {len(tools)}")
    return {"version": VERSION, "tools": len(tools), "groups": groups, "problems": problems, "ok": not problems}


def run_doctor(explicit_root=None):
    root = find_root(explicit_root)
    agents = {}
    if root:
        for name, rel_path in (("claude", ".mcp.json"), ("cursor", ".cursor/mcp.json"), ("opencode", "opencode.json"), ("gemini", ".gemini/settings.json"), ("codex", ".codex/config.toml")):
            agents[name] = (root / rel_path).is_file()
    models_dir = (root / "build" / "mcp" / "models") if root else None
    models = sorted(p.name for p in models_dir.glob("*") if p.is_file()) if models_dir and models_dir.is_dir() else []
    disk = shutil.disk_usage(str(root if root else Path.cwd()))
    return {
        "version": VERSION,
        "executable": exe_path(),
        "frozen": bool(getattr(sys, "frozen", False)),
        "python": sys.version.split()[0],
        "git": shutil.which("git"),
        "gh": shutil.which("gh"),
        "root": str(root) if root else None,
        "configs": agents,
        "models_cached": models,
        "disk_free_gb": round(disk.free / (1024 ** 3), 2),
        "tools": len(REGISTRY.list()),
    }


def make_parser():
    parser = argparse.ArgumentParser(prog="absentmotion-mcp")
    sub = parser.add_subparsers(dest="command", required=True)
    p_serve = sub.add_parser("serve")
    p_serve.add_argument("--root", default=None)
    p_serve.add_argument("--http", action="store_true")
    p_serve.add_argument("--host", default="127.0.0.1")
    p_serve.add_argument("--port", type=int, default=8787)
    p_install = sub.add_parser("install")
    p_install.add_argument("--root", default=None)
    p_install.add_argument("--agent", default="all", choices=["all", "claude", "cursor", "opencode", "codex", "gemini"])
    p_verify = sub.add_parser("verify")
    p_verify.add_argument("--root", default=None)
    p_doctor = sub.add_parser("doctor")
    p_doctor.add_argument("--root", default=None)
    p_doctor.add_argument("--json", action="store_true")
    sub.add_parser("version")
    return parser


def main(argv=None):
    args = make_parser().parse_args(argv)
    if args.command == "version":
        print(json.dumps({"name": "absentmotion-mcp", "version": VERSION, "tools": len(REGISTRY.list())}))
        return 0
    if args.command == "verify":
        res = verify_registry()
        print(json.dumps(res, indent=2))
        return 0 if res["ok"] else 1
    if args.command == "doctor":
        info = run_doctor(args.root)
        if args.json:
            print(json.dumps(info, indent=2))
        else:
            print(f"absentmotion-mcp {info['version']} ({info['executable']})")
            print(f"root: {info['root'] or 'not found'}")
            print(f"git: {info['git'] or 'missing'} | gh: {info['gh'] or 'missing'} | tools: {info['tools']}")
            print(f"disk free: {info['disk_free_gb']} GB | models: {len(info['models_cached'])}")
        return 0
    root = find_root(args.root)
    if root is None:
        print(json.dumps({"error": "repository root not found; pass --root <path>"}), file=sys.stderr)
        return 2
    if args.command == "install":
        written = write_configs(root, exe_path(), args.agent)
        print(json.dumps({"root": str(root), "command": exe_path(), "written": written}, indent=2))
        return 0
    server = Server(root)
    if args.http:
        serve_http(server, args.host, args.port)
    else:
        serve_stdio(server)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
