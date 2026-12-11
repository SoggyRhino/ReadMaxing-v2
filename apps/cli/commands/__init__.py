from __future__ import annotations

from commands.base import Command, pick_command
from commands.hello import HelloCommand
from commands.help import HelpCommand

COMMANDS: list[Command] = [
    HelpCommand(),
    HelloCommand(),
]

__all__ = [
    "COMMANDS",
    "Command",
    "HelloCommand",
    "HelpCommand",
    "pick_command",
]
