from api.client import EdgeClient
from api.stages import list_stages
from commands.base import Command
from ui.formatters import format_stage_label, print_stage_summary
from ui.prompts import browse_paginated


class ListStagesCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="list",
            aliases=("list-stages", "ls"),
        )

    def run(self) -> int:
        client = EdgeClient.from_env()
        selected = browse_paginated(
            title="Stages",
            fetch_page=lambda page, limit: list_stages(client, page=page, limit=limit),
            items_key="stages",
            format_label=format_stage_label,
            empty_message="No stages in the database.",
        )
        if selected is not None:
            print_stage_summary(selected)
        return 0
