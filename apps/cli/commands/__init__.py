from __future__ import annotations

from commands.base import Command, pick_command
from commands.cloudflare import CloudflareCommand
from commands.cloudflare_health import CloudflareHealthCommand
from commands.hello import HelloCommand
from commands.help import HelpCommand

COMMANDS: list[Command] = [
    HelpCommand(),
    HelloCommand(),
    CloudflareCommand(),
]

__all__ = [
    "COMMANDS",
    "CloudflareCommand",
    "CloudflareHealthCommand",
    "Command",
    "HelloCommand",
    "HelpCommand",
    "pick_command",
]
