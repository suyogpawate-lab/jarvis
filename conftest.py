"""Tests exercise the same embedded import system as the single-file runtime."""
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

import jarvis  # noqa: F401
