from __future__ import annotations

from commands.base import Command
from commands.cloudflare.health import CloudflareHealthCommand
from commands.cloudflare.pair import CloudflarePairCommand


class CloudflareCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="cloudflare",
            description="Cloudflare Worker commands",
            aliases=("cf",),
            subcommands=[
                CloudflareHealthCommand(),
                CloudflarePairCommand(),
            ],
        )
