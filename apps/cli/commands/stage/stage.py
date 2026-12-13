from __future__ import annotations

from commands.base import Command
from commands.stage.create_regex_stage import CreateRegexStageCommand


class CreateStageCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="create",
            description="Create a pipeline stage",
            aliases=("add",),
            subcommands=[
                CreateRegexStageCommand(),
            ],
        )


class StageCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="stage",
            description="Manage pipeline stages",
            aliases=("stages",),
            subcommands=[
                CreateStageCommand(),
            ],
        )
