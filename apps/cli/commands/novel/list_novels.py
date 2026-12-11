from __future__ import annotations

from commands.base import Command


class ListNovelsCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="list",
            description="List novels",
            aliases=("list-novels",),
        )

    def run(self) -> None:
        print("No functionality yet.")
