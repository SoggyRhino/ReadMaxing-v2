import questionary
from api.client import EdgeClient, ValidationError
from api.cursors import MAX_WINDOW_SIZE, list_cursors
from typing import Any
from ui.formatters import format_cursor_label
from ui.prompts import prompt_select, prompt_text


def pick_cursor(
    client: EdgeClient,
    *,
    prompt: str = "Select a cursor:",
) -> dict[str, Any] | None:
    data = list_cursors(client)
    cursors = [c for c in (data.get("cursors") or []) if isinstance(c, dict)]
    if not cursors:
        print("No cursors configured.")
        return None
    choices = [
        questionary.Choice(title=format_cursor_label(cursor), value=cursor)
        for cursor in cursors
    ]
    return prompt_select(prompt, choices)


def prompt_optional_window_size(
    *,
    current: int | None = None,
    default_window: int | None = None,
) -> int | None:
    default_hint = (
        f"worker default {default_window}" if default_window is not None else "worker default"
    )
    raw = prompt_text(
        f"Window size override (1-{MAX_WINDOW_SIZE}, leave empty for {default_hint}):",
        default=str(current) if current is not None else "",
    )
    if not raw or raw.lower() in ("default", "none"):
        return None
    try:
        value = int(raw)
    except ValueError as exc:
        raise ValidationError(
            f"Window size must be an integer between 1 and {MAX_WINDOW_SIZE}.",
        ) from exc
    if value < 1 or value > MAX_WINDOW_SIZE:
        raise ValidationError(
            f"Window size must be an integer between 1 and {MAX_WINDOW_SIZE}.",
        )
    return value
