# AppImage packaging and the glibc baseline

Current state (see `linux/README.md` and `linux/package.sh`):

- `package.sh` produces a `.deb`, a `.tar.gz` and an AppImage. The AppImage is the Compose app folder with a
  type 2 runtime in front of it (`appimagetool --runtime-file "$APPIMAGE_RUNTIME"`).
- The native build targets glibc 2.35 and newer: `linux/native/glibc_compat.c` remaps the few newer glibc
  symbols an Ubuntu 24.04 compiler picks, and Skia links libstdc++ statically. Practically that means
  Ubuntu 22.04 / Debian 12 and newer. `linux/distro_check.sh` verifies Ubuntu 22.04, 24.04, Debian 12,
  Linux Mint 22, Fedora, Arch and openSUSE Tumbleweed.

## What issue #167 asks

Older distributions (glibc < 2.35, e.g. Debian 10/11, RHEL/CentOS 7-8) cannot run the current AppImage.
The request is to base the AppImage on onelf / AnyLinux-AppImages, which produce AppImages that run on
much older glibc (their baseline is glibc 2.17).

## What a migration involves

This is a packaging change, not an app-code change. The maintainer steps are:

1. **Build the whole native stack against the old glibc.** onelf-style images only help if every native
   binary in the AppDir (the app's `libamdesktop.so`, Skia, FFamp and its codec libraries) is built for
   the old baseline. Building inside the onelf/AnyLinux Docker builder images (or an old-glibc sysroot)
   replaces the Ubuntu 24.04 build machine for the AppImage variant only; the `.deb` and `.tar.gz`
   artifacts can stay as they are.
2. **Swap the runtime step.** Replace the `appimagetool --runtime-file ...` line in `linux/package.sh`
   with the onelf/AnyLinux packer invocation for the same AppDir layout (`AppRun`, `.desktop`, icon,
   `bin/absentmotion.sh`). The AppDir contents do not change.
3. **Re-check the parts that assume a modern system**: Vulkan/VA-API are loaded at runtime and already
   degrade gracefully; the `start.sh` fallbacks (fonts via fontconfig, `LC_CTYPE`, class archive in
   `~/.cache`) are distribution-independent.
4. **Extend `linux/distro_check.sh`** with an old-glibc container (e.g. Debian 10 or CentOS 7) and run
   the same unpack, install, headless-render and `--warmup` checks there.
5. **Publish alongside, not instead of**: keep the current AppImage (glibc 2.35) and ship the onelf one
   as a second artifact (plus checksums) until the old distributions are confirmed working, then decide
   whether it becomes the only AppImage.

## Blockers

- Needs a maintainer-run build in the onelf/AnyLinux builder environment (network + Docker); it cannot
  be produced from a normal checkout by CI alone today because `package.sh` expects a locally built
  Compose distributable and an operator-provided `APPIMAGE_RUNTIME`.
- FFamp's codec libraries (`third_party/FFamp/third_party/build_linux.sh`, x86_64 only, needs NASM)
  must also be rebuilt against the old glibc for the new AppImage; arm64 currently has no FFamp build.
