from api.client import EdgeClient
from api.cursors import delete_cursor
from commands.base import Command
from commands.cursor.helpers import pick_cursor
from ui.formatters import print_cursor_summary
from ui.prompts import confirm_action


class DeleteCursorCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="delete",
            aliases=("rm", "remove"),
            requires_tty=True,
        )

    def run(self) -> int:
        client = EdgeClient.from_env()
        cursor = pick_cursor(client, prompt="Select cursor to delete:")
        if cursor is None:
            return 0

        cursor_id = str(cursor.get("id") or "")
        print_cursor_summary(cursor, title="Delete Cursor")
        confirm_action(
            f"delete cursor {cursor_id}",
            cancel_message="Delete cancelled.",
        )

        delete_cursor(client, cursor_id)
        print(f"Deleted cursor '{cursor.get('novel_title')}' ({cursor_id}).")
        return 0
