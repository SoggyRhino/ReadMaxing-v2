import questionary
from api.client import EdgeClient
from api.cursors import (
    CURSOR_STATUSES,
    MAX_CURSOR_PRIORITY,
    MIN_CURSOR_PRIORITY,
    update_cursor,
)
from commands.base import Command
from commands.cursor.helpers import pick_cursor, prompt_optional_window_size
from ui.formatters import print_cursor_summary, print_feed_summary
from ui.prompts import confirm_action, prompt_confirm, prompt_int, prompt_select


class UpdateCursorCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="update",
            description="Edit status, priority, or settings",
            aliases=("edit", "set"),
            requires_tty=True,
        )

    def run(self) -> int:
        client = EdgeClient.from_env()
        cursor = pick_cursor(client, prompt="Select cursor to update:")
        if cursor is None:
            return 0

        cursor_id = str(cursor.get("id") or "")
        current_status = str(cursor.get("status") or "PENDING")
        current_priority = int(cursor.get("priority") or 0)
        min_ch = int(cursor.get("min_chapter") or 1)
        max_ch = int(cursor.get("max_chapter") or cursor.get("total_chapters") or min_ch)
        current_seek = int(cursor.get("seek_chapter") or min_ch)
        current_loop = bool(cursor.get("loop_to_start"))
        current_auto_advance = bool(cursor.get("auto_advance", True))
        current_window = cursor.get("window_size")
        current_window_int = int(current_window) if isinstance(current_window, int) else None

        ordered_statuses = [current_status] + [
            s for s in CURSOR_STATUSES if s != current_status
        ]
        status_choices = [
            questionary.Choice(
                title=f"{s} (current)" if s == current_status else s,
                value=s,
            )
            for s in ordered_statuses
        ]

        new_status = prompt_select("Status:", status_choices)
        new_priority = prompt_int(
            f"Priority ({MIN_CURSOR_PRIORITY} to {MAX_CURSOR_PRIORITY}):",
            default=current_priority,
            min_value=MIN_CURSOR_PRIORITY,
            max_value=MAX_CURSOR_PRIORITY,
            label="Priority",
        )
        new_seek = prompt_int(
            f"Seek chapter ({min_ch}-{max_ch}):",
            default=current_seek,
            min_value=min_ch,
            max_value=max_ch,
            label="Seek chapter",
        )
        new_loop = prompt_confirm(
            "Loop back to chapter 1 after reaching the end?",
            default=current_loop,
        )
        new_auto_advance = prompt_confirm(
            "Auto-promote highest-priority PENDING cursor on completion?",
            default=current_auto_advance,
        )
        new_window = prompt_optional_window_size(current=current_window_int)

        preview = dict(cursor)
        preview.update(
            {
                "status": new_status,
                "priority": new_priority,
                "seek_chapter": new_seek,
                "loop_to_start": new_loop,
                "auto_advance": new_auto_advance,
                "window_size": new_window,
            },
        )
        print_cursor_summary(preview, title="Updated Cursor Preview")
        confirm_action(f"update cursor {cursor_id}")

        result = update_cursor(
            client,
            cursor_id,
            status=new_status,
            priority=new_priority,
            seek_chapter=new_seek,
            loop_to_start=new_loop,
            auto_advance=new_auto_advance,
            window_size=new_window,
        )
        updated = result.get("cursor") or {}
        print(
            f"Updated cursor '{updated.get('novel_title')}' "
            f"(status={updated.get('status')}, seek=#{updated.get('seek_chapter')}, "
            f"priority={updated.get('priority')}).",
        )
        print_feed_summary(result.get("feed"))
        return 0
