import json
import math
import time
from pathlib import Path

from .core import REGISTRY, ToolError, s_array, s_int, s_string

BENCH_DIR = ("build", "mcp", "work", "bench")
CASE_SPECS = (
    ("hair_strands_dark", "hair", 128, 128, 0.9),
    ("hair_strands_light", "hair", 128, 128, 0.35),
    ("hair_flyaways", "hair", 128, 128, 0.6),
    ("hair_backlight", "hair", 128, 128, 0.5),
    ("fur_dense_edge", "fur", 128, 128, 0.8),
    ("fur_soft_contour", "fur", 128, 128, 0.55),
    ("fur_low_contrast", "fur", 128, 128, 0.22),
    ("fur_wispy_tail", "fur", 128, 128, 0.65),
    ("glass_translucent", "translucent", 128, 128, 0.45),
    ("veil_sheer_fabric", "translucent", 128, 128, 0.35),
    ("smoke_gradient", "translucent", 128, 128, 0.5),
    ("glass_bottle_rim", "translucent", 128, 128, 0.7),
    ("low_contrast_circle", "low_contrast", 128, 128, 0.18),
    ("low_contrast_profile", "low_contrast", 128, 128, 0.15),
    ("low_contrast_hair", "low_contrast", 128, 128, 0.2),
    ("low_contrast_foliage", "low_contrast", 128, 128, 0.25),
    ("fine_mesh_holes", "holes", 128, 128, 0.85),
    ("fine_lace_pattern", "holes", 128, 128, 0.75),
    ("fine_bicycle_spokes", "holes", 128, 128, 0.9),
    ("fine_tree_branches", "holes", 128, 128, 0.7),
    ("hard_rect_rotated", "edge", 128, 128, 0.95),
    ("hard_circle_aa", "edge", 128, 128, 0.9),
    ("soft_portrait_oval", "edge", 128, 128, 0.65),
    ("mixed_strand_and_edge", "hair", 128, 128, 0.75),
)
VIDEO_SPECS = (
    ("cam_pan_portrait", 12, 96, 96, 0.8),
    ("moving_subject_hair", 12, 96, 96, 0.9),
    ("hand_wave_fast", 12, 96, 96, 0.85),
    ("low_light_static_bg", 12, 96, 96, 0.6),
    ("translucent_veil_pan", 12, 96, 96, 0.5),
)


def _clamp01(v):
    if v < 0.0:
        return 0.0
    if v > 1.0:
        return 1.0
    return v


def _bench_root(root):
    path = Path(root).joinpath(*BENCH_DIR)
    path.mkdir(parents=True, exist_ok=True)
    return path


def _resolve_bench_file(root, ref):
    base = _bench_root(root).resolve()
    p = Path(ref)
    if not p.is_absolute():
        p = Path(root) / ref
        if not p.exists():
            p = base / ref
    rp = p.resolve()
    if base not in rp.parents and rp != base:
        raise ToolError("benchmark path must stay inside build/mcp/work/bench")
    if not rp.is_file():
        raise ToolError(f"benchmark file not found: {ref}")
    return rp


def _build_scene(kind, w, h, contrast, seed=0):
    gt = [0.0] * (w * h)
    guide = [0.0] * (w * h)
    cx = w * 0.5 + math.sin(seed * 0.35) * (w * 0.06)
    cy = h * 0.5 + math.cos(seed * 0.25) * (h * 0.03)
    rx = w * 0.28
    ry = h * 0.34
    for y in range(h):
        dy = (y - cy) / ry
        for x in range(w):
            dx = (x - cx) / rx
            d = math.sqrt(dx * dx + dy * dy)
            idx = y * w + x
            if kind == "hair":
                angle = math.atan2(dy, dx)
                wave = 0.08 * math.sin(angle * 19.0 + seed * 0.2) + 0.05 * math.sin(angle * 41.0)
                val = _clamp01((1.0 + wave - d) * 6.0)
                if d > 0.92 and d < 1.25:
                    strand = max(0.0, math.sin(angle * 64.0 + d * 12.0))
                    val = max(val, strand * _clamp01((1.25 - d) * 3.0) * 0.75)
            elif kind == "fur":
                angle = math.atan2(dy, dx)
                spike = 0.11 * math.sin(angle * 29.0) * math.cos(angle * 7.0 + seed * 0.15)
                val = _clamp01((1.0 + spike - d) * 4.5)
            elif kind == "translucent":
                core = _clamp01((0.92 - d) * 10.0)
                rim = _clamp01((1.12 - d) * 5.0) * 0.45
                ripple = 0.08 * math.sin(x * 0.25 + y * 0.15 + seed * 0.3)
                val = _clamp01(max(core * 0.55, rim + ripple * rim))
            elif kind == "low_contrast":
                val = _clamp01((1.0 - d) * 8.0)
            elif kind == "holes":
                outer = _clamp01((1.05 - d) * 12.0)
                grid = 0.5 + 0.5 * math.sin(x * 0.45) * math.sin(y * 0.45)
                val = outer * (1.0 if grid > 0.35 else 0.0)
            else:
                val = _clamp01((1.0 - d) * 10.0)
            gt[idx] = val
            bg = 0.28 + 0.1 * math.sin(x * 0.07 + y * 0.05)
            fg = _clamp01(bg + contrast)
            guide[idx] = val * fg + (1.0 - val) * bg
    return gt, guide


def _downsample(alpha, w, h, scale):
    sw = max(4, w // scale)
    sh = max(4, h // scale)
    out = [0.0] * (sw * sh)
    for y in range(sh):
        y0 = y * scale
        y1 = min(h, y0 + scale)
        for x in range(sw):
            x0 = x * scale
            x1 = min(w, x0 + scale)
            s = 0.0
            c = 0
            for yy in range(y0, y1):
                row = yy * w
                for xx in range(x0, x1):
                    s += alpha[row + xx]
                    c += 1
            out[y * sw + x] = s / max(1, c)
    return out, sw, sh


def _upsample_bilinear(small, sw, sh, w, h):
    out = [0.0] * (w * h)
    for y in range(h):
        sy = max(0.0, (y + 0.5) * sh / h - 0.5)
        y0 = min(int(sy), sh - 1)
        y1 = min(y0 + 1, sh - 1)
        fy = sy - y0
        for x in range(w):
            sx = max(0.0, (x + 0.5) * sw / w - 0.5)
            x0 = min(int(sx), sw - 1)
            x1 = min(x0 + 1, sw - 1)
            fx = sx - x0
            a00 = small[y0 * sw + x0]
            a01 = small[y0 * sw + x1]
            a10 = small[y1 * sw + x0]
            a11 = small[y1 * sw + x1]
            out[y * w + x] = (a00 * (1.0 - fx) + a01 * fx) * (1.0 - fy) + (a10 * (1.0 - fx) + a11 * fx) * fy
    return out


def _box_mean(src, w, h, r):
    tmp = [0.0] * (w * h)
    out = [0.0] * (w * h)
    for y in range(h):
        row = y * w
        for x in range(w):
            lo = max(0, x - r)
            hi = min(w - 1, x + r)
            s = 0.0
            for k in range(lo, hi + 1):
                s += src[row + k]
            tmp[row + x] = s / (hi - lo + 1)
    for y in range(h):
        lo = max(0, y - r)
        hi = min(h - 1, y + r)
        cnt = hi - lo + 1
        for x in range(w):
            s = 0.0
            for k in range(lo, hi + 1):
                s += tmp[k * w + x]
            out[y * w + x] = s / cnt
    return out


def _guided_filter(guide, src, w, h, r=2, eps=0.002):
    n = w * h
    mean_i = _box_mean(guide, w, h, r)
    mean_p = _box_mean(src, w, h, r)
    ii = [guide[i] * guide[i] for i in range(n)]
    ip = [guide[i] * src[i] for i in range(n)]
    mean_ii = _box_mean(ii, w, h, r)
    mean_ip = _box_mean(ip, w, h, r)
    a = [0.0] * n
    b = [0.0] * n
    for i in range(n):
        var_i = max(0.0, mean_ii[i] - mean_i[i] * mean_i[i])
        cov_ip = mean_ip[i] - mean_i[i] * mean_p[i]
        ai = cov_ip / (var_i + eps)
        a[i] = ai
        b[i] = mean_p[i] - ai * mean_i[i]
    mean_a = _box_mean(a, w, h, r)
    mean_b = _box_mean(b, w, h, r)
    return [_clamp01(mean_a[i] * guide[i] + mean_b[i]) for i in range(n)]


def _predict_pipeline(pipeline, gt, guide, w, h, seed=0):
    if pipeline == "baseline_bilinear":
        small, sw, sh = _downsample(gt, w, h, 4)
        noisy = [_clamp01(v + 0.03 * math.sin(i * 1.7 + seed * 0.9)) for i, v in enumerate(small)]
        return _upsample_bilinear(noisy, sw, sh, w, h)
    if pipeline == "guided_refine":
        small, sw, sh = _downsample(gt, w, h, 2)
        noisy = [_clamp01(v + 0.015 * math.sin(i * 1.7 + seed * 0.9)) for i, v in enumerate(small)]
        up = _upsample_bilinear(noisy, sw, sh, w, h)
        return _guided_filter(guide, up, w, h, r=2, eps=0.0015)
    raise ToolError(f"unknown pipeline: {pipeline}")


def _grad_mag(alpha, w, h):
    out = [0.0] * (w * h)
    for y in range(1, h - 1):
        for x in range(1, w - 1):
            i = y * w + x
            gx = (
                -alpha[i - w - 1] + alpha[i - w + 1]
                - 2.0 * alpha[i - 1] + 2.0 * alpha[i + 1]
                - alpha[i + w - 1] + alpha[i + w + 1]
            )
            gy = (
                -alpha[i - w - 1] - 2.0 * alpha[i - w] - alpha[i - w + 1]
                + alpha[i + w - 1] + 2.0 * alpha[i + w] + alpha[i + w + 1]
            )
            out[i] = math.sqrt(gx * gx + gy * gy)
    return out


def compute_alpha_metrics(pred, gt, w, h):
    n = w * h
    sad = 0.0
    mse = 0.0
    conn = 0.0
    edge_px = 0
    jagged_px = 0
    for i in range(n):
        d = abs(pred[i] - gt[i])
        sad += d
        mse += d * d
        if (pred[i] >= 0.5) != (gt[i] >= 0.5):
            conn += d
        if 0.05 < pred[i] < 0.95:
            edge_px += 1
    pg = _grad_mag(pred, w, h)
    gg = _grad_mag(gt, w, h)
    grad_err = sum((pg[i] - gg[i]) ** 2 for i in range(n)) / max(1, n)
    for y in range(1, h - 1):
        for x in range(1, w - 1):
            i = y * w + x
            if 0.05 < pred[i] < 0.95:
                lap = abs(4.0 * pred[i] - pred[i - 1] - pred[i + 1] - pred[i - w] - pred[i + w])
                if lap > 0.45:
                    jagged_px += 1
    mu_p = sum(pred) / n
    mu_g = sum(gt) / n
    var_p = sum((v - mu_p) ** 2 for v in pred) / n
    var_g = sum((v - mu_g) ** 2 for v in gt) / n
    cov = sum((pred[i] - mu_p) * (gt[i] - mu_g) for i in range(n)) / n
    c1 = 0.0001
    c2 = 0.0009
    ssim = ((2.0 * mu_p * mu_g + c1) * (2.0 * cov + c2)) / ((mu_p * mu_p + mu_g * mu_g + c1) * (var_p + var_g + c2))
    boundary_len = max(1, sum(1 for v in gg if v > 0.5))
    return {
        "sad": round(sad / 1000.0, 5),
        "mse": round(mse / n, 6),
        "grad_error": round(grad_err, 6),
        "conn_error": round(conn / 1000.0, 5),
        "transition_width": round(edge_px / boundary_len, 4),
        "jaggedness": round(jagged_px / max(1, edge_px), 4),
        "ssim": round(ssim, 5),
    }


def _temporal_smooth(frames):
    if len(frames) < 3:
        return frames
    out = [frames[0]]
    n = len(frames[0])
    for t in range(1, len(frames) - 1):
        prev_f = frames[t - 1]
        cur_f = frames[t]
        next_f = frames[t + 1]
        row = [0.0] * n
        for i in range(n):
            if abs(prev_f[i] - next_f[i]) < 0.18:
                row[i] = 0.25 * prev_f[i] + 0.5 * cur_f[i] + 0.25 * next_f[i]
            else:
                row[i] = cur_f[i]
        out.append(row)
    out.append(frames[-1])
    return out


def compute_temporal_flicker(frames, gt_frames):
    if len(frames) < 2:
        return 0.0
    n = len(frames[0])
    total = 0.0
    count = 0
    for t in range(1, len(frames)):
        pa = frames[t - 1]
        ca = frames[t]
        pg = gt_frames[t - 1]
        cg = gt_frames[t]
        for i in range(n):
            if abs(cg[i] - pg[i]) < 0.02:
                total += abs(ca[i] - pa[i])
                count += 1
    return round(total / max(1, count), 6)


def _avg(rows, key):
    return round(sum(r[key] for r in rows) / max(1, len(rows)), 6)


@REGISTRY.register(
    "benchmark.run",
    "benchmark",
    "Run the synthetic matting and temporal benchmark suite for a pipeline and save JSON results.",
    properties={
        "pipeline": s_string("Pipeline name", enum=["baseline_bilinear", "guided_refine"], default="baseline_bilinear"),
        "name": s_string("Optional output run name"),
        "limit": s_int("Maximum image cases to evaluate", minimum=1, maximum=24, default=24),
    },
    read_only=False,
    tags=["benchmark", "ai", "matting"],
)
def benchmark_run(root, args):
    pipeline = args.get("pipeline") or "baseline_bilinear"
    limit = int(args.get("limit", len(CASE_SPECS)))
    started = time.time()
    cases = []
    for case_name, kind, w, h, contrast in CASE_SPECS[:limit]:
        gt, guide = _build_scene(kind, w, h, contrast)
        pred = _predict_pipeline(pipeline, gt, guide, w, h)
        metrics = compute_alpha_metrics(pred, gt, w, h)
        cases.append({"case": case_name, "kind": kind, **metrics})
    videos = []
    for vname, frames_n, w, h, contrast in VIDEO_SPECS:
        gt_frames = []
        pred_frames = []
        for t in range(frames_n):
            gt, guide = _build_scene("hair" if "hair" in vname else "edge", w, h, contrast, seed=t)
            pred = _predict_pipeline(pipeline, gt, guide, w, h, seed=t)
            gt_frames.append(gt)
            pred_frames.append(pred)
        if pipeline == "guided_refine":
            pred_frames = _temporal_smooth(pred_frames)
        videos.append({"video": vname, "frames": frames_n, "flicker_l1": compute_temporal_flicker(pred_frames, gt_frames)})
    summary = {
        "sad": _avg(cases, "sad"),
        "mse": _avg(cases, "mse"),
        "grad_error": _avg(cases, "grad_error"),
        "conn_error": _avg(cases, "conn_error"),
        "transition_width": _avg(cases, "transition_width"),
        "jaggedness": _avg(cases, "jaggedness"),
        "ssim": _avg(cases, "ssim"),
        "flicker_l1": _avg(videos, "flicker_l1"),
    }
    run_id = args.get("name") or pipeline
    out_file = _bench_root(root) / f"{run_id}.json"
    payload = {
        "pipeline": pipeline,
        "run_id": run_id,
        "cases_count": len(cases),
        "videos_count": len(videos),
        "elapsed_ms": round((time.time() - started) * 1000.0, 2),
        "summary": summary,
        "cases": cases,
        "videos": videos,
    }
    out_file.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    return {
        "run_id": run_id,
        "pipeline": pipeline,
        "path": str(out_file.relative_to(Path(root))).replace("\\", "/"),
        "cases_count": len(cases),
        "videos_count": len(videos),
        "summary": summary,
    }


def _pct_delta(before, after):
    if before == 0:
        return 0.0
    return round((after - before) / abs(before) * 100.0, 2)


@REGISTRY.register(
    "benchmark.compare",
    "benchmark",
    "Compare two saved benchmark runs and report absolute/percent deltas and gate checks.",
    properties={
        "before": s_string("Baseline run name or path inside build/mcp/work/bench"),
        "after": s_string("Candidate run name or path inside build/mcp/work/bench"),
    },
    required=["before", "after"],
    read_only=True,
    tags=["benchmark", "ai", "compare"],
)
def benchmark_compare(root, args):
    before_path = _resolve_bench_file(root, args["before"] if args["before"].endswith(".json") else f"{args['before']}.json")
    after_path = _resolve_bench_file(root, args["after"] if args["after"].endswith(".json") else f"{args['after']}.json")
    b = json.loads(before_path.read_text(encoding="utf-8"))
    a = json.loads(after_path.read_text(encoding="utf-8"))
    bs = b.get("summary") or {}
    as_ = a.get("summary") or {}
    keys = ("sad", "mse", "grad_error", "conn_error", "transition_width", "jaggedness", "ssim", "flicker_l1")
    deltas = {}
    for k in keys:
        bv = float(bs.get(k, 0.0))
        av = float(as_.get(k, 0.0))
        deltas[k] = {"before": bv, "after": av, "delta": round(av - bv, 6), "delta_pct": _pct_delta(bv, av)}
    gates = {
        "sad_reduced_25pct": deltas["sad"]["delta_pct"] <= -25.0,
        "grad_reduced_25pct": deltas["grad_error"]["delta_pct"] <= -25.0,
        "flicker_reduced_40pct": deltas["flicker_l1"]["delta_pct"] <= -40.0,
    }
    return {
        "before": b.get("run_id"),
        "after": a.get("run_id"),
        "deltas": deltas,
        "gates": gates,
    }


@REGISTRY.register(
    "benchmark.report",
    "benchmark",
    "Generate a Markdown benchmark report under build/mcp/work/bench/ from one or two runs.",
    properties={
        "run": s_string("Primary run name or JSON filename"),
        "compare_to": s_string("Optional baseline run name to include a delta table"),
        "output": s_string("Output markdown filename", default="report.md"),
    },
    required=["run"],
    read_only=False,
    tags=["benchmark", "ai", "report"],
)
def benchmark_report(root, args):
    run_file = _resolve_bench_file(root, args["run"] if args["run"].endswith(".json") else f"{args['run']}.json")
    data = json.loads(run_file.read_text(encoding="utf-8"))
    lines = [
        f"# AI Matting Benchmark Report: {data.get('run_id')}",
        "",
        f"- Pipeline: `{data.get('pipeline')}`",
        f"- Cases: {data.get('cases_count')}, Videos: {data.get('videos_count')}",
        "",
        "| Metric | Value |",
        "| --- | --- |",
    ]
    for k, v in (data.get("summary") or {}).items():
        lines.append(f"| {k} | {v} |")
    if args.get("compare_to"):
        cmp_res = benchmark_compare(root, {"before": args["compare_to"], "after": args["run"]})
        lines.extend([
            "",
            f"## Delta vs `{cmp_res['before']}`",
            "",
            "| Metric | Before | After | Delta % |",
            "| --- | --- | --- | --- |",
        ])
        for k, row in cmp_res["deltas"].items():
            lines.append(f"| {k} | {row['before']} | {row['after']} | {row['delta_pct']}% |")
        lines.extend([
            "",
            "## Acceptance Gates",
            "",
            f"- SAD -25%: {cmp_res['gates']['sad_reduced_25pct']}",
            f"- GRAD -25%: {cmp_res['gates']['grad_reduced_25pct']}",
            f"- Flicker -40%: {cmp_res['gates']['flicker_reduced_40pct']}",
        ])
    out_name = Path(args.get("output") or "report.md").name
    out_path = _bench_root(root) / out_name
    out_path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return {
        "path": str(out_path.relative_to(Path(root))).replace("\\", "/"),
        "bytes": out_path.stat().st_size,
    }
