# Making tools for AbsentMotion

A tool is a small add-on that anyone can write and share. It can add a button to the layer tools, show a form in Home › Tools,
change the background of Home, vibrate the phone, show a label at the top of the editor, read and change the open project, work
on videos and pictures, keep its own files and, if you say so, reach websites you name.

Tools are written in **JavaScript**. Heavy maths can go in a **WebAssembly** module made from **Rust** or **C**, which the
JavaScript loads. Everything runs inside the app, in a sandbox, with limits on time and memory and only the permissions the
tool asks for.

Tools come from **Home › Community › Tools**, or from a signed `.amtool` file with **Home › Tools › Added tools › Add from file**. Every tool is read, scanned and signed by the AbsentMotion
maintainer. The app refuses a tool that is not signed, that was changed after signing, or that was signed with another key:
"This tool is not signed by AbsentMotion." To try your own tool, use **AbsentMotion Tester**
(see [Testing your tool](#testing-your-tool)).

The four example tools are in the Community repository, `tools/`: **Text Physics**, **Background Gradient**, **Haptics Demo**
and **Build Timer**.

## Contents

1. [Quick start](#quick-start)
2. [The package](#the-package)
3. [tool.json](#tooljson)
4. [Entry points and events](#entry-points-and-events)
5. [The am object](#the-am-object)
6. [Permissions](#permissions)
7. [Limits](#limits)
8. [JavaScript in tools](#javascript-in-tools)
9. [WebAssembly (Rust or C)](#webassembly-rust-or-c)
10. [Logo](#logo)
11. [Testing your tool](#testing-your-tool)
12. [Sending your tool](#sending-your-tool)
13. [Updates and removal](#updates-and-removal)
14. [Error messages](#error-messages)

## Quick start

Make a folder with three files.

`tool.json`:

```json
{
  "id": "hello-badge",
  "name": "Hello Badge",
  "version": 1,
  "versionName": "1.0",
  "creator": "Your name",
  "description": "Says hello at the top of the editor.",
  "logo": "logo.svg",
  "api": 2,
  "minVersion": 68,
  "badge": true,
  "ticks": true
}
```

`main.js`:

```js
function onTick(event, am) {
  am.ui.badge("Hello " + event.project.name);
}
```

`logo.svg` (see [Logo](#logo)):

```xml
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"
     stroke-linecap="round" stroke-linejoin="round"><path d="M4 12A8 8 0 1 0 20 12A8 8 0 1 0 4 12Z"/></svg>
```

Pack it, add it to a developer build of the app, open a project, and the label shows at the top.

## The package

A tool is shared as a `.amtool` file: a zip with these files at the top level and nothing else.

| File | Needed | At most |
|---|---|---|
| `tool.json` | yes | |
| `main.js` | yes | 256 KB |
| `logo.svg` | yes | 16 KB |
| `*.wasm` (name of letters, digits, `.`, `_`, `-`) | no | 4 files, 16 MB each |
| Sounds: `*.mp3`, `*.wav`, `*.ogg`, `*.m4a`, `*.flac`, `*.opus` (letters, digits, spaces, `.`, `_`, `-`) | no | see the size table |
| `README.md`, `LICENSE`, `LICENSE.txt` | no | 256 KB each |
| `signature.json` | added by the maintainer | |

No folders, links, hidden files or other file types. Each sound must really be that kind of file (the app checks its first
bytes), and a file may not unpack to more than 100 times its packed size.

| | Limit |
|---|---|
| Package | 100 MB |
| Unpacked | 160 MB |
| Files | 400 |
| One `.wasm` | 16 MB |
| WebAssembly memory per module | Signed: 128 MB, 256 MB on phones with 3 GB or more, 512 MB with 6 GB or more. Not signed: 64 MB. 32-bit phones: 32 MB |

Big packages are unpacked straight to storage, so sounds never sit in memory all at once.

A **sound pack** is a tool with sounds in it: list them with `am.assets()` and add one with
`am.project.addMedia(am.asset("whoosh.mp3"), {at: ms})`. Effect packs (`.abmfx`) only hold effects; sounds in them are left out
because an effect cannot play sound, so ship sound effects as a tool.

Make one with the script in this repository (it needs Java 17 or later):

```sh
java tools/ToolPack.java pack my-tool my-tool.amtool
java tools/ToolPack.java verify my-tool.amtool
```

`verify` says "not signed" for your own packages. Packages from Community say "signed by AbsentMotion".

## tool.json

| Key | Type | Meaning |
|---|---|---|
| `id` | text | Lower-case letters, digits, `.`, `_`, `-`; at most 64. Stays the same in every version. |
| `name` | text | Shown everywhere; at most 40 characters. |
| `version` | whole number | 1, 2, 3 ... Every update needs a higher number. |
| `versionName` | text | Optional, shown to people (for example `1.2`); at most 16 characters. |
| `creator` | text | Your name or team; at most 40 characters. |
| `description` | text | What it does; at most 300 characters. |
| `logo` | text | Always `"logo.svg"`. |
| `api` | number | Always `2` for this version of the tool system. |
| `minVersion` | number | The lowest app version code the tool needs (5.5 is 68 or later). |
| `permissions` | object | See [Permissions](#permissions). |
| `where` | list | `"home"` and/or `"editor"`: where the tool's form opens (Home › Tools, the editor's Add › Tools). |
| `inputs` | list | Fields of the form (see below). The form's **Run** calls `run(input, am)`. |
| `settings` | list | Fields shown on the tool's page in Home › Tools. Every event gets them in `event.settings`. |
| `buttons` | list | Buttons in the layer tools, next to Crop and AI (see below). Each calls `onButton(id, event, am)`. |
| `badge` | true/false | The tool may show a short label at the top of the editor with `am.ui.badge(text)`. |
| `ticks` | true/false | `onTick(event, am)` runs once a second while a project is open and the app is in front. |
| `window` | text | `"page"` (the default) opens the form as a full page. `"panel"` opens it in the editor as a small window over the project: a panel at the bottom on phones, a small window you can drag by its title on tablets and computers. Both close with the X or Back. Home › Tools always uses the page. |

A tool needs at least one of `where`, `buttons` or `ticks`.

### Fields (inputs and settings)

```json
{"id": "gravity", "type": "number", "label": "Gravity", "min": 1, "max": 10, "step": 0.5, "default": 4}
```

| `type` | Value your code gets | Extra keys |
|---|---|---|
| `number` | a number | `min`, `max`, `step`, `default` |
| `choice` | the index of the option (0, 1, ...) | `options` (1 to 12 labels), `default` |
| `switch` | `true` or `false` | `default` |
| `text` | text, at most 500 characters | `default` |
| `colour` | `"#RRGGBB"` | `default` |
| `video`, `image`, `audio`, `media` | a file handle such as `"f1"` (inputs only) | |
| `videos` | a list of handles (inputs only) | |

`id`: a letter, then letters, digits or `_`; at most 32. At most 24 fields. Labels at most 60 characters. The app draws every
field in its own style, so tools look like built-in tools.

### Buttons

```json
{"id": "drop", "label": "Physics", "place": "layer", "kinds": ["text"]}
```

- `label`: at most 24 characters. At most 8 buttons.
- `place`: `"layer"` (the only place in this version): the tool bar of the selected layer, after Crop and AI.
- `kinds`: which layers show the button. Empty or missing = every layer. Kinds: `text`, `shape`, `image`, `video`, `audio`,
  `drawing`, `camera`, `model`, `group`, `light`, `null`.
- The button shows the tool's logo.

## Entry points and events

Write these as plain function declarations at the top level of `main.js` (`function onButton(...) {}`, not `const onButton = ...`).
The app starts a fresh sandbox for every call: nothing you keep in variables survives to the next call. Use `am.storage` to keep
things.

| Function | When | Arguments |
|---|---|---|
| `run(input, am)` | the form's Run button | `input`: the form values by field id |
| `onButton(id, event, am)` | a button is pressed | `id`: the button id; `event`: see below |
| `onTick(event, am)` | once a second while editing (`ticks: true`) | `event`: see below |

`event` for `onButton`:

```js
{
  project: { id, name, width, height, fps, durationMs, timeMs },
  selected: ["123"],
  layers: [{ id, kind, name, text, startMs, endMs, x, y, rotation, scaleX, scaleY, opacity, locked, bounds }],
  settings: { gravity: 4, ... }
}
```

- `project`, `selected` and `layers` need the `project` permission. Without it, `project` is only `{ id, name }`.
- Layer ids are text. `x`, `y`, `rotation` (degrees), `scaleX`, `scaleY` and `opacity` are values at the playhead (`timeMs`).
- `bounds` is `[left, top, right, bottom]` in project pixels at the playhead, or `null` when the layer is not shown there.
- `text` is the text of a text layer, otherwise `null`.

`event` for `onTick`: `{ project: { id, name }, openMs, idleMs, playing, settings }`. `openMs` is how long the project has been
open, `idleMs` how long since the last change.

What `run` returns: text (shown as the result), a file handle, or a list of handles (shown with Save, Share and, in a project,
Add to project). If an event throws, the app shows "Tool name: message". A tool that fails 3 times in a row is turned off;
people can turn it on again on its page.

## The am object

Calls need the permission in the last column. Calls you did not ask for do not exist (`am.haptics` is `undefined` without
`haptics`). Every call either returns a value or throws an `Error` with a message.

### Always there

| Call | Does |
|---|---|
| `am.log(text)` | Keeps a line for the error report (at most 200 lines). |
| `am.progress(0..1)`, `am.status(text)` | Progress bar and text while `run` works. |
| `am.ui.toast(text)` | A short message (at most 80 characters) shown when the call ends; for buttons, the way to say what happened. |
| `am.ui.badge(text)` | Label at the top of the editor, at most 24 characters; `""` hides it. Needs `badge: true`. |
| `am.wasm.load(name)` | Loads one of the tool's `.wasm` files. See [WebAssembly](#webassembly-rust-or-c). |
| `am.assets()` | Names of the sounds in the tool's package. |
| `am.asset(name)` | A file handle for one of them (for `am.project.addMedia`, `am.info`, `am.trim`, a module's `readFile` ...). |

### Project (`project`)

| Call | Does |
|---|---|
| `am.project.info()` | The same object as `event.project`. |
| `am.project.layers()` | The same list as `event.layers`. |
| `am.project.keyframes(layerId, property, keys)` | Replaces the keyframes of `location` (`[x, y]`), `rotation` (degrees), `scale` (`[x, y]`) or `opacity` (0 to 1). `keys` = `[[ms, value], ...]` in project time; times outside the layer are moved to its ends. At most 4096 keys a call and 20,000 an event. |
| `am.project.frame({ms})` | Renders the whole project at the playhead (or at `ms`) at its full export size, at most 4096 pixels on the long side, and returns a PNG file. |
| `am.project.addMedia(file, {at: ms})` | Adds a video, picture or sound the tool made, downloaded or carries as a new layer (sounds become audio layers). Raw frames must go through `am.encode` first. |
| `am.project.media()` | The project's videos, pictures and sounds: `[{file, name, kind, layers}]`; `kind` is `"video"`, `"image"` or `"audio"`, `layers` are the ids of the layers that use it, `file` works with every media call (for example `am.frames`). |

Project changes are collected and applied when your function returns, as **one undo step**. If it throws, nothing changes.
Locked layers are left alone.

### Home background (`theme`)

| Call | Does |
|---|---|
| `am.theme.gradient(colours, angle)` | 2 to 4 `"#RRGGBB"` colours and an angle in degrees (0 = left to right, 90 = top to bottom). Stays until cleared or the tool is removed or turned off. |
| `am.theme.clear()` | Back to the normal background (only clears this tool's gradient). |

### Vibration (`haptics`)

| Call | Does |
|---|---|
| `am.haptics.play(kind)` | `"tick"`, `"click"`, `"heavy"` or `"double"`. Returns `true` when it played. It does not play when vibration is off in Settings, on computers, or after 4 in a second or 30 in a minute. |

### Storage (`storage`)

The tool's own folder on this device, at most 50 MB and 1000 files. Names: letters, digits, `.`, `_`, `-`, at most 64,
starting with a letter or digit.

| Call | Does |
|---|---|
| `am.storage.get(name)` | Text kept under `name`, or `null`. |
| `am.storage.set(name, text)` | Keeps text (at most 256 KB). |
| `am.storage.remove(name)` | Deletes it. |
| `am.storage.keep(file, name)` | Keeps a file the tool made. |
| `am.storage.file(name)` | A handle to a kept file, or `null`. |

### Videos, pictures and sound (`media`)

Files are handles (`"f1"`), never paths. A tool can only open what the person picked and what the tool made.

| Call | Returns |
|---|---|
| `am.info(file)` | `{name, video, width, height, durationMs, fps, audio, bytes}` |
| `am.trim(file, {from, to, exact})` | a new file |
| `am.compress(file, {mb, quality, side, fps, sound})` | a new file |
| `am.extractAudio(file, {mp3, kbps})` | a new file |
| `am.gif(file, {from, to, side, fps})` | a new file |
| `am.merge([files])` | a new file (2 to 50 videos) |
| `am.convertImage(file, "png" or "jpg" or "webp")` | a new file |
| `am.stills(file, [ms, ...], {side})` | a list of pictures (at most 200) |
| `am.frames(file, {times: [ms, ...]})` or `am.frames(file, {from, to, step, side, as})` | decoded frames: `[{file, ms, width, height}]`, see [Frames](#frames) |
| `am.encode([files], {fps, width, height})` | a new H.264 video from pictures or raw frames (1 to 600, 1 to 120 fps) |
| `am.keyframes(file)` | key frame times in ms |
| `am.beats(file)` | beat times in ms |
| `am.upscale(picture, {scale: 2 or 4, anime})` | a new picture made larger with the app's AI (the one in Tools › Enhance Image). The first use downloads the AI model. Not on Compatible builds or phones too weak for AI: it throws "AI upscaling isn't available on this device". |

### Frames

`am.frames` reads the real frames of a video (one you picked, a project video from `am.project.media()`, or one the tool made):

- `{times: [0, 40, 80]}` takes the frame nearest each time; `{from: 0, to: 2000}` takes every frame between, and `step: 100`
  takes one every 100 ms instead.
- `side` (16 to 4096, default 512) is the longest side; frames keep their shape and are turned the way the video is shown.
- `as: "png"` (default) gives PNG pictures; `as: "rgba"` gives raw files of `width × height × 4` bytes (red, green, blue, alpha)
  that a WebAssembly module can read with `readFile`.
- At most 600 frames a call; every frame counts toward the run's 2 GB of files, and Cancel stops between frames.

`am.encode(list, {fps})` puts pictures (or raw frames with `{width, height}`) back together as a video, which
`am.project.addMedia` adds as a clip. A simple frame-doubling tool:

```js
function run(input, am) {
  const shots = am.frames(input.video, {from: 0, to: 3000, side: 720, as: "rgba"});
  const blend = am.wasm.load("blend.wasm");
  const out = [];
  for (let i = 0; i < shots.length; i++) {
    out.push(shots[i].file);
    if (i + 1 == shots.length) break;
    const size = blend.readFile(shots[i].file, blend.call("a_ptr"));
    blend.readFile(shots[i + 1].file, blend.call("b_ptr"));
    blend.call("mix", size);
    out.push(blend.writeFile(blend.call("out_ptr"), size, "mid" + i + ".rgba"));
    am.progress(i / shots.length);
  }
  const clip = am.encode(out, {fps: 60, width: shots[0].width, height: shots[0].height});
  am.project.addMedia(clip, {at: 0});
  return clip;
}
```

### Clipboard (`clipboard`)

| Call | What it does |
|---|---|
| `am.clipboard.copy(picture)` | Copies a picture the tool made (for example from `am.project.frame()`) to the clipboard. Returns `true` when it worked. |

### Saving (`save`)

| Call | What it does |
|---|---|
| `am.save(file)` | Saves a picture or video the tool made to the gallery (Pictures or Movies › AbsentMotion; on computers the Pictures and Videos folders). Returns where it went. At most 10 a run. |

### Internet (`network`, `download`)

| Call | Does |
|---|---|
| `am.fetch(url, {as: "json"})` | GET from an `https://` address on a declared host; text or JSON, at most 2 MB, 100 a run. |
| `am.download(url, {name})` | Downloads a file into the run (needs `download`); at most `maxMb` each, 20 a run. |

Only the exact hosts you list, only https on port 443, and never addresses inside the person's network. Redirects to other hosts
are refused.

## Permissions

```json
"permissions": {"project": true, "storage": true, "network": {"hosts": ["api.example.com"]}, "download": {"maxMb": 20}}
```

| Permission | What people see before adding |
|---|---|
| `media` | Opens the videos, pictures and sounds you pick and makes new files from them |
| `storage` | Keeps its own files on this device |
| `project` | Reads and changes the open project (shown in red) |
| `theme` | Changes the background of Home |
| `haptics` | Vibrates the phone |
| `clipboard` | Copies pictures to the clipboard |
| `save` | Saves pictures and videos to your gallery |
| `network` | Connects to the internet, and the list of hosts (red) |
| `download` | Downloads files, up to N MB each (red; needs `network`) |

Buttons, the badge and ticks are listed too. When an update asks for more, the new lines are marked **New** before people
update. Ask only for what you use: the review sends back tools that ask for more.

Never possible, whatever a tool asks: reading other files, other apps or other projects, the camera or microphone, sockets,
running programs, changing app settings, installing other tools, or doing anything after the app is closed.

## Limits

| | Limit |
|---|---|
| Memory | 64 MB of JavaScript memory (32 MB on 32-bit phones); 1 MB stack |
| Package | 100 MB (see [The package](#the-package)) |
| Work | A budget of JavaScript steps between app calls and in total; `onButton` and `onTick` get a quarter of what `run` gets |
| Time | 20 seconds without an app call ends a run (5 seconds for events) |
| WebAssembly | 2 billion instructions, 64 MB of memory (32 MB on 32-bit) per module, up to 512 MB for signed tools on big phones, 4 modules per call |
| Frames | 600 per `am.frames` or `am.encode` call |
| Files a run makes | 2 GB in all, 200 results |
| Ticks | One `onTick` a second, only while a project is open and the app is in front |

When a limit is hit, the call ends with "the tool ran too long" or "out of memory". Stop and Cancel always work.

## JavaScript in tools

Tools run on QuickJS (modern JavaScript: `let`, `const`, arrow functions, classes, `Map`, `Set`, `JSON`, `Math`, regular
expressions, template strings).

Not there, on purpose: `eval`, `new Function`, `import`, `require`, `Date`, `Promise`/`async`, timers (`setTimeout`), typed
arrays, `Proxy`, `WeakRef`, `SharedArrayBuffer`, the DOM and `fetch` (use `am.fetch`). Code must be readable: minified or
obfuscated code is sent back in review.

## WebAssembly (Rust or C)

Use WebAssembly for maths that is too slow in JavaScript (physics, image maths, audio analysis). The JavaScript stays the glue:
it reads the event, calls the module, and calls `am`.

```js
const sim = am.wasm.load("physics.wasm");
const ptr = sim.call("bodies_ptr");
sim.write("f32", ptr, [x, y, halfWidth, halfHeight]);
sim.call("simulate", 1, 90, 30, 2400);
const track = sim.read("f32", sim.call("track_ptr"), 270);
```

| Member | Does |
|---|---|
| `exports` | Names of the exported functions. |
| `call(name, ...args)` | Calls an export. Numbers go in as the export's types (`i64` takes a number or a BigInt). Returns `undefined`, a number, or a list for several results. |
| `read(type, ptr, count)` | Reads `count` values from the module's exported `memory`: `u8`, `i8`, `u16`, `i16`, `u32`, `i32`, `f32`, `f64`. At most 1,000,000. |
| `write(type, ptr, values)` | Writes a list of numbers. |
| `text(ptr, length)` | Reads UTF-8 text. |
| `readFile(file, ptr)` | Copies a file handle's bytes (a raw frame, a picture, a sound, at most 32 MB) into memory at `ptr`; returns the byte count. |
| `writeFile(ptr, length, name)` | Saves `length` bytes from memory as a new file of the run and returns its handle (a `.rgba` name makes a raw frame for `am.encode`; `.png`, `.wav` and so on work with the other calls). |

Pass arrays through a static buffer the module exports a pointer to, as above.

What modules may use: WebAssembly 1.0 with sign extension, saturating float-to-int, bulk memory and multi-value (what Rust and
clang make by default). No SIMD, threads, exceptions or other proposals. Imports from module `env` or `am`, nothing else:
`sin cos tan asin acos atan atan2 exp log pow fmod` (f64) and `sinf cosf tanf atan2f expf logf powf fmodf` (f32), and
`am_print(ptr, len)` for a log line. A trap ends the call with "WebAssembly: <reason>", for example "WebAssembly: unreachable" or
"WebAssembly: out of bounds memory access".

### Rust

`Cargo.toml`:

```toml
[package]
name = "physics"
version = "1.0.0"
edition = "2021"

[lib]
crate-type = ["cdylib"]

[profile.release]
panic = "abort"
opt-level = "s"
```

`src/lib.rs`:

```rust
#![no_std]

#[panic_handler]
fn panic(_: &core::panic::PanicInfo) -> ! {
    core::arch::wasm32::unreachable()
}

static mut DATA: [f32; 4096] = [0.0; 4096];

#[no_mangle]
pub extern "C" fn data_ptr() -> *mut f32 {
    unsafe { core::ptr::addr_of_mut!(DATA).cast() }
}

#[no_mangle]
pub extern "C" fn fall(n: i32, dt: f32, gravity: f32) {
    let data = unsafe { &mut *core::ptr::addr_of_mut!(DATA) };
    for p in data.chunks_exact_mut(2).take(n.clamp(0, 2048) as usize) {
        p[1] += gravity * dt;
        p[0] += p[1] * dt;
    }
}
```

```sh
rustup target add wasm32-unknown-unknown
cargo build --release --target wasm32-unknown-unknown
cp target/wasm32-unknown-unknown/release/physics.wasm my-tool/
```

`no_std` has no `f32::sin`: declare `extern "C" { fn sinf(x: f32) -> f32; }` to use the app's, or use the `libm` crate.
A panic becomes a trap.

### C

```c
#define EXPORT(name) __attribute__((export_name(#name)))
static float data[4096];
EXPORT(data_ptr) float* data_ptr(void) { return data; }
EXPORT(fall) void fall(int n, float dt, float g) { for (int i = 0; i < n && i < 2048; i++) { data[2 * i + 1] += g * dt; data[2 * i] += data[2 * i + 1] * dt; } }
```

```sh
clang --target=wasm32 -O2 -nostdlib -fno-builtin -Wl,--no-entry -Wl,--export-dynamic -Wl,--allow-undefined -Wl,--strip-all -o fall.wasm fall.c
```

You need a clang with `wasm-ld` next to it (the Android NDK's `toolchains/llvm/prebuilt/<host>/bin`, LLVM from your package
manager, or wasi-sdk). There is no C library.

Send the Rust or C source with the tool. The review rebuilds the module and compares it.

## Logo

Every tool has `logo.svg`, drawn like the app's own icons so tools sit well next to Crop and AI:

- A line icon on a 24 × 24 grid: `viewBox="0 0 24 24"`, drawn inside about 2 to 22.
- One colour, set by the app: `stroke="currentColor"` (and `fill="currentColor"` only for small solid parts), `fill="none"` elsewhere.
- Stroke width 1.8, round ends and corners: `stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"`.
- Simple shapes that read at 18 pixels; no text, no fine detail.
- Only `<svg>`, `<g>` and `<path d="...">`. Allowed attributes: `fill`, `stroke`, `stroke-width`, `stroke-linecap`,
  `stroke-linejoin`, `stroke-miterlimit`, `fill-rule`, `clip-rule`, `opacity`, `fill-opacity`, `stroke-opacity` (and `viewBox`,
  `width`, `height`, `version`, `xmlns` on the root). No colours, styles, gradients, images, links, scripts or text.
  At most 200 elements and 16 KB.
- Do not use the AbsentMotion logo, other apps' logos or a tick mark that looks like a badge.

The app refuses a logo that breaks these rules ("The tool's logo.svg isn't a plain icon of shapes.").

## Testing your tool

**AbsentMotion Tester** is the latest AbsentMotion with tool verification off, for Android, Mac and Windows. Download it from
[AbsentMotion-Testing](https://github.com/Comett1225/AbsentMotion-Testing/releases). It is a separate app next to
AbsentMotion, with its own projects and settings. Then:

- Home › Tools › Added tools has **Add from file**. Pick your `.amtool`; the app shows its permissions as people will see them,
  with "Not checked: tool verification is off" instead of "Signed by AbsentMotion".
- Everything else works as for a signed tool: permissions, limits, one undo step.
- AbsentMotion itself still refuses unsigned tools ("This tool is not signed by AbsentMotion.").

The tester apps are built from this repository with `-PtesterBuild=true` on release builds (Android `assembleFossRelease`, computers `packageDmg` or `createRelease`).

A **developer build** of either app also has verification off:

```sh
./gradlew :app:installFossDebug -PtoolVerificationOff=true
cd pc && ./gradlew run -PtoolVerificationOff=true
```

It shows "Tool verification is off: tools are not checked and may be unsafe." when it starts. Release and packaged builds refuse
`-PtoolVerificationOff` ("toolVerificationOff is for debug builds only ..."); `tools/tool_verify_check.sh` checks this.

To try the maths of a WebAssembly module quickly, keep a small `run` that calls it and returns the numbers as text.

## Sending your tool

1. Make sure it works in a developer build and `java tools/ToolPack.java pack` makes a package without "left out" lines.
2. Put the folder (or the unsigned `.amtool`) and the Rust or C source of any `.wasm` on a file hosting site that anyone with
   the link can download from.
3. Send the link with the Community form (the link is at the top of the Community tab) and choose **Tool**. Say what the tool
   does and why it needs each permission.
4. The maintainer reads the code, runs it in a scanner that records what it does (app calls, permissions used, addresses it
   tries, files, time and memory) and checks it against what it asks for. Tools that hide what they do, reach hosts they did
   not list, or ask for more than they use are sent back with the reason.
5. When it passes, the maintainer signs it and adds it to Community under `tools/`. Your name stays as the creator.

## Updates and removal

- An update is a new package with a higher `version`. People see the new permissions marked **New** before they update.
  A lower version is refused, also after the tool was removed. The same version with other files is refused too.
- A tool's page in Home › Tools turns it off and on, changes its settings, and removes it with everything it kept.
- If a signed tool turns out to be unsafe, the maintainer lists it in Community, and every app that opens Community turns it
  off: "AbsentMotion turned this tool off because it isn't safe."

## Error messages

| Message | Why |
|---|---|
| This tool is not signed by AbsentMotion. | No signature, a changed file, or another key. |
| tool.json has a missing or wrong value: X | Check the key X against the tables above. |
| The tool's logo.svg isn't a plain icon of shapes. | See [Logo](#logo). |
| Update AbsentMotion to use this tool. | `minVersion` or `api` is newer than the app. |
| A newer version of this tool was already added (N). | Raise `version`. |
| main.js has no function onButton | Declare it with `function onButton(id, event, am) {}`. |
| am.X is not a function / cannot read property of undefined | The tool did not ask for the permission that call needs. |
| the tool ran too long | A loop that does not end, or too much work for one call. |
| WebAssembly: ... | A trap or a module the app can't load. |
| X is not a sound file this app can play. | A file named like a sound whose first bytes are not that kind of sound. |
| The tool is too big. | Over the size table in [The package](#the-package) for its trust level. |
