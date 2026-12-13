from __future__ import annotations

from commands.base import Command, pick_command
from commands.cloudflare.cloudflare import CloudflareCommand
from commands.cloudflare.health import CloudflareHealthCommand
from commands.cloudflare.pair import CloudflarePairCommand
from commands.hello import HelloCommand
from commands.help import HelpCommand
from commands.novel.create_novel import CreateNovelCommand
from commands.novel.list_novels import ListNovelsCommand
from commands.novel.novel import NovelCommand

COMMANDS: list[Command] = [
    HelpCommand(),
    HelloCommand(),
    CloudflareCommand(),
    NovelCommand(),
]

__all__ = [
    "COMMANDS",
    "CloudflareCommand",
    "CloudflareHealthCommand",
    "CloudflarePairCommand",
    "Command",
    "CreateNovelCommand",
    "HelloCommand",
    "HelpCommand",
    "ListNovelsCommand",
    "NovelCommand",
    "pick_command",
]
