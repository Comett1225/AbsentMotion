# windows

What only Windows uses: the native build (`build.ps1`, using `native/windows.cmake`), a compatibility header for MSVC
(`native/compat`) and the app icon (`AbsentMotion.ico`, made by `tools/icon/make_icon.py`). The engine draws with Vulkan
(`../pc/native/gpu_vulkan.cpp`, shared with Linux), else with OpenGL 3.0 or newer (`../pc/native/gpu_gl.cpp`, for graphics cards
without a Vulkan driver), else on the CPU; `AM_SKIP_VULKAN=1` skips Vulkan (OpenGL, else the CPU).

Needs Visual Studio Build Tools with clang-cl (C and C++ both go through clang-cl) and Skia built for Windows (`SKIA_DIR`:
the libraries come from `out/win-ft-x64`, `icudtl.dat` from `out/win-x64` or, without that folder, from
`out/win-ft-x64`). `out/win-ft-x64/args.gn` is `target_cpu = "x64"`,
`clang_win` and `win_vc` (the LLVM and Visual C++ folders) followed by `skia-args.gn`. Before building Skia, apply the patches in
`../tools/skia-patches` to `SKIA_DIR` the way `tools/build_skia.sh` does: `git apply` each one, unless
`git apply --reverse --check` shows it is already applied. Then
`ninja -C out/win-ft-x64 skia skparagraph skshaper skunicode_core skunicode_icu`. `build.ps1` copies Skia's `icudtl.dat`
next to `amdesktop.dll`; Skia's ICU loader looks there after the program folder, so text shaping works in the app, the
tests and `gradlew run`.

Set `FFAMP_DEPS` to the folder `../third_party/FFamp/third_party/build_windows.sh` made, with NASM on `PATH`: FFamp
(`../third_party/FFamp`) is linked into `amdesktop.dll` and reads, plays, exports and converts all media; the app has no
FFmpeg. FFamp decodes through Media Foundation (on the GPU when it can) and falls back to its software libraries on Windows
editions without it.

`cd ..\pc`, then `gradlew createDistributable` builds the app and `gradlew packageAmpack` the Windows download (the
one-file setup, see below). There is no MSI any more: a release ships the setup and the `.ampack` only. Apps 5.0.3 to 5.2.3 that were installed from
an MSI cannot install the setup by themselves; they download it and open it, and the setup takes over the MSI install (see below).

## launcher

`setup/launcher.cpp` is the app's own `AbsentMotion.exe`. `gradlew createDistributable` builds it with the setup program
(same CMake project) and copies it over jpackage's launcher in the app folder, so the one-file setup and the `.ampack` both carry it. It starts the app the way jpackage's launcher did: it reads
`app\AbsentMotion.cfg` (class path, main class and `java-options`, with `$APPDIR`, `$BINDIR` and `$ROOTDIR` filled in),
adds `-Djpackage.app-path`, appends the `app` folder to `PATH`, makes `runtime\bin` the DLL directory, loads `jli.dll` and
calls `JLI_Launch` with the same arguments followed by its own command line (files opened through the file types or dropped
on it). Java runs in the launcher's own process; jpackage's launcher started a second copy of itself for it. Paths stay
UTF-16 until they reach Java and the manifest sets the UTF-8 code page, so the app starts from folders whose names the PC's
"language for non-Unicode programs" cannot write (jpackage's launcher stopped there with "could not find java.dll") and file
names in any language reach the app intact. Before Java starts, the launcher opens the files it cannot start without (the
config, the class path, `jli.dll`, `java.dll`, `jvm.dll`, `jvm.cfg`, `modules`) and loads `jli.dll` and `jvm.dll`; when one
is missing or Windows refuses it (an antivirus, Smart App Control) it names the file in a message instead of closing without
a word. It carries the app icon and the same version information as the setup program, so it can be signed with it.

## One command

`ci_build.ps1` builds everything above from a clean checkout (`git clone --recurse-submodules`), and the GitHub Actions workflow
`../.github/workflows/windows.yml` runs it. It needs Visual Studio or its Build Tools with the C++ x64 tools, CMake, Git for
Windows and Python 3; everything else is downloaded at pinned versions and checked against SHA-256 sums written in the script:
LLVM (clang-cl, used instead of `C:\Program Files\LLVM` through `AM_LLVM`, so a newer Visual Studio library never meets an older
clang), NASM, Ninja, the JetBrains Runtime (JDK 21; Gradle runs on it, so the app's runtime gets its JetBrains-signed
DLLs), Android's `android.jar` (only to compile against), Meson, Skia at the commit in `../tools/build_skia.sh` with
`../tools/skia-patches` and the args in `skia-args.gn` (gn built from source at the commit in `../tools/build_gn.sh`), and
FFamp's libraries through FFamp's `build_windows.sh`. Downloads, tools, Skia and the libraries go to `-Work` (default
`build/windows`) and are reused by later runs while their pins stay the same.

`.\windows\ci_build.ps1` makes the app folder (`pc/build/compose/binaries/main/app/AbsentMotion`, with the launcher and the
setup program from `setup/`) and, in `pc/build/compose/binaries/main/windows`, `AbsentMotion-<version>-windows-x64-setup.exe`
and `-windows-x64.ampack`. The app step stops when the folder has an unsigned program other
than `AbsentMotion.exe`, `AbsentMotionSetup.exe`, `app/resources/amdesktop.dll` and Skiko's `app/skiko-windows-x64.dll`.
`-Step skia` builds only Skia, `-Step libraries` only FFamp's libraries (their quiet commands' output goes to `ffamp-libraries.log` in
`-Work`, and its end is printed if one fails), `-Step app` stops after the app folder, and `-Step installers` packs the
setup and the `.ampack` from an existing app folder (`-App`), so signed programs can be put into the folder first. Both carry the
folder's own `AbsentMotionSetup.exe` (`-SetupFromApp`), so the signed one is installed.

## Signing

The workflow signs through SignPath (`signpath/`): first the programs built from this repository in the app folder
(`AbsentMotion.exe`, `AbsentMotionSetup.exe` and `app/resources/amdesktop.dll`, artifact configuration `windows-app`), then it
packs the setup and the `.ampack` from the signed folder and signs the setup program (`windows-installers`). Programs made by
other projects are not signed with the project's certificate: the Java runtime's come signed by JetBrains and Microsoft, Skiko's
DLL stays unsigned. A push to the `win-sign` branch signs with the `test-signing` policy. A release is signed by starting the
workflow by hand on the release's tag with `release-signing`, which waits for an approval in SignPath. The API token is the
repository secret `SIGNPATH_API_TOKEN`. The signed files are the workflow's artifact.

## setup

`setup/` is AbsentMotion's own installer and updater, with its own window instead of the Windows Installer wizard.
`setup/build.ps1` builds `AbsentMotionSetup.exe` (a small native program drawn with Direct2D) and `ampack.exe`, and packs the
app image from `gradlew createDistributable` into `pc/build/compose/binaries/main/setup/`:

- `AbsentMotion-<version>-windows-x64-setup.exe`: the Windows download, one file to run. It installs for the current Windows
  account without admin rights, adds Start menu and desktop shortcuts and an Apps entry with an uninstaller, then opens the
  app. Its first screen asks for the language, set to Windows' display language (the first of the user's preferred UI
  languages the setup has, else the user locale, else English); the dropdown is a Windows menu with every language in its
  own name. The whole window follows the choice. Arabic, Persian, Urdu and Hebrew mirror it: the close button, logo and
  buttons swap sides and the bar fills from the right, while paths stay left to right. When the user picks a language other
  than Windows' own and the app has it, the setup writes it to `%APPDATA%\AbsentMotion\prefs\language.properties`
  (`tag=<language>`), the file the app's own language setting uses; Hebrew is offered in the setup only and its hint says
  the app opens in English. Updates and uninstalls speak the app's language. The texts are in `setup/strings.h`, one block
  per language, with `{name}`-style placeholders; names, numbers and paths go in Unicode isolates so they keep their own
  direction.
  The second screen shows the folder: `%LOCALAPPDATA%\Programs\AbsentMotion`, the folder of an existing install, or the
  folder of an MSI install. Under it the setup shows how much it needs (the app, 4 KB a file and 64 MB to spare) and how much
  is free on that drive, with a bar for how full the drive is. Browse… (or a click on the folder) opens the Windows folder
  picker; like other installers, the setup then installs into an `AbsentMotion` folder inside the chosen one, or into the
  chosen folder itself when it is named AbsentMotion or already holds the app. A folder Windows protects (Windows, Program
  Files, ProgramData, where the app could not update itself), one it may not write to, one on a disk without room (the
  message says how much to free up) or with too long a path shows the reason in red and Install stays off until another
  folder is chosen. Back returns to the language. Choosing another folder for an existing install moves it: the old
  folder's app files are deleted, files you added there stay. The Apps entry records the folder, so repairs, in-app
  updates and uninstalling use it. `--quiet` skips both screens; `--dir` sets the folder it shows. If the disk fills up
  while unpacking, the message also says how much is needed and how much to free up.
- `AbsentMotion-<version>-windows-x64.ampack`: the same package without the program, for in-app updates. An app that finds
  `AbsentMotionSetup.exe` next to its launcher downloads the signed `.ampack` and runs a copy of its own setup program with no
  further clicks. The setup unpacks next to the app, waits for the app to quit, closes every program still running from the app folder (a polite
  close, then ended after 5 s), swaps the two folders and opens the new version. When Windows refuses to rename the app
  folder because another program has a file in it open (a virus scanner, an overlay or screen recorder, or a program started
  from the app whose current folder is there), the setup moves the app's files aside and the new ones in one by one, which
  Windows allows for files opened with delete sharing; a file held without it stops the update and the result file gets a
  `held by <programs>` line before the `fail` line, which the app shows. An app that still shows a window a minute after
  the update began (an export or an unsaved project kept it open) is asked to close once more and never ended: the update stops
  with `the app did not close`. If anything fails, the old version stays and opens again.

MSI installs made by 5.4.3 and older carry the setup next to `AbsentMotion.exe`, so they update through it. That first setup
update moves the install off Windows Installer: it moves the old folder aside, removes the MSI product with `msiexec /x` (passing `INSTALLDIR` for that folder and
`MSIRESTARTMANAGERCONTROL=Disable`, so nothing outside it is touched or closed), puts the new version in place and adds its
own Apps entry, Start menu shortcut and `.absproj`/`.amproj` file types. If Windows Installer cannot remove the MSI (for
example errors 1303 or 1307 when it may not write `Config.Msi` on another drive), the setup tries once more with
`DISABLEROLLBACK=1`; if that fails too, the update still goes ahead: the MSI product stays registered with its Apps entry
hidden (`SystemComponent`), so it cannot be uninstalled over the new files by mistake, its shortcuts keep working, and the
next update tries to remove it again. Running the setup by hand over an MSI install does the same: it picks the MSI
install's folder, moves it aside after unpacking, removes the MSI product and keeps the desktop shortcut. `gradlew packageAmpack` writes the `.ampack` and the
one-file setup into `pc/build/compose/binaries/main/ampack/`.

During an update the setup appends to the `--result` file: `started`, then `stage verify`, `stage close`, `stage msi`,
`stage swap` and `stage register`, and last `ok <version>` or `fail <reason>`. The app reads the last line on its next start
and explains a failure. The package uses the LZMS compression and SHA-256 built into Windows, so no third-party code is
added. Command line: `--dir`, `--name`, `--no-launch`, `--quiet`, `--log`, `--uninstall`,
`--update --payload <file> --wait-pid <pid> --result <file>` and `--probe`.

Every unpacked file is read back and compared with the package (its size and the SHA-256 of each 4 MB part, taken while
unpacking) before anything is swapped. A file that is missing, cannot be opened or differs is unpacked again, after 1 s and
after 2 s; if it still fails, the setup names it as removed or blocked by Windows Security or another antivirus and says to
allow it under Protection history (an update stops with `fail security software blocked or removed a file`). Opening a file
that is busy (an antivirus scan) is retried for up to 6 s. Before unpacking, the setup checks the payload's SHA-256, that it
may write next to the app folder and that the disk has room for the whole app (it says how much is needed and how much to
free up); an install offers Try again for these. A desktop shortcut Windows refuses (Controlled folder access) is left out
and said once. A setup that cannot show its window answers every question with Cancel instead of waiting.

Running the setup again repairs an install: it unpacks every file fresh, also when the app itself or the Start menu shortcut
was deleted. A folder left by an install or update that stopped half-way is handled first: if the app folder is missing and
`<folder>.old` holds the app (stopped between the two renames), it is put back; otherwise files you added are moved out of
`<folder>.old` and it is deleted. Uninstalling moves the running setup out of the app folder (to `%TEMP%` as
`AbsentMotionSetup-<pid>.tmp`, which the next setup run deletes) instead of starting a copy of itself or a command shell; it
then deletes the folder, its shortcuts, its Apps entry and file types (and the file type keys it leaves empty) and, when it
used the default log, its log.

The setup also does what Windows Installer did for an install, except keeping a backup of every file. It writes the list of
installed files to `AbsentMotionSetup.files`, so an update or an uninstall keeps files a user added to the app folder
(everything outside `app\` and `runtime\` that is not on the list). It refuses to put an older version over a newer one unless
asked (`--quiet` always refuses). When files are in use it asks Windows Restart Manager which programs hold them and names
them, without closing anything outside the app folder. The Apps entry carries `VersionMajor` and `VersionMinor`.

`build.ps1 -StubOnly` builds only the setup
program and the launcher; `-UpgradeCode` and `-DefaultName` make a test build that never matches a real install. With Smart App Control on,
Windows refuses unsigned programs, so sign the setup before relying on it there.
