# Measuring the effects gallery on a 2 GB device

This is the scenario for checking the lazy effect pictures, the memory profile budgets and the effect crash quarantine on a phone or emulator with 2 GB of RAM. The script only reads Android counters, so the maintainer drives the app and the numbers stay reproducible.

## What changed

- Community effect pictures (thumbnail and hero) are not downloaded into a `Map` for the whole pack anymore. A preview row loads only its own visible picture and the shared `PictureLru` cache is bounded by the active memory profile.
- The memory profile is Auto by default and can be set manually in Settings -> Playback and preview -> Memory profile (`Auto`, `Low memory`, `Normal`). The row shows the active profile, for example `Auto (now: Low memory)`.
- A weak device (2 GB RAM, low-RAM or `memoryClass` below 192 MB) gets Low memory under Auto. Choosing `Normal` manually is allowed and shows a warning; the crash quarantine of added effects works in every profile.
- A thumbnail that cannot be fetched is replaced by a rendered sample picture, in the preview row and when the effect is installed.
- Budgets that change live with the profile: picture download parallelism, still/picture LRU cache sizes and decode side.

## Thresholds

| Profile | RSS growth over the baseline after opening Effects | p95 frame time while scrolling | Janky frames |
| --- | --- | --- | --- |
| Low memory | at most 64 MB | at most 34 ms | at most 15 % |
| Normal | at most 128 MB | at most 34 ms | at most 15 % |

The 64 MB low-profile budget covers the 463-effect AE pack and the 1044-effect full official set: peak RSS must not grow with the pack size. Compare the two runs on the same device: their peaks should differ by no more than the preview list itself (well under 16 MB).

## Emulator with 2 GB

If no phone is connected, create a 2 GB AVD (the `device_matrix.py` `AbsentMatrix28` profile also uses 2 GB):

```bash
avdmanager create avd -n am2g -k "system-images;android-33;google_apis;x86_64" -d pixel_4
# edit ~/.android/avd/am2g.avd/config.ini -> hw.ramSize=2048
emulator -avd am2g -memory 2048 -no-snapshot
```

Install the APK under test with `adb install -r android/build/outputs/apk/foss/debug/...apk`, start the app once and install the AE bundle (463 effects) or all official packs (1044 effects) from Effects -> Added.

## Running

```bash
python tools/measure_effect_gallery.py --profile low --out build/effect-memory-low.json
python tools/measure_effect_gallery.py --profile normal --out build/effect-memory-normal.json
```

Pick the same profile in the app (Settings -> Playback and preview -> Memory profile) before each run. The script prints one step at a time, waits for Enter, then samples `dumpsys meminfo` for RSS/PSS and reads `dumpsys gfxinfo framestats` for frame times. Repeat the `pack_preview` step once with the AE pack and once with all official packs; record both JSON reports in the PR.

What to check besides the script output:

- Opening the 1044-effect pack must show the preview dialog without a long pre-download wait and without memory growing with the number of effects (the preview rows load lazily as you scroll).
- Installing the pack must keep the thumbnails and hero pictures on the installed effects (Effects browser shows the pack pictures afterwards).
- Switch the profile in Settings while the Effects browser is open: the category grid keeps its scroll position, thumbnails reload at the new decode size, and no crash happens. On a weak device choosing `Normal` shows the warning text.
- An effect that crashes the engine twice is still moved to quarantine regardless of the selected profile.
