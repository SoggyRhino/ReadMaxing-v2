from api.client import EdgeClient
from api.novels import list_novels
from commands.base import Command
from ui.formatters import format_novel_label, print_novel_summary
from ui.prompts import browse_paginated


class ListNovelsCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="list",
            aliases=("list-novels",),
        )

    def run(self) -> int:
        client = EdgeClient.from_env()
        selected = browse_paginated(
            title="Novels",
            fetch_page=lambda page, limit: list_novels(client, page=page, limit=limit),
            items_key="novels",
            format_label=format_novel_label,
            format_non_tty=lambda n: f"{n.get('id', '')}  {format_novel_label(n)}",
            empty_message="No novels in the database.",
        )
        if selected is not None:
            print_novel_summary(selected)
        return 0
