import os
import sys
from pathlib import Path

# Tests always run offline with the deterministic provider.
os.environ["LLM_PROVIDER"] = "heuristic"
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
