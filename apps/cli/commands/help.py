from __future__ import annotations

from typing import Sequence

from commands.base import Command


class HelpCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="help",
            description="Show available commands",
            aliases=("-h", "--help"),
        )

    def run(self) -> None:
        from commands import COMMANDS

        print("Usage: readmaxing <command>\n")
        print("Commands:")

        def print_tree(commands: Sequence[Command], indent: int = 2) -> None:
            for cmd in commands:
                pad = " " * indent
                print(f"{pad}{cmd.label:<20}  {cmd.description}")
                if cmd.subcommands:
                    print_tree(cmd.subcommands, indent + 2)

        print_tree(COMMANDS)
