from __future__ import annotations

from commands.base import Command
from commands.novel.create_novel import CreateNovelCommand
from commands.novel.list_novels import ListNovelsCommand


class NovelCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="novel",
            description="Manage novels",
            subcommands=[
                CreateNovelCommand(),
                ListNovelsCommand(),
            ],
        )
