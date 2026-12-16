import hashlib
import json
import os
import subprocess
import sys
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Callable

VERSION = "1.0.0"
PROTOCOL_VERSION = "2025-06-18"


class ToolError(Exception):
    pass


_UNSET = object()


def s_string(desc, enum=None, default=_UNSET):
    node = {"type": "string", "description": desc}
    if enum is not None:
        node["enum"] = list(enum)
    if default is not _UNSET:
        node["default"] = default
    return node


def s_int(desc, minimum=None, maximum=None, default=_UNSET):
    node = {"type": "integer", "description": desc}
    if minimum is not None:
        node["minimum"] = minimum
    if maximum is not None:
        node["maximum"] = maximum
    if default is not _UNSET:
        node["default"] = default
    return node


def s_number(desc, minimum=None, maximum=None, default=_UNSET):
    node = {"type": "number", "description": desc}
    if minimum is not None:
        node["minimum"] = minimum
    if maximum is not None:
        node["maximum"] = maximum
    if default is not _UNSET:
        node["default"] = default
    return node


def s_bool(desc, default=_UNSET):
    node = {"type": "boolean", "description": desc}
    if default is not _UNSET:
        node["default"] = default
    return node


def s_array(desc, items=None, default=_UNSET):
    node = {"type": "array", "description": desc, "items": items or {"type": "string"}}
    if default is not _UNSET:
        node["default"] = default
    return node


def s_object(desc, properties=None, required=None, default=_UNSET):
    node = {"type": "object", "description": desc}
    if properties is not None:
        node["properties"] = properties
    if required is not None:
        node["required"] = required
    if default is not _UNSET:
        node["default"] = default
    return node


def make_schema(properties, required=None, raw=None):
    props = dict(properties)
    req = list(required or [])
    if raw:
        for key, value in raw.items():
            props[key] = value
            if key not in req and "default" not in value:
                req.append(key)
    node = {"type": "object", "properties": props, "additionalProperties": False}
    if req:
        node["required"] = req
    return node


@dataclass
class Tool:
    name: str
    group: str
    summary: str
    tags: list
    schema: dict
    handler: Callable
    idempotent: bool = True
    read_only: bool = False
    title: str = ""

    def manifest(self):
        return {
            "name": self.name,
            "title": self.title or self.summary,
            "description": self.summary,
            "inputSchema": self.schema,
            "annotations": {
                "readOnlyHint": bool(self.read_only),
                "idempotentHint": bool(self.idempotent),
                "destructiveHint": False,
                "openWorldHint": False,
            },
        }


class Registry:
    def __init__(self):
        self.tools = {}

    def register(self, name, group, summary, properties=None, required=None, raw=None, tags=None,
                 idempotent=True, read_only=False, title=""):
        if name in self.tools:
            raise RuntimeError(f"duplicate tool {name}")

        def decorate(fn):
            schema = make_schema(properties or {}, required, raw)
            self.tools[name] = Tool(name, group, summary, list(tags or [group]), schema, fn, idempotent, read_only, title)
            return fn

        return decorate

    def get(self, name):
        tool = self.tools.get(name)
        if tool is None:
            raise ToolError(f"unknown tool: {name}")
        return tool

    def list(self):
        return [self.tools[key] for key in sorted(self.tools)]

    def call(self, name, args, root):
        tool = self.get(name)
        args = args or {}
        if not isinstance(args, dict):
            raise ToolError("arguments must be an object")
        validate(tool.schema, args)
        started = time.time()
        try:
            result = tool.handler(Path(root).resolve(), dict(args))
        except ToolError:
            raise
        except FileNotFoundError as error:
            raise ToolError(f"{name}: file not found: {error.filename or error}") from error
        except Exception as error:
            raise ToolError(f"{name}: {type(error).__name__}: {error}") from error
        elapsed = time.time() - started
        return {"ok": True, "tool": name, "elapsed_ms": round(elapsed * 1000, 2), "result": result}


REGISTRY = Registry()


def validate(schema, value, path=""):
    kind = schema.get("type")
    if kind == "object":
        if not isinstance(value, dict):
            raise ToolError(f"{path or 'arguments'} must be an object")
        props = schema.get("properties", {})
        for key in schema.get("required", []):
            if key not in value:
                raise ToolError(f"missing required argument: {key}")
        if schema.get("additionalProperties") is False:
            extra = sorted(set(value) - set(props))
            if extra:
                raise ToolError(f"unknown argument: {extra[0]}")
        for key, item in value.items():
            if key in props:
                validate(props[key], item, key)
    elif kind == "array":
        if not isinstance(value, list):
            raise ToolError(f"{path} must be an array")
        items = schema.get("items")
        if items:
            for index, item in enumerate(value):
                validate(items, item, f"{path}[{index}]")
    elif kind == "string":
        if not isinstance(value, str):
            raise ToolError(f"{path} must be a string")
        if "enum" in schema and value not in schema["enum"]:
            raise ToolError(f"{path} must be one of: {', '.join(map(str, schema['enum']))}")
    elif kind == "integer":
        if isinstance(value, bool) or not isinstance(value, int):
            raise ToolError(f"{path} must be an integer")
        check_range(schema, value, path)
    elif kind == "number":
        if isinstance(value, bool) or not isinstance(value, (int, float)):
            raise ToolError(f"{path} must be a number")
        check_range(schema, value, path)
    elif kind == "boolean":
        if not isinstance(value, bool):
            raise ToolError(f"{path} must be a boolean")


def check_range(schema, value, path):
    if "minimum" in schema and value < schema["minimum"]:
        raise ToolError(f"{path} must be >= {schema['minimum']}")
    if "maximum" in schema and value > schema["maximum"]:
        raise ToolError(f"{path} must be <= {schema['maximum']}")


def root_path(root):
    return Path(root).resolve()


def resolve(root, relative, must_exist=False, allow_dir=True):
    root = Path(root).resolve()
    if not isinstance(relative, str) or not relative.strip():
        raise ToolError("path must be a non-empty string")
    candidate = Path(relative)
    if not candidate.is_absolute():
        candidate = root / candidate
    target = candidate.resolve()
    try:
        target.relative_to(root)
    except ValueError as error:
        raise ToolError(f"path escapes repository: {relative}") from error
    if must_exist and not target.exists():
        raise ToolError(f"path not found: {relative}")
    if not allow_dir and target.exists() and target.is_dir():
        raise ToolError(f"path is a directory: {relative}")
    if target != root and not Path(relative).is_absolute():
        pass
    return target


def rel(root, path):
    return Path(path).resolve().relative_to(Path(root).resolve()).as_posix()


def work_dir(root, sub="work"):
    target = Path(root).resolve() / "build" / "mcp" / sub
    target.mkdir(parents=True, exist_ok=True)
    return target


def cache_dir(root):
    target = Path(root).resolve() / "build" / "mcp" / "cache"
    target.mkdir(parents=True, exist_ok=True)
    return target


def read_json(path, default=None):
    path = Path(path)
    if not path.exists():
        if default is not None:
            return default
        raise ToolError(f"file not found: {path}")
    return json.loads(path.read_text(encoding="utf-8"))


def write_json(path, data):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    text = json.dumps(data, ensure_ascii=False, indent=1, sort_keys=True)
    if path.exists() and path.read_text(encoding="utf-8") == text:
        return False
    path.write_text(text + "\n", encoding="utf-8")
    return True


def read_text(path):
    return Path(path).read_text(encoding="utf-8", errors="replace")


def sha256_file(path):
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for chunk in iter(lambda: handle.read(65536), b""):
            digest.update(chunk)
    return digest.hexdigest()


def run_process(command, cwd, timeout=120, env=None):
    merged = os.environ.copy()
    merged.update({"PYTHONIOENCODING": "utf-8", "NO_COLOR": "1"})
    if env:
        merged.update(env)
    try:
        proc = subprocess.run(command, cwd=str(cwd), capture_output=True, text=True, timeout=timeout, env=merged,
                              encoding="utf-8", errors="replace")
    except subprocess.TimeoutExpired as error:
        raise ToolError(f"command timed out after {timeout}s: {' '.join(command)}") from error
    except FileNotFoundError as error:
        raise ToolError(f"executable not found: {command[0]}") from error
    return {"returncode": proc.returncode, "stdout": proc.stdout, "stderr": proc.stderr}


def git(root, *args, timeout=60):
    result = run_process(["git", *args], root, timeout=timeout)
    return result


def audit(root, tool, elapsed_ms, ok, error=None):
    try:
        path = Path(root).resolve() / "build" / "mcp" / "audit.jsonl"
        path.parent.mkdir(parents=True, exist_ok=True)
        row = {"time": round(time.time(), 3), "tool": tool, "ms": elapsed_ms, "ok": bool(ok)}
        if error:
            row["error"] = str(error)[:300]
        with open(path, "a", encoding="utf-8") as handle:
            handle.write(json.dumps(row, ensure_ascii=False) + "\n")
    except OSError:
        pass


def list_files(root, base=".", pattern="*", recursive=True, max_results=2000):
    root = Path(root).resolve()
    start = resolve(root, base, must_exist=True)
    if start.is_file():
        return [start]
    iterator = start.rglob(pattern) if recursive else start.glob(pattern)
    found = []
    for item in iterator:
        if item.is_file() and ".git" not in item.parts:
            found.append(item)
        if len(found) >= max_results:
            break
    return sorted(found)


def jsonable(value):
    if isinstance(value, Path):
        return value.as_posix()
    if isinstance(value, dict):
        return {str(k): jsonable(v) for k, v in value.items()}
    if isinstance(value, (list, tuple)):
        return [jsonable(v) for v in value]
    if hasattr(value, "tolist"):
        return value.tolist()
    return value
