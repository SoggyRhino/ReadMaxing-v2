import json
from api.auth import check_health
from api.client import EdgeClient
from commands.base import Command


class CloudflareHealthCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="health",
            description="Check worker health",
        )

    def run(self) -> int:
        client = EdgeClient.from_env(require_auth=False)
        status, health_url, data = check_health(client)
        print(f"{status} {health_url} -> {json.dumps(data)}")
        return 0 if status == 200 and data.get("ok") is True else 1
