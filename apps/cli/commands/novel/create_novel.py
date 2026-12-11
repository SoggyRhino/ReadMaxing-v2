from __future__ import annotations

from commands.base import Command


class CreateNovelCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="create",
            description="Create a novel",
            aliases=("create-novel",),
        )

    def run(self) -> None:
        print("No functionality yet.")
