from commands.base import Command
from commands.pipeline.create_pipeline import CreatePipelineCommand
from commands.pipeline.list_pipelines import ListPipelinesCommand


class PipelineCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="pipeline",
            description="Processing pipelines",
            aliases=("pipelines",),
            subcommands=[
                CreatePipelineCommand(),
                ListPipelinesCommand(),
            ],
        )
