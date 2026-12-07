from pathlib import Path

import numpy as np
from PIL import Image


SIZE = 1024
AXIS = (np.arange(SIZE, dtype=np.float32) + 0.5) / SIZE
X, Y = np.meshgrid(AXIS, AXIS)
TAU = 2 * np.pi


def noise(rng, columns, rows=None, x=X, y=Y):
    rows = columns if rows is None else rows
    grid = rng.uniform(-1, 1, (rows, columns)).astype(np.float32)
    u, v = x * columns, y * rows
    i, j = np.floor(u).astype(np.int32), np.floor(v).astype(np.int32)
    u, v = u - i, v - j
    u, v = u * u * (3 - 2 * u), v * v * (3 - 2 * v)
    top = grid[j % rows, i % columns] * (1 - u) + grid[j % rows, (i + 1) % columns] * u
    bottom = grid[(j + 1) % rows, i % columns] * (1 - u) + grid[(j + 1) % rows, (i + 1) % columns] * u
    return top * (1 - v) + bottom * v


def cells(rng, count, x, y, jitter):
    seeds = rng.uniform(-jitter, jitter, (2, count, count)).astype(np.float32)
    u, v = x * count, y * count
    i, j = np.floor(u).astype(np.int32), np.floor(v).astype(np.int32)
    nearest = np.full(X.shape, np.inf)
    next_nearest = nearest.copy()
    for dy in range(-2, 3):
        for dx in range(-2, 3):
            sx, sy = i + dx, j + dy
            mx, my = seeds[:, sy % count, sx % count]
            distance = (u - sx - 0.5 - mx) ** 2 + (v - sy - 0.5 - my) ** 2
            next_nearest = np.minimum(next_nearest, np.maximum(nearest, distance))
            nearest = np.minimum(nearest, distance)
    return np.sqrt(nearest), np.sqrt(next_nearest) - np.sqrt(nearest)


def canvas(rng):
    x = X + 0.009 * noise(rng, 8, 9) + 0.007 * noise(rng, 24, 28) + 0.0033 * noise(rng, 72, 55)
    y = Y + 0.009 * noise(rng, 8, 11) + 0.006 * noise(rng, 18, 26) + 0.0028 * noise(rng, 64, 48)
    warp = np.cos(TAU * 50 * x)
    weft = np.cos(TAU * 60 * y)
    warp_thread = (0.5 + 0.5 * np.cos(TAU * 100 * x)) ** 2
    weft_thread = (0.5 + 0.5 * np.cos(TAU * 120 * y)) ** 2
    weave = 0.5 + 0.5 * np.tanh(1.7 * warp * weft)
    fibers = 0.105 * weave * warp_thread + (0.16 - 0.085 * weave) * weft_thread
    thickness = 1 + 0.19 * noise(rng, 12, 18) + 0.34 * noise(rng, 45, 59, x, y)
    return thickness * fibers + 0.061 * noise(rng, 165, 155) + 0.068 * noise(rng, 29, 32)


def leather(rng):
    x = X + 0.039 * noise(rng, 11) + 0.013 * noise(rng, 32) + 0.004 * noise(rng, 63)
    y = Y + 0.033 * noise(rng, 12) + 0.014 * noise(rng, 28) + 0.004 * noise(rng, 60)
    radius, edge = cells(rng, 29, x, y, 0.47)
    width = 5.0 + 3.2 * noise(rng, 33)
    folds = np.tanh(edge * width)
    grain = noise(rng, 59, 70, x, y) + 0.49 * noise(rng, 141, 156, x, y)
    return (0.11 + 0.10 * noise(rng, 24)) * folds - 0.065 * radius + 0.147 * grain + 0.075 * noise(rng, 39)


def earth(rng):
    x = X + 0.031 * noise(rng, 10) + 0.010 * noise(rng, 29) + 0.003 * noise(rng, 66)
    y = Y + 0.037 * noise(rng, 9) + 0.011 * noise(rng, 25) + 0.003 * noise(rng, 60)
    radius, edge = cells(rng, 9, x, y, 0.44)
    width = 0.067 + 0.036 * noise(rng, 17)
    cracked = 0.19 * np.tanh(edge / width) + 0.22 * np.tanh(edge * 2.9)
    flaking = 0.047 * np.exp(-((edge - width * 1.8) / width) ** 2) * noise(rng, 26)
    crust = 0.095 * noise(rng, 28) + 0.086 * noise(rng, 67) + 0.077 * noise(rng, 155)
    return cracked - 0.065 * radius + flaking + crust


def plaster(rng):
    x = X + 0.03 * noise(rng, 12)
    y = Y + 0.02 * noise(rng, 9)
    ridges = np.abs(noise(rng, 25, 30, x, y) + 0.35 * noise(rng, 45, 50, x, y))
    pits = np.maximum(noise(rng, 36, 46, x, y) + 0.26 * noise(rng, 57) - 0.72, 0) ** 1.25
    trowel = noise(rng, 43, 69, x, y)
    return 0.16 * noise(rng, 9) - 0.17 * ridges - 0.44 * pits + 0.09 * trowel + 0.046 * noise(rng, 145)


def wood(rng):
    board_edges = np.array([0, 0.105, 0.247, 0.361, 0.515, 0.658, 0.765, 0.893])
    edges = X + 0.001 * noise(rng, 13, 24)
    distance = np.min(np.abs((edges[..., None] - board_edges + 0.5) % 1 - 0.5), axis=-1)
    joints = -0.255 * np.exp(-((distance / 0.0028) ** 2))
    dx, dy = (X - 0.595 + 0.5) % 1 - 0.5, (Y - 0.37 + 0.5) % 1 - 0.5
    r = np.hypot(dx, dy * 0.31)
    knot = np.exp(-((r / 0.035) ** 2))
    distortion = 0.021 * np.tanh(dx * 100) * knot
    x = X + distortion + 0.006 * noise(rng, 19, 11) + 0.002 * noise(rng, 54, 17)
    grain = 0.09 * noise(rng, 65, 9, x, Y) + 0.068 * noise(rng, 162, 23, x, Y)
    roughness = 0.052 * noise(rng, 113, 50, x, Y) + 0.029 * noise(rng, 195, 125)
    rings = 0.055 * np.cos(590 * (r + 0.0017 * noise(rng, 28))) * knot - 0.15 * knot ** 9
    return joints + rings + grain + roughness


def stucco(rng):
    u, v = np.abs((2 * X + 0.5) % 1 - 0.5), np.abs((2 * Y + 0.5) % 1 - 0.5)
    axis = np.minimum(u, v)
    reach = np.maximum(u, v)
    seam = np.exp(-((axis / 0.0034) ** 2)) * np.clip((reach - 0.064) * 180, 0, 1)
    joint = np.exp(-(((reach - 0.064) / 0.0034) ** 2))
    chips = np.maximum(noise(rng, 225, 270) + 0.4 * noise(rng, 335), 0)
    return 0.067 * chips + 0.02 * noise(rng, 86) - 0.08 * seam - 0.15 * joint


def main():
    output = Path(__file__).resolve().parents[1] / "shared/assets/effects"
    for seed, texture in enumerate((canvas, leather, earth, plaster, wood, stucco), 2):
        height = texture(np.random.default_rng(seed))
        height = np.clip(0.5 + height - np.median(height), 0, 1)
        pixels = np.rint(height * 255).astype(np.uint8)
        Image.fromarray(pixels).save(output / f"bumpmap2-{texture.__name__}.png", optimize=True)


if __name__ == "__main__":
    main()
