from api.client import EdgeClient
from api.pipelines import get_pipeline, list_pipelines
from commands.base import Command
from ui.formatters import format_pipeline_label, print_pipeline_summary
from ui.prompts import browse_paginated


class ListPipelinesCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="list",
            aliases=("list-pipelines", "ls"),
        )

    def run(self) -> int:
        client = EdgeClient.from_env()
        selected = browse_paginated(
            title="Pipelines",
            fetch_page=lambda page, limit: list_pipelines(client, page=page, limit=limit),
            items_key="pipelines",
            format_label=format_pipeline_label,
            format_non_tty=lambda p: f"{p.get('id', '')}  {format_pipeline_label(p)}",
            empty_message="No pipelines in the database.",
        )
        if selected is not None:
            detail = get_pipeline(client, str(selected.get("id") or ""))
            print_pipeline_summary(detail)
        return 0
