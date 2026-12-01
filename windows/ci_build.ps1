param(
    [ValidateSet('all', 'skia', 'libraries', 'app', 'installers')][string]$Step = 'all',
    [string]$Work = '',
    [string]$App = '',
    [string]$Out = '',
    [int]$Jobs = [Environment]::ProcessorCount
)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$root = Split-Path -Parent $PSScriptRoot
if (-not $Work) { $Work = Join-Path $root 'build/windows' }
if (-not $App) { $App = Join-Path $root 'pc/build/compose/binaries/main/app/AbsentMotion' }
if (-not $Out) { $Out = Join-Path $root 'pc/build/compose/binaries/main/windows' }
New-Item -ItemType Directory -Force $Work | Out-Null
$Work = (Resolve-Path $Work).Path
$version = ((Get-Content (Join-Path $root 'version.properties')) | Where-Object { $_ -like 'versionName=*' } | Select-Object -First 1).Split('=')[1].Trim()
$tar = Join-Path $env:SystemRoot 'System32/tar.exe'

function Say($message) { Write-Host ('[{0:HH:mm:ss}] {1}' -f (Get-Date), $message) }

function Run {
    $exe, $rest = $args
    & $exe @rest | Out-Host
    if ($LASTEXITCODE -ne 0) { throw "$args failed with exit code $LASTEXITCODE" }
}

function TextHash($text) {
    (Get-FileHash -Algorithm SHA256 -InputStream ([IO.MemoryStream]::new([Text.Encoding]::UTF8.GetBytes($text)))).Hash
}

function Fetch($url, $sha256, $name) {
    $dir = Join-Path $Work 'downloads'
    New-Item -ItemType Directory -Force $dir | Out-Null
    $file = Join-Path $dir $name
    if (-not (Test-Path $file) -or (Get-FileHash $file -Algorithm SHA256).Hash -ne $sha256) {
        Run curl.exe -fsSL --retry 3 -o "$file.part" $url
        Move-Item -Force "$file.part" $file
    }
    $got = (Get-FileHash $file -Algorithm SHA256).Hash.ToLower()
    if ($got -ne $sha256) { throw "checksum of $name is $got, expected $sha256" }
    $file
}

function Tool($url, $sha256, $name, $strip, $members) {
    $dir = Join-Path $Work ('tools/' + ($name -replace '\.(zip|tar\.gz|tar\.xz)$', ''))
    if (-not (Test-Path (Join-Path $dir '.done'))) {
        $file = Fetch $url $sha256 $name
        if (Test-Path $dir) { Remove-Item -Recurse -Force $dir }
        New-Item -ItemType Directory -Force $dir | Out-Null
        Run $tar -xf $file -C $dir --strip-components $strip @members
        New-Item -ItemType File (Join-Path $dir '.done') | Out-Null
    }
    $dir
}

$vswhere = Join-Path ${env:ProgramFiles(x86)} 'Microsoft Visual Studio/Installer/vswhere.exe'
$vs = & $vswhere -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
if (-not $vs) { throw 'Visual Studio or its Build Tools with the C++ x64 tools are needed' }
cmd /c "`"$(Join-Path $vs 'VC/Auxiliary/Build/vcvars64.bat')`" >nul && set" | ForEach-Object {
    if ($_ -match '^([^=]+)=(.*)$') { [Environment]::SetEnvironmentVariable($matches[1], $matches[2], 'Process') }
}
$bash = Join-Path $env:ProgramFiles 'Git/bin/bash.exe'
if (-not (Test-Path $bash)) { throw 'Git for Windows is needed (its bash runs the FFamp library build)' }
$python = Get-Command python -ErrorAction SilentlyContinue | Where-Object { $_.Source -notlike '*\WindowsApps\*' } | Select-Object -First 1
if (-not $python) { throw 'Python 3 is needed (python on PATH, not the Microsoft Store alias)' }
$venv = Join-Path $Work 'python'
if (-not (Test-Path (Join-Path $venv 'Scripts/python.exe'))) { Run $python.Source -m venv $venv }
$py = Join-Path $venv 'Scripts/python.exe'
if (-not (Test-Path (Join-Path $venv 'Scripts/python3.exe'))) { Copy-Item $py (Join-Path $venv 'Scripts/python3.exe') }

$nasm = Tool 'https://www.nasm.us/pub/nasm/releasebuilds/3.02/win64/nasm-3.02-win64.zip' '161d0bfaff53c2f9e9f3e69fd0672323ebabafd1268976a5cec11be92a19aee7' 'nasm-3.02-win64.zip' 1
$ninja = Tool 'https://github.com/ninja-build/ninja/releases/download/v1.13.2/ninja-win.zip' '07fc8261b42b20e71d1720b39068c2e14ffcee6396b76fb7a795fb460b78dc65' 'ninja-1.13.2-win.zip' 0
$wix = Tool 'https://github.com/wixtoolset/wix3/releases/download/wix3112rtm/wix311-binaries.zip' '2c1888d5d1dba377fc7fa14444cf556963747ff9a0a289a3599cf09da03b9e2e' 'wix311-binaries.zip' 0
$llvm = Tool 'https://github.com/llvm/llvm-project/releases/download/llvmorg-23.1.4/clang+llvm-23.1.4-x86_64-pc-windows-msvc.tar.xz' '854bffcfc84528e0ee92490ff5c178920abd358a79c3e98f053e41e3e8e4c6d2' 'clang+llvm-23.1.4-x86_64-pc-windows-msvc.tar.xz' 1 @('*/bin/*', '*/lib/clang/*')
$jbr = Tool 'https://cache-redirector.jetbrains.com/intellij-jbr/jbrsdk-21.0.11-windows-x64-b1163.125.tar.gz' '70cba75c4675881437670f639d49d8a63f363970b9c3eef45f3f4fad7726a290' 'jbrsdk-21.0.11-windows-x64-b1163.125.tar.gz' 1
$env:PATH = "$(Join-Path $venv 'Scripts');$nasm;$ninja;$(Join-Path $llvm 'bin');$env:PATH"
$env:JAVA_HOME = $jbr
$env:WIX_PATH = $wix
$env:AM_LLVM = $llvm
Say ("$(& (Join-Path $llvm 'bin/clang-cl.exe') --version | Select-Object -First 1), MSVC $env:VCToolsVersion, $(& $py --version)")
$env:GIT_CONFIG_COUNT = '2'
$env:GIT_CONFIG_KEY_0 = 'core.longpaths'
$env:GIT_CONFIG_VALUE_0 = 'true'
$env:GIT_CONFIG_KEY_1 = 'core.autocrlf'
$env:GIT_CONFIG_VALUE_1 = 'false'

function Skia {
    $commit = (Select-String -Path (Join-Path $root 'tools/build_skia.sh') -Pattern '^COMMIT=(\w+)$').Matches[0].Groups[1].Value
    $gnRev = (Select-String -Path (Join-Path $root 'tools/build_gn.sh') -Pattern '^REV=(\w+)$').Matches[0].Groups[1].Value
    $patches = Get-ChildItem (Join-Path $root 'tools/skia-patches') -Filter *.patch | Sort-Object Name
    $argsFile = Join-Path $PSScriptRoot 'skia-args.gn'
    $stamp = TextHash (($commit, $gnRev, (Split-Path -Leaf $llvm), (Get-FileHash $argsFile).Hash) + ($patches | ForEach-Object { (Get-FileHash $_.FullName).Hash }) -join ' ')
    $skia = Join-Path $Work 'skia'
    $out = Join-Path $skia 'out/win-ft-x64'
    if ((Test-Path (Join-Path $out 'skia.lib')) -and (Get-Content (Join-Path $skia '.am-stamp') -ErrorAction SilentlyContinue) -eq $stamp) { return $skia }
    Say "Skia $commit"
    if (-not (Test-Path (Join-Path $skia '.git'))) {
        if (Test-Path $skia) { Remove-Item -Recurse -Force $skia }
        Run git init -q $skia
        Run git -C $skia remote add origin https://skia.googlesource.com/skia
    }
    if ((git -C $skia rev-parse -q --verify HEAD) -ne $commit) {
        Run git -C $skia fetch -q --depth 1 origin $commit
    }
    Run git -C $skia checkout -q --force $commit
    Run git -C $skia clean -q -fd -e third_party/externals -e out
    Run $py (Join-Path $root 'tools/skia_sync.py') $skia
    foreach ($p in $patches) { Run git -C $skia apply $p.FullName }

    $gnDir = Join-Path $Work 'gn'
    $gn = Join-Path $gnDir 'out/gn.exe'
    if (-not (Test-Path $gn) -or (git -C $gnDir rev-parse -q --verify HEAD) -ne $gnRev) {
        Say "gn $gnRev"
        if (Test-Path $gnDir) { Remove-Item -Recurse -Force $gnDir }
        Run git init -q $gnDir
        Run git -C $gnDir remote add origin https://gn.googlesource.com/gn
        Run git -C $gnDir fetch -q --depth 1 origin $gnRev
        Run git -C $gnDir checkout -q FETCH_HEAD
        Push-Location $gnDir
        try {
            $env:CXXFLAGS = '/FIstring'
            Run $py build/gen.py --no-last-commit-position
            Remove-Item Env:CXXFLAGS
            Set-Content -Encoding ascii (Join-Path $gnDir 'out/last_commit_position.h') ("#ifndef OUT_LAST_COMMIT_POSITION_H_`n#define OUT_LAST_COMMIT_POSITION_H_`n#define LAST_COMMIT_POSITION_NUM 0`n#define LAST_COMMIT_POSITION `"0 ({0})`"`n#endif`n" -f $gnRev.Substring(0, 12))
            Run ninja -C out gn.exe
        } finally { Pop-Location }
    }

    New-Item -ItemType Directory -Force $out | Out-Null
    $toolchain = "clang_win = `"$($llvm -replace '\\', '/')`"`nwin_vc = `"$((Join-Path $vs 'VC') -replace '\\', '/')`"`n"
    Set-Content -Encoding ascii (Join-Path $out 'args.gn') ($toolchain + (Get-Content -Raw $argsFile))
    Push-Location $skia
    try {
        Run $gn gen out/win-ft-x64 "--script-executable=$py"
        Run ninja -C out/win-ft-x64 -j $Jobs skia skparagraph skshaper skunicode_core skunicode_icu
    } finally { Pop-Location }
    Remove-Item -Recurse -Force (Join-Path $out 'obj')
    Set-Content (Join-Path $skia '.am-stamp') $stamp
    $skia
}

function FFampLibraries {
    $script = Join-Path $root 'third_party/FFamp/third_party/build_windows.sh'
    if (-not (Test-Path $script)) { throw 'third_party/FFamp is missing (git submodule update --init third_party/FFamp)' }
    $text = [IO.File]::ReadAllText($script) -replace "`r`n", "`n"
    $stamp = TextHash ((Split-Path -Leaf $llvm) + $text)
    $deps = Join-Path $Work 'ffamp-libraries'
    if ((Get-Content (Join-Path $deps '.am-stamp') -ErrorAction SilentlyContinue) -eq $stamp) { return $deps }
    Say 'FFamp libraries'
    $requirements = Join-Path $Work 'meson-requirements.txt'
    Set-Content -Encoding ascii $requirements 'meson==1.12.1 --hash=sha256:930bc7542cbd9f57009e182fd014eba48cf1a0180a7b9006d2d32d8f168d8b02'
    Run $py -m pip install -q --disable-pip-version-check --no-deps --require-hashes -r $requirements
    if (Test-Path $deps) { Remove-Item -Recurse -Force $deps }
    $sources = Join-Path $Work 'ffamp-sources'
    $lf = Join-Path $Work 'build_windows.sh'
    $log = Join-Path $Work 'ffamp-libraries.log'
    Remove-Item $log -ErrorAction SilentlyContinue
    [IO.File]::WriteAllText($lf, ($text -replace '>/dev/null', ">>'$($log -replace '\\', '/')' 2>&1"))
    $env:JOBS = "$Jobs"
    $env:PIP_DISABLE_PIP_VERSION_CHECK = '1'
    & $bash -x ($lf -replace '\\', '/') ($deps -replace '\\', '/') ($sources -replace '\\', '/') | Out-Host
    if ($LASTEXITCODE -ne 0) {
        $code = $LASTEXITCODE
        Say "FFamp's build_windows.sh stopped with exit code $code; the last lines of the quiet commands' output:"
        Get-Content $log -Tail 80 -ErrorAction SilentlyContinue | Out-Host
        Get-ChildItem -Recurse -File $sources -Include meson-log.txt, config.log -ErrorAction SilentlyContinue | Sort-Object LastWriteTime | Select-Object -Last 1 | ForEach-Object {
            Say "the end of $($_.FullName):"
            Get-Content $_.FullName -Tail 60 | Out-Host
        }
        throw "FFamp's build_windows.sh failed with exit code $code"
    }
    Remove-Item -Recurse -Force $sources
    Set-Content (Join-Path $deps '.am-stamp') $stamp
    $deps
}

function AppFolder {
    $env:SKIA_DIR = (Skia) -replace '\\', '/'
    $env:FFAMP_DEPS = (FFampLibraries) -replace '\\', '/'
    $platform = Fetch 'https://dl.google.com/android/repository/platform-37.0_r02.zip' '840b23e827f96e64aea4c89a1194aac3dc5f6bad37edb231c5c795d890330e8d' 'platform-37.0_r02.zip'
    $sdk = Join-Path $Work 'android-sdk'
    $platformDir = Join-Path $sdk 'platforms/android-37.0'
    if (-not (Test-Path (Join-Path $platformDir 'android.jar'))) {
        New-Item -ItemType Directory -Force $platformDir | Out-Null
        Run $tar -xf $platform -C $platformDir --strip-components 1 '*/android.jar'
    }
    $env:ANDROID_HOME = $sdk
    Remove-Item Env:ANDROID_SDK_ROOT, Env:AM_ANDROID_API, Env:FFMPEG_DIR, Env:AM_FFMPEG, Env:AM_FFPROBE -ErrorAction SilentlyContinue
    Say 'Gradle createDistributable'
    Push-Location (Join-Path $root 'pc')
    try { Run (Join-Path $root 'pc/gradlew.bat') --no-daemon createDistributable } finally { Pop-Location }
    Say "App folder: $App"
}

function Installers {
    if (-not (Test-Path (Join-Path $App 'AbsentMotion.exe'))) { throw "No app folder in $App" }
    if (Test-Path $Out) { Remove-Item -Recurse -Force $Out }
    New-Item -ItemType Directory -Force $Out | Out-Null
    $associations = foreach ($extension in 'absproj', 'amproj') {
        $file = Join-Path $Work "$extension.properties"
        Set-Content -Encoding ascii $file "mime-type=application/x-absentmotion-project`nextension=$extension`ndescription=AbsentMotion project"
        '--file-associations'
        $file
    }
    Say 'MSI'
    $env:PATH = "$wix;$env:PATH"
    Run (Join-Path $jbr 'bin/jpackage.exe') --type msi --app-image $App --dest $Out --name AbsentMotion --app-version $version --vendor AbsentMotion @associations `
        --win-dir-chooser --win-per-user-install --win-shortcut --win-menu --win-menu-group AbsentMotion --win-upgrade-uuid 5b0e7a52-3c1f-4d8e-9a6b-2f4c8d1e7a30
    $msi = Join-Path $Out "AbsentMotion-$version-windows-x64.msi"
    Move-Item (Join-Path $Out "AbsentMotion-$version.msi") $msi
    Run powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $PSScriptRoot 'msi.ps1') -Msi $msi
    Say 'Setup and update package'
    & (Join-Path $PSScriptRoot 'setup/build.ps1') -App $App -Version $version -Out $Out -SetupFromApp
    if ($LASTEXITCODE -ne 0) { throw "setup/build.ps1 failed with exit code $LASTEXITCODE" }
    Remove-Item (Join-Path $Out 'AbsentMotionSetup.exe')
    Get-ChildItem $Out | ForEach-Object { Say ('{0} {1}' -f $_.Name, $_.Length) }
}

if ($Step -eq 'skia') { Skia | Out-Null }
if ($Step -eq 'libraries') { FFampLibraries | Out-Null }
if ($Step -in 'all', 'app') { AppFolder }
if ($Step -in 'all', 'installers') { Installers }
Say 'done'
