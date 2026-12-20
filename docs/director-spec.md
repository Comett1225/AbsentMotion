# AbsentMotion Director — Specification (M0)

## 1. Goal

On-device automatic editor that turns raw video clips + a music track + target format (`9:16` / `16:9` / `1:1`) + style (`dynamic` / `calm` / `beat-clip`) into an **editable Edit Decision List (EDL)** JSON artifact and translates it into a standard AbsentMotion scene XML.

## 2. EDL JSON Schema (v1)

```json
{
  "version": 1,
  "format": "9:16",
  "width": 1080,
  "height": 1920,
  "fps": 30,
  "style": "dynamic",
  "music": {"path": "music.wav", "duration_ms": 15000, "bpm": 120.0},
  "beats_ms": [0, 500, 1000],
  "segments": [
    {
      "id": "seg_0",
      "clip": "clip_a.mp4",
      "src_in_ms": 0,
      "src_out_ms": 1000,
      "dst_start_ms": 0,
      "dst_end_ms": 1000,
      "score": 0.85,
      "transition": "fade",
      "transition_ms": 150
    }
  ]
}
```

## 3. Style Grammar

| Style | Min Cut ms | Max Cut ms | Beat Snap | Transition | Default Overlap ms |
| --- | --- | --- | --- | --- | --- |
| `dynamic` | 500 | 1500 | every beat | `fade` | 120 |
| `calm` | 2000 | 4000 | downbeat (every 4th) | `fade` | 300 |
| `beat-clip` | 400 | 1000 | every beat | `none` | 0 |

Scene format note: AbsentMotion XML represents inter-layer transitions via overlapping layer intervals + `opacity` keyframes. Director emits standard `<shape>`/`<media>` layers with zero schema extensions.

## 4. Segment Scoring Formula

`score = 0.40 * sharpness + 0.25 * exposure + 0.20 * stability + 0.15 * motion`

Each component is normalized to `[0, 1]`. Segments below `min_score = 0.3` are discarded unless needed to cover music duration.

## 5. Acceptance Gates (M5)

- Total scene duration matches music duration within `±50 ms`.
- Every cut snaps to the nearest beat within `±50 ms`.
- Generated scene XML passes `ET.fromstring` and has zero negative/inverted timings.
- 3 synthetic fixture sets pass `director.bench` with `ok: true`.
