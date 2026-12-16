import questionary
from api.client import EdgeClient, ValidationError
from api.cursors import (
    CREATE_CURSOR_STATUSES,
    MAX_CURSOR_PRIORITY,
    MIN_CURSOR_PRIORITY,
    create_cursor,
    list_cursors,
)
from api.novels import list_novels
from api.pipelines import list_pipelines
from commands.base import Command
from commands.cursor.helpers import prompt_optional_window_size
from typing import Any
from ui.formatters import (
    format_novel_label,
    format_pipeline_label,
    print_cursor_summary,
    print_feed_summary,
)
from ui.prompts import (
    browse_paginated,
    confirm_action,
    prompt_confirm,
    prompt_int,
    prompt_select,
)


class CreateCursorCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="create",
            description="Put a novel cursor up",
            aliases=("add", "put"),
            requires_tty=True,
        )

    def run(self) -> int:
        client = EdgeClient.from_env()
        existing_data = list_cursors(client)
        existing_cursors = [
            c for c in (existing_data.get("cursors") or []) if isinstance(c, dict)
        ]
        max_cursors = int(existing_data.get("max_cursors", 10))
        default_window = existing_data.get("default_window_size")

        if len(existing_cursors) >= max_cursors:
            raise ValidationError(
                f"Cursor limit reached ({len(existing_cursors)}/{max_cursors}). "
                "Delete an existing cursor first (`just cli cursor delete`).",
            )

        novel = browse_paginated(
            title="Select novel for cursor",
            fetch_page=lambda page, limit: list_novels(client, page=page, limit=limit),
            items_key="novels",
            format_label=format_novel_label,
            empty_message="No novels found. Upload a novel first (`just cli novel create`).",
        )
        if novel is None:
            return 0

        chapter_count = int(novel.get("chapter_count") or 0)
        if chapter_count < 1:
            raise ValidationError("Selected novel has no chapters.")

        pipeline = browse_paginated(
            title="Select pipeline for cursor",
            fetch_page=lambda page, limit: list_pipelines(client, page=page, limit=limit),
            items_key="pipelines",
            format_label=format_pipeline_label,
            empty_message="No pipelines found. Create a pipeline first (`just cli pipeline create`).",
        )
        if pipeline is None:
            return 0

        active_cursor = next(
            (c for c in existing_cursors if c.get("status") == "ACTIVE"),
            None,
        )
        if active_cursor is not None:
            print(
                f"Note: '{active_cursor.get('novel_title')}' is currently ACTIVE; "
                "selecting ACTIVE will demote it to PENDING.",
            )

        ordered_statuses = (
            ("ACTIVE", "PENDING", "STOPPED")
            if active_cursor is None
            else ("PENDING", "ACTIVE", "STOPPED")
        )
        status_choices = [
            questionary.Choice(title=s, value=s)
            for s in ordered_statuses
            if s in CREATE_CURSOR_STATUSES
        ]

        seek_chapter = prompt_int(
            f"Starting seek chapter (1-{chapter_count}):",
            default=1,
            min_value=1,
            max_value=chapter_count,
            label="Seek chapter",
        )
        status = prompt_select("Initial status:", status_choices)
        priority = prompt_int(
            f"Priority ({MIN_CURSOR_PRIORITY} to {MAX_CURSOR_PRIORITY}, higher promotes first):",
            default=0,
            min_value=MIN_CURSOR_PRIORITY,
            max_value=MAX_CURSOR_PRIORITY,
            label="Priority",
        )
        loop_to_start = prompt_confirm(
            "Loop back to chapter 1 after reaching the end?",
            default=False,
        )
        auto_advance = prompt_confirm(
            "Auto-promote highest-priority PENDING cursor on completion?",
            default=True,
        )
        window_size = prompt_optional_window_size(
            default_window=int(default_window) if isinstance(default_window, int) else None,
        )

        preview: dict[str, Any] = {
            "novel_id": novel.get("id"),
            "novel_title": novel.get("title"),
            "pipeline_id": pipeline.get("id"),
            "pipeline_name": pipeline.get("name"),
            "status": status,
            "priority": priority,
            "seek_chapter": seek_chapter,
            "loop_to_start": loop_to_start,
            "auto_advance": auto_advance,
            "window_size": window_size,
            "total_chapters": chapter_count,
        }
        print_cursor_summary(preview, title="New Cursor Summary")
        confirm_action(f"save to {client.url('/cursors')}")

        result = create_cursor(
            client,
            novel_id=str(novel.get("id") or ""),
            pipeline_id=str(pipeline.get("id") or ""),
            status=status,
            priority=priority,
            seek_chapter=seek_chapter,
            loop_to_start=loop_to_start,
            auto_advance=auto_advance,
            window_size=window_size,
        )
        created = result.get("cursor") or {}
        print(
            f"Created cursor for '{created.get('novel_title')}' "
            f"(id={created.get('id')}, status={created.get('status')}, "
            f"seek=#{created.get('seek_chapter')}).",
        )
        print_feed_summary(result.get("feed"))
        return 0
