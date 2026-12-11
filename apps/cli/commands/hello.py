from __future__ import annotations

from commands.base import Command


class HelloCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="hello",
            description="Print a greeting",
        )

    def run(self) -> None:
        print("Hello, World!")
