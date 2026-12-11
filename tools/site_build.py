#!/usr/bin/env python3
import argparse
import json
import os
import re
from collections import Counter
import shutil
import struct
import subprocess
import sys
import xml.etree.ElementTree as ET
from html import escape
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SITE = ROOT / "site"
ASSETS = ROOT / "shared/assets"
EFFECTS = ASSETS / "effects"
OUT = ROOT / "build/site"
HELP = ASSETS / "help"
HELP_DATA = SITE / "data/help-translations"
EFFECT_NAMES = EFFECTS / "i18n"
LANGUAGES_KT = ROOT / "android/src/main/kotlin/app/absentmotion/i18n/AppLanguage.kt"
SHORTCUTS_KT = ROOT / "shared/kotlin/app/absentmotion/desk/DeskShortcuts.kt"
STRINGS_XML = ROOT / "shared/res/values/strings.xml"
MAC_MODS = [("ctrl", "\u2303", "Control"), ("alt", "\u2325", "Option"), ("shift", "\u21e7", "Shift"), ("cmd", "\u2318", "Command")]
PC_MODS = [("cmd", "Ctrl"), ("ctrl", "Ctrl"), ("alt", "Alt"), ("shift", "Shift")]
KEY_NAMES = {
    "Comma": (",", None, ","), "Period": (".", None, "."), "Equals": ("=", None, "="), "Minus": ("-", None, "-"), "Plus": ("+", None, "+"),
    "LeftBracket": ("[", None, "["), "RightBracket": ("]", None, "]"),
    "Left": ("\u2190", "Left arrow", "\u2190"), "Right": ("\u2192", "Right arrow", "\u2192"), "Up": ("\u2191", "Up arrow", "\u2191"), "Down": ("\u2193", "Down arrow", "\u2193"),
    "Home": ("\u2196", "Home (fn \u2190)", "Home"), "End": ("\u2198", "End (fn \u2192)", "End"),
    "Delete": ("\u2326", "Forward Delete (fn \u232b)", "Delete"), "Backspace": ("\u232b", "Delete", "Backspace"),
    "Space": ("Space", None, "Space"), "Enter": ("\u21a9\ufe0e", "Return", "Enter"), "Esc": ("esc", None, "Esc"), "Tab": ("\u21e5", "Tab", "Tab"),
}
KEY_ALIASES = {"DirectionLeft": "Left", "DirectionRight": "Right", "DirectionUp": "Up", "DirectionDown": "Down", "MoveHome": "Home", "MoveEnd": "End", "Spacebar": "Space",
               "Zero": "0", "One": "1", "Two": "2", "Three": "3", "Four": "4", "Five": "5", "Six": "6", "Seven": "7", "Eight": "8", "Nine": "9"}
MOUSE = {"Click": "click", "Scroll": "scroll", "Drag": "drag"}
STRING_FOLDERS = {"id": "in"}
RTL = {"ar", "fa", "ur"}
REPO = "https://github.com/Comett1225/AbsentMotion"
SITE_URL = "https://absentmotion.com/"
LINUX_ARM64_VERSION = "5.4.1"
OWNER = REPO.split("/")[3].lower()
SHORT = {
    "repo": REPO,
    "releases": REPO + "/releases",
    "issues": REPO + "/issues",
    "report-form": "https://forms.gle/6bY8KBPMKc2iUypV6",
    "feature-form": "https://forms.gle/5ZohVpB2eBPvzhu4A",
    "discord": "https://discord.gg/xXEHj8Sx8X",
    "privacy-file": REPO + "/blob/main/PRIVACY.md",
    "license-file": REPO + "/blob/main/LICENSE",
    "notices-file": REPO + "/blob/main/THIRD_PARTY_NOTICES.md",
}
GROUPS = ["Start", "Interface", "Create", "Sound and AI", "Export and projects", "Help"]
CATEGORIES = [("color", "Color & Light"), ("drawing", "Drawing & Edge"), ("blur", "Blur"), ("distort", "Distortion/Warp"), ("procedural", "Procedural"),
              ("3d", "3D"), ("move", "Move/Transform"), ("repeat", "Repeat"), ("key", "Matte/Mask/Key"), ("opacity", "Opacity/Visibility"), ("text", "Text"), ("other", "Other")]
TIERS = {"latest", "compatible", "unsupported"}
AI_CLASSES = {"great", "good", "slow"}
DEVICE_KEYS = ["brand", "name", "aliases", "modelCodes", "year", "launchAndroid", "maxAndroid", "chip", "ramGB", "arm64",
               "vulkan11", "tier", "aiClass", "notes", "confidence"]
CHROME = [
    "Contents", "Effects", "Help", "On this page", "Next and previous page",
    "Start", "Interface", "Create", "Sound and AI", "Export and projects",
    "All {count} effects", "Every effect with its settings, ranges and defaults.", "Categories",
    "Added in version {version}", "Added in version 2.1.0 or earlier", "Preview of the {name} effect",
    "Presets", "Pick one from the effect\u2019s detail page in the Effects Library. Each one is a ready-made setting you can keep editing.",
    "Settings", "This effect has no settings.", "Setting", "Type", "Range", "Default", "More {category} effects",
    "Choice", "On or off", "On", "Off", "Color", "Text", "(empty)", "Point (X, Y)", "Angle", "Number",
    "{low} to {high}", "{range} (at most the layer\u2019s length)", "{color}, {percent}% opaque", ", ",
    "Palette", "{count} colors", "Computer", "or", "click", "scroll", "drag",
]
RTL_CSS = (
    "[dir=rtl] th,[dir=rtl] td{text-align:right}\n"
    "[dir=rtl] blockquote{border-left:0;border-right:4px solid var(--line)}\n"
    "[dir=rtl] .callout{border-left:0;border-right:4px solid var(--link);border-radius:.6rem 0 0 .6rem}\n"
    "[dir=rtl] .callout.warn{border-right-color:var(--bad)}\n"
    "[dir=rtl] .callout.tip{border-right-color:var(--ok)}\n"
    "[dir=rtl] .toc ul{padding-left:0;padding-right:1.1rem}\n"
    "[dir=rtl] .sw{margin-right:0;margin-left:.4em}\n"
    "[dir=rtl] pre,[dir=rtl] code{direction:ltr;unicode-bidi:isolate}\n"
    "[dir=rtl] .keys{direction:ltr;unicode-bidi:isolate}\n"
    "@media (min-width:900px){[dir=rtl] body.app figure,[dir=rtl] body.app .fx-thumb{float:left;clear:left;margin:.4rem 2rem 1rem 0}}\n"
)
OTHER_EDITORS = ("alight", "capcut", "kinemaster", "premiere pro", "davinci", "filmora", "inshot")
LINE = 'fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"'
DEVICE_ICONS = {
    "android": '<rect x="6" y="2.5" width="12" height="19" rx="2.6" %s/><circle cx="12" cy="5.6" r="1" fill="currentColor"/>' % LINE,
    "android-go": '<rect x="5.5" y="2.5" width="13" height="19" rx="2.6" %s/><circle cx="12" cy="5.6" r="1" fill="currentColor"/>'
                  '<text x="12" y="16" text-anchor="middle" font-family="system-ui,sans-serif" font-size="7.4" font-weight="800" fill="currentColor">go</text>' % LINE,
    "chromebook": '<rect x="3.5" y="3" width="17" height="13.2" rx="1.6" %s/><path d="M2 19.6H22" %s/><circle cx="12" cy="9.6" r="4.7" fill="none" stroke="currentColor" stroke-width="1.2"/>'
                  '<circle cx="12" cy="9.6" r="1.9" fill="none" stroke="currentColor" stroke-width="1.2"/><path d="M12 7.7L16.3 7.7M10.4 10.6L8.2 6.8M13.6 10.6L11.5 14.3" fill="none" stroke="currentColor" stroke-width="1.2" stroke-linecap="round"/>' % (LINE, LINE),
    "mac": '<path fill="currentColor" d="M12 8.1C10.6 6.8 8.6 6.5 6.9 7.3 4.5 8.5 3.5 11.5 4.3 14.6 5.1 17.8 7.3 20.8 9.4 20.8 10.4 20.8 11 20.2 12 20.2S13.6 20.8 14.6 20.8C16.7 20.8 18.9 17.8 19.7 14.6 20.5 11.5 19.5 8.5 17.1 7.3 15.4 6.5 13.4 6.8 12 8.1Z"/>'
           '<path fill="currentColor" d="M12.3 7C12.2 4.9 13.6 3.4 15.8 3.2 15.9 5.3 14.4 6.8 12.3 7Z"/>',
    "windows": '<path fill="currentColor" d="M3 3h8.4v8.4H3zM12.6 3H21v8.4h-8.4zM3 12.6h8.4V21H3zM12.6 12.6H21V21h-8.4z"/>',
    "linux": '<path fill="currentColor" fill-rule="evenodd" d="M12 2.4C9.6 2.4 8.1 4.3 8.1 6.9 8.1 8.3 7.6 9.3 6.8 10.5 5.4 12.5 4.7 14.5 4.9 16.7 5.1 18.9 6.6 20.4 8.6 20.4H15.4C17.4 20.4 18.9 18.9 19.1 16.7 19.3 14.5 18.6 12.5 17.2 10.5 16.4 9.3 15.9 8.3 15.9 6.9 15.9 4.3 14.4 2.4 12 2.4Z'
             'M12 10.9C9.9 10.9 8.5 13 8.5 15.4S9.9 19.4 12 19.4 15.5 17.8 15.5 15.4 14.1 10.9 12 10.9ZM10.6 5.4A.95 .95 0 1 0 10.6 7.3 .95 .95 0 1 0 10.6 5.4ZM13.4 5.4A.95 .95 0 1 0 13.4 7.3 .95 .95 0 1 0 13.4 5.4ZM10.7 8.3H13.3L12 9.8Z"/>'
             '<path fill="currentColor" d="M6.2 21.6C6.2 20.6 7.6 20 9.6 20.2 10.6 20.3 10.8 21.6 9.8 21.9 8.4 22.3 6.2 22.4 6.2 21.6ZM17.8 21.6C17.8 20.6 16.4 20 14.4 20.2 13.4 20.3 13.2 21.6 14.2 21.9 15.6 22.3 17.8 22.4 17.8 21.6Z"/>',
    "ios": '<rect x="2.5" y="3" width="12.5" height="18" rx="2" %s/><rect x="16.5" y="8" width="5.5" height="13" rx="1.4" %s/><circle cx="8.75" cy="18.3" r=".8" fill="currentColor"/>' % (LINE, LINE),
}
DOWNLOAD_ICONS = {
    "dl-foss": "android", "dl-compatible": "android", "dl-compatible32": "android-go", "dl-x86": "chromebook", "dl-foss-x86": "chromebook", "dl-compatible-x86": "chromebook",
    "dl-mac-arm64": "mac", "dl-mac-x64": "mac", "dl-windows": "windows", "dl-linux-x86_64-appimage": "linux", "dl-linux-arm64-appimage": "linux", "dl-ios": "ios",
}


def version():
    for line in (ROOT / "version.properties").read_text().splitlines():
        if line.startswith("versionName="):
            return line.split("=", 1)[1].strip()
    raise SystemExit("version.properties has no versionName")


def read_strings(path):
    if not path.is_file():
        return {}
    return {node.get("name"): "".join(node.itertext()).replace("\\'", "'").replace('\\"', '"').strip() for node in ET.parse(path).getroot().findall("string")}


def load_shortcuts(tag=None):
    strings = read_strings(STRINGS_XML)
    if tag:
        strings.update({k: v for k, v in read_strings(ROOT / "shared/res" / ("values-" + re.sub(r"-(\w+)$", r"-r\1", STRING_FOLDERS.get(tag, tag))) / "strings.xml").items() if v})
    text = SHORTCUTS_KT.read_text()
    body = text.split("enum class Shortcut(", 1)[1]
    body = body[body.index("{") + 1:body.index(";\n")]
    groups = {}
    everywhere = []
    for line in body.strip().split("\n"):
        if re.match(r"\s*\w+\(R\.string\.\w+, R\.string\.\w+, emptyList\(\)", line):
            continue
        m = re.match(r"\s*(\w+)\(R\.string\.(\w+), R\.string\.(\w+), listOf\(", line)
        chords = re.findall(r"(cmd|plain)\(Key\.(\w+)((?:, \w+ = true)*)\)", line)
        if not m or not chords or any(k not in strings for k in m.group(2, 3)):
            raise SystemExit("site_build: cannot read this shortcut in %s: %s" % (SHORTCUTS_KT.relative_to(ROOT), line.strip()))
        keys = [(("cmd",) if kind == "cmd" else ()) + tuple(f for f in ("alt", "shift") if f + " = true" in flags) for kind, _, flags in chords]
        keys = [(mods, KEY_ALIASES.get(key, key)) for mods, (_, key, _) in zip(keys, chords)]
        shown = [(mods, key) for mods, key in keys if not key.startswith("NumPad") and not ("shift" in mods and (tuple(x for x in mods if x != "shift"), key) in keys)]
        label = (strings["play_play"] + " / " + strings["play_pause"] if m.group(1) == "PlayPause" else strings[m.group(3)]).rstrip("\u2026.")
        groups.setdefault(m.group(2), (strings[m.group(2)], []))[1].append((label, ", ".join(" ".join(mods + (key,)) for mods, key in shown)))
        if "global = true" in line:
            everywhere.append(label)
    return list(groups.values()), everywhere


def front(text):
    meta = {}
    if text.startswith("---\n"):
        head, _, body = text[4:].partition("\n---\n")
        for line in head.splitlines():
            key, _, value = line.partition(":")
            meta[key.strip()] = value.strip()
        return meta, body
    return meta, text


def image_size(path):
    data = path.read_bytes()[:64]
    if data[:8] == b"\x89PNG\r\n\x1a\n":
        return struct.unpack(">II", data[16:24])
    if data[:4] == b"RIFF" and data[8:12] == b"WEBP":
        kind = data[12:16]
        if kind == b"VP8X":
            return 1 + int.from_bytes(data[24:27], "little"), 1 + int.from_bytes(data[27:30], "little")
        if kind == b"VP8L":
            bits = int.from_bytes(data[21:25], "little")
            return 1 + (bits & 0x3FFF), 1 + ((bits >> 14) & 0x3FFF)
        if kind == b"VP8 ":
            return struct.unpack("<HH", data[26:30])[0] & 0x3FFF, struct.unpack("<HH", data[26:30])[1] & 0x3FFF
    raise SystemExit("cannot read the size of " + str(path))


def slugify(text):
    return re.sub(r"[^a-z0-9]+", "-", re.sub(r"<[^>]+>", "", text).lower()).strip("-") or "section"


def number(value):
    text = ("%.4f" % value).rstrip("0").rstrip(".")
    return "0" if text in ("", "-0") else text


class Page:
    def __init__(self, slug, meta, body):
        self.slug = slug
        self.meta = meta
        self.body = body
        self.title = meta.get("title", slug)
        self.kind = meta.get("kind", "guide")
        self.site_only = meta.get("site_only") == "true"
        self.group = meta.get("group", "")
        self.order = int(meta.get("order", "0") or 0)
        self.summary = meta.get("summary", "")


class Locale:
    def __init__(self, tag, data, names):
        self.tag = tag
        self.pages = data.get("pages", {})
        self.effect_md = data.get("effects", {})
        self.chrome = data.get("chrome", {})
        self.fx = names.get("effects", {})
        self.categories = names.get("categories", {})


class Site:
    def __init__(self, target, locale=None, base=None):
        self.target = target
        self.locale = locale
        self.base = base
        self.up = 1 if locale else 0
        self.prefix = locale.tag + "/" if locale else ""
        self.rtl = bool(locale) and locale.tag in RTL
        self.chrome = locale.chrome if locale else {}
        self.version = version()
        self.errors = []
        self.files = {}
        self.images = set()
        self.pages = {}
        self.plan = None
        self.id_logs = {}
        for path in sorted((SITE / "pages").glob("*.md")):
            meta, body = front(path.read_text())
            page = Page(path.stem, meta, body)
            if target == "app" and page.site_only:
                continue
            if locale:
                text = locale.pages[page.slug]
                page.title, page.summary, page.body = text["title"], text.get("summary", ""), text["body"]
            self.pages[page.slug] = page
        self.effects = [self.localise(e) for e in load_effects()] if locale else load_effects()
        self.by_effect = {e["id"]: e for e in self.effects}
        self.devices = load_devices()

    def localise(self, effect):
        text = self.locale.fx[effect["id"]]
        out = dict(effect, name=text["name"], description=text["description"])
        params = []
        for p in effect["params"]:
            translated = text["params"][p["id"]]
            params.append(dict(p, label=translated["label"], **({"options": translated["options"]} if p["type"] == "choice" else {})))
        out["params"] = params
        out["presets"] = [dict(pr, slug=slugify(pr["name"]), name=text["presets"][slugify(pr["name"])]) for pr in effect.get("presets") or []]
        return out

    def raw(self, key):
        return self.chrome.get(key, key)

    def t(self, key, **values):
        text = escape(self.raw(key)).replace("\u2019", "&rsquo;")
        for name, value in values.items():
            text = text.replace("{%s}" % name, value)
        return text

    def category(self, key):
        return self.locale.categories[key] if self.locale else dict(CATEGORIES)[key]

    def heading_id(self, title, used, where):
        plan = self.plan
        if plan is not None and plan["queue"] is not None:
            if plan["queue"]:
                return plan["queue"].pop(0)
            self.fail(where, "more headings than the English page")
            return slugify(title), title
        ident = slugify(title)
        while ident in used:
            ident += "-2"
        used.add(ident)
        if plan is not None:
            plan["log"].append((ident, title))
        return ident, title

    def begin(self, key):
        self.plan = {"log": [], "queue": list(self.base.id_logs.get(key, [])) if self.locale else None}

    def end(self, key, where):
        plan, self.plan = self.plan, None
        if self.locale:
            if plan["queue"]:
                self.fail(where, "fewer headings than the English page")
        else:
            self.id_logs[key] = plan["log"]

    def out_path(self, slug):
        if self.target == "site" and slug == "download":
            return "index.html"
        if self.target == "app" and slug == "guide":
            return "index.html"
        if slug == "effects":
            return "effects/index.html"
        return slug + ".html"

    def href(self, key, depth):
        base = "../" * depth
        if key in SHORT:
            return SHORT[key]
        if key in self.pages:
            return base + self.out_path(key)
        if key.startswith("effect/") and key[7:] in self.by_effect:
            return base + "effects/" + self.by_effect[key[7:]]["page"] + ".html"
        return None

    def thumb(self, name, depth):
        if self.target == "site":
            return "../" * depth + "effects/thumb/" + name
        return "../" * (depth + 1 + self.up) + "effects/thumb/" + name

    def fail(self, where, message):
        self.errors.append("%s: %s" % (where, message))

    def inline(self, text, where, depth):
        codes = []

        def stash(match):
            codes.append(match.group(1))
            return "\x00%d\x00" % (len(codes) - 1)

        def link(match):
            label, url = match.group(1), match.group(2)
            if url.startswith("@"):
                key, _, frag = url[1:].partition("#")
                target = self.href(key, depth)
                if target is None:
                    if key == "download" and self.target == "app":
                        return label
                    self.fail(where, "unknown link @" + key)
                    return label
                return '<a href="%s%s">%s</a>' % (escape(target), "#" + frag if frag else "", label)
            if url.startswith("https://"):
                return '<a href="%s" rel="noopener">%s</a>' % (url, label)
            if url.startswith("#"):
                return '<a href="%s">%s</a>' % (url, label)
            self.fail(where, "bad link " + url)
            return label

        def image(match):
            alt, url = match.group(1), match.group(2)
            if not (SITE / "assets" / url).is_file():
                self.fail(where, "missing image " + url)
                return alt
            self.images.add(url)
            width, height = image_size(SITE / "assets" / url)
            return '<img src="%sassets/%s" width="%d" height="%d" alt="%s" loading="lazy">' % ("../" * (depth + self.up), url, width, height, alt)

        def keys(match):
            codes.append((self.keys_html(match.group(1), where),))
            return "\x00%d\x00" % (len(codes) - 1)

        text = re.sub(r"\{\{keys:([^}]+)\}\}", keys, text)
        text = re.sub(r"`([^`]+)`", stash, text)
        text = escape(text, quote=False)
        text = re.sub(r"!\[([^\]]*)\]\(([^)\s]+)\)", image, text)
        text = re.sub(r"\[([^\]]+)\]\(([^)\s]+)\)", link, text)
        text = re.sub(r"\*\*(.+?)\*\*", r"<strong>\1</strong>", text)
        text = re.sub(r"(?<![\w*])\*(?!\s)(.+?)(?<!\s)\*(?![\w*])", r"<em>\1</em>", text)

        def unstash(match):
            code = codes[int(match.group(1))]
            return code[0] if isinstance(code, tuple) else "<code>%s</code>" % escape(code, quote=False)

        return re.sub("\x00(\\d+)\x00", unstash, text)

    def keys_html(self, spec, where):
        mac, pc = [], []
        for chord in spec.split(","):
            words = chord.split()
            mods = [w for w in words if w in ("cmd", "ctrl", "alt", "shift")]
            rest = [w for w in words if w not in mods]
            if len(rest) > 1 or rest and rest[0] not in KEY_NAMES and rest[0] not in MOUSE and not re.fullmatch(r"[A-Z0-9]", rest[0]):
                self.fail(where, "unknown keys " + chord.strip())
                return escape(spec)
            key = rest[0] if rest else None
            a = "".join('<kbd title="%s">%s</kbd>' % (title, sign) for name, sign, title in MAC_MODS if name in mods)
            b = [("<kbd>%s</kbd>" % name) for mod, name in PC_MODS if mod in mods and not (mod == "ctrl" and "cmd" in mods)]
            if key in MOUSE:
                a += ('+' if a else "") + '<span class="act">%s</span>' % self.t(MOUSE[key])
                b.append('<span class="act">%s</span>' % self.t(MOUSE[key]))
            elif key:
                sign, title, name = KEY_NAMES.get(key, (key, None, key))
                a += '<kbd title="%s">%s</kbd>' % (title, escape(sign)) if title else "<kbd>%s</kbd>" % escape(sign)
                b.append("<kbd>%s</kbd>" % escape(name))
            mac.append(a)
            pc.append("+".join(b))
        either = ' <span class="or">%s</span> ' % self.t("or")
        return '<span class="keys mac">%s</span><span class="keys pc">%s</span>' % (either.join(mac), either.join(pc))

    def shortcut_markdown(self, inner, where):
        groups, everywhere = load_shortcuts(self.locale.tag if self.locale else None)
        lines = inner.strip().split("\n")
        head = [line for line in lines if line.startswith("|")]
        intro = "\n".join(line for line in lines if not line.startswith("|")).strip()
        if len(head) != 2 or intro.count("{{everywhere}}") != 1:
            self.fail(where, "the shortcuts block needs one paragraph with {{everywhere}} and a two-line table head")
        out = [intro.replace("{{everywhere}}", self.raw(", ").join(everywhere))]
        for group, rows in groups:
            out += ["", "## " + group, ""] + head + ["| %s | {{keys:%s}} |" % (label, spec) for label, spec in rows]
        return "\n".join(out)

    def markdown(self, text, where, depth, heads=None):
        lines = text.replace("{{version}}", self.version if self.target == "site" else "").replace("{{effect_count}}", str(len(self.effects))).split("\n")
        if self.target == "app" and "{{version}}" in text:
            self.fail(where, "{{version}} in the in-app help")
        out = []
        used = set()
        i = 0
        while i < len(lines):
            line = lines[i]
            if not line.strip():
                i += 1
                continue
            if line.startswith("```"):
                end = i + 1
                while end < len(lines) and not lines[end].startswith("```"):
                    end += 1
                out.append("<pre><code>%s</code></pre>" % escape("\n".join(lines[i + 1:end]), quote=False))
                i = end + 1
                continue
            match = re.match(r"^::: (\w+)\s*$", line)
            if match:
                end, level = i + 1, 1
                while end < len(lines) and level:
                    level += 1 if re.match(r"^::: \w+\s*$", lines[end]) else -1 if lines[end].strip() == ":::" else 0
                    end += 1
                inner = "\n".join(lines[i + 1:end - 1])
                kind = match.group(1)
                if kind in ("site", "app"):
                    if kind == self.target:
                        out.append(self.markdown(inner, where, depth, heads))
                elif kind == "os":
                    out.append('<div class="os-pick" role="radiogroup" aria-label="%s">%s</div>' % (self.t("Computer"), "".join(
                        '<input type="radio" name="os" id="os-%s" value="%s"%s><label for="os-%s">%s</label>' % (k, k, " checked" if k == "windows" else "", k, n)
                        for k, n in (("mac", "macOS"), ("windows", "Windows"), ("linux", "Linux")))))
                elif kind == "shortcuts":
                    out.append(self.markdown(self.shortcut_markdown(inner, where), where, depth, heads))
                elif kind in ("mac", "pc"):
                    out.append('<div class="for %s">%s</div>' % (kind, self.markdown(inner, where, depth, heads)))
                elif kind in ("note", "tip", "warn"):
                    out.append('<aside class="callout %s">%s</aside>' % (kind, self.markdown(inner, where, depth, heads)))
                else:
                    self.fail(where, "unknown block " + kind)
                i = end
                continue
            match = re.match(r"^(#{2,4}) (.*?)\s*$", line)
            if match:
                level, title = len(match.group(1)), match.group(2)
                ident, english = self.heading_id(title, used, where)
                if heads is not None and level == 2 and english != "Next":
                    heads.append((ident, re.sub(r"[`*]", "", title)))
                out.append('<h%d id="%s">%s</h%d>' % (level, ident, self.inline(title, where, depth), level))
                i += 1
                continue
            if line.startswith("|") and i + 1 < len(lines) and re.match(r"^\|[\s:|-]+\|\s*$", lines[i + 1]):
                end = i + 2
                while end < len(lines) and lines[end].startswith("|"):
                    end += 1
                out.append(self.table(lines[i], lines[i + 2:end], where, depth))
                i = end
                continue
            if re.match(r"^\s*([-*]|\d+\.)\s+", line):
                html, i = self.list(lines, i, len(line) - len(line.lstrip()), where, depth)
                out.append(html)
                continue
            if line.startswith("> "):
                end = i
                while end < len(lines) and lines[end].startswith(">"):
                    end += 1
                out.append("<blockquote>%s</blockquote>" % self.markdown("\n".join(l[1:].lstrip() for l in lines[i:end]), where, depth))
                i = end
                continue
            if line.strip() == "---":
                out.append("<hr>")
                i += 1
                continue
            end = i
            while end < len(lines) and lines[end].strip() and not re.match(r"^(#{2,4} |```|::: |\||> |\s*([-*]|\d+\.)\s+)", lines[end]):
                end += 1
            para = " ".join(l.strip() for l in lines[i:max(end, i + 1)])
            figure = re.fullmatch(r"!\[([^\]]*)\]\(([^)\s]+)\)", para)
            if figure:
                out.append("<figure>%s<figcaption>%s</figcaption></figure>" % (self.inline(para, where, depth), self.inline(figure.group(1), where, depth)))
            else:
                out.append("<p>%s</p>" % self.inline(para, where, depth))
            i = max(end, i + 1)
        return "\n".join(out)

    def table(self, head, rows, where, depth):
        def cells(row):
            return [c.strip() for c in row.strip().strip("|").split("|")]

        names = cells(head)
        html = ["<div class=\"table-wrap\"><table><thead><tr>%s</tr></thead><tbody>" % "".join("<th>%s</th>" % self.inline(n, where, depth) for n in names)]
        for row in rows:
            html.append("<tr>%s</tr>" % "".join('<td data-label="%s">%s</td>' % (escape(n), self.inline(c, where, depth)) for n, c in zip(names, cells(row))))
        html.append("</tbody></table></div>")
        return "".join(html)

    def list(self, lines, i, indent, where, depth):
        tag = "ol" if re.match(r"^\s*\d+\.", lines[i]) else "ul"
        items = []
        while i < len(lines):
            match = re.match(r"^(\s*)([-*]|\d+\.)\s+(.*)$", lines[i])
            if not match or len(match.group(1)) < indent:
                break
            if len(match.group(1)) > indent:
                sub, i = self.list(lines, i, len(match.group(1)), where, depth)
                items[-1] += sub
                continue
            text = match.group(3)
            i += 1
            while i < len(lines) and lines[i].strip() and not re.match(r"^\s*([-*]|\d+\.)\s+", lines[i]) and lines[i].startswith(" " * (indent + 2)):
                text += " " + lines[i].strip()
                i += 1
            items.append(self.inline(text, where, depth))
        return "<%s>%s</%s>" % (tag, "".join("<li>%s</li>" % item for item in items), tag), i

    def sidebar(self, current, depth):
        base = "../" * depth
        out = []
        for group in GROUPS:
            members = sorted((p for p in self.pages.values() if p.group == group), key=lambda p: p.order)
            if not members:
                continue
            out.append("<h2>%s</h2><ul>" % escape(group))
            for page in members:
                mark = ' aria-current="page"' if page.slug == current else ""
                out.append('<li><a href="%s%s"%s>%s</a></li>' % (base, self.out_path(page.slug), mark, escape(page.title)))
            out.append("</ul>")
        mark = ' aria-current="page"' if current == "effects" else ""
        out.append('<h2>Effects</h2><ul><li><a href="%seffects/index.html"%s>All %d effects</a></li></ul>' % (base, mark, len(self.effects)))
        return "".join(out)

    def sequence(self):
        return [p for g in GROUPS for p in sorted((p for p in self.pages.values() if p.group == g), key=lambda p: p.order)]

    def pager(self, slug, depth):
        order = self.sequence()
        names = [p.slug for p in order]
        if slug not in names:
            return ""
        i = names.index(slug)
        base = "../" * depth
        prev = '<a rel="prev" href="%s%s">%s %s</a>' % (base, self.out_path(order[i - 1].slug), self.back(), escape(order[i - 1].title)) if i else "<span></span>"
        nxt = '<a rel="next" href="%s%s">%s %s</a>' % (base, self.out_path(order[i + 1].slug), escape(order[i + 1].title), self.forward()) if i + 1 < len(order) else "<span></span>"
        return '<nav class="pager" aria-label="%s">%s%s</nav>' % (self.t("Next and previous page"), prev, nxt)

    def back(self):
        return "&rarr;" if self.rtl else "&larr;"

    def forward(self):
        return "&larr;" if self.rtl else "&rarr;"

    def shell(self, path, title, description, body, current, kind="guide", sidebar=True):
        depth = path.count("/")
        base = "../" * depth
        site = self.target == "site"
        if site:
            top = (
                '<header class="top"><a class="brand" href="%sindex.html"><img src="%sassets/logo.png" width="32" height="32" alt="">AbsentMotion</a>'
                '<nav class="main" aria-label="Main"><a href="%sindex.html"%s>Download</a><a href="%sguide.html"%s>Guide</a>'
                '<a href="%seffects/index.html"%s>Effects</a>'
                '<a href="%sroadmap.html"%s>Roadmap</a><a href="%s" rel="noopener">Source</a></nav></header>'
            ) % (
                base, base, base, ' aria-current="page"' if current == "download" else "", base, ' aria-current="page"' if current == "guide" else "",
                base, ' aria-current="page"' if current == "effects" else "",
                base, ' aria-current="page"' if current == "roadmap" else "", REPO)
        else:
            top = '<header class="top appbar"><nav class="main" aria-label="%s"><a href="%sindex.html">%s</a><a href="%seffects/index.html">%s</a></nav></header>' % (
                self.t("Help"), base, self.t("Contents"), base, self.t("Effects"))
        side = ""
        if sidebar and site:
            side = '<input type="checkbox" id="menu" class="menu-box" aria-label="Show the page list"><label for="menu" class="menu-btn">Pages</label><nav class="side" aria-label="Pages">%s</nav>' % self.sidebar(current, depth)
        foot = (
            '<footer><p>AbsentMotion is free and open source under the Apache License 2.0. <a href="%s" rel="noopener">Source code</a> &middot; '
            '<a href="%s" rel="noopener">Privacy</a> &middot; <a href="%scode-signing.html">Code signing policy</a> &middot; <a href="%s" rel="noopener">Report a problem</a> &middot; '
            '<a href="%s" rel="noopener">Bug report form</a> &middot; <a href="%s" rel="noopener">Feature request form</a></p></footer>'
            % (REPO, SHORT["privacy-file"], base, SHORT["issues"], SHORT["report-form"], SHORT["feature-form"])) if site else ""
        script = '<script src="%sassets/site.js" defer></script>' % base if site else ""
        shared = "../" * (depth + self.up)
        html = '<html lang="%s" dir="%s">' % (self.locale.tag, "rtl" if self.rtl else "ltr") if self.locale else '<html lang="en">'
        meta = ""
        if site:
            url = page_url(path)
            meta = (
                '<link rel="icon" href="%sfavicon.ico" sizes="16x16 32x32 48x48"><link rel="icon" type="image/png" sizes="192x192" href="%sassets/icon-192.png"><link rel="apple-touch-icon" href="%sapple-touch-icon.png">'
                '<link rel="canonical" href="%s"><meta property="og:type" content="website"><meta property="og:site_name" content="AbsentMotion">'
                '<meta property="og:title" content="%s"><meta property="og:description" content="%s"><meta property="og:url" content="%s">'
                '<meta property="og:image" content="%sassets/og.png"><meta property="og:image:width" content="1200"><meta property="og:image:height" content="630">'
                '<meta property="og:image:alt" content="AbsentMotion"><meta name="twitter:card" content="summary_large_image">'
                '<meta name="theme-color" content="#ffffff" media="(prefers-color-scheme: light)"><meta name="theme-color" content="#1c1e24" media="(prefers-color-scheme: dark)">'
            ) % (base, base, base, url, escape(title), escape(description), url, SITE_URL)
            if kind == "download":
                meta += self.app_data(description)
        style = '<link rel="stylesheet" href="%sassets/site.css">' % shared + ('<link rel="stylesheet" href="%sassets/rtl.css">' % shared if self.rtl else "")
        return (
            '<!doctype html>\n%s<head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">'
            '<title>%s</title><meta name="description" content="%s"><meta name="color-scheme" content="light dark">'
            '%s%s%s</head>'
            '<body class="%s" data-page="%s">%s%s<div class="wrap">%s<main id="main">%s</main></div>%s</body></html>\n'
        ) % (html, escape(title), escape(description), meta, style, script, "site" if site else "app", kind, '<a class="skip" href="#main">Skip to the content</a>' if site else "", top, side, body, foot)

    def app_data(self, description):
        site = {"@context": "https://schema.org", "@type": "WebSite", "name": "AbsentMotion", "alternateName": ["Absent Motion"], "url": SITE_URL}
        data = {"@context": "https://schema.org", "@graph": [
            {"@type": "SoftwareApplication", "name": "AbsentMotion", "url": SITE_URL, "description": description,
             "applicationCategory": "MultimediaApplication", "applicationSubCategory": "Video editor",
             "operatingSystem": "Android 8 or newer, macOS 11 or newer, Windows 10 and 11, Linux",
             "softwareVersion": self.version, "downloadUrl": REPO + "/releases/latest", "image": SITE_URL + "assets/og.png",
             "license": "https://www.apache.org/licenses/LICENSE-2.0", "isAccessibleForFree": True,
             "offers": {"@type": "Offer", "price": "0", "priceCurrency": "USD"}}]}
        return "".join('<script type="application/ld+json">%s</script>' % json.dumps(d, ensure_ascii=False).replace("</", "<\\/") for d in (site, data))

    def add_sitemap(self):
        pages = sorted((p for p in self.files if p.endswith(".html")), key=lambda p: (p != "index.html", p))
        self.files["sitemap.xml"] = ('<?xml version="1.0" encoding="UTF-8"?>\n<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">\n%s</urlset>\n'
                                     % "".join("<url><loc>%s</loc></url>\n" % escape(page_url(p)) for p in pages)).encode()
        self.files["robots.txt"] = ("User-agent: *\nAllow: /\n\nSitemap: %ssitemap.xml\n" % SITE_URL).encode()

    def add(self, path, text):
        if self.target == "site" and path.endswith(".html"):
            text = clean_links(text)
        self.files[self.prefix + path] = text.encode()

    def build(self):
        for page in self.pages.values():
            self.render_page(page)
        self.render_effects()
        if self.target == "site":
            self.add_site_assets()
            self.add_sitemap()
        elif not self.locale:
            self.add_app_assets()
        return self.files

    def render_page(self, page):
        path = self.out_path(page.slug)
        depth = path.count("/")
        where = "site/pages/%s.md" % page.slug
        heads = []
        self.begin(page.slug)
        if page.kind == "html" and self.target == "site":
            body = (SITE / "pages" / (page.slug + ".html")).read_text()
        else:
            body = self.markdown(page.body, where, depth, heads)
        self.end(page.slug, "locale %s, page %s" % (self.locale.tag, page.slug) if self.locale else where)
        parts = ["<h1>%s</h1>" % escape(page.title)]
        if page.summary and page.kind != "download":
            parts.append('<p class="lead">%s</p>' % self.inline(page.summary, where, depth))
        if len(heads) >= 3 and page.kind in ("guide", "effects"):
            parts.append('<details class="toc"><summary>%s</summary><ul>%s</ul></details>' % (self.t("On this page"), "".join('<li><a href="#%s">%s</a></li>' % (i, escape(t)) for i, t in heads)))
        if page.kind == "download":
            parts = [self.download_top(page, depth), self.download_all(depth), body]
        elif page.kind == "toc":
            parts.append(body)
            parts.append(self.toc(depth))
        elif page.kind == "effects":
            parts.append(body)
            parts.append(self.effects_index(depth))
        else:
            parts.append(body)
        parts.append(self.pager(page.slug, depth))
        title = "AbsentMotion: free video editor for Android, Mac, Windows and Linux" if page.kind == "download" else page.title + " | AbsentMotion"
        description = page.summary or "AbsentMotion is a free and open source video editor for Android, Mac, Windows and Linux."
        self.add(path, self.shell(path, title, re.sub(r"[`*]|\]\([^)]*\)|\[", "", description), "".join(parts), page.slug, page.kind, page.kind not in ("download",)))

    def toc(self, depth):
        out = ['<div class="toc-groups">']
        for group in GROUPS:
            members = sorted((p for p in self.pages.values() if p.group == group), key=lambda p: p.order)
            if not members:
                continue
            out.append("<section><h2>%s</h2><ul>" % escape(self.raw(group)))
            for page in members:
                out.append('<li><a href="%s%s">%s</a><span>%s</span></li>' % ("../" * depth, self.out_path(page.slug), escape(page.title), self.inline(page.summary, "toc", depth)))
            out.append("</ul></section>")
        out.append('<section><h2>%s</h2><ul><li><a href="%seffects/index.html">%s</a><span>%s</span></li></ul></section></div>' % (
            self.t("Effects"), "../" * depth, self.t("All {count} effects", count=str(len(self.effects))), self.t("Every effect with its settings, ranges and defaults.")))
        return "".join(out)

    def download_links(self):
        v = self.version
        base = "%s/releases/download/v%s/AbsentMotion-%s-" % (REPO, v, v)
        return {"foss": base + "foss.apk", "compatible": base + "compatible.apk", "compatible32": base + "compatible-32bit.apk",
                "foss_x86": base + "foss-x86_64.apk", "compatible_x86": base + "compatible-x86_64.apk", "sums": "%s/releases/download/v%s/SHA256SUMS.txt" % (REPO, v),
                "mac_arm64": base + "macos-arm64.dmg", "mac_x64": base + "macos-x64.dmg", "windows": base + "windows-x64-setup.exe", "ios": base + "ios.ipa",
                **{"linux_%s_%s" % (chip, kind): "%s/releases/download/v%s/AbsentMotion-%s-linux-%s.%s" % (REPO, cv, cv, chip, ext)
                   for chip, cv in (("x86_64", v), ("arm64", LINUX_ARM64_VERSION or v)) for kind, ext in (("deb", "deb"), ("appimage", "AppImage"), ("tar", "tar.gz"))}}

    def download_top(self, page, depth):
        return (
            '<section class="hero"><img class="hero-logo" src="assets/logo.png" width="96" height="96" alt="">'
            '<h1>AbsentMotion</h1><p class="lead">%s</p>'
            '<p class="hero-actions"><a class="btn discord" href="%s"><svg viewBox="0 0 24 24" width="26" height="26" aria-hidden="true"><path fill="currentColor" d="M 20.317 4.3698 a 19.7913 19.7913 0 0 0 -4.8851 -1.5152 .0741 .0741 0 0 0 -.0785 .0371 c -.211 .3753 -.4447 .8648 -.6083 1.2495 -1.8447 -.2762 -3.68 -.2762 -5.4868 0 -.1636 -.3933 -.4058 -.8742 -.6177 -1.2495 a .077 .077 0 0 0 -.0785 -.037 19.7363 19.7363 0 0 0 -4.8852 1.515 .0699 .0699 0 0 0 -.0321 .0277 C .5334 9.0458 -.319 13.5799 .0992 18.0578 a .0824 .0824 0 0 0 .0312 .0561 c 2.0528 1.5076 4.0413 2.4228 5.9929 3.0294 a .0777 .0777 0 0 0 .0842 -.0276 c .4616 -.6304 .8731 -1.2952 1.226 -1.9942 a .076 .076 0 0 0 -.0416 -.1057 c -.6528 -.2476 -1.2743 -.5495 -1.8722 -.8923 a .077 .077 0 0 1 -.0076 -.1277 c .1258 -.0943 .2517 -.1923 .3718 -.2914 a .0743 .0743 0 0 1 .0776 -.0105 c 3.9278 1.7933 8.18 1.7933 12.0614 0 a .0739 .0739 0 0 1 .0785 .0095 c .1202 .099 .246 .1981 .3728 .2924 a .077 .077 0 0 1 -.0066 .1276 12.2986 12.2986 0 0 1 -1.873 .8914 .0766 .0766 0 0 0 -.0407 .1067 c .3604 .698 .7719 1.3628 1.225 1.9932 a .076 .076 0 0 0 .0842 .0286 c 1.961 -.6067 3.9495 -1.5219 6.0023 -3.0294 a .077 .077 0 0 0 .0313 -.0552 c .5004 -5.177 -.8382 -9.6739 -3.5485 -13.6604 a .061 .061 0 0 0 -.0312 -.0286z M 8.02 15.3312 c -1.1825 0 -2.1569 -1.0857 -2.1569 -2.419 0 -1.3332 .9555 -2.4189 2.157 -2.4189 1.2108 0 2.1757 1.0952 2.1568 2.419 0 1.3332 -.9555 2.4189 -2.1569 2.4189z m 7.9748 0 c -1.1825 0 -2.1569 -1.0857 -2.1569 -2.419 0 -1.3332 .9554 -2.4189 2.1569 -2.4189 1.2108 0 2.1757 1.0952 2.1568 2.419 0 1.3332 -.946 2.4189 -2.1568 2.4189Z"/></svg>Join Discord</a></p></section>'
            '<section id="rec" class="rec" aria-live="polite" data-version="%s"><p class="rec-wait">Looking at your phone&hellip;</p>'
            '<noscript><p><strong>Choose the file that matches your Android version.</strong> Android 13 or newer: the first one. Android 8 to 12: the Compatible one. '
            'Phones with a 32-bit system, often sold as Android Go edition: the Compatible 32-bit one. To find your version open Settings, About phone, Android version.</p></noscript></section>'
        ) % (self.inline(page.summary, "download", depth), SHORT["discord"], self.version)

    def download_all(self, depth):
        links = self.download_links()
        v = self.version
        items = (
            '<li><a id="dl-foss" class="btn" href="%s">Latest</a><div><strong>Android 13 or newer. Recommended.</strong> Every feature. '
            'Background removal uses its own offline model; this file contains no Google libraries. <code>AbsentMotion-%s-foss.apk</code></div></li>'
            '%s<li><a id="dl-ios" class="btn alt" href="%s">iPhone and iPad</a><div><strong>iOS and iPadOS 17 or newer.</strong> The same app, to sideload. <code>AbsentMotion-%s-ios.ipa</code></div></li>'
        ) % (links["foss"], v, self.compatible_item() + self.computer_items(), links["ios"], v)
        items = re.sub(r'<li>(?=<(?:a|span) id="([\w-]+)")', lambda m: '<li><svg class="os" viewBox="0 0 24 24" width="28" height="28" aria-hidden="true">%s</svg>' % DEVICE_ICONS[DOWNLOAD_ICONS[m.group(1)]], items)
        return (
            '<section id="all"><h2>All downloads <span class="ver">version %s</span></h2><ul class="dl">%s</ul>'
            '<p class="small"><a id="dl-sums" href="%s">SHA256SUMS.txt</a> has the checksum of every file. <a href="%s" rel="noopener">All releases and older versions</a> &middot; '
            '<a href="%s" rel="noopener">Source code</a></p></section>'
        ) % (v, items, links["sums"], SHORT["releases"], REPO)

    def computer_items(self):
        if tuple(int(part) for part in self.version.split(".")[:3]) < (5, 0, 0):
            return ""
        l, v = self.download_links(), self.version
        linux = "".join('<li><a id="dl-linux-%s-appimage" class="btn alt" href="%s">Linux %s</a><div><strong>Linux on %s</strong>, glibc 2.35 or newer (Ubuntu 22.04, Debian 12 and later). '
                        'AppImage, also as <a id="dl-linux-%s-deb" href="%s">.deb</a> and <a id="dl-linux-%s-tar" href="%s">.tar.gz</a>. <code>AbsentMotion-%s-linux-%s.AppImage</code></div></li>'
                        % (chip, l["linux_%s_appimage" % chip], chip, label, chip, l["linux_%s_deb" % chip], chip, l["linux_%s_tar" % chip], cv, chip)
                        for chip, label, cv in (("x86_64", "Intel or AMD computers (x86_64)", v), ("arm64", "ARM computers (arm64)", LINUX_ARM64_VERSION or v)))
        return ('<li><a id="dl-mac-arm64" class="btn alt" href="%s">Mac, Apple silicon</a><div><strong>Macs with Apple silicon</strong> (M1 or newer), macOS 11 or newer. <code>AbsentMotion-%s-macos-arm64.dmg</code></div></li>'
                '<li><a id="dl-mac-x64" class="btn alt" href="%s">Mac, Intel</a><div><strong>Macs with an Intel chip</strong>, macOS 11 or newer. <code>AbsentMotion-%s-macos-x64.dmg</code></div></li>'
                '<li><a id="dl-windows" class="btn alt" href="%s">Windows</a><div><strong>64-bit Windows 10 and 11.</strong> Installer for your user. <code>AbsentMotion-%s-windows-x64-setup.exe</code></div></li>'
                % (l["mac_arm64"], v, l["mac_x64"], v, l["windows"], v)) + linux

    def compatible_item(self):
        v = self.version
        released = tuple(int(part) for part in v.split(".")[:3])
        if released < (3, 3, 0):
            return ('<li><span id="dl-compatible" class="btn alt" aria-disabled="true">Compatible</span><div><strong>Android 8 to 12.</strong> '
                    'Coming with the next update. <a href="compatible.html">What it is</a>.</div></li>')
        item = ('<li><a id="dl-compatible" class="btn alt" href="%s">Compatible</a><div><strong>Android 8 to 12.</strong> Some features are left out: '
                '<a href="compatible.html">see the list</a>. <code>AbsentMotion-%s-compatible.apk</code></div></li>') % (self.download_links()["compatible"], v)
        if released < (4, 3, 0):
            return item + ('<li><span id="dl-compatible32" class="btn alt" aria-disabled="true">Compatible 32-bit</span><div><strong>Phones with a 32-bit system.</strong> '
                           'Coming with the next update.</div></li>')
        item += ('<li><a id="dl-compatible32" class="btn alt" href="%s">Compatible 32-bit</a><div><strong>Phones with a 32-bit system</strong>, often sold as Android Go edition, '
                 'Android 8 or newer. The Compatible version built for 32-bit ARM. <code>AbsentMotion-%s-compatible-32bit.apk</code></div></li>') % (self.download_links()["compatible32"], v)
        if released < (5, 0, 0):
            return item + ('<li><span id="dl-x86" class="btn alt" aria-disabled="true">Intel or AMD</span><div><strong>Chromebooks with Intel or AMD chips.</strong> '
                           'Coming with the next update.</div></li>')
        links = self.download_links()
        return item + ('<li><a id="dl-foss-x86" class="btn alt" href="%s">Latest, Intel or AMD</a><div><strong>Chromebooks with Intel or AMD chips</strong>, Android 13 or newer. '
                       'The Latest version built for x86_64. <code>AbsentMotion-%s-foss-x86_64.apk</code></div></li>'
                       '<li><a id="dl-compatible-x86" class="btn alt" href="%s">Compatible, Intel or AMD</a><div><strong>Chromebooks with Intel or AMD chips</strong> on Android 9 to 12. '
                       'The Compatible version built for x86_64. <code>AbsentMotion-%s-compatible-x86_64.apk</code></div></li>') % (links["foss_x86"], v, links["compatible_x86"], v)

    def effects_index(self, depth):
        site = self.target == "site"
        out = []
        if site:
            out.append('<div id="fx-tools" class="fx-tools" hidden><input id="fxq" type="search" placeholder="Search effects" aria-label="Search effects" autocapitalize="off" spellcheck="false">'
                       '<div id="fx-chips" class="chips"></div><p id="fx-count" class="muted" aria-live="polite"></p></div>')
        out.append('<nav class="jump" aria-label="%s">%s</nav>' % (self.t("Categories"), " ".join('<a href="#cat-%s">%s</a>' % (k, escape(self.category(k))) for k, n in CATEGORIES)))
        for key, _ in CATEGORIES:
            name = escape(self.category(key))
            members = [e for e in self.effects if e["category"] == key or key in (e.get("also") or ())]
            out.append('<section class="fx-cat" id="cat-%s" data-cat="%s"><h2>%s <span>%d</span></h2><ul class="%s">' % (key, key, name, len(members), "fx-grid" if site else "fx-list"))
            for e in members:
                text = escape((e["name"] + " " + e["description"]).lower())
                if site:
                    out.append('<li data-text="%s"><a href="%s.html"><img src="%s" width="96" height="96" alt="" loading="lazy"><span>%s</span></a></li>' % (
                        text, e["page"], "thumb/" + e["id"] + ".webp", escape(e["name"])))
                else:
                    out.append('<li><a href="%s.html">%s</a></li>' % (e["page"], escape(e["name"])))
            out.append("</ul></section>")
        return "".join(out)

    def render_effects(self):
        for n, e in enumerate(self.effects):
            path = "effects/%s.html" % e["page"]
            where = "shared/assets/effects/%s.json" % e["id"]
            extra_path = SITE / "effects" / (e["id"] + ".md")
            extra = ""
            if extra_path.is_file():
                source = self.locale.effect_md[e["id"]] if self.locale else extra_path.read_text()
                self.begin("effect/" + e["id"])
                extra = self.markdown(source, "site/effects/%s.md" % e["id"], 1)
                self.end("effect/" + e["id"], "locale %s, effect %s" % (self.locale.tag, e["id"]) if self.locale else where)
            category = escape(self.category(e["category"]))
            since = e.get("since")
            added = self.t("Added in version {version}", version=escape(since)) if since else self.t("Added in version 2.1.0 or earlier")
            body = ['<h1>%s</h1><p class="meta"><a href="index.html#cat-%s">%s</a> &middot; %s</p>' % (escape(e["name"]), e["category"], category, added)]
            body.append('<img class="fx-thumb" src="%s" width="192" height="192" alt="%s">' % (self.thumb(e["id"] + ".webp", 1), self.t("Preview of the {name} effect", name=escape(e["name"]))))
            body.append("<p>%s</p>" % escape(e["description"]))
            body.append(extra)
            body.append(self.params_html(e))
            if e.get("presets"):
                body.append("<h2>%s</h2><p>%s</p><ul class=\"presets\">" % (self.t("Presets"), self.t("Pick one from the effect\u2019s detail page in the Effects Library. Each one is a ready-made setting you can keep editing.")))
                for p in e["presets"]:
                    slug = p.get("slug") or slugify(p["name"])
                    thumb = "%s.%s.webp" % (e["id"], slug)
                    image = '<img src="%s" width="96" height="96" alt="" loading="lazy">' % self.thumb(thumb, 1) if (EFFECTS / "thumb" / thumb).is_file() else ""
                    body.append("<li>%s<span>%s</span></li>" % (image, escape(p["name"])))
                body.append("</ul>")
            same = [x for x in self.effects if x["category"] == e["category"]]
            i = same.index(e)
            prev = '<a rel="prev" href="%s.html">%s %s</a>' % (same[i - 1]["page"], self.back(), escape(same[i - 1]["name"])) if i else "<span></span>"
            nxt = '<a rel="next" href="%s.html">%s %s</a>' % (same[i + 1]["page"], escape(same[i + 1]["name"]), self.forward()) if i + 1 < len(same) else "<span></span>"
            body.append('<nav class="pager" aria-label="%s">%s%s</nav>' % (self.t("More {category} effects", category=category), prev, nxt))
            self.add(path, self.shell(path, e["name"] + (" | AbsentMotion" if self.locale else " effect | AbsentMotion"), e["description"], "".join(body), "effects", "effect"))
            if not e["description"]:
                self.fail(where, "no description")

    def params_html(self, e):
        if not e["params"]:
            return "<h2>%s</h2><p>%s</p>" % (self.t("Settings"), self.t("This effect has no settings."))
        rows = []
        names = [self.t(n) for n in ("Setting", "Type", "Range", "Default")]
        for p in e["params"]:
            if p.get("hidden"):
                continue
            kind, rng, default = self.describe(p)
            rows.append('<tr><td data-label="%s"><strong>%s</strong></td><td data-label="%s">%s</td><td data-label="%s">%s</td><td data-label="%s">%s</td></tr>' % (
                names[0], escape(p["label"]), names[1], kind, names[2], rng, names[3], default))
        return '<h2>%s</h2><div class="table-wrap"><table class="params"><thead><tr>%s</tr></thead><tbody>%s</tbody></table></div>' % (
            self.t("Settings"), "".join("<th>%s</th>" % n for n in names), "".join(rows))

    def describe(self, p):
        t = self.t
        kind = p["type"]
        low, high, default = p.get("min"), p.get("max"), p["default"]
        if kind == "choice":
            options = p["options"]
            return t("Choice"), escape(self.raw(", ").join(options)), escape(options[int(default)])
        if kind == "switch":
            return t("On or off"), "&ndash;", t("On") if default in (True, 1) else t("Off")
        if kind == "color":
            value = default.lstrip("#")
            rgb = value[-6:]
            alpha = int(value[:2], 16) / 255 if len(value) == 8 else 1
            shown = "#" + rgb.upper() if alpha > 0.995 else t("{color}, {percent}% opaque", color="#" + rgb.upper(), percent=str(round(alpha * 100)))
            return t("Color"), "&ndash;", '<span><span class="sw" style="background:#%s"></span>%s</span>' % (rgb, shown)
        if kind == "text" and p.get("palette"):
            colors = re.findall(r"[0-9a-fA-F]{6}", str(default))
            return t("Palette"), "&ndash;", t("{count} colors", count=str(len(colors)))
        if kind == "text":
            return t("Text"), "&ndash;", escape(str(default)) or t("(empty)")
        unit = ""
        scale = 1
        if p.get("percent"):
            unit, scale = "%", 100
        elif p.get("pixels"):
            unit = " px"
        elif p.get("unit"):
            unit = " " + p["unit"]
        elif kind == "angle":
            unit = "&deg;"

        def fmt(v):
            return number(v * scale) + unit

        if kind == "point":
            label = t("Point (X, Y)")
            value = "%s, %s" % (fmt(default[0]), fmt(default[1]))
        else:
            label = t({"angle": "Angle", "float": "Number"}[kind])
            value = fmt(default)
        rng = t("{low} to {high}", low=fmt(low), high=fmt(high)) if low is not None and high is not None else "&ndash;"
        if p.get("layerTime"):
            rng = t("{range} (at most the layer\u2019s length)", range=rng)
        return label, rng, value

    def add_site_assets(self):
        for name in ("site.css", "site.js", "logo.png", "icon-192.png", "og.png"):
            self.files["assets/" + name] = (SITE / "assets" / name).read_bytes()
        for name in ("favicon.ico", "apple-touch-icon.png"):
            self.files[name] = (SITE / "assets" / name).read_bytes()
        for url in self.images:
            self.files["assets/" + url] = (SITE / "assets" / url).read_bytes()
        for thumb in sorted((EFFECTS / "thumb").glob("*.webp")):
            self.files["effects/thumb/" + thumb.name] = thumb.read_bytes()
        self.files["data/devices.json"] = (SITE / "data/devices.json").read_bytes()
        for extra in sorted((SITE / "secret-56-update-early").glob("*")):
            self.files["secret-56-update-early/" + extra.name] = extra.read_bytes()

    def add_app_assets(self):
        self.files["assets/site.css"] = (SITE / "assets/site.css").read_bytes()
        for url in self.images:
            self.files["assets/" + url] = (SITE / "assets" / url).read_bytes()


def load_effects():
    index = json.loads((EFFECTS / "index.json").read_text())
    out = []
    for key in index:
        data = json.loads((EFFECTS / (key + ".json")).read_text())
        if data.get("hidden") or data.get("internal"):
            continue
        out.append({k: data.get(k) for k in ("id", "name", "category", "also", "description", "params", "presets", "since")})
        out[-1]["params"] = data.get("params", [])
        out[-1]["page"] = re.sub(r"[^a-z0-9]", "", data["name"].lower())
    return out


def load_devices():
    path = SITE / "data/devices.json"
    return json.loads(path.read_text()) if path.is_file() else []


def validate_devices(devices):
    problems = []
    for d in devices:
        name = "%s %s" % (d.get("brand"), d.get("name"))
        for key in DEVICE_KEYS:
            if key not in d:
                problems.append("devices.json: %s has no %s" % (name, key))
        if d.get("tier") not in TIERS:
            problems.append("devices.json: %s has a bad tier" % name)
        if d.get("aiClass") not in AI_CLASSES:
            problems.append("devices.json: %s has a bad aiClass" % name)
        newest = d.get("maxAndroid")
        if not isinstance(newest, (int, float)):
            problems.append("devices.json: %s has no numeric maxAndroid" % name)
            continue
        expected = "unsupported" if newest < 8 else "latest" if newest >= 13 and d.get("arm64") is True else "compatible"
        if d.get("tier") != expected:
            problems.append("devices.json: %s is %s but its data says %s" % (name, d.get("tier"), expected))
    return problems


def clean_link(ref):
    if re.match(r"^([a-z]+:|//|#)", ref):
        return ref
    name, mark, frag = ref.partition("#")
    if name == "index.html" or name.endswith("/index.html"):
        name = name[:-len("index.html")] or "./"
    elif name.endswith(".html"):
        name = name[:-len(".html")]
    return name + mark + frag


def page_url(path):
    name = clean_link(path)
    return SITE_URL + ("" if name == "./" else name)


def clean_links(text):
    return re.sub(r'\bhref="([^"]*)"', lambda m: 'href="%s"' % clean_link(m.group(1)), text)


MOVED = {"liftgammagain": "colorwheels", "splittone": "splittone", "exposure": "exposure", "highlightsshadows": "highlightshadow",
         "edgedetect": "edgedetect", "halftone": "halftone", "framerate": "timequant",
         "adjustmentlayer": "backdrop", "lightflare": "lensflare"}


def add_moved(files, effects, site):
    if site and "download.html" not in files and "index.html" in files:
        page = files["index.html"].decode()
        files["download.html"] = ('<!doctype html>\n%s<head><meta charset="utf-8"><meta http-equiv="refresh" content="0; url=./"><link rel="canonical" href="%s">'
                                  '<meta name="robots" content="noindex"><title>Download | AbsentMotion</title></head><body><p><a href="./">Download AbsentMotion</a></p></body></html>\n'
                                  % (re.search(r"<html[^>]*>", page).group(0), SITE_URL)).encode()
    pages = {e["id"]: e["page"] + ".html" for e in effects}
    for old, key in MOVED.items():
        new = pages[key]
        for path in [p for p in files if p == "effects/" + new or p.endswith("/effects/" + new)]:
            stub = path[:-len(new)] + old + ".html"
            if stub in files:
                continue
            page = files[path].decode()
            name = re.search(r"<h1>(.*?)</h1>", page).group(1)
            target = clean_link(new) if site else new
            files[stub] = ('<!doctype html>\n%s<head><meta charset="utf-8"><meta http-equiv="refresh" content="0; url=%s"><link rel="canonical" href="%s">'
                           '<meta name="robots" content="noindex"><title>%s | AbsentMotion</title></head><body><p><a href="%s">%s</a></p></body></html>\n'
                           % (re.search(r"<html[^>]*>", page).group(0), target, page_url(path) if site else new, name, target, name)).encode()


def page_key(files, key):
    if key in files:
        return key
    for candidate in (key + ".html", (key + "/" if key else "") + "index.html"):
        if candidate in files:
            return candidate
    return key


def check_links(files, target):
    problems = []
    ids = {}
    for path, data in files.items():
        if path.endswith(".html"):
            ids[path] = set(re.findall(r'\bid="([^"]+)"', data.decode()))
    for path, data in files.items():
        if not path.endswith(".html"):
            continue
        text = data.decode()
        for attr, ref in re.findall(r'\b(href|src)="([^"]*)"', text):
            if re.match(r"^(https://|mailto:)", ref):
                continue
            name, _, frag = ref.partition("#")
            if not name:
                if frag and frag not in ids[path]:
                    problems.append("%s: no anchor #%s" % (path, frag))
                continue
            resolved = (Path(path).parent / name)
            parts = []
            for part in resolved.parts:
                if part == "..":
                    if parts:
                        parts.pop()
                    else:
                        parts.append("..")
                elif part != ".":
                    parts.append(part)
            key = page_key(files, "/".join(parts))
            if key in files:
                if frag and key.endswith(".html") and frag not in ids[key]:
                    problems.append("%s: %s has no anchor #%s" % (path, key, frag))
                continue
            if target == "app" and key.startswith("../effects/thumb/") and (EFFECTS / "thumb" / key.split("/")[-1]).is_file():
                continue
            problems.append("%s: broken %s %s" % (path, attr, ref))
    return problems


def check_text(files):
    problems = []
    for path, data in files.items():
        if not path.endswith((".html", ".css", ".js", ".json")):
            continue
        text = data.decode()
        lower = text.lower()
        for word in OTHER_EDITORS:
            if path in ("roadmap.html", "index.html") and word in ("alight", "capcut"):
                continue
            if word in lower and not path.startswith("effects/thumb"):
                problems.append("%s: names another editor (%s)" % (path, word))
        if "<!--" in text:
            problems.append(path + ": HTML comment")
        if re.search(r"github\.io", lower):
            problems.append(path + ": a Pages address")
        if re.search(r"/(Users|home)/\w|@[a-z0-9-]+\.(com|net|org)\b", text):
            problems.append(path + ": a path or e-mail address")
        if OWNER in text.replace(REPO, "").lower():
            problems.append(path + ": the repository owner name outside the repository address")
    return problems


def supported_tags():
    return re.findall(r'^\s+\w+\("([A-Za-z-]+)", "[^"]+"\)', LANGUAGES_KT.read_text(), re.M)


def load_locales(problems):
    out = []
    supported = set(supported_tags()) - {"en"}
    if not HELP_DATA.is_dir():
        return out
    for path in sorted(HELP_DATA.glob("*.json")):
        tag = path.stem
        where = "site/data/help-translations/" + path.name
        if tag not in supported:
            problems.append("%s: %s is not an app language" % (where, tag))
            continue
        names = EFFECT_NAMES / (tag + ".json")
        if not names.is_file():
            problems.append("%s: shared/assets/effects/i18n/%s.json is missing" % (where, tag))
            continue
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
            names = json.loads(names.read_text(encoding="utf-8"))
        except ValueError as error:
            problems.append("%s: not valid JSON (%s)" % (where, error))
            continue
        if not isinstance(data, dict) or set(data) != {"pages", "effects", "chrome"} or not all(isinstance(data[k], dict) for k in data):
            problems.append("%s: needs exactly the objects pages, effects and chrome" % where)
            continue
        out.append(Locale(tag, data, names))
    return out


def outline(text):
    heads, blocks, fences, tables, items = [], [], 0, 0, 0
    inside = False
    for line in text.split("\n"):
        if line.startswith("```"):
            fences += 1
            inside = not inside
            continue
        if inside:
            continue
        match = re.match(r"^(#{2,4}) ", line)
        if match:
            heads.append(len(match.group(1)))
        match = re.match(r"^::: (\w+)\s*$", line)
        if match:
            blocks.append(match.group(1))
        elif line.strip() == ":::":
            blocks.append(":::")
        tables += line.startswith("|")
        items += bool(re.match(r"^\s*([-*]|\d+\.)\s+", line))
    return {
        "heading levels": heads, "blocks": blocks, "code fences": fences, "table lines": tables, "list items": items,
        "backticks": text.count("`"), "references": Counter(re.findall(r"\]\(([^)\s]+)\)", text)),
        "placeholders": Counter(re.findall(r"\{\{(?:keys:[^}]+|\w+)\}\}", text)),
    }


def unsafe(text, source=""):
    problems = []
    if len(re.findall(r"<[A-Za-z/!?]", text)) > len(re.findall(r"<[A-Za-z/!?]", source)):
        problems.append("raw HTML")
    if re.search("[‪-‮⁦-⁩]", text):
        problems.append("a bidirectional override character")
    if re.search(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]", text):
        problems.append("a control character")
    return problems


def compare(where, source, text):
    problems = []
    want, have = outline(source), outline(text)
    for key in want:
        if want[key] == have[key]:
            continue
        if isinstance(want[key], Counter):
            gone = sorted((want[key] - have[key]).elements())
            added = sorted((have[key] - want[key]).elements())
            problems.append("%s: %s differ from the English (missing %s; unexpected %s)" % (where, key, gone or "none", added or "none"))
        else:
            problems.append("%s: %s differ from the English (%s, expected %s)" % (where, key, have[key], want[key]))
    return problems + ["%s: %s" % (where, kind) for kind in unsafe(text, source)]


def one_line(where, value, source=""):
    if not isinstance(value, str) or not value.strip() or "\n" in value:
        return ["%s: must be one non-empty line" % where]
    return ["%s: %s" % (where, kind) for kind in unsafe(value, source)]


def validate_locale(locale, english):
    out = []
    where = "site/data/help-translations/%s.json" % locale.tag
    sources = english.pages
    for slug in sorted(set(sources) - set(locale.pages)):
        out.append("%s: no translation of page %s" % (where, slug))
    for slug in sorted(set(locale.pages) - set(sources)):
        out.append("%s: page %s does not exist in the app help" % (where, slug))
    for slug, page in sorted(locale.pages.items()):
        if slug not in sources:
            continue
        place = "%s: page %s" % (where, slug)
        source = sources[slug]
        if not isinstance(page, dict) or set(page) - {"title", "summary", "body"} or not {"title", "body"} <= set(page):
            out.append("%s: needs title, summary and body only" % place)
            continue
        out += one_line(place + " title", page["title"])
        if source.summary:
            out += one_line(place + " summary", page.get("summary"), source.summary)
            if isinstance(page.get("summary"), str):
                out += compare(place + " summary", source.summary, page["summary"])
        elif page.get("summary"):
            out.append("%s: has a summary but the English has none" % place)
        if not isinstance(page["body"], str) or not page["body"].strip():
            out.append("%s: empty body" % place)
        else:
            out += compare(place + " body", source.body, page["body"])
    wanted = {e["id"] for e in english.effects if (SITE / "effects" / (e["id"] + ".md")).is_file()}
    for key in sorted(wanted - set(locale.effect_md)):
        out.append("%s: no translation of effects/%s.md" % (where, key))
    for key in sorted(set(locale.effect_md) - wanted):
        out.append("%s: effects/%s.md does not exist" % (where, key))
    for key in sorted(wanted & set(locale.effect_md)):
        text = locale.effect_md[key]
        if not isinstance(text, str) or not text.strip():
            out.append("%s: effect %s is empty" % (where, key))
        else:
            out += compare("%s: effect %s" % (where, key), (SITE / "effects" / (key + ".md")).read_text(), text)
    for key in sorted(set(CHROME) - set(locale.chrome)):
        out.append("%s: no chrome label for %r" % (where, key))
    for key in sorted(set(locale.chrome) - set(CHROME)):
        out.append("%s: unknown chrome label %r" % (where, key))
    for key in CHROME:
        value = locale.chrome.get(key)
        if value is None:
            continue
        if key == ", ":
            if not isinstance(value, str) or not value or "\n" in value:
                out.append("%s: chrome label ', ' must be a non-empty separator" % where)
            continue
        out += one_line("%s: chrome label %r" % (where, key), value, key)
        if isinstance(value, str) and Counter(re.findall(r"\{\w+\}", value)) != Counter(re.findall(r"\{\w+\}", key)):
            out.append("%s: chrome label %r must keep the placeholders %s" % (where, key, re.findall(r"\{\w+\}", key)))
    return out + validate_names(locale, english, "shared/assets/effects/i18n/%s.json" % locale.tag)


def validate_names(locale, english, where):
    out = []
    for key in sorted({k for k, _ in CATEGORIES} - set(locale.categories)):
        out.append("%s: no category %s" % (where, key))
    for e in english.effects:
        text = locale.fx.get(e["id"])
        if not isinstance(text, dict) or not text.get("name") or not text.get("description"):
            out.append("%s: effect %s has no name or description" % (where, e["id"]))
            continue
        for p in e["params"]:
            translated = (text.get("params") or {}).get(p["id"]) or {}
            if not translated.get("label"):
                out.append("%s: effect %s setting %s has no label" % (where, e["id"], p["id"]))
            if p["type"] == "choice" and len(translated.get("options") or []) != len(p["options"]):
                out.append("%s: effect %s setting %s needs %d options" % (where, e["id"], p["id"], len(p["options"])))
        for preset in e.get("presets") or []:
            if not (text.get("presets") or {}).get(slugify(preset["name"])):
                out.append("%s: effect %s has no name for the preset %s" % (where, e["id"], preset["name"]))
    return out


def normal(path):
    parts = []
    for part in path.parts:
        if part == "..":
            if parts:
                parts.pop()
        elif part != ".":
            parts.append(part)
    return "/".join(parts)


def check_navigation(files, tag, english_paths):
    prefix = tag + "/"
    mine = {p[len(prefix):] for p in files if p.startswith(prefix)}
    problems = ["%s: missing %s" % (tag, p) for p in sorted(english_paths - mine)]
    problems += ["%s: unexpected %s" % (tag, p) for p in sorted(mine - english_paths)]
    seen, queue = set(), ["index.html"]
    while queue:
        current = queue.pop()
        if current in seen or prefix + current not in files:
            continue
        seen.add(current)
        for ref in re.findall(r'\bhref="([^"#]*)', files[prefix + current].decode()):
            if ref and not re.match(r"^(https://|mailto:)", ref):
                queue.append(normal(Path(current).parent / ref))
    return problems + ["%s: %s cannot be reached from the contents page" % (tag, p) for p in sorted(english_paths - seen)]


def check_app_html(files):
    problems = []
    for path, data in files.items():
        if not path.endswith(".html"):
            continue
        text = data.decode()
        if re.search(r"<(script|iframe|object|embed|form|base)\b|\son[a-z]+\s*=|javascript:|http://", text, re.I):
            problems.append(path + ": script, active content or an unsafe address")
        if not re.search(r"<html lang=\"[A-Za-z-]+\"", text):
            problems.append(path + ": no lang attribute")
    return problems


def write(files, out):
    if out.exists():
        shutil.rmtree(out)
    for path, data in files.items():
        target = out / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data)


def disk_files(folder):
    return {str(p.relative_to(folder)): p.read_bytes() for p in sorted(folder.rglob("*")) if p.is_file()} if folder.is_dir() else {}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--check", action="store_true", help="exit 1, changing nothing, if the in-app help is out of date or a link, a device entry or a rule is broken")
    parser.add_argument("--chrome-keys", action="store_true", help="print the English interface labels each help translation must translate, as JSON")
    args = parser.parse_args()
    if args.chrome_keys:
        print(json.dumps({key: key for key in CHROME}, ensure_ascii=False, indent=2))
        return 0
    site, app = Site("site"), Site("app")
    site_files, app_files = site.build(), app.build()
    problems = site.errors + app.errors + validate_devices(site.devices)
    english_paths = {p for p in app_files if p.endswith(".html")}
    for locale in load_locales(problems):
        found = validate_locale(locale, app)
        problems += found
        if found:
            continue
        built = Site("app", locale, app)
        app_files.update(built.build())
        problems += built.errors + check_navigation(app_files, locale.tag, english_paths)
        if built.rtl:
            app_files["assets/rtl.css"] = RTL_CSS.encode()
    add_moved(site_files, site.effects, True)
    add_moved(app_files, app.effects, False)
    problems += check_links(site_files, "site") + check_links(app_files, "app")
    problems += check_text(site_files) + check_text(app_files) + check_app_html(app_files)
    if args.check:
        have = disk_files(HELP)
        for path in sorted(set(have) | set(app_files)):
            if have.get(path) != app_files.get(path):
                problems.append("shared/assets/help/%s is out of date: run python3 tools/site_build.py" % path)
        node = shutil.which("node")
        test = ROOT / "tools/site_test.js"
        if node and test.is_file():
            run = subprocess.run([node, str(test)], capture_output=True, text=True)
            if run.returncode:
                problems.append("tools/site_test.js failed:\n" + (run.stdout + run.stderr).strip())
        elif test.is_file() and os.environ.get("CI"):
            problems.append("node is not installed, so tools/site_test.js did not run")
        helptest = subprocess.run([sys.executable, "-I", str(ROOT / "tools/site_help_test.py")], capture_output=True, text=True)
        if helptest.returncode:
            problems.append("tools/site_help_test.py failed:\n" + (helptest.stdout + helptest.stderr).strip()[-3000:])
        for line in problems[:60]:
            print(line, file=sys.stderr)
        print("site_build: %d problem(s); %d site files, %d help files" % (len(problems), len(site_files), len(app_files)))
        return 1 if problems else 0
    if problems:
        for line in problems[:60]:
            print(line, file=sys.stderr)
        print("site_build: %d problem(s); nothing written" % len(problems), file=sys.stderr)
        return 1
    write(site_files, OUT)
    write(app_files, HELP)
    print("site_build: %d site files in build/site, %d help files in shared/assets/help (%d languages)" % (len(site_files), len(app_files), len({p.split("/")[0] for p in app_files if re.match(r"^[a-z]{2,3}(-[A-Z]{2})?/", p)})))
    return 0


if __name__ == "__main__":
    sys.exit(main())
