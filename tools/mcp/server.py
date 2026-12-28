import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

from amcp.server import main

if __name__ == "__main__":
    raise SystemExit(main())
