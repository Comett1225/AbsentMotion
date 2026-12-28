import argparse
import json
import sys
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from . import PROTOCOL_VERSION, REGISTRY, VERSION, ToolError, audit, jsonable, root_path


class Server:
    def __init__(self, root):
        self.root = root_path(root)
        self.session_id = uuid.uuid4().hex
        self.started = time.time()
        self.lock = threading.Lock()

    def handle(self, message):
        if not isinstance(message, dict):
            return {"jsonrpc": "2.0", "id": None, "error": {"code": -32600, "message": "Invalid Request"}}
        method = message.get("method")
        msg_id = message.get("id")
        params = message.get("params") or {}
        if method is None:
            return {"jsonrpc": "2.0", "id": msg_id, "error": {"code": -32600, "message": "Invalid Request"}}
        if method.startswith("notifications/"):
            return None
        if method == "initialize":
            result = {
                "protocolVersion": PROTOCOL_VERSION,
                "capabilities": {"tools": {"listChanged": False}, "resources": {"subscribe": False}, "prompts": {"listChanged": False}},
                "serverInfo": {"name": "absentmotion-mcp", "version": VERSION},
                "instructions": "AbsentMotion repository, scene, effects, reference, render, codegen, release and discovery tools. Call capabilities.search or recipe.plan first.",
            }
            return self.reply(msg_id, result)
        if method == "ping":
            return self.reply(msg_id, {"pong": True, "version": VERSION, "tools": len(REGISTRY.tools)})
        if method == "tools/list":
            return self.reply(msg_id, {"tools": [tool.manifest() for tool in REGISTRY.list()]})
        if method == "resources/list":
            return self.reply(msg_id, {"resources": self.doc_resources()})
        if method == "resources/read":
            uri = params.get("uri") or ""
            return self.reply(msg_id, self.read_doc(uri))
        if method == "prompts/list":
            return self.reply(msg_id, {"prompts": self.recipe_prompts()})
        if method == "prompts/get":
            return self.reply(msg_id, self.recipe_prompt(params.get("name") or ""))
        if method == "tools/call":
            name = params.get("name")
            arguments = params.get("arguments") or {}
            if not isinstance(name, str):
                return self.reply(msg_id, None, -32602, "tool name is required")
            started = time.time()
            try:
                with self.lock:
                    envelope = REGISTRY.call(name, arguments, self.root)
                elapsed = round((time.time() - started) * 1000, 2)
                audit(self.root, name, elapsed, True)
                payload = {"content": [{"type": "text", "text": json.dumps(jsonable(envelope["result"]), ensure_ascii=False)}],
                           "structuredContent": jsonable(envelope["result"]), "isError": False}
                return self.reply(msg_id, payload)
            except ToolError as error:
                elapsed = round((time.time() - started) * 1000, 2)
                audit(self.root, str(name), elapsed, False, str(error))
                payload = {"content": [{"type": "text", "text": str(error)}], "isError": True}
                return self.reply(msg_id, payload)
            except Exception as error:
                elapsed = round((time.time() - started) * 1000, 2)
                audit(self.root, str(name), elapsed, False, str(error))
                payload = {"content": [{"type": "text", "text": f"{type(error).__name__}: {error}"}], "isError": True}
                return self.reply(msg_id, payload)
        return self.reply(msg_id, None, -32601, f"Method not found: {method}")

    def doc_resources(self):
        docs = []
        base = self.root / "docs"
        if base.is_dir():
            files = sorted(base.rglob("*.md"))[:40]
        else:
            files = []
        extra = [self.root / "tools" / "mcp" / "README.md", self.root / "CHANGELOG.md", self.root / "docs" / "BUILD.md"]
        for f in sorted(set(files + [e for e in extra if e.is_file()])):
            rel_path = f.relative_to(self.root).as_posix()
            docs.append({"uri": f"absentmotion://docs/{rel_path}", "name": f.name,
                         "title": rel_path, "mimeType": "text/markdown",
                         "description": f"AbsentMotion doc: {rel_path}"})
        return docs

    def read_doc(self, uri):
        prefix = "absentmotion://docs/"
        rel_path = uri.removeprefix(prefix)
        target = (self.root / rel_path).resolve()
        try:
            target.relative_to(self.root)
        except ValueError:
            return {"contents": [], "isError": True}
        if not target.is_file():
            return {"contents": [], "isError": True}
        text = target.read_text(encoding="utf-8", errors="replace")[:200_000]
        return {"contents": [{"uri": uri, "mimeType": "text/markdown", "text": text}]}

    def recipe_prompts(self):
        from .discovery_tools import REGISTRY
        prompts = []
        try:
            listing = REGISTRY.get("recipe.list").handler(self.root, {})
            for recipe in listing.get("recipes", [])[:12]:
                prompts.append({"name": f"recipe_{recipe['name']}", "title": recipe.get("title", recipe["name"]),
                                "description": recipe.get("description", ""),
                                "arguments": [{"name": "args", "description": f"JSON args for {recipe['name']}: {recipe.get('args', [])}", "required": False}]})
        except Exception:
            pass
        return prompts

    def recipe_prompt(self, name):
        short = name.removeprefix("recipe_")
        from .discovery_tools import REGISTRY
        got = REGISTRY.get("recipe.get").handler(self.root, {"name": short})
        recipe = got.get("recipe", got)
        text = f"Run the AbsentMotion recipe '{short}'.\nStages: {', '.join(recipe.get('stages', []))}\nTools: {', '.join(recipe.get('tools', []))}\nArguments: {', '.join(recipe.get('args', []))}\nFill the arguments and execute the stages in order with the listed tools."
        return {"description": recipe.get("description", short), "messages": [{"role": "user", "content": {"type": "text", "text": text}}]}

    def reply(self, msg_id, result, code=None, message=None):
        if code is not None:
            return {"jsonrpc": "2.0", "id": msg_id, "error": {"code": code, "message": message}}
        return {"jsonrpc": "2.0", "id": msg_id, "result": result}


def serve_stdio(server):
    stream = sys.stdin
    while True:
        line = stream.readline()
        if not line:
            break
        line = line.strip()
        if not line:
            continue
        try:
            message = json.loads(line)
        except ValueError:
            response = {"jsonrpc": "2.0", "id": None, "error": {"code": -32700, "message": "Parse error"}}
        else:
            response = server.handle(message)
        if response is not None:
            sys.stdout.write(json.dumps(response, ensure_ascii=False) + "\n")
            sys.stdout.flush()


def make_handler(server):
    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, fmt, *args):
            return

        def send_json(self, code, payload, headers=None):
            body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Mcp-Session-Id", server.session_id)
            self.send_header("Access-Control-Allow-Origin", "*")
            self.send_header("Access-Control-Allow-Headers", "content-type, mcp-session-id, accept")
            self.send_header("Access-Control-Allow-Methods", "POST, GET, DELETE, OPTIONS")
            if headers:
                for key, value in headers.items():
                    self.send_header(key, value)
            self.end_headers()
            self.wfile.write(body)

        def do_OPTIONS(self):
            self.send_response(204)
            self.send_header("Access-Control-Allow-Origin", "*")
            self.send_header("Access-Control-Allow-Headers", "content-type, mcp-session-id, accept")
            self.send_header("Access-Control-Allow-Methods", "POST, GET, DELETE, OPTIONS")
            self.send_header("Content-Length", "0")
            self.end_headers()

        def do_GET(self):
            if self.path.rstrip("/") in ("/health", "/status"):
                payload = {"status": "ok", "name": "absentmotion-mcp", "version": VERSION, "tools": len(REGISTRY.tools),
                           "root": str(server.root), "sessions": [server.session_id], "uptime_s": round(time.time() - server.started, 2)}
                self.send_json(200, payload)
                return
            self.send_json(405, {"error": "use POST /mcp for Streamable HTTP"})

        def do_DELETE(self):
            self.send_json(200, {"closed": True, "session": server.session_id})

        def do_POST(self):
            length = int(self.headers.get("Content-Length") or 0)
            raw = self.rfile.read(length) if length else b""
            if self.path.rstrip("/") not in ("/mcp", "/"):
                self.send_json(404, {"error": "not found"})
                return
            try:
                body = json.loads(raw.decode("utf-8") or "{}")
            except ValueError:
                payload = {"jsonrpc": "2.0", "id": None, "error": {"code": -32700, "message": "Parse error"}}
                self.send_json(400, payload)
                return
            if isinstance(body, list):
                replies = [item for item in (server.handle(entry) for entry in body) if item is not None]
                if not replies:
                    self.send_response(202)
                    self.send_header("Content-Length", "0")
                    self.send_header("Mcp-Session-Id", server.session_id)
                    self.end_headers()
                    return
                self.send_json(200, replies)
                return
            response = server.handle(body)
            if response is None:
                self.send_response(202)
                self.send_header("Content-Length", "0")
                self.send_header("Mcp-Session-Id", server.session_id)
                self.end_headers()
                return
            self.send_json(200, response)

    return Handler


def serve_http(server, host="127.0.0.1", port=8787):
    httpd = ThreadingHTTPServer((host, int(port)), make_handler(server))
    httpd.daemon_threads = True
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        httpd.server_close()


def build_parser():
    parser = argparse.ArgumentParser(description="AbsentMotion MCP server")
    parser.add_argument("--root", default=os_root(), help="repository root")
    parser.add_argument("--http", action="store_true", help="serve Streamable HTTP instead of stdio")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8787)
    return parser


def os_root():
    import os
    return os.environ.get("ABSENTMOTION_ROOT") or str(Path(__file__).resolve().parents[3])


def main(argv=None):
    args = build_parser().parse_args(argv)
    server = Server(args.root)
    if args.http:
        serve_http(server, args.host, args.port)
    else:
        serve_stdio(server)
    return 0
