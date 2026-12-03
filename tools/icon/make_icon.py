#!/usr/bin/env python3
import math, os, sys

BG = "#FF5A36"
FG = "#FFFFFF"
C = 54.0
R = 24.0
SW = 7.0
HEAD = -30.0
DASHES = [130.0, 60.0, 24.0, 0.0]
GAP = 26.0
CORE = 7.0
RADIUS = 0.22
SUPER = 8

def polar(a, r=R):
    return C + r * math.cos(math.radians(a)), C + r * math.sin(math.radians(a))

def dashes():
    out, end = [], HEAD
    for length in DASHES:
        out.append((end - length, end))
        end = end - length - GAP
    return out

def f(v):
    return ("%.3f" % v).rstrip("0").rstrip(".")

def arc_path(a0, a1):
    (x0, y0), (x1, y1) = polar(a0), polar(a1)
    large = 1 if (a1 - a0) > 180 else 0
    return "M%s,%s A%s,%s 0 %d 1 %s,%s" % (f(x0), f(y0), f(R), f(R), large, f(x1), f(y1))

def shapes():
    items = []
    for a0, a1 in dashes():
        if a1 - a0 < 0.01:
            x, y = polar(a0)
            items.append(("dot", x, y, SW / 2))
        else:
            items.append(("arc", arc_path(a0, a1)))
    items.append(("dot", C, C, CORE))
    return items

def circle_path(cx, cy, r):
    return "M%s,%s a%s,%s 0 1 0 %s,0 a%s,%s 0 1 0 %s,0 z" % (f(cx - r), f(cy), f(r), f(r), f(2 * r), f(r), f(r), f(-2 * r))

def svg_marks():
    out = []
    for it in shapes():
        if it[0] == "arc":
            out.append('<path d="%s" fill="none" stroke="%s" stroke-width="%s" stroke-linecap="round"/>' % (it[1], FG, f(SW)))
        else:
            out.append('<circle cx="%s" cy="%s" r="%s" fill="%s"/>' % (f(it[1]), f(it[2]), f(it[3]), FG))
    return "\n  ".join(out)

def write_svg(path):
    with open(path, "w") as fh:
        fh.write('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108" width="108" height="108">\n'
                 '  <rect width="108" height="108" fill="%s"/>\n  %s\n</svg>\n' % (BG, svg_marks()))

def write_android(root):
    d = os.path.join(root, "android/src/main/res/drawable")
    lines = ['<?xml version="1.0" encoding="utf-8"?>',
             '<vector xmlns:android="http://schemas.android.com/apk/res/android"',
             '    android:width="108dp" android:height="108dp"',
             '    android:viewportWidth="108" android:viewportHeight="108">']
    for it in shapes():
        if it[0] == "arc":
            lines.append('    <path android:pathData="%s" android:strokeColor="%s" android:strokeWidth="%s" android:strokeLineCap="round" />'
                         % (it[1], "#FF" + FG[1:], f(SW)))
        else:
            lines.append('    <path android:fillColor="%s" android:pathData="%s" />' % ("#FF" + FG[1:], circle_path(it[1], it[2], it[3])))
    lines.append('</vector>')
    with open(os.path.join(d, "ic_launcher_foreground.xml"), "w") as fh:
        fh.write("\n".join(lines) + "\n")
    with open(os.path.join(d, "ic_launcher_background.xml"), "w") as fh:
        fh.write('<?xml version="1.0" encoding="utf-8"?>\n'
                 '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
                 '    android:width="108dp" android:height="108dp"\n'
                 '    android:viewportWidth="108" android:viewportHeight="108">\n'
                 '    <path android:fillColor="%s" android:pathData="M0,0h108v108h-108z" />\n'
                 '</vector>\n' % ("#FF" + BG[1:]))

def rgba(hex_color):
    return tuple(int(hex_color[i:i + 2], 16) for i in (1, 3, 5)) + (255,)

def raster(size, rounded=True):
    from PIL import Image, ImageDraw
    n = size * SUPER
    k = n / 108.0
    im = Image.new("RGBA", (n, n), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    if rounded:
        d.rounded_rectangle((0, 0, n - 1, n - 1), radius=RADIUS * n, fill=rgba(BG))
    else:
        d.rectangle((0, 0, n - 1, n - 1), fill=rgba(BG))
    white = rgba(FG)
    def disc(x, y, r):
        d.ellipse(((x - r) * k, (y - r) * k, (x + r) * k, (y + r) * k), fill=white)
    for a0, a1 in dashes():
        if a1 - a0 >= 0.01:
            outer = (R + SW / 2) * k
            d.arc((C * k - outer, C * k - outer, C * k + outer, C * k + outer), a0, a1, fill=white, width=round(SW * k))
            disc(*polar(a1), SW / 2)
        disc(*polar(a0), SW / 2)
    disc(C, C, CORE)
    return im.convert("RGBa").resize((size, size), Image.BOX).convert("RGBA")

def png_bytes(im):
    import io
    out = io.BytesIO()
    im.save(out, "PNG", optimize=True)
    return out.getvalue()

def write_ico(path, sizes):
    import struct
    blobs = [png_bytes(raster(s)) for s in sizes]
    head = struct.pack("<HHH", 0, 1, len(sizes))
    offset = 6 + 16 * len(sizes)
    entries = b""
    for s, blob in zip(sizes, blobs):
        entries += struct.pack("<BBBBHHII", s % 256, s % 256, 0, 0, 1, 32, len(blob), offset)
        offset += len(blob)
    with open(path, "wb") as fh:
        fh.write(head + entries + b"".join(blobs))

def write_png(path, size, rounded=True):
    with open(path, "wb") as fh:
        fh.write(png_bytes(raster(size, rounded)))

def write_rasters(root):
    write_ico(os.path.join(root, "windows/AbsentMotion.ico"), [16, 20, 24, 32, 40, 48, 64, 128, 256])
    write_ico(os.path.join(root, "site/assets/favicon.ico"), [16, 32, 48])
    write_png(os.path.join(root, "docs/logo.png"), 512)
    write_png(os.path.join(root, "fastlane/metadata/android/en-US/images/icon.png"), 512)
    write_png(os.path.join(root, "site/assets/logo.png"), 192)
    write_png(os.path.join(root, "site/assets/icon-192.png"), 192)
    write_png(os.path.join(root, "site/assets/apple-touch-icon.png"), 180, rounded=False)

if __name__ == "__main__":
    root = os.getcwd()
    here = os.path.join(root, "tools/icon")
    write_svg(os.path.join(here, "mark.svg"))
    write_android(root)
    write_rasters(root)
    print("ok")
