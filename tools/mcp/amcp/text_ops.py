import base64
import difflib
import hashlib
import json
import re
import uuid as uuid_mod
from pathlib import Path

from .core import REGISTRY, ToolError, list_files, read_text, rel, resolve, s_array, s_bool, s_int, s_object, s_string, write_json

CASES = {"upper": str.upper, "lower": str.lower, "title": str.title, "capitalize": str.capitalize}


def _one(root, path):
    return resolve(root, path, must_exist=True, allow_dir=False)


def _load(root, path):
    return read_text(_one(root, path))


def _save(root, path, text):
    target = _one(root, path)
    if target.exists() and target.read_text(encoding="utf-8", errors="replace") == text:
        return False
    target.write_text(text, encoding="utf-8")
    return True


def _snake(name):
    step1 = re.sub(r"([A-Z]+)([A-Z][a-z])", r"\1_\2", name)
    step2 = re.sub(r"([a-z0-9])([A-Z])", r"\1_\2", step1)
    return re.sub(r"[-\s]+", "_", step2).lower()


@REGISTRY.register("text.stats", "text", "Line, word, char and blank-line statistics of a file or literal text.",
                   properties={"path": s_string("File path"), "text": s_string("Or inline text")},
                   read_only=True, tags=["text"])
def text_stats(root, args):
    text = args.get("text") if args.get("text") is not None else _load(root, args["path"])
    lines = text.splitlines()
    return {"lines": len(lines), "words": len(text.split()), "chars": len(text), "bytes": len(text.encode("utf-8")),
            "blank": sum(1 for line in lines if not line.strip()), "longest": max((len(line) for line in lines), default=0)}


@REGISTRY.register("text.replace", "text", "Regex replace inside a file; returns the number of substitutions.",
                   properties={"path": s_string("File path"), "pattern": s_string("Python regex"),
                               "replacement": s_string("Replacement, supports \\1 groups"),
                               "count": s_int("Max replacements, 0 = all", minimum=0, default=0),
                               "ignore_case": s_bool("Flag", default=False)},
                   required=["path", "pattern", "replacement"], idempotent=False, tags=["text"])
def text_replace(root, args):
    target = _one(root, args["path"])
    text = read_text(target)
    flags = re.IGNORECASE if args.get("ignore_case") else 0
    new, n = re.subn(args["pattern"], args["replacement"], text, count=args.get("count") or 0, flags=flags)
    if n:
        _save(root, args["path"], new)
    return {"replacements": n, "path": rel(root, target)}


@REGISTRY.register("text.replace_many", "text", "Apply several literal find/replace pairs to one file.",
                   properties={"path": s_string("File path"), "pairs": s_array("List of {old, new}", items={"type": "object"})},
                   required=["path", "pairs"], idempotent=False, tags=["text"])
def text_replace_many(root, args):
    text = _load(root, args["path"])
    applied = []
    for pair in args["pairs"]:
        old, new = pair.get("old"), pair.get("new")
        if old is None:
            raise ToolError("pair needs old and new")
        hits = text.count(old)
        if hits:
            text = text.replace(old, new if new is not None else "")
            applied.append({"old": old[:80], "hits": hits})
    changed = _save(root, args["path"], text)
    return {"changed": changed, "applied": applied}


@REGISTRY.register("text.search_files", "text", "Regex search across files under a base path with context lines.",
                   properties={"path": s_string("Base path", default="."), "pattern": s_string("Python regex"),
                               "glob": s_string("Filename glob", default="*"), "context": s_int("Context lines", minimum=0, maximum=10, default=0),
                               "max": s_int("Max matches", minimum=1, maximum=1000, default=100), "ignore_case": s_bool("Flag", default=False)},
                   required=["pattern"], read_only=True, tags=["text", "repo"])
def text_search_files(root, args):
    flags = re.IGNORECASE if args.get("ignore_case") else 0
    rx = re.compile(args["pattern"], flags)
    base = resolve(root, args.get("path") or ".", must_exist=True)
    found, truncated = [], False
    for f in sorted(base.rglob(args.get("glob") or "*")):
        if not f.is_file() or ".git" in f.parts or "build" in f.parts:
            continue
        try:
            lines = read_text(f).splitlines()
        except OSError:
            continue
        for i, line in enumerate(lines):
            if rx.search(line):
                lo, hi = max(0, i - args.get("context", 0)), min(len(lines), i + 1 + args.get("context", 0))
                found.append({"path": rel(root, f), "line": i + 1, "text": line.strip()[:300],
                              "context": lines[lo:hi]})
                if len(found) >= args.get("max", 100):
                    truncated = True
                    break
        if truncated:
            break
    return {"count": len(found), "truncated": truncated, "matches": found}


@REGISTRY.register("text.diff", "text", "Unified diff of two files or a file against inline text.",
                   properties={"a": s_string("Left file"), "b": s_string("Right file"), "text": s_string("Or inline right side"),
                               "context": s_int("Context lines", minimum=0, maximum=20, default=3)},
                   required=["a"], read_only=True, tags=["text"])
def text_diff(root, args):
    left = _load(root, args["a"]).splitlines(keepends=True)
    right = args["text"].splitlines(keepends=True) if args.get("text") is not None else _load(root, args["b"]).splitlines(keepends=True)
    diff = list(difflib.unified_diff(left, right, fromfile=args["a"], tofile=args.get("b", "<text>"), n=args.get("context", 3)))
    return {"changed": bool(diff), "diff": "".join(diff)[:20000]}


@REGISTRY.register("text.transform_lines", "text", "Sort, dedupe, trim, renumber or filter lines of a file.",
                   properties={"path": s_string("File path"), "op": s_string("sort | sort_desc | dedup | trim | strip_empty | reverse",
                               enum=["sort", "sort_desc", "dedup", "trim", "strip_empty", "reverse"]),
                               "in_place": s_bool("Write back", default=False)},
                   required=["path", "op"], idempotent=False, tags=["text"])
def text_transform_lines(root, args):
    lines = _load(root, args["path"]).splitlines()
    op = args["op"]
    if op == "sort":
        lines = sorted(lines)
    elif op == "sort_desc":
        lines = sorted(lines, reverse=True)
    elif op == "dedup":
        seen, out = set(), []
        for line in lines:
            if line not in seen:
                seen.add(line)
                out.append(line)
        lines = out
    elif op == "trim":
        lines = [line.strip() for line in lines]
    elif op == "strip_empty":
        lines = [line for line in lines if line.strip()]
    elif op == "reverse":
        lines = lines[::-1]
    changed = False
    if args.get("in_place"):
        changed = _save(root, args["path"], "\n".join(lines) + "\n")
    return {"count": len(lines), "lines": lines[:1000], "written": changed}


@REGISTRY.register("text.edit_lines", "text", "Insert, replace or delete a line range in a file.",
                   properties={"path": s_string("File path"), "start": s_int("1-based line", minimum=1),
                               "count": s_int("Lines to replace/delete", minimum=0, default=1),
                               "text": s_string("Replacement text, empty deletes")},
                   required=["path", "start"], idempotent=False, tags=["text"])
def text_edit_lines(root, args):
    lines = _load(root, args["path"]).splitlines()
    start, count = args["start"], args.get("count", 1)
    if start > len(lines) + 1:
        raise ToolError(f"start beyond end of file ({len(lines)} lines)")
    replacement = args["text"].splitlines() if args.get("text") else []
    lines[start - 1:start - 1 + count] = replacement
    _save(root, args["path"], "\n".join(lines) + "\n")
    return {"lines": len(lines), "replaced_range": [start, start - 1 + count]}


@REGISTRY.register("text.case", "text", "Convert text between naming conventions.",
                   properties={"text": s_string("Input"), "style": s_string("snake | camel | pascal | kebab | upper | lower | title | constant",
                               enum=["snake", "camel", "pascal", "kebab", "upper", "lower", "title", "constant"])},
                   required=["text", "style"], read_only=True, tags=["text"])
def text_case(root, args):
    raw, style = args["text"], args["style"]
    if style in CASES:
        return {"result": CASES[style](raw)}
    snake = _snake(raw.strip())
    parts = [p for p in snake.split("_") if p]
    if style == "snake":
        result = snake
    elif style == "constant":
        result = snake.upper()
    elif style == "kebab":
        result = snake.replace("_", "-")
    elif style == "camel":
        result = parts[0] + "".join(p.capitalize() for p in parts[1:]) if parts else ""
    elif style == "pascal":
        result = "".join(p.capitalize() for p in parts)
    else:
        raise ToolError(f"unknown style {style}")
    return {"result": result}


@REGISTRY.register("text.extract", "text", "Extract regex captures with optional named groups from a file.",
                   properties={"path": s_string("File path"), "pattern": s_string("Python regex with groups"),
                               "max": s_int("Max matches", minimum=1, maximum=1000, default=200), "ignore_case": s_bool("Flag", default=False)},
                   required=["path", "pattern"], read_only=True, tags=["text"])
def text_extract(root, args):
    flags = re.IGNORECASE if args.get("ignore_case") else 0
    rx = re.compile(args["pattern"], flags)
    text = _load(root, args["path"])
    out = []
    for m in rx.finditer(text):
        item = {"match": m.group(0)}
        if m.groups():
            item["groups"] = list(m.groups())
        if m.groupdict():
            item["named"] = {k: v for k, v in m.groupdict().items() if v is not None}
        out.append(item)
        if len(out) >= args.get("max", 200):
            break
    return {"count": len(out), "matches": out}


@REGISTRY.register("text.count", "text", "Count occurrences of a literal substring.",
                   properties={"path": s_string("File path"), "needle": s_string("Substring")},
                   required=["path", "needle"], read_only=True, tags=["text"])
def text_count(root, args):
    return {"count": _load(root, args["path"]).count(args["needle"])}


@REGISTRY.register("text.encode", "text", "Base64-encode a string or file content.",
                   properties={"text": s_string("Inline text"), "path": s_string("Or file"), "urlsafe": s_bool("Flag", default=False)},
                   read_only=True, tags=["text"])
def text_encode(root, args):
    raw = args["text"].encode("utf-8") if args.get("text") is not None else _one(root, args["path"]).read_bytes()
    fn = base64.urlsafe_b64encode if args.get("urlsafe") else base64.b64encode
    return {"encoded": fn(raw).decode("ascii")}


@REGISTRY.register("text.decode", "text", "Decode base64 back to text.",
                   properties={"encoded": s_string("Base64 input"), "urlsafe": s_bool("Flag", default=False)},
                   required=["encoded"], read_only=True, tags=["text"])
def text_decode(root, args):
    fn = base64.urlsafe_b64decode if args.get("urlsafe") else base64.b64decode
    return {"decoded": fn(args["encoded"]).decode("utf-8", errors="replace")}


@REGISTRY.register("text.hash", "text", "Hash a string or file with md5, sha1 or sha256.",
                   properties={"text": s_string("Inline text"), "path": s_string("Or file"), "algo": s_string("md5 | sha1 | sha256", enum=["md5", "sha1", "sha256"], default="sha256")},
                   read_only=True, tags=["text"])
def text_hash(root, args):
    algo = args.get("algo") or "sha256"
    raw = args["text"].encode("utf-8") if args.get("text") is not None else _one(root, args["path"]).read_bytes()
    return {"algo": algo, "digest": hashlib.new(algo, raw).hexdigest()}


@REGISTRY.register("text.uuid", "text", "Generate UUID v4 or v5 in the requested case.",
                   properties={"count": s_int("How many", minimum=1, maximum=100, default=1),
                               "namespace": s_string("UUID for v5"), "name": s_string("Name for v5"), "upper": s_bool("Flag", default=False)},
                   read_only=True, tags=["text"])
def text_uuid(root, args):
    items = []
    for _ in range(args.get("count", 1)):
        if args.get("name"):
            value = uuid_mod.uuid5(uuid_mod.UUID(args["namespace"]), args["name"])
        else:
            value = uuid_mod.uuid4()
        items.append(str(value).upper() if args.get("upper") else str(value))
    return {"uuids": items}


@REGISTRY.register("text.wrap", "text", "Hard-wrap text to a column width.",
                   properties={"text": s_string("Input"), "width": s_int("Column width", minimum=10, maximum=500, default=100)},
                   required=["text"], read_only=True, tags=["text"])
def text_wrap(root, args):
    import textwrap
    return {"wrapped": textwrap.fill(args["text"], width=args.get("width", 100))}


@REGISTRY.register("text.template", "text", "Fill a {name} template with variables.",
                   properties={"template": s_string("Template with {placeholders}"), "vars": s_object("Values")},
                   required=["template"], read_only=True, tags=["text"])
def text_template(root, args):
    try:
        return {"result": args["template"].format_map(args.get("vars") or {})}
    except KeyError as error:
        raise ToolError(f"missing variable {error}")


@REGISTRY.register("text.prepend_append", "text", "Prepend or append text to a file.",
                   properties={"path": s_string("File path"), "text": s_string("Content"), "where": s_string("start | end", enum=["start", "end"], default="end"),
                               "newline": s_bool("Add separating newline", default=True)},
                   required=["path", "text"], idempotent=False, tags=["text"])
def text_prepend_append(root, args):
    old = _load(root, args["path"])
    glue = "\n" if args.get("newline", True) else ""
    text = args["text"] + glue + old if args.get("where") == "start" else old + glue + args["text"]
    _save(root, args["path"], text)
    return {"path": args["path"], "lines": len(text.splitlines())}


@REGISTRY.register("text.escape", "text", "Escape or unescape regex, HTML, JSON and URL entities.",
                   properties={"text": s_string("Input"), "mode": s_string("regex | html | unhtml | json | url",
                               enum=["regex", "html", "unhtml", "json", "url"])},
                   required=["text", "mode"], read_only=True, tags=["text"])
def text_escape(root, args):
    import html as html_mod
    import urllib.parse as url_mod
    mode, raw = args["mode"], args["text"]
    if mode == "regex":
        return {"result": re.escape(raw)}
    if mode == "html":
        return {"result": html_mod.escape(raw)}
    if mode == "unhtml":
        return {"result": html_mod.unescape(raw)}
    if mode == "json":
        return {"result": json.dumps(raw)}
    return {"result": url_mod.quote(raw)}


@REGISTRY.register("text.slug", "text", "URL-safe slug from arbitrary text.",
                   properties={"text": s_string("Input"), "sep": s_string("Separator", default="-")},
                   required=["text"], read_only=True, tags=["text"])
def text_slug(root, args):
    sep = args.get("sep") or "-"
    slug = re.sub(r"[^\w\s-]", "", args["text"].lower()).strip()
    return {"slug": re.sub(r"[\s_-]+", sep, slug)}


@REGISTRY.register("text.columns", "text", "Parse delimited text (csv/tsv) into rows of columns.",
                   properties={"path": s_string("File path"), "delimiter": s_string("Delimiter", default=","),
                               "header": s_bool("First row is header", default=True), "max": s_int("Max rows", minimum=1, maximum=5000, default=200)},
                   required=["path"], read_only=True, tags=["text"])
def text_columns(root, args):
    import csv as csv_mod
    import io
    rows = list(csv_mod.reader(io.StringIO(_load(root, args["path"])), delimiter=args.get("delimiter") or ","))
    if not rows:
        return {"rows": [], "count": 0}
    header = rows[0] if args.get("header", True) else [f"col{i}" for i in range(len(rows[0]))]
    body = rows[1:] if args.get("header", True) else rows
    return {"header": header, "count": len(body), "rows": [dict(zip(header, r)) for r in body[:args.get("max", 200)]]}
