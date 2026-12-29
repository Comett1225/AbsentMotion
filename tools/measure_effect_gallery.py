#!/usr/bin/env python3
import argparse
import json
import re
import statistics
import subprocess
import sys
import threading
import time
from pathlib import Path

THRESHOLDS = {
    "low": {"rss_mb": 64.0, "p95_ms": 34.0, "jank_percent": 15.0},
    "normal": {"rss_mb": 128.0, "p95_ms": 34.0, "jank_percent": 15.0},
}
PHASES = [
    ("baseline", "Open AbsentMotion and stay on the Home screen."),
    ("effects", "Open the Effects browser and wait until the category tiles are visible."),
    ("pack_preview", "Open the AE pack (463 effects) or all official packs (1044 effects) and let the import preview list appear. Scroll it up and down."),
    ("install", "Press Add and wait until the effects are installed and the dialog closes."),
    ("gallery_scroll", "Open a category with added effects and scroll the effect grid quickly for a few seconds."),
]


class Adb:
    def __init__(self, serial):
        self.base = ["adb"] + (["-s", serial] if serial else [])

    def run(self, *args, check=False, timeout=30):
        proc = subprocess.run(self.base + list(args), capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=timeout)
        if check and proc.returncode != 0:
            raise RuntimeError("adb failed: " + " ".join(args) + "\n" + proc.stderr)
        return proc.stdout

    def shell(self, *args, timeout=30):
        return self.run("shell", *args, timeout=timeout)


def find_pid(adb, package):
    out = adb.shell("pidof", package).strip()
    if out:
        return int(out.split()[0])
    out = adb.shell("dumpsys", "meminfo", package)
    match = re.search(r"pid[:\s]+(\d+)", out, re.I)
    return int(match.group(1)) if match else None


def read_memory_mb(adb, package, pid):
    if pid is None:
        pid = find_pid(adb, package)
        if pid is None:
            return None
    out = adb.shell("dumpsys", "meminfo", str(pid))
    for label in ("TOTAL RSS", "TOTAL PSS", "TOTAL"):
        match = re.search(label + r":\s+(\d+)\s*(?:K|kB)?", out)
        if match:
            return int(match.group(1)) / 1024.0
    out = adb.shell("cat", "/proc/%d/status" % pid)
    match = re.search(r"VmRSS:\s+(\d+)\s*kB", out)
    if match:
        return int(match.group(1)) / 1024.0
    return None


def reset_frames(adb, package):
    adb.shell("dumpsys", "gfxinfo", package, "reset")


def parse_frames(adb, package):
    out = adb.shell("dumpsys", "gfxinfo", package, "framestats")
    jank = None
    match = re.search(r"Janky frames:\s*(\d+)\s*\(([\d.]+)%\)", out)
    if match:
        jank = float(match.group(2))
    frames = []
    section = False
    header = None
    for line in out.splitlines():
        if line.startswith("---PROFILEDATA---"):
            section = not section
            header = None
            continue
        if not section:
            continue
        parts = line.strip().split(",")
        if header is None:
            header = parts
            continue
        if len(parts) < 2 or not parts[0].strip().lstrip("-").isdigit():
            continue
        try:
            intended = int(parts[1])
            index = header.index("FrameCompleted") if "FrameCompleted" in header else len(parts) - 1
            done = int(parts[index])
        except (ValueError, IndexError):
            continue
        if done > intended:
            frames.append((done - intended) / 1_000_000.0)
    stats = {"jank_percent": jank}
    if frames:
        frames.sort()
        stats["frames"] = len(frames)
        stats["p50_ms"] = round(statistics.median(frames), 2)
        stats["p90_ms"] = round(frames[int(len(frames) * 0.90) - 1], 2)
        stats["p95_ms"] = round(frames[int(len(frames) * 0.95) - 1], 2)
        stats["p99_ms"] = round(frames[int(len(frames) * 0.99) - 1], 2)
    return stats


def sample_phase(adb, package, seconds, interval):
    readings = []
    end = time.monotonic() + seconds
    pid = find_pid(adb, package)
    while time.monotonic() < end:
        value = read_memory_mb(adb, package, pid)
        if value is not None:
            readings.append(value)
        time.sleep(interval)
    return readings


def main():
    parser = argparse.ArgumentParser(description="Measure effect gallery RSS and frame times (see docs/EFFECT_MEMORY.md)")
    parser.add_argument("--serial", default="", help="adb device serial (optional)")
    parser.add_argument("--package", default="app.absentmotion", help="application id")
    parser.add_argument("--profile", choices=["low", "normal"], default="low", help="profile selected in the app settings for this run")
    parser.add_argument("--seconds", type=float, default=15.0, help="measurement seconds per phase")
    parser.add_argument("--interval", type=float, default=0.5, help="RSS sampling interval")
    parser.add_argument("--out", default="build/effect-memory-report.json", help="report path")
    parser.add_argument("--no-wait", action="store_true", help="do not wait for Enter before each phase")
    args = parser.parse_args()

    adb = Adb(args.serial)
    devices = adb.run("devices")
    if "\tdevice" not in devices:
        sys.exit("no adb device found:\n" + devices)
    model = adb.shell("getprop", "ro.product.model").strip()
    ram = adb.shell("cat", "/proc/meminfo")
    match = re.search(r"MemTotal:\s+(\d+)\s*kB", ram)
    ram_mb = int(match.group(1)) // 1024 if match else 0
    print("device: %s, reported RAM: %s MB, package: %s, profile: %s" % (model, ram_mb or "?", args.package, args.profile))

    report = {"device": model, "ram_mb": ram_mb, "package": args.package, "profile": args.profile, "phases": {}}
    baseline = None
    for name, instruction in PHASES:
        print("\n[%s] %s" % (name, instruction))
        if not args.no_wait:
            input("Press Enter when the step is ready...")
        pid = find_pid(adb, args.package)
        reset_frames(adb, args.package)
        readings = sample_phase(adb, args.package, args.seconds, args.interval)
        stats = parse_frames(adb, args.package)
        peak = max(readings) if readings else None
        average = round(statistics.mean(readings), 2) if readings else None
        if name == "baseline":
            baseline = peak
        growth = round(peak - baseline, 2) if peak is not None and baseline is not None else None
        report["phases"][name] = {"peak_mb": round(peak, 2) if peak is not None else None,
                                  "average_mb": average, "growth_mb": growth, "frames": stats}
        print("  RSS peak: %s MB (avg %s, growth %s) | p95: %s ms, p99: %s ms, jank: %s%%" % (
            report["phases"][name]["peak_mb"], average, growth,
            stats.get("p95_ms", "?"), stats.get("p99_ms", "?"), stats.get("jank_percent", "?")))

    limits = THRESHOLDS[args.profile]
    failures = []
    for name, data in report["phases"].items():
        if name == "baseline":
            continue
        growth = data["growth_mb"]
        if growth is not None and growth > limits["rss_mb"]:
            failures.append("%s: RSS grew by %.1f MB (limit %.0f MB)" % (name, growth, limits["rss_mb"]))
        frames = data["frames"]
        if frames.get("p95_ms") is not None and frames["p95_ms"] > limits["p95_ms"]:
            failures.append("%s: p95 frame time %.1f ms (limit %.0f ms)" % (name, frames["p95_ms"], limits["p95_ms"]))
        if frames.get("jank_percent") is not None and frames["jank_percent"] > limits["jank_percent"]:
            failures.append("%s: janky frames %.1f%% (limit %.0f%%)" % (name, frames["jank_percent"], limits["jank_percent"]))
    report["thresholds"] = limits
    report["failures"] = failures
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(report, indent=2), encoding="utf-8")
    print("\nreport: %s" % out)
    if failures:
        print("FAIL:")
        for failure in failures:
            print("  " + failure)
        return 1
    print("PASS: profile %s stayed within the expected memory and frame time thresholds" % args.profile)
    return 0


if __name__ == "__main__":
    sys.exit(main())
