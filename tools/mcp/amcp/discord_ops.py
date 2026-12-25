import json
import os
import re
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

from .core import REGISTRY, ToolError, s_array, s_bool, s_int, s_object, s_string

DEFAULT_GUILD_ID = "1566601705691549739"
DEFAULT_CHANNEL_ID = "1583978551533895690"
API_BASE = "https://discord.com/api/v10"
USER_AGENT = "AbsentMotionMCP/1.0"
CLIP_EXTS = (".mp4", ".mov", ".webm", ".mkv", ".zip")
LINK_PATTERNS = (
    ("mega", re.compile(r"https?://(?:www\.)?mega\.nz/(?:file|folder)/[\w#!-]+", re.I)),
    ("mediafire", re.compile(r"https?://(?:www\.)?mediafire\.com/file/\S+", re.I)),
    ("gdrive", re.compile(r"https?://drive\.google\.com/file/d/[\w-]+(?:/[^\s)>\]\"]*)?", re.I)),
    ("gofile", re.compile(r"https?://(?:www\.)?gofile\.io/d/\w+", re.I)),
)
MEDIAFIRE_DIRECT_RE = re.compile(r'href="(https://download[^"]*mediafire\.com/[^"]+)"', re.I)
TRAILING_PUNCT = ".,;:)>]\"'"


def _mcp_root(root):
    return Path(root) / "build" / "mcp"


def _config_path(root):
    return _mcp_root(root) / "discord.json"


def _index_path(root):
    return _mcp_root(root) / "cache" / "discord_clips.json"


def _clips_dir(root):
    return _mcp_root(root) / "work" / "clips"


def _load_config(root, args=None):
    args = args or {}
    file_cfg = {}
    cfg_path = _config_path(root)
    if cfg_path.is_file():
        try:
            loaded = json.loads(cfg_path.read_text(encoding="utf-8"))
            if isinstance(loaded, dict):
                file_cfg = loaded
        except ValueError as error:
            raise ToolError(f"invalid discord.json: {error}")
    guild_id = str(args.get("guild_id") or file_cfg.get("guild_id") or DEFAULT_GUILD_ID).strip()
    channel_id = str(args.get("channel_id") or file_cfg.get("channel_id") or DEFAULT_CHANNEL_ID).strip()
    token = os.environ.get("DISCORD_BOT_TOKEN", "").strip()
    return {
        "guild_id": guild_id,
        "channel_id": channel_id,
        "has_token": bool(token),
        "token_env": "DISCORD_BOT_TOKEN",
        "config_file": str(cfg_path.relative_to(Path(root))).replace("\\", "/"),
        "config_exists": cfg_path.is_file(),
        "token": token,
    }


def _require_token(cfg):
    if not cfg["token"]:
        raise ToolError("DISCORD_BOT_TOKEN environment variable is not set")
    return cfg["token"]


def _http_open(request, timeout=30):
    return urllib.request.urlopen(request, timeout=timeout)


def _discord_get(path, token, params=None, max_retries=3):
    url = f"{API_BASE}{path}"
    if params:
        url = f"{url}?{urllib.parse.urlencode(params)}"
    headers = {
        "Authorization": f"Bot {token}",
        "User-Agent": USER_AGENT,
        "Accept": "application/json",
    }
    for attempt in range(max_retries + 1):
        req = urllib.request.Request(url, headers=headers, method="GET")
        try:
            with _http_open(req, timeout=30) as resp:
                raw = resp.read().decode("utf-8", errors="replace")
                return json.loads(raw) if raw else {}
        except urllib.error.HTTPError as error:
            body = error.read().decode("utf-8", errors="replace")
            if error.code == 429 and attempt < max_retries:
                retry_after = 1.0
                try:
                    data = json.loads(body)
                    retry_after = float(data.get("retry_after", retry_after))
                except (ValueError, TypeError):
                    header_val = error.headers.get("Retry-After") if error.headers else None
                    if header_val:
                        try:
                            retry_after = float(header_val)
                        except ValueError:
                            retry_after = 1.0
                time.sleep(min(max(retry_after, 0.0), 10.0))
                continue
            raise ToolError(f"Discord API error {error.code}: {body[:240]}")
        except urllib.error.URLError as error:
            raise ToolError(f"Discord network error: {error.reason}")
    raise ToolError("Discord API rate limit exceeded")


def _clean_url(url):
    return url.rstrip(TRAILING_PUNCT)


def _extract_links_from_text(text):
    found = []
    seen = set()
    if not text:
        return found
    for provider, pattern in LINK_PATTERNS:
        for match in pattern.finditer(text):
            url = _clean_url(match.group(0))
            if url not in seen:
                seen.add(url)
                found.append({"provider": provider, "url": url})
    return found


def extract_clips_from_message(msg):
    message_id = str(msg.get("id") or "")
    author_obj = msg.get("author") or {}
    author = author_obj.get("username") or author_obj.get("global_name") or ""
    timestamp = msg.get("timestamp") or ""
    content = msg.get("content") or ""
    attachments = msg.get("attachments") or []
    embeds = msg.get("embeds") or []
    thumbnail = None
    for emb in embeds:
        thumb = emb.get("thumbnail") or emb.get("image")
        if isinstance(thumb, dict) and thumb.get("url"):
            thumbnail = thumb["url"]
            break
    if thumbnail is None:
        for att in attachments:
            ct = str(att.get("content_type") or "")
            if ct.startswith("image/") and att.get("url"):
                thumbnail = att["url"]
                break
    clips = []
    seen_urls = set()
    for att in attachments:
        filename = str(att.get("filename") or "")
        url = str(att.get("url") or "")
        if not url:
            continue
        lower = filename.lower()
        if any(lower.endswith(ext) for ext in CLIP_EXTS):
            if url not in seen_urls:
                seen_urls.add(url)
                clips.append({
                    "message_id": message_id,
                    "source": "attachment",
                    "url": url,
                    "title": filename or content[:80],
                    "author": author,
                    "timestamp": timestamp,
                    "size": att.get("size"),
                    "thumbnail": thumbnail,
                })
    text_parts = [content]
    for emb in embeds:
        if emb.get("description"):
            text_parts.append(str(emb["description"]))
        if emb.get("url"):
            text_parts.append(str(emb["url"]))
    for item in _extract_links_from_text("\n".join(text_parts)):
        if item["url"] not in seen_urls:
            seen_urls.add(item["url"])
            clips.append({
                "message_id": message_id,
                "source": item["provider"],
                "url": item["url"],
                "title": content.strip().splitlines()[0][:120] if content.strip() else item["url"],
                "author": author,
                "timestamp": timestamp,
                "size": None,
                "thumbnail": thumbnail,
            })
    return clips


def _load_index(root):
    path = _index_path(root)
    if not path.is_file():
        return {"items": []}
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
        if isinstance(data, dict) and isinstance(data.get("items"), list):
            return data
    except ValueError:
        pass
    return {"items": []}


def _save_index(root, data):
    path = _index_path(root)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
    return path


def _safe_filename(name):
    cleaned = re.sub(r"[^A-Za-z0-9._-]+", "_", os.path.basename(name or "clip.bin")).strip("._")
    return cleaned or "clip.bin"


@REGISTRY.register(
    "discord.config",
    "discord",
    "Read Discord clips configuration and report whether DISCORD_BOT_TOKEN is set.",
    properties={
        "guild_id": s_string("Override guild ID"),
        "channel_id": s_string("Override channel ID"),
    },
    read_only=True,
    tags=["discord", "clips", "config"],
)
def discord_config(root, args):
    cfg = _load_config(root, args)
    return {
        "guild_id": cfg["guild_id"],
        "channel_id": cfg["channel_id"],
        "has_token": cfg["has_token"],
        "token_env": cfg["token_env"],
        "config_file": cfg["config_file"],
        "config_exists": cfg["config_exists"],
    }


@REGISTRY.register(
    "discord.clips_scan",
    "discord",
    "Paginate Discord channel messages via REST v10 and extract clip attachments and mirror links.",
    properties={
        "channel_id": s_string("Override channel ID"),
        "limit": s_int("Messages per page", minimum=1, maximum=100, default=100),
        "max_pages": s_int("Maximum pages to fetch", minimum=1, maximum=20, default=3),
        "before": s_string("Optional message ID cursor"),
        "save_index": s_bool("Merge discovered clips into local index", default=False),
    },
    read_only=False,
    tags=["discord", "clips", "scan"],
)
def discord_clips_scan(root, args):
    cfg = _load_config(root, args)
    token = _require_token(cfg)
    limit = int(args.get("limit", 100))
    max_pages = int(args.get("max_pages", 3))
    before = args.get("before")
    clips = []
    messages_seen = 0
    for _ in range(max_pages):
        params = {"limit": limit}
        if before:
            params["before"] = before
        page = _discord_get(f"/channels/{cfg['channel_id']}/messages", token, params=params)
        if not isinstance(page, list) or not page:
            break
        messages_seen += len(page)
        for msg in page:
            if isinstance(msg, dict):
                clips.extend(extract_clips_from_message(msg))
        last_id = page[-1].get("id")
        if not last_id or len(page) < limit:
            before = last_id
            break
        before = str(last_id)
    if args.get("save_index") and clips:
        _merge_index(root, clips)
    return {
        "channel_id": cfg["channel_id"],
        "messages_scanned": messages_seen,
        "count": len(clips),
        "next_before": before,
        "clips": clips,
    }


@REGISTRY.register(
    "discord.clips_search",
    "discord",
    "Search Discord guild messages in the clips channel via REST v10 and extract clip links.",
    properties={
        "query": s_string("Search text"),
        "guild_id": s_string("Override guild ID"),
        "channel_id": s_string("Override channel ID"),
        "offset": s_int("Pagination offset", minimum=0, maximum=9975, default=0),
    },
    required=["query"],
    read_only=True,
    tags=["discord", "clips", "search"],
)
def discord_clips_search(root, args):
    cfg = _load_config(root, args)
    token = _require_token(cfg)
    query = str(args["query"]).strip()
    if not query:
        raise ToolError("query must not be empty")
    params = {"channel_id": cfg["channel_id"], "content": query}
    offset = int(args.get("offset", 0))
    if offset > 0:
        params["offset"] = offset
    payload = _discord_get(f"/guilds/{cfg['guild_id']}/messages/search", token, params=params)
    groups = payload.get("messages") if isinstance(payload, dict) else []
    clips = []
    for group in groups or []:
        if isinstance(group, list):
            for msg in group:
                if isinstance(msg, dict) and msg.get("hit", True):
                    clips.extend(extract_clips_from_message(msg))
        elif isinstance(group, dict):
            clips.extend(extract_clips_from_message(group))
    return {
        "guild_id": cfg["guild_id"],
        "channel_id": cfg["channel_id"],
        "query": query,
        "total_results": payload.get("total_results", len(clips)) if isinstance(payload, dict) else len(clips),
        "count": len(clips),
        "clips": clips,
    }


@REGISTRY.register(
    "discord.mediafire_direct",
    "discord",
    "Resolve a MediaFire file page URL to its direct download link.",
    properties={
        "url": s_string("MediaFire file URL"),
    },
    required=["url"],
    read_only=True,
    tags=["discord", "clips", "mediafire"],
)
def discord_mediafire_direct(root, args):
    url = str(args["url"]).strip()
    if not re.match(r"^https?://(?:www\.)?mediafire\.com/file/", url, re.I):
        raise ToolError("url must be a MediaFire file link")
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT}, method="GET")
    try:
        with _http_open(req, timeout=30) as resp:
            html = resp.read().decode("utf-8", errors="replace")
    except urllib.error.HTTPError as error:
        raise ToolError(f"MediaFire HTTP error {error.code}")
    except urllib.error.URLError as error:
        raise ToolError(f"MediaFire network error: {error.reason}")
    match = MEDIAFIRE_DIRECT_RE.search(html)
    if not match:
        raise ToolError("direct download link not found on MediaFire page")
    return {"url": url, "direct_url": match.group(1)}


def _merge_index(root, new_items):
    data = _load_index(root)
    by_key = {}
    for item in data.get("items", []):
        if isinstance(item, dict):
            key = f"{item.get('message_id', '')}|{item.get('url', '')}"
            by_key[key] = item
    added = 0
    for item in new_items:
        if isinstance(item, dict):
            key = f"{item.get('message_id', '')}|{item.get('url', '')}"
            if key not in by_key:
                added += 1
            by_key[key] = item
    items = sorted(by_key.values(), key=lambda r: (str(r.get("timestamp") or ""), str(r.get("message_id") or "")), reverse=True)
    saved = {"items": items}
    path = _save_index(root, saved)
    return path, items, added


@REGISTRY.register(
    "discord.clips_index",
    "discord",
    "Read, query, reset or incrementally merge clips in build/mcp/cache/discord_clips.json.",
    properties={
        "action": s_string("Operation", enum=["list", "upsert", "reset"], default="list"),
        "query": s_string("Optional substring filter for list"),
        "source": s_string("Optional source filter (attachment, mega, mediafire, gdrive, gofile)"),
        "limit": s_int("Maximum items to return", minimum=1, maximum=500, default=50),
        "items": s_array("Clip objects to merge for upsert", items=s_object("Clip item")),
    },
    read_only=False,
    tags=["discord", "clips", "index"],
)
def discord_clips_index(root, args):
    action = args.get("action") or "list"
    if action == "reset":
        path = _save_index(root, {"items": []})
        return {"action": "reset", "path": str(path.relative_to(Path(root))).replace("\\", "/"), "count": 0}
    if action == "upsert":
        new_items = args.get("items") or []
        path, items, added = _merge_index(root, new_items)
        return {
            "action": "upsert",
            "path": str(path.relative_to(Path(root))).replace("\\", "/"),
            "added": added,
            "total": len(items),
        }
    items = _load_index(root).get("items", [])
    query = str(args.get("query") or "").strip().lower()
    source = str(args.get("source") or "").strip().lower()
    limit = int(args.get("limit", 50))
    filtered = []
    for item in items:
        if not isinstance(item, dict):
            continue
        if source and str(item.get("source") or "").lower() != source:
            continue
        if query:
            hay = " ".join(str(item.get(k) or "") for k in ("title", "url", "author", "message_id")).lower()
            if query not in hay:
                continue
        filtered.append(item)
        if len(filtered) >= limit:
            break
    return {
        "action": "list",
        "path": str(_index_path(root).relative_to(Path(root))).replace("\\", "/"),
        "total": len(items),
        "count": len(filtered),
        "items": filtered,
    }


@REGISTRY.register(
    "discord.clip_download",
    "discord",
    "Download a clip attachment URL into build/mcp/work/clips/ using urllib.",
    properties={
        "url": s_string("Direct clip URL to download"),
        "filename": s_string("Optional target filename inside build/mcp/work/clips/"),
        "max_bytes": s_int("Maximum allowed download size", minimum=1, maximum=524288000, default=104857600),
    },
    required=["url"],
    read_only=False,
    tags=["discord", "clips", "download"],
)
def discord_clip_download(root, args):
    url = str(args["url"]).strip()
    parsed = urllib.parse.urlparse(url)
    if parsed.scheme not in ("http", "https"):
        raise ToolError("url must use http or https scheme")
    target_dir = _clips_dir(root)
    target_dir.mkdir(parents=True, exist_ok=True)
    name = _safe_filename(args.get("filename") or parsed.path)
    target = (target_dir / name).resolve()
    if target_dir.resolve() not in target.parents:
        raise ToolError("invalid target filename")
    max_bytes = int(args.get("max_bytes", 104857600))
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT}, method="GET")
    written = 0
    try:
        with _http_open(req, timeout=60) as resp:
            with target.open("wb") as handle:
                while True:
                    chunk = resp.read(65536)
                    if not chunk:
                        break
                    written += len(chunk)
                    if written > max_bytes:
                        raise ToolError("download exceeded max_bytes limit")
                    handle.write(chunk)
    except urllib.error.HTTPError as error:
        if target.exists():
            target.unlink()
        raise ToolError(f"download HTTP error {error.code}")
    except urllib.error.URLError as error:
        if target.exists():
            target.unlink()
        raise ToolError(f"download network error: {error.reason}")
    except ToolError:
        if target.exists():
            target.unlink()
        raise
    return {
        "url": url,
        "path": str(target.relative_to(Path(root))).replace("\\", "/"),
        "bytes": written,
    }
