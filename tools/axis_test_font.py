#!/usr/bin/env python3
import math
import sys
from fontTools.fontBuilder import FontBuilder
from fontTools.pens.ttGlyphPen import TTGlyphPen
from fontTools.ttLib.tables.TupleVariation import TupleVariation

ROWS = {
    'A': '.###.|#...#|#...#|#####|#...#|#...#|#...#',
    'B': '####.|#...#|#...#|####.|#...#|#...#|####.',
    'C': '.###.|#...#|#....|#....|#....|#...#|.###.',
    'D': '####.|#...#|#...#|#...#|#...#|#...#|####.',
    'E': '#####|#....|#....|####.|#....|#....|#####',
    'F': '#####|#....|#....|####.|#....|#....|#....',
    'G': '.###.|#...#|#....|#.###|#...#|#...#|.###.',
    'H': '#...#|#...#|#...#|#####|#...#|#...#|#...#',
    'I': '.###.|..#..|..#..|..#..|..#..|..#..|.###.',
    'J': '..###|...#.|...#.|...#.|#..#.|#..#.|.##..',
    'K': '#...#|#..#.|#.#..|##...|#.#..|#..#.|#...#',
    'L': '#....|#....|#....|#....|#....|#....|#####',
    'M': '#...#|##.##|#.#.#|#.#.#|#...#|#...#|#...#',
    'N': '#...#|#...#|##..#|#.#.#|#..##|#...#|#...#',
    'O': '.###.|#...#|#...#|#...#|#...#|#...#|.###.',
    'P': '####.|#...#|#...#|####.|#....|#....|#....',
    'Q': '.###.|#...#|#...#|#...#|#.#.#|#..#.|.##.#',
    'R': '####.|#...#|#...#|####.|#.#..|#..#.|#...#',
    'S': '.####|#....|#....|.###.|....#|....#|####.',
    'T': '#####|..#..|..#..|..#..|..#..|..#..|..#..',
    'U': '#...#|#...#|#...#|#...#|#...#|#...#|.###.',
    'V': '#...#|#...#|#...#|#...#|#...#|.#.#.|..#..',
    'W': '#...#|#...#|#...#|#.#.#|#.#.#|#.#.#|.#.#.',
    'X': '#...#|#...#|.#.#.|..#..|.#.#.|#...#|#...#',
    'Y': '#...#|#...#|.#.#.|..#..|..#..|..#..|..#..',
    'Z': '#####|....#|...#.|..#..|.#...|#....|#####',
}
CELL = 100
ADVANCE = 600
SIZES = {100: 40, 400: 80, 900: 112}


def squares(rows):
    for r, line in enumerate(rows.split('|')):
        for c, ch in enumerate(line):
            if ch == '#':
                yield c * CELL + CELL / 2, (6 - r) * CELL + CELL / 2, r


def corners(cx, cy, half):
    return [(cx - half, cy - half), (cx - half, cy + half), (cx + half, cy + half), (cx + half, cy - half)]


def build(out):
    names = ['.notdef', 'space'] + list(ROWS)
    fb = FontBuilder(1000, isTTF=True)
    fb.setupGlyphOrder(names)
    cmap = {32: 'space'}
    for ch in ROWS:
        cmap[ord(ch)] = ch
        cmap[ord(ch.lower())] = ch
    fb.setupCharacterMap(cmap)
    glyphs, variations, points = {}, {}, {}
    half = SIZES[400] / 2
    for name in names:
        pen = TTGlyphPen(None)
        cells = list(squares(ROWS[name])) if name in ROWS else []
        for cx, cy, _ in cells:
            p = corners(cx, cy, half)
            pen.moveTo(p[0])
            for q in p[1:]:
                pen.lineTo(q)
            pen.closePath()
        glyphs[name] = pen.glyph()
        points[name] = cells
    fb.setupGlyf(glyphs)
    fb.setupHorizontalMetrics({n: (ADVANCE if n != '.notdef' else 500, 0) for n in names})
    fb.setupHorizontalHeader(ascent=800, descent=-200)
    fb.setupNameTable({'familyName': 'AM Axis Test', 'styleName': 'Regular'})
    fb.setupOS2(sTypoAscender=800, sTypoDescender=-200, usWinAscent=800, usWinDescent=200, usWeightClass=400)
    fb.setupPost()
    fb.setupFvar([('wght', 100, 400, 900, 'Weight'), ('wdth', 50, 100, 150, 'Width'), ('slnt', -15, 0, 0, 'Slant'), ('WAVE', 0, 0, 100, 'Wave')], [])
    slant = math.tan(math.radians(15))
    for name in names:
        cells = points[name]
        def deltas(move, advance=0):
            d = []
            for cx, cy, row in cells:
                for x, y in corners(cx, cy, half):
                    d.append(move(cx, cy, x, y, row))
            return d + [(0, 0), (advance, 0), (0, 0), (0, 0)]
        def grow(size):
            g = (size - SIZES[400]) / 2
            return lambda cx, cy, x, y, row: (round(g if x > cx else -g), round(g if y > cy else -g))
        tuples = [
            TupleVariation({'wght': (-1, -1, 0)}, deltas(grow(SIZES[100]))),
            TupleVariation({'wght': (0, 1, 1)}, deltas(grow(SIZES[900]))),
            TupleVariation({'wdth': (-1, -1, 0)}, deltas(lambda cx, cy, x, y, row: (round(-x * 0.5), 0), -ADVANCE // 2)),
            TupleVariation({'wdth': (0, 1, 1)}, deltas(lambda cx, cy, x, y, row: (round(x * 0.5), 0), ADVANCE // 2)),
            TupleVariation({'slnt': (-1, -1, 0)}, deltas(lambda cx, cy, x, y, row: (round(y * slant), 0))),
            TupleVariation({'WAVE': (0, 1, 1)}, deltas(lambda cx, cy, x, y, row: (round(45 * math.sin(row * 1.3)), 0))),
        ]
        variations[name] = tuples if cells else []
    fb.setupGvar(variations)
    fb.save(out)


if __name__ == '__main__':
    build(sys.argv[1])
