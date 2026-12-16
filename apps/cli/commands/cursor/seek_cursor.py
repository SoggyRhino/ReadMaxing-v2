from api.client import EdgeClient
from api.cursors import update_cursor
from commands.base import Command
from commands.cursor.helpers import pick_cursor
from ui.formatters import print_cursor_summary, print_feed_summary
from ui.prompts import confirm_action, prompt_confirm, prompt_int


class SeekCursorCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="seek",
            description="Move seek chapter",
            requires_tty=True,
        )

    def run(self) -> int:
        client = EdgeClient.from_env()
        cursor = pick_cursor(client, prompt="Select cursor to seek:")
        if cursor is None:
            return 0

        cursor_id = str(cursor.get("id") or "")
        min_ch = int(cursor.get("min_chapter") or 1)
        max_ch = int(cursor.get("max_chapter") or cursor.get("total_chapters") or min_ch)
        current_seek = int(cursor.get("seek_chapter") or min_ch)
        current_status = str(cursor.get("status") or "PENDING")

        new_seek = prompt_int(
            f"New seek chapter ({min_ch}-{max_ch}):",
            default=current_seek,
            min_value=min_ch,
            max_value=max_ch,
            label="Seek chapter",
        )

        new_status: str | None = None
        if current_status != "ACTIVE":
            if prompt_confirm("Set this cursor as ACTIVE now?", default=True):
                new_status = "ACTIVE"

        preview = dict(cursor)
        preview["seek_chapter"] = new_seek
        if new_status is not None:
            preview["status"] = new_status
        elif current_status == "COMPLETED":
            preview["status"] = "PENDING"
        print_cursor_summary(preview, title="Updated Cursor Preview")
        confirm_action(f"update cursor {cursor_id}")

        kwargs: dict[str, object] = {"seek_chapter": new_seek}
        if new_status is not None:
            kwargs["status"] = new_status
        result = update_cursor(client, cursor_id, **kwargs)  # type: ignore[arg-type]
        updated = result.get("cursor") or {}
        print(
            f"Moved cursor '{updated.get('novel_title')}' to seek #{updated.get('seek_chapter')} "
            f"(status={updated.get('status')}).",
        )
        print_feed_summary(result.get("feed"))
        return 0
