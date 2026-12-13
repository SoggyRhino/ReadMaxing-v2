from __future__ import annotations

import os
from pathlib import Path


def get_env_value(key: str) -> str:
    value = os.environ.get(key, "").strip()
    if value:
        return value

    env_file = Path(__file__).resolve().parents[4] / ".env.local"
    if env_file.is_file():
        for line in env_file.read_text(encoding="utf-8").splitlines():
            line = line.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            k, v = line.split("=", 1)
            if k.strip() == key:
                return v.strip().strip('"').strip("'")
    return ""
