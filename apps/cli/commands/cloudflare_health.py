from __future__ import annotations

import json
import os
import sys
import urllib.error
import urllib.request
from pathlib import Path

from commands.base import Command


def _get_worker_url() -> str:
    url = os.environ.get("WORKER_URL", "").strip()
    if url:
        return url

    env_file = Path(__file__).resolve().parents[3] / ".env.local"
    if env_file.is_file():
        for line in env_file.read_text(encoding="utf-8").splitlines():
            line = line.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            key, value = line.split("=", 1)
            if key.strip() == "WORKER_URL":
                return value.strip().strip('"').strip("'")
    return ""


class CloudflareHealthCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="health",
            description="Check edge worker /health endpoint",
        )

    def run(self) -> int:
        worker_url = _get_worker_url()
        if not worker_url:
            print("WORKER_URL is not set in environment or .env.local", file=sys.stderr)
            return 1

        health_url = f"{worker_url.rstrip('/')}/health"
        req = urllib.request.Request(
            health_url,
            headers={
                "Accept": "application/json",
                "User-Agent": "readmaxing-cli/0.1",
            },
        )
        try:
            with urllib.request.urlopen(req, timeout=10) as resp:
                body = resp.read().decode("utf-8")
                data = json.loads(body)
                print(f"{resp.status} {health_url} -> {json.dumps(data)}")
                return 0 if resp.status == 200 and data.get("ok") is True else 1
        except urllib.error.HTTPError as exc:
            print(f"HTTP {exc.code} from {health_url}: {exc.reason}", file=sys.stderr)
            return 1
        except urllib.error.URLError as exc:
            print(f"Failed to reach {health_url}: {exc.reason}", file=sys.stderr)
            return 1
