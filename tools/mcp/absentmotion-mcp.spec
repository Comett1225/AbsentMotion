# -*- mode: python ; coding: utf-8 -*-


a = Analysis(
    ['C:/Users/varenya/AbsentMotion-mcp/tools/mcp/launcher.py'],
    pathex=['C:/Users/varenya/AbsentMotion-mcp/tools/mcp'],
    binaries=[],
    datas=[],
    hiddenimports=[],
    hookspath=[],
    hooksconfig={},
    runtime_hooks=[],
    excludes=['torch', 'torchvision', 'torchaudio', 'tensorflow', 'onnxruntime', 'faster_whisper', 'cv2', 'numpy', 'scipy', 'pandas', 'matplotlib', 'sklearn', 'sympy', 'skia', 'yt_dlp', 'tkinter', 'PyQt5', 'PyQt6', 'PySide6'],
    noarchive=False,
    optimize=0,
)
pyz = PYZ(a.pure)

exe = EXE(
    pyz,
    a.scripts,
    a.binaries,
    a.datas,
    [],
    name='absentmotion-mcp',
    debug=False,
    bootloader_ignore_signals=False,
    strip=False,
    upx=True,
    upx_exclude=[],
    runtime_tmpdir=None,
    console=True,
    disable_windowed_traceback=False,
    argv_emulation=False,
    target_arch=None,
    codesign_identity=None,
    entitlements_file=None,
)
