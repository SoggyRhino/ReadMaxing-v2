from __future__ import annotations

from commands.base import Command


class HelloCommand(Command):
    def __init__(self):
        self.name = "hello"
        self.description = "Print a greeting"

    def run(self) -> None:
        print("Hello, World!")
