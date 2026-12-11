import re
import sys
from pathlib import Path

for name in sys.argv[1:]:
    path = Path(name)
    if not path.is_file():
        print(f"!! missing {name}")
        continue
    lines = path.read_text(encoding='utf-8', errors='replace').splitlines()
    print(f"===== {name} ({len(lines)} lines) =====")
    i = 0
    while i < len(lines):
        if lines[i].startswith('<<<<<<<'):
            start = i
            j = i + 1
            while j < len(lines) and not lines[j].startswith('>>>>>>>'):
                j += 1
            ctx_start = max(0, start - 6)
            for k in range(ctx_start, start):
                print(f"{k+1:>5}| {lines[k]}")
            for k in range(start, min(j + 1, len(lines))):
                print(f"{k+1:>5}> {lines[k]}")
            print("      ---")
            i = j + 1
        else:
            i += 1
