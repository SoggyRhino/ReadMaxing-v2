import questionary
from api.client import EdgeClient
from api.cursors import list_cursors
from commands.base import Command
from ui.formatters import format_cursor_label, print_cursor_summary
from ui.prompts import is_tty, prompt_select


class ListCursorsCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="list",
            aliases=("ls",),
        )

    def run(self) -> int:
        client = EdgeClient.from_env()
        data = list_cursors(client)
        cursors = [c for c in (data.get("cursors") or []) if isinstance(c, dict)]
        max_cursors = data.get("max_cursors", 10)
        in_flight = data.get("in_flight", 0)

        if not cursors:
            print("No cursors configured.")
            return 0

        if not is_tty():
            for cursor in cursors:
                print(f"{cursor.get('id', '')}  {format_cursor_label(cursor)}")
            return 0

        choices = [
            questionary.Choice(title=format_cursor_label(cursor), value=cursor)
            for cursor in cursors
        ]
        selected = prompt_select(
            f"Cursors ({len(cursors)}/{max_cursors}, {in_flight} in-flight):",
            choices,
        )
        print_cursor_summary(selected)
        return 0
