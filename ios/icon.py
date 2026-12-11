import os
import sys
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "tools", "icon"))
import make_icon as m

SIZE = 1024
VIEW = 84.0
DARK = "#1C1C1E"
OUT = os.path.join(HERE, "App", "AbsentMotion", "Assets.xcassets", "AppIcon.appiconset")


def glyph():
    big = SIZE + 2 * round(SIZE * (108 / VIEW - 1) / 2)
    o = (big - SIZE) // 2
    bg, fg = m.BG, m.FG
    m.SUPER, m.BG, m.FG = 4, "#000000", "#FFFFFF"
    try:
        return m.raster(big, rounded=False).convert("L").crop((o, o, o + SIZE, o + SIZE))
    finally:
        m.BG, m.FG = bg, fg


def main():
    mask = glyph()
    light = Image.new("RGB", (SIZE, SIZE), m.BG)
    light.paste(m.FG, mask=mask)
    dark = Image.new("RGB", (SIZE, SIZE), DARK)
    dark.paste(m.BG, mask=mask)
    tinted = Image.new("RGBA", (SIZE, SIZE), (255, 255, 255, 0))
    tinted.putalpha(mask)
    for name, im in (("icon-1024.png", light), ("icon-1024-dark.png", dark), ("icon-1024-tinted.png", tinted)):
        im.save(os.path.join(OUT, name), optimize=True)
    print(OUT)


if __name__ == "__main__":
    main()
