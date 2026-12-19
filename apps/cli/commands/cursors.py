from typing import Annotated, Any

import questionary
import typer

from api.client import EdgeClient, ValidationError
from api.cursors import (
    CREATE_CURSOR_STATUSES,
    CURSOR_STATUSES,
    MAX_CURSOR_PRIORITY,
    MAX_WINDOW_SIZE,
    MIN_CURSOR_PRIORITY,
    create_cursor,
    delete_cursor,
    list_cursors,
    trigger_feeder,
    update_cursor,
)
from api.novels import list_novels
from api.pipelines import list_pipelines
from context import get_context
from ui.formatters import (
    format_cursor_label,
    format_novel_label,
    format_pipeline_label,
    print_cursor_summary,
    print_feed_summary,
)
from ui.prompts import (
    browse_paginated,
    prompt_confirm,
    prompt_int,
    prompt_select,
    prompt_text,
)

app = typer.Typer(help="Manage novel processing cursors and queue feeding.", no_args_is_help=True)


def _pick_cursor(client: EdgeClient, *, prompt: str = "Select a cursor:") -> dict[str, Any] | None:
    data = list_cursors(client)
    cursors = [c for c in (data.get("cursors") or []) if isinstance(c, dict)]
    if not cursors:
        print("No cursors configured.")
        return None
    choices = [questionary.Choice(title=format_cursor_label(cursor), value=cursor) for cursor in cursors]
    return prompt_select(prompt, choices)


def _prompt_optional_window_size(
    *,
    current: int | None = None,
    default_window: int | None = None,
) -> int | None:
    default_hint = f"worker default {default_window}" if default_window is not None else "worker default"
    raw = prompt_text(
        f"Window size override (1-{MAX_WINDOW_SIZE}, leave empty for {default_hint}):",
        default=str(current) if current is not None else "",
    )
    if not raw or raw.lower() in ("default", "none"):
        return None
    try:
        value = int(raw)
    except ValueError as exc:
        raise ValidationError(f"Window size must be an integer between 1 and {MAX_WINDOW_SIZE}.") from exc
    if value < 1 or value > MAX_WINDOW_SIZE:
        raise ValidationError(f"Window size must be an integer between 1 and {MAX_WINDOW_SIZE}.")
    return value


@app.command("list")
def list_cmd(ctx: typer.Context) -> None:
    """List configured processing cursors."""
    state = get_context(ctx)
    with state.client() as client:
        data = list_cursors(client)

    if state.as_json:
        state.print_json(data)
        return

    cursors = [c for c in (data.get("cursors") or []) if isinstance(c, dict)]
    max_cursors = data.get("max_cursors", 10)
    in_flight = data.get("in_flight", 0)
    if not cursors:
        state.console.print("No cursors configured.")
        return

    if not state.interactive:
        for cursor in cursors:
            print(f"{cursor.get('id', '')}  {format_cursor_label(cursor)}")
        return

    choices = [questionary.Choice(title=format_cursor_label(cursor), value=cursor) for cursor in cursors]
    selected = prompt_select(f"Cursors ({len(cursors)}/{max_cursors}, {in_flight} in-flight):", choices)
    print_cursor_summary(selected)


@app.command("create")
def create_cmd(ctx: typer.Context) -> None:
    """Create a new novel processing cursor interactively."""
    state = get_context(ctx)
    if not state.interactive:
        raise ValidationError("Creating a cursor interactively requires a TTY (disable --no-input).")

    with state.client() as client:
        existing_data = list_cursors(client)
        existing_cursors = [c for c in (existing_data.get("cursors") or []) if isinstance(c, dict)]
        max_cursors = int(existing_data.get("max_cursors", 10))
        default_window = existing_data.get("default_window_size")

        if len(existing_cursors) >= max_cursors:
            raise ValidationError(
                f"Cursor limit reached ({len(existing_cursors)}/{max_cursors}). "
                "Delete an existing cursor first (`just cli cursor delete`).",
            )

        novel = browse_paginated(
            title="Select novel for cursor",
            fetch_page=lambda p, lim: list_novels(client, page=p, limit=lim),
            items_key="novels",
            format_label=format_novel_label,
            empty_message="No novels found. Upload a novel first (`just cli novel create`).",
        )
        if novel is None:
            return

        chapter_count = int(novel.get("chapter_count") or 0)
        if chapter_count < 1:
            raise ValidationError("Selected novel has no chapters.")

        pipeline = browse_paginated(
            title="Select pipeline for cursor",
            fetch_page=lambda p, lim: list_pipelines(client, page=p, limit=lim),
            items_key="pipelines",
            format_label=format_pipeline_label,
            empty_message="No pipelines found. Create a pipeline first (`just cli pipeline create`).",
        )
        if pipeline is None:
            return

        active_cursor = next((c for c in existing_cursors if c.get("status") == "ACTIVE"), None)
        if active_cursor is not None:
            state.console.print(
                f"Note: '{active_cursor.get('novel_title')}' is currently ACTIVE; "
                "selecting ACTIVE will demote it to PENDING.",
            )

        ordered_statuses = ("ACTIVE", "PENDING", "STOPPED") if active_cursor is None else ("PENDING", "ACTIVE", "STOPPED")
        status_choices = [questionary.Choice(title=s, value=s) for s in ordered_statuses if s in CREATE_CURSOR_STATUSES]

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
        loop_to_start = prompt_confirm("Loop back to chapter 1 after reaching the end?", default=False)
        auto_advance = prompt_confirm("Auto-promote highest-priority PENDING cursor on completion?", default=True)
        window_size = _prompt_optional_window_size(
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
        if not state.as_json:
            print_cursor_summary(preview, title="New Cursor Summary")
        state.confirm(f"save to {client.url('/cursors')}")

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

    if state.as_json:
        state.print_json(result)
        return
    created = result.get("cursor") or {}
    state.console.print(
        f"[green]Created cursor[/green] for '{created.get('novel_title')}' "
        f"(id={created.get('id')}, status={created.get('status')}, seek=#{created.get('seek_chapter')}).",
    )
    print_feed_summary(result.get("feed"))


@app.command("seek")
def seek_cmd(
    ctx: typer.Context,
    cursor_id: Annotated[str | None, typer.Argument(help="Cursor ID to seek.")] = None,
    chapter: Annotated[int | None, typer.Option("--chapter", "-c", min=1, help="Target seek chapter.")] = None,
    activate: Annotated[bool, typer.Option("--activate", help="Also set status to ACTIVE.")] = False,
) -> None:
    """Move a cursor's seek chapter."""
    state = get_context(ctx)
    with state.client() as client:
        if cursor_id and chapter is not None:
            kwargs: dict[str, Any] = {"seek_chapter": chapter}
            if activate:
                kwargs["status"] = "ACTIVE"
            state.confirm(f"update cursor {cursor_id}")
            result = update_cursor(client, cursor_id, **kwargs)
        else:
            if not state.interactive:
                raise ValidationError("Pass <cursor_id> and --chapter when running non-interactively.")
            cursor = _pick_cursor(client, prompt="Select cursor to seek:")
            if cursor is None:
                return
            cid = str(cursor.get("id") or "")
            min_ch = int(cursor.get("min_chapter") or 1)
            max_ch = int(cursor.get("max_chapter") or cursor.get("total_chapters") or min_ch)
            current_seek = int(cursor.get("seek_chapter") or min_ch)
            current_status = str(cursor.get("status") or "PENDING")

            new_seek = chapter if chapter is not None else prompt_int(
                f"New seek chapter ({min_ch}-{max_ch}):",
                default=current_seek,
                min_value=min_ch,
                max_value=max_ch,
                label="Seek chapter",
            )
            new_status: str | None = "ACTIVE" if activate else None
            if new_status is None and current_status != "ACTIVE":
                if prompt_confirm("Set this cursor as ACTIVE now?", default=True):
                    new_status = "ACTIVE"

            preview = dict(cursor)
            preview["seek_chapter"] = new_seek
            if new_status is not None:
                preview["status"] = new_status
            elif current_status == "COMPLETED":
                preview["status"] = "PENDING"
            if not state.as_json:
                print_cursor_summary(preview, title="Updated Cursor Preview")
            state.confirm(f"update cursor {cid}")

            kwargs = {"seek_chapter": new_seek}
            if new_status is not None:
                kwargs["status"] = new_status
            result = update_cursor(client, cid, **kwargs)

    if state.as_json:
        state.print_json(result)
        return
    updated = result.get("cursor") or {}
    state.console.print(
        f"[green]Moved cursor[/green] '{updated.get('novel_title')}' "
        f"to seek #{updated.get('seek_chapter')} (status={updated.get('status')}).",
    )
    print_feed_summary(result.get("feed"))


@app.command("update")
def update_cmd(ctx: typer.Context) -> None:
    """Edit a cursor's status, priority, or settings interactively."""
    state = get_context(ctx)
    if not state.interactive:
        raise ValidationError("Updating a cursor interactively requires a TTY (disable --no-input).")

    with state.client() as client:
        cursor = _pick_cursor(client, prompt="Select cursor to update:")
        if cursor is None:
            return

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

        ordered_statuses = [current_status] + [s for s in CURSOR_STATUSES if s != current_status]
        status_choices = [
            questionary.Choice(title=f"{s} (current)" if s == current_status else s, value=s)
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
        new_loop = prompt_confirm("Loop back to chapter 1 after reaching the end?", default=current_loop)
        new_auto_advance = prompt_confirm(
            "Auto-promote highest-priority PENDING cursor on completion?",
            default=current_auto_advance,
        )
        new_window = _prompt_optional_window_size(current=current_window_int)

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
        if not state.as_json:
            print_cursor_summary(preview, title="Updated Cursor Preview")
        state.confirm(f"update cursor {cursor_id}")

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

    if state.as_json:
        state.print_json(result)
        return
    updated = result.get("cursor") or {}
    state.console.print(
        f"[green]Updated cursor[/green] '{updated.get('novel_title')}' "
        f"(status={updated.get('status')}, seek=#{updated.get('seek_chapter')}, priority={updated.get('priority')}).",
    )
    print_feed_summary(result.get("feed"))


@app.command("delete")
def delete_cmd(
    ctx: typer.Context,
    cursor_id: Annotated[str | None, typer.Argument(help="Cursor ID to delete.")] = None,
) -> None:
    """Delete a processing cursor."""
    state = get_context(ctx)
    with state.client() as client:
        title = ""
        resolved_id = cursor_id
        if not resolved_id:
            if not state.interactive:
                raise ValidationError("Pass <cursor_id> when running non-interactively.")
            cursor = _pick_cursor(client, prompt="Select cursor to delete:")
            if cursor is None:
                return
            resolved_id = str(cursor.get("id") or "")
            title = str(cursor.get("novel_title") or "")
            if not state.as_json:
                print_cursor_summary(cursor, title="Delete Cursor")

        state.confirm(f"delete cursor {resolved_id}", cancel_message="Delete cancelled.")
        result = delete_cursor(client, resolved_id)

    if state.as_json:
        state.print_json(result or {"deleted": resolved_id})
        return
    label = f" '{title}'" if title else ""
    state.console.print(f"[green]Deleted cursor[/green]{label} ({resolved_id}).")


@app.command("trigger")
def trigger_cmd(ctx: typer.Context) -> None:
    """Trigger the queue window feeder immediately."""
    state = get_context(ctx)
    with state.client() as client:
        result = trigger_feeder(client)
    if state.as_json:
        state.print_json(result)
        return
    print_feed_summary(result.get("feed"))
