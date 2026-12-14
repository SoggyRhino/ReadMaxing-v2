from __future__ import annotations

from commands.base import Command
from commands.cloudflare.health import CloudflareHealthCommand
from commands.cloudflare.pair import CloudflarePairCommand
from commands.cloudflare.redeem import CloudflareRedeemCommand


class CloudflareCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="cloudflare",
            description="Edge Worker & auth",
            aliases=("cf",),
            subcommands=[
                CloudflareHealthCommand(),
                CloudflarePairCommand(),
                CloudflareRedeemCommand(),
            ],
        )
