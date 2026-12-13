from __future__ import annotations

import json
import sys
import urllib.error
import urllib.request

from commands.base import Command
from commands.cloudflare.env import get_env_value


class CloudflareHealthCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="health",
            description="Check edge worker /health endpoint",
        )

    def run(self) -> int:
        worker_url = get_env_value("WORKER_URL")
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
