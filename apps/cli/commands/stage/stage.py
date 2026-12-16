from commands.base import Command
from commands.stage.create_ai_stage import CreateAIStageCommand
from commands.stage.create_regex_stage import CreateRegexStageCommand
from commands.stage.create_tts_engine import CreateTTSEngineCommand
from commands.stage.create_tts_stage import CreateTTSStageCommand
from commands.stage.list_stages import ListStagesCommand


class CreateStageCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="create",
            aliases=("add",),
            subcommands=[
                CreateRegexStageCommand(),
                CreateAIStageCommand(),
                CreateTTSStageCommand(),
                CreateTTSEngineCommand(),
            ],
        )


class StageCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="stage",
            description="Pipeline stages",
            aliases=("stages",),
            subcommands=[
                CreateStageCommand(),
                ListStagesCommand(),
            ],
        )
