import struct
from pathlib import Path

from .core import REGISTRY, ToolError, rel, resolve, s_int, s_string

FOURCC_KIND = {"ftyp": "file-type", "moov": "movie-box", "mdat": "media-data", "moof": "movie-fragment",
               "mvhd": "movie-header", "trak": "track", "tkhd": "track-header", "mdia": "media",
               "stsd": "sample-description", "stss": "sync-samples", "stsz": "sample-sizes",
               "stco": "chunk-offsets", "avc1": "video-h264", "hev1": "video-h265", "hvc1": "video-h265",
               "mp4a": "audio-aac", "soun": "sound-handler", "vide": "video-handler", "meta": "metadata"}


def _boxes(data: bytes, start: int = 0, end: int | None = None, depth: int = 0, limit: int = 200) -> list:
    end = len(data) if end is None else end
    out = []
    pos = start
    while pos + 8 <= end and len(out) < limit:
        size = struct.unpack(">I", data[pos:pos + 4])[0]
        kind = data[pos + 4:pos + 8].decode("latin-1", errors="replace")
        header = 8
        if size == 1:
            size = struct.unpack(">Q", data[pos + 8:pos + 16])[0]
            header = 16
        if size < 8:
            break
        box = {"type": kind, "size": size, "offset": pos}
        if kind in ("moov", "trak", "mdia", "minf", "stbl", "moof", "meta", "edts", "dinf") and depth < 4:
            box["children"] = _boxes(data, pos + header, min(end, pos + size), depth + 1, limit)
        out.append(box)
        pos += size
    return out


def _find(boxes, kinds, results=None):
    results = [] if results is None else results
    for box in boxes:
        if box["type"] in kinds:
            results.append(box)
        results = _find(box.get("children", []), kinds, results)
    return results


@REGISTRY.register("media.probe_mp4", "media", "Parse an MP4/MOV container: tracks, codecs, duration, resolution, sync frames.",
                   properties={"path": s_string("MP4/MOV file"), "boxes": s_int("Max boxes listed", minimum=1, maximum=400, default=60)},
                   required=["path"], read_only=True, tags=["media", "video"])
def media_probe_mp4(root, args):
    path = resolve(root, args["path"], must_exist=True, allow_dir=False)
    data = path.read_bytes()
    if data[4:8] != b"ftyp":
        raise ToolError("not an MP4/MOV container (no ftyp)")
    boxes = _boxes(data, limit=args.get("boxes", 60))
    codecs = []
    for box in _find(boxes, ["avc1", "hev1", "hvc1", "mp4a", "soun", "vide"]):
        codecs.append({"type": box["type"], "kind": FOURCC_KIND.get(box["type"], box["type"])})
    mvhd = _find(boxes, ["mvhd"])
    duration_s = timescale = None
    if mvhd:
        raw = data[mvhd[0]["offset"] + 8:mvhd[0]["offset"] + 8 + 24]
        if len(raw) >= 16:
            timescale, duration = struct.unpack(">II", raw[12:20])
            duration_s = round(duration / timescale, 3) if timescale else None
    sync_count = None
    stss = _find(boxes, ["stss"])
    if stss:
        raw = data[stss[0]["offset"] + 8:stss[0]["offset"] + 8 + 4]
        if len(raw) >= 4:
            sync_count = struct.unpack(">I", raw)[0]
    return {"file": rel(root, path), "bytes": len(data), "brand": data[8:12].decode("latin-1", errors="replace"),
            "top_boxes": [b["type"] for b in boxes], "codecs": codecs, "duration_s": duration_s,
            "timescale": timescale, "sync_samples": sync_count, "tree": boxes[:args.get("boxes", 60)]}


@REGISTRY.register("media.probe_wav", "media", "Full WAV header parse: rate, channels, bits, data length, duration.",
                   properties={"path": s_string("WAV file")}, required=["path"], read_only=True, tags=["media", "audio"])
def media_probe_wav(root, args):
    path = resolve(root, args["path"], must_exist=True, allow_dir=False)
    data = path.read_bytes()
    if data[:4] != b"RIFF" or data[8:12] != b"WAVE":
        raise ToolError("not a RIFF/WAVE file")
    pos, chunks = 12, []
    fmt = None
    while pos + 8 <= len(data) and len(chunks) < 64:
        cid = data[pos:pos + 4].decode("latin-1", errors="replace")
        size = struct.unpack("<I", data[pos + 4:pos + 8])[0]
        chunks.append({"id": cid, "size": size, "offset": pos})
        if cid == "fmt ":
            fmt = struct.unpack("<HHIIHH", data[pos + 8:pos + 8 + 16])
        pos += 8 + size + (size & 1)
    if not fmt:
        raise ToolError("no fmt chunk")
    audio_format, channels, rate, byte_rate, block_align, bits = fmt
    data_chunks = [c for c in chunks if c["id"] == "data"]
    frames = data_chunks[0]["size"] // block_align if data_chunks and block_align else 0
    return {"file": rel(root, path), "format": audio_format, "channels": channels, "rate": rate,
            "bits": bits, "byte_rate": byte_rate, "block_align": block_align,
            "data_bytes": data_chunks[0]["size"] if data_chunks else 0, "frames": frames,
            "duration_s": round(frames / rate, 3) if rate else None,
            "clipping_ratio": None, "chunks": chunks[:32]}


@REGISTRY.register("media.probe_mp3", "media", "MP3 header probe: bitrate, sample rate, mode, estimated duration.",
                   properties={"path": s_string("MP3 file")}, required=["path"], read_only=True, tags=["media", "audio"])
def media_probe_mp3(root, args):
    path = resolve(root, args["path"], must_exist=True, allow_dir=False)
    data = path.read_bytes()
    bitrates_v1l3 = [0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0]
    rates = {0: [44100, 48000, 32000], 1: [22050, 24000, 16000]}
    pos = 0
    header = None
    while pos < min(len(data) - 4, 64 * 1024) and data[pos] != 0xFF:
        pos += 1
    if data[pos:pos + 2] >= b"\xff\xfb" or data[pos:pos + 2] >= b"\xff\xfa":
        b1, b2 = data[pos + 1], data[pos + 2]
        version = (b1 >> 3) & 3
        layer = (b1 >> 1) & 3
        bitrate = bitrates_v1l3[(b2 >> 4) & 15]
        rate_idx = (b2 >> 2) & 3
        rate = rates.get(0 if version == 3 else 1, [44100])[rate_idx] if rate_idx != 3 else 0
        mode = (b2 >> 6) & 3
        if bitrate and rate:
            duration = round(len(data) * 8 / (bitrate * 1000), 2)
            header = {"version": "MPEG1" if version == 3 else "MPEG2", "layer": 4 - layer if layer else 0,
                      "bitrate_kbps": bitrate, "sample_rate": rate, "mode": ["stereo", "joint", "dual", "mono"][mode],
                      "estimated_duration_s": duration}
    return {"file": rel(root, path), "bytes": len(data), "header": header or "not found in first 64KB",
            "id3": data[:3] == b"ID3"}


@REGISTRY.register("media.check", "media", "Corruption heuristics for media files: container sanity, zero-filled tails, truncated headers.",
                   properties={"path": s_string("Media file")}, required=["path"], read_only=True, tags=["media"])
def media_check(root, args):
    path = resolve(root, args["path"], must_exist=True, allow_dir=False)
    data = path.read_bytes()
    issues = []
    ext = path.suffix.lower().lstrip(".")
    if ext in {"mp4", "mov"} and data[4:8] != b"ftyp":
        issues.append("mp4 without ftyp box")
    if ext == "wav" and data[:4] != b"RIFF":
        issues.append("wav without RIFF header")
    if ext == "png" and data[:8] != b"\x89PNG\r\n\x1a\n":
        issues.append("png signature broken")
    if ext in {"jpg", "jpeg"} and data[:2] != b"\xff\xd8":
        issues.append("jpeg signature broken")
    if len(data) > 4096 and data[-4096:].count(0) > 3800:
        issues.append("tail is almost all zero bytes (possible truncation)")
    if not data:
        issues.append("empty file")
    return {"file": rel(root, path), "bytes": len(data), "issues": issues, "ok": not issues}


@REGISTRY.register("media.probe_image", "media", "Image container probe: format signature, dimensions from headers (png/jpg/gif/webp).",
                   properties={"path": s_string("Image file")}, required=["path"], read_only=True, tags=["media"])
def media_probe_image(root, args):
    path = resolve(root, args["path"], must_exist=True, allow_dir=False)
    data = path.read_bytes()
    import struct as s
    kind, dims = None, None
    if data[:8] == b"\x89PNG\r\n\x1a\n":
        kind = "png"
        dims = list(s.unpack(">II", data[16:24]))
    elif data[:2] == b"\xff\xd8":
        kind = "jpeg"
        pos = 2
        while pos + 9 < len(data):
            if data[pos] == 0xFF and data[pos + 1] in (0xC0, 0xC1, 0xC2):
                dims = list(s.unpack(">HH", data[pos + 7:pos + 11]))
                break
            pos += 2 + s.unpack(">H", data[pos + 2:pos + 4])[0]
    elif data[:4] == b"GIF8":
        kind = "gif"
        dims = list(s.unpack("<HH", data[6:10]))
    elif data[:4] == b"RIFF" and data[8:12] == b"WEBP":
        kind = "webp"
        if data[12:16] == b"VP8X":
            w = 1 + int.from_bytes(data[24:27], "little")
            h = 1 + int.from_bytes(data[27:30], "little")
            dims = [w, h]
    return {"file": rel(root, path), "bytes": len(data), "format": kind or "unknown", "dimensions": dims}
