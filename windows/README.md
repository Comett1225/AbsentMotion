# windows

What only Windows uses: the native build (`build.ps1`, using `native/windows.cmake`), a compatibility header for MSVC
(`native/compat`) and the app icon (`AbsentMotion.ico`, made from the Android store icon). The engine draws with Vulkan
(`../pc/native/gpu_vulkan.cpp`, shared with Linux).

Needs Visual Studio Build Tools with clang-cl (C and C++ both go through clang-cl) and Skia built for Windows (`SKIA_DIR`:
the libraries come from `out/win-ft-x64`, `icudtl.dat` from `out/win-x64`). Before building Skia, apply the patches in
`../tools/skia-patches` to `SKIA_DIR` the way `tools/build_skia.sh` does: `git apply` each one, unless
`git apply --reverse --check` shows it is already applied. Then
`ninja -C out/win-ft-x64 skia skparagraph skshaper skunicode_core skunicode_icu`. `build.ps1` copies Skia's `icudtl.dat`
next to `amdesktop.dll`; Skia's ICU loader looks there after the program folder, so text shaping works in the app, the
tests and `gradlew run`.

Set `FFAMP_DEPS` to the folder `../third_party/FFamp/third_party/build_windows.sh` made, with NASM on `PATH`: FFamp
(`../third_party/FFamp`) is linked into `amdesktop.dll` and reads, plays, exports and converts all media; the app has no
FFmpeg. FFamp decodes through Media Foundation (on the GPU when it can) and falls back to its software libraries on Windows
editions without it.

`cd ..\pc`, then `gradlew createDistributable` builds the app and `gradlew packageMsi` the per-user installer (Compose
downloads WiX for it). `packageMsi` then runs `msi.ps1` on the MSI: it takes out jpackage's unsigned custom-action DLL (its
version check and the "folder is not empty" question) and the path check of the folder page, so an install runs no DLL from the
package (Windows stops an install with error 1723 when antivirus or Smart App Control blocks one); WiX's signed action that
empties the app folder runs only on uninstall.

## One command

`ci_build.ps1` builds everything above from a clean checkout (`git clone --recurse-submodules`), and the GitHub Actions
workflow `../.github/workflows/windows.yml` runs it. It needs Visual Studio or its Build Tools with the C++ x64 tools, CMake,
Git for Windows and Python 3; everything else is downloaded at pinned versions and checked against SHA-256 sums written in
the script: LLVM (clang-cl, used instead of `C:\Program Files\LLVM` through `AM_LLVM`, so a newer Visual Studio library never
meets an older clang), NASM, Ninja, WiX 3.11, the JetBrains Runtime (JDK 21), Android's
`android.jar` (only to compile against), Meson, Skia at the commit in `../tools/build_skia.sh` with `../tools/skia-patches`
and the args in `skia-args.gn` (gn built from source at the commit in `../tools/build_gn.sh`), and FFamp's libraries
through FFamp's `build_windows.sh`. Downloads, tools, Skia and the libraries go to `-Work` (default `build/windows`) and are
reused by later runs while their pins stay the same.

`.\windows\ci_build.ps1` makes the app folder (`pc/build/compose/binaries/main/app/AbsentMotion`) and, in
`pc/build/compose/binaries/main/windows`, `AbsentMotion-<version>-windows-x64.msi`, `-windows-x64-setup.exe` and
`-windows-x64.ampack`. `-Step skia` builds only Skia, `-Step libraries` only FFamp's libraries (their quiet commands' output
goes to `ffamp-libraries.log` in `-Work`, and its end is printed if one fails), `-Step app` stops after the app folder, and
`-Step installers` packs the installers from an existing app folder (`-App`), so signed programs can be put into the folder
first. The MSI is made from the app folder with `jpackage --app-image`, with the same options `gradlew packageMsi` uses.

## Signing

The workflow signs through SignPath (`signpath/`): first the programs built from this repository in the app folder
(`AbsentMotion.exe`, `AbsentMotionSetup.exe` and `app/resources/amdesktop.dll`, artifact configuration `windows-app`), then it
packs the installers from the signed folder and signs the setup program and the MSI (`windows-installers`). Programs made by
other projects (the JetBrains Runtime, Skiko) are not signed with the project's certificate. Manual runs use the
`test-signing` policy unless `release-signing` is picked; tags `v*` use `release-signing`, which waits for an approval in
SignPath. The API token is the repository secret `SIGNPATH_API_TOKEN`. The signed files are the workflow's artifact; releases
are published as before.

## setup

`setup/` is AbsentMotion's own installer and updater, with its own window instead of the Windows Installer wizard.
`setup/build.ps1` builds `AbsentMotionSetup.exe` (a small native program drawn with Direct2D) and `ampack.exe`, and packs the
app image from `gradlew createDistributable` into `pc/build/compose/binaries/main/setup/`:

- `AbsentMotion-<version>-windows-x64-setup.exe`: one file to download and run. It installs for the current Windows account
  into `%LOCALAPPDATA%\Programs\AbsentMotion` without prompts or admin rights, adds Start menu and desktop shortcuts and an
  Apps entry with an uninstaller, then opens the app.
- `AbsentMotion-<version>-windows-x64.ampack`: the same package without the program, for in-app updates. An app that finds
  `AbsentMotionSetup.exe` next to its launcher downloads the signed `.ampack` and runs a copy of its own setup program with no
  further clicks. The setup unpacks next to the app, waits for the app to quit, closes every program still running from the app folder (a polite
  close, then ended after 5 s), swaps the two folders and opens the new version. An app that still shows a window a minute after
  the update began (an export or an unsaved project kept it open) is asked to close once more and never ended: the update stops
  with `the app did not close`. If anything fails, the old version stays and opens again.

`gradlew packageMsi` builds the setup program first and ships it next to `AbsentMotion.exe` (jpackage `--app-content`), so an
MSI install updates through the setup from its next update on. That first setup update moves the install off Windows
Installer: it moves the old folder aside, removes the MSI product with `msiexec /x` (passing `INSTALLDIR` for that folder and
`MSIRESTARTMANAGERCONTROL=Disable`, so nothing outside it is touched or closed), puts the new version in place and adds its
own Apps entry, Start menu shortcut and `.absproj`/`.amproj` file types. `gradlew packageAmpack` writes the `.ampack` and the
one-file setup into `pc/build/compose/binaries/main/ampack/`.

During an update the setup appends to the `--result` file: `started`, then `stage verify`, `stage close`, `stage msi`,
`stage swap` and `stage register`, and last `ok <version>` or `fail <reason>`. The app reads the last line on its next start
and explains a failure. The package uses the LZMS compression and SHA-256 built into Windows, so no third-party code is
added. Command line: `--dir`, `--name`, `--no-launch`, `--quiet`, `--log`, `--uninstall`,
`--update --payload <file> --wait-pid <pid> --result <file>` and `--probe`.

The setup also does what Windows Installer did for an install, except keeping a backup of every file. It writes the list of
installed files to `AbsentMotionSetup.files`, so an update or an uninstall keeps files a user added to the app folder
(everything outside `app\` and `runtime\` that is not on the list). It refuses to put an older version over a newer one unless
asked (`--quiet` always refuses). When files are in use it asks Windows Restart Manager which programs hold them and names
them, without closing anything outside the app folder. The Apps entry carries `VersionMajor` and `VersionMinor`.

`build.ps1 -StubOnly` builds only the setup
program; `-UpgradeCode` and `-DefaultName` make a test build that never matches a real install. With Smart App Control on,
Windows refuses unsigned programs, so sign the setup before relying on it there.
