import shutil
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
LAUNCHER = HERE / "launcher.py"
EXCLUDES = (
    "torch",
    "torchvision",
    "torchaudio",
    "tensorflow",
    "onnxruntime",
    "faster_whisper",
    "cv2",
    "numpy",
    "scipy",
    "pandas",
    "matplotlib",
    "sklearn",
    "sympy",
    "skia",
    "yt_dlp",
    "tkinter",
    "PyQt5",
    "PyQt6",
    "PySide6",
)


def build(name="absentmotion-mcp"):
    if shutil.which("pyinstaller") is None:
        print("pyinstaller not found; install with: pip install pyinstaller", file=sys.stderr)
        return 1
    cmd = [
        "pyinstaller",
        "--onefile",
        "--clean",
        "--noconfirm",
        "--name",
        name,
        "--paths",
        str(HERE),
    ]
    for mod in EXCLUDES:
        cmd.extend(["--exclude-module", mod])
    cmd.append(str(LAUNCHER))
    return subprocess.call(cmd, cwd=str(HERE))


if __name__ == "__main__":
    raise SystemExit(build())
