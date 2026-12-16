import re
from pathlib import Path

from .core import REGISTRY, ToolError, list_files, read_text, rel, resolve, s_array, s_bool, s_int, s_object, s_string, write_json

HEADING = re.compile(r"^(#{1,6})\s+(.*?)\s*#*\s*$", re.M)
NUMBERED = re.compile(r"(?m)^\s*\d+\.\s+")
CHECKBOX = re.compile(r"(?m)^\s*[-*]\s+\[( |x|X)\]\s+")
LINK = re.compile(r"\[([^\]]+)\]\(([^)\s]+)[^)]*\)")
CODEBLOCK = re.compile(r"(?m)^```(\w*)\s*\n(.*?)^```", re.S)
FRONT = re.compile(r"(?m)^---\s*\n(.*?)\n---\s*\n", re.S)
WIKIREF = re.compile(r"`?([\w/.\\-]+\.\w+)`?:(\d+)(?:-(\d+))?")


def _md(root, path):
    target = resolve(root, path, must_exist=True, allow_dir=False)
    if target.suffix not in (".md", ".markdown"):
        raise ToolError(f"not a markdown file: {path}")
    return target, read_text(target)


@REGISTRY.register("docs.outline", "docs", "Heading tree of a markdown file with line numbers.",
                   properties={"path": s_string("Markdown file"), "max_depth": s_int("Max heading level", minimum=1, maximum=6, default=6)},
                   required=["path"], read_only=True, tags=["docs"])
def docs_outline(root, args):
    target, text = _md(root, args["path"])
    max_depth = args.get("max_depth", 6)
    items = [{"level": len(m.group(1)), "title": m.group(2), "line": text[:m.start()].count("\n") + 1}
             for m in HEADING.finditer(text)]
    return {"path": rel(root, target), "headings": [h for h in items if h["level"] <= max_depth], "count": len(items)}


@REGISTRY.register("docs.toc", "docs", "Generate a markdown table of contents from headings.",
                   properties={"path": s_string("Markdown file"), "in_place": s_bool("Insert after the first heading", default=False)},
                   required=["path"], idempotent=False, tags=["docs"])
def docs_toc(root, args):
    target, text = _md(root, args["path"])
    entries = []
    for m in HEADING.finditer(text):
        level, title = len(m.group(1)), m.group(2)
        if level == 1:
            continue
        anchor = re.sub(r"[^\w\s-]", "", title.lower()).strip().replace(" ", "-")
        entries.append(f"{'  ' * (level - 2)}- [{title}](#{anchor})")
    toc = "\n".join(entries)
    if args.get("in_place"):
        lines = text.splitlines()
        for i, line in enumerate(lines):
            if HEADING.match(line):
                lines.insert(i + 1, "\n" + toc + "\n")
                break
        target.write_text("\n".join(lines) + "\n", encoding="utf-8")
        return {"inserted": True, "entries": len(entries)}
    return {"toc": toc, "entries": len(entries)}


@REGISTRY.register("docs.list", "docs", "List markdown files with word counts under a base path.",
                   properties={"path": s_string("Base path", default="docs"), "min_words": s_int("Limit", default=0)},
                   read_only=True, tags=["docs"])
def docs_list(root, args):
    base = resolve(root, args.get("path") or "docs", must_exist=True)
    out = []
    for f in sorted(base.rglob("*.md")):
        if not f.is_file() or "build" in f.parts:
            continue
        text = read_text(f)
        words = len(text.split())
        if words < args.get("min_words", 0):
            continue
        first = next((HEADING.match(line) for line in text.splitlines() if HEADING.match(line)), None)
        out.append({"path": rel(root, f), "words": words, "lines": text.count("\n") + 1,
                    "title": first.group(2) if first else f.stem})
    return {"count": len(out), "docs": out}


@REGISTRY.register("docs.search", "docs", "Full-text search across markdown files with heading context.",
                   properties={"path": s_string("Base path", default="docs"), "pattern": s_string("Python regex"),
                               "max": s_int("Limit", default=100), "ignore_case": s_bool("Flag", default=True)},
                   required=["pattern"], read_only=True, tags=["docs"])
def docs_search(root, args):
    flags = re.IGNORECASE if args.get("ignore_case", True) else 0
    rx = re.compile(args["pattern"], flags)
    base = resolve(root, args.get("path") or "docs", must_exist=True)
    hits = []
    for f in sorted(base.rglob("*.md")):
        if not f.is_file() or "build" in f.parts:
            continue
        text = read_text(f)
        heading = "top"
        for i, line in enumerate(text.splitlines()):
            m = HEADING.match(line)
            if m:
                heading = m.group(2)
            if rx.search(line):
                hits.append({"path": rel(root, f), "line": i + 1, "heading": heading, "text": line.strip()[:300]})
                if len(hits) >= args.get("max", 100):
                    return {"count": len(hits), "hits": hits}
    return {"count": len(hits), "hits": hits}


@REGISTRY.register("docs.links", "docs", "Extract markdown links and check which repo-relative targets are missing.",
                   properties={"path": s_string("Markdown file or base dir"), "check": s_bool("Verify targets exist", default=True)},
                   required=["path"], read_only=True, tags=["docs"])
def docs_links(root, args):
    base = resolve(root, args["path"], must_exist=True)
    files = [base] if base.is_file() else [f for f in base.rglob("*.md") if f.is_file()]
    links, broken = [], []
    for f in files:
        for m in LINK.finditer(read_text(f)):
            target = m.group(2)
            link = {"file": rel(root, f), "text": m.group(1), "target": target}
            links.append(link)
            if args.get("check", True) and not target.startswith(("http://", "https://", "#", "mailto:")):
                clean = target.split("#")[0]
                if clean and not (f.parent / clean).exists():
                    broken.append(link)
    return {"count": len(links), "broken": len(broken), "links": links[:300], "broken_links": broken[:100]}


@REGISTRY.register("docs.checklist", "docs", "Count markdown checkboxes: done, open and total.",
                   properties={"path": s_string("Markdown file or dir")}, required=["path"], read_only=True, tags=["docs"])
def docs_checklist(root, args):
    base = resolve(root, args["path"], must_exist=True)
    files = [base] if base.is_file() else [f for f in base.rglob("*.md") if f.is_file()]
    done, open_, per = 0, 0, []
    for f in files:
        text = read_text(f)
        d = len(re.findall(r"(?m)^\s*[-*]\s+\[[xX]\]\s+", text))
        o = len(re.findall(r"(?m)^\s*[-*]\s+\[ \]\s+", text))
        done += d
        open_ += o
        if d or o:
            per.append({"path": rel(root, f), "done": d, "open": o})
    return {"done": done, "open": open_, "total": done + open_, "files": per}


@REGISTRY.register("docs.numbered", "docs", "Count top-level numbered items per file, like the audit point counters.",
                   properties={"path": s_string("Markdown file or dir", default="docs/optimizations")},
                   read_only=True, tags=["docs"])
def docs_numbered(root, args):
    base = resolve(root, args.get("path") or "docs/optimizations", must_exist=True)
    files = [base] if base.is_file() else [f for f in base.rglob("*.md") if f.is_file() and f.name != "README.md"]
    per, total = [], 0
    for f in sorted(files):
        n = len(NUMBERED.findall(read_text(f)))
        per.append({"path": rel(root, f), "items": n})
        total += n
    return {"total": total, "files": len(per), "per_file": per}


@REGISTRY.register("docs.tables", "docs", "Parse markdown tables into JSON rows.",
                   properties={"path": s_string("Markdown file")}, required=["path"], read_only=True, tags=["docs"])
def docs_tables(root, args):
    _, text = _md(root, args["path"])
    tables = []
    lines = text.splitlines()
    i = 0
    while i < len(lines):
        if "|" in lines[i] and i + 1 < len(lines) and re.match(r"^\s*\|?[\s:|-]+\|?\s*$", lines[i + 1]) and "-" in lines[i + 1]:
            def cells(row):
                return [c.strip() for c in row.strip().strip("|").split("|")]
            header = cells(lines[i])
            rows = []
            i += 2
            while i < len(lines) and "|" in lines[i]:
                rows.append(dict(zip(header, cells(lines[i]))))
                i += 1
            tables.append({"header": header, "rows": rows, "count": len(rows)})
        else:
            i += 1
    return {"count": len(tables), "tables": tables}


@REGISTRY.register("docs.code_blocks", "docs", "Extract fenced code blocks with their language tags.",
                   properties={"path": s_string("Markdown file"), "lang": s_string("Filter by language"), "max": s_int("Limit", default=50)},
                   required=["path"], read_only=True, tags=["docs"])
def docs_code_blocks(root, args):
    _, text = _md(root, args["path"])
    blocks = [{"lang": m.group(1) or "text", "line": text[:m.start()].count("\n") + 1, "code": m.group(2)}
              for m in CODEBLOCK.finditer(text)]
    if args.get("lang"):
        blocks = [b for b in blocks if b["lang"] == args["lang"]]
    return {"count": len(blocks), "blocks": blocks[:args.get("max", 50)]}


@REGISTRY.register("docs.refs", "docs", "Find `path:line` references in docs and verify the targets exist.",
                   properties={"path": s_string("Markdown file or dir", default="docs"), "max": s_int("Limit", default=300)},
                   read_only=True, tags=["docs"])
def docs_refs(root, args):
    base = resolve(root, args.get("path") or "docs", must_exist=True)
    files = [base] if base.is_file() else [f for f in base.rglob("*.md") if f.is_file()]
    refs, missing = [], []
    for f in files:
        text = read_text(f)
        for m in WIKIREF.finditer(text):
            target = m.group(1).replace("\\", "/")
            if target.startswith(("http", "build/")):
                continue
            exists = (Path(root) / target).exists()
            ref = {"file": rel(root, f), "target": target, "line": m.group(2), "exists": exists}
            refs.append(ref)
            if not exists:
                missing.append(ref)
            if len(refs) >= args.get("max", 300):
                break
        if len(refs) >= args.get("max", 300):
            break
    return {"count": len(refs), "missing": len(missing), "refs": refs, "missing_refs": missing[:100]}


@REGISTRY.register("docs.frontmatter", "docs", "Read or set YAML front matter of a markdown file.",
                   properties={"path": s_string("Markdown file"), "set": s_object("Fields to merge into front matter")},
                   required=["path"], idempotent=False, tags=["docs"])
def docs_frontmatter(root, args):
    import yaml
    target, text = _md(root, args["path"])
    m = FRONT.match(text)
    data = yaml.safe_load(m.group(1)) or {} if m else {}
    if args.get("set"):
        data.update(args["set"])
        block = "---\n" + yaml.safe_dump(data, allow_unicode=True, sort_keys=True) + "---\n"
        text = block + text[m.end():] if m else block + text
        target.write_text(text, encoding="utf-8")
        return {"written": True, "frontmatter": data}
    return {"frontmatter": data, "present": bool(m)}


@REGISTRY.register("docs.word_freq", "docs", "Most frequent words of a markdown file, stop-words removed.",
                   properties={"path": s_string("Markdown file"), "top": s_int("Limit", default=30)},
                   required=["path"], read_only=True, tags=["docs"])
def docs_word_freq(root, args):
    _, text = _md(root, args["path"])
    words = re.findall(r"[a-zA-Zа-яА-ЯёЁ]{3,}", text.lower())
    stop = {"the", "and", "for", "with", "that", "this", "from", "into", "are", "was", "not", "but", "has", "have",
            "все", "для", "как", "это", "или", "при", "его", "она", "они", "что", "чтобы", "когда", "тогда"}
    freq = {}
    for w in words:
        if w not in stop:
            freq[w] = freq.get(w, 0) + 1
    ranked = sorted(freq.items(), key=lambda kv: -kv[1])[:args.get("top", 30)]
    return {"words": len(words), "unique": len(freq), "top": [{"word": w, "count": c} for w, c in ranked]}


@REGISTRY.register("docs.rename_heading", "docs", "Rename a heading and its anchor references.",
                   properties={"path": s_string("Markdown file"), "old": s_string("Current heading text"), "new": s_string("New heading text")},
                   required=["path", "old", "new"], idempotent=False, tags=["docs"])
def docs_rename_heading(root, args):
    target, text = _md(root, args["path"])
    pattern = re.compile(r"(?m)^(\s*#{1,6}\s+)" + re.escape(args["old"]) + r"\s*$")
    new_text, n = pattern.subn(lambda m: m.group(1) + args["new"], text)
    if not n:
        raise ToolError(f"heading not found: {args['old']}")
    target.write_text(new_text, encoding="utf-8")
    return {"renamed": n, "path": rel(root, target)}


@REGISTRY.register("docs.concat", "docs", "Concatenate markdown files into one document with source headers.",
                   properties={"paths": s_array("Input files in order"), "out": s_string("Output file"),
                               "separator": s_string("Value", default="\n\n---\n\n")}, required=["paths", "out"], idempotent=False, tags=["docs"])
def docs_concat(root, args):
    parts = []
    for p in args["paths"]:
        f, text = _md(root, p)
        parts.append(f"<!-- {rel(root, f)} -->\n\n{text}")
    out = resolve(root, args["out"], allow_dir=False)
    text = args.get("separator") or "\n\n---\n\n"
    out.write_text(text.join(parts), encoding="utf-8")
    return {"out": rel(root, out), "parts": len(parts), "bytes": out.stat().st_size}


@REGISTRY.register("docs.split_sections", "docs", "Split a markdown file into per-heading files.",
                   properties={"path": s_string("Markdown file"), "out_dir": s_string("Output directory"), "level": s_int("Heading level to split on", minimum=1, maximum=3, default=2)},
                   required=["path", "out_dir"], idempotent=False, tags=["docs"])
def docs_split_sections(root, args):
    target, text = _md(root, args["path"])
    out_dir = resolve(root, args["out_dir"], allow_dir=True)
    out_dir.mkdir(parents=True, exist_ok=True)
    level = args.get("level", 2)
    sections = re.split(rf"(?m)^(#{{{level}}}\s+.*)$", text)
    written = []
    intro = sections[0].strip()
    if intro:
        p = out_dir / "_intro.md"
        p.write_text(intro + "\n", encoding="utf-8")
        written.append(rel(root, p))
    for i in range(1, len(sections), 2):
        title = sections[i].lstrip("#").strip()
        body = sections[i + 1] if i + 1 < len(sections) else ""
        slug = re.sub(r"[^\w\s-]", "", title.lower()).strip().replace(" ", "-")[:60] or f"section-{i}"
        p = out_dir / f"{slug}.md"
        p.write_text(sections[i] + "\n" + body, encoding="utf-8")
        written.append(rel(root, p))
    return {"out_dir": rel(root, out_dir), "files": written}


@REGISTRY.register("docs.index_build", "docs", "Build a JSON index of all docs: title, headings, word count, links.",
                   properties={"path": s_string("Base dir", default="docs"), "out": s_string("Index JSON path", default="build/mcp/cache/docs_index.json")},
                   idempotent=False, tags=["docs"])
def docs_index_build(root, args):
    base = resolve(root, args.get("path") or "docs", must_exist=True)
    entries = []
    for f in sorted(base.rglob("*.md")):
        if not f.is_file() or "build" in f.parts:
            continue
        text = read_text(f)
        headings = [m.group(2) for m in HEADING.finditer(text)]
        entries.append({"path": rel(root, f), "title": headings[0] if headings else f.stem,
                        "words": len(text.split()), "headings": headings, "links": len(LINK.findall(text))})
    out = resolve(root, args.get("out") or "build/mcp/cache/docs_index.json", allow_dir=False)
    write_json(out, entries)
    return {"indexed": len(entries), "out": rel(root, out)}
