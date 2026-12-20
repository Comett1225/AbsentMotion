import shutil
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
LAUNCHER = HERE / "launcher.py"


def build(name="absentmotion-mcp"):
    if shutil.which("pyinstaller") is None:
        print("pyinstaller not found; install with: pip install pyinstaller", file=sys.stderr)
        return 1
    cmd = [
        "pyinstaller",
        "--onefile",
        "--name",
        name,
        "--paths",
        str(HERE),
        str(LAUNCHER),
    ]
    return subprocess.call(cmd, cwd=str(HERE))


if __name__ == "__main__":
    raise SystemExit(build())
