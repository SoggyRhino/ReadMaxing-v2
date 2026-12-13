from __future__ import annotations

from commands.base import Command


class AddProviderKeyCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="add-key",
            description="Add an AI provider key",
            aliases=("add",),
        )

    def run(self) -> int:
        print("TODO: add provider key via Cloudflare AI Gateway / Secrets Store.")
        return 0


class AICommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="ai",
            description="Manage AI providers",
            subcommands=[
                AddProviderKeyCommand(),
            ],
        )
