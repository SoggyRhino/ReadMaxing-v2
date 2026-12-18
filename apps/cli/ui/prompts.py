import json
import math
import questionary
import sys
from api.client import ValidationError
from typing import Any, Callable, Sequence

PAGE_LIMIT = 20


class UserCancelled(Exception):
    pass


def is_tty() -> bool:
    return sys.stdin.isatty() and sys.stdout.isatty()


def prompt_text(
    message: str,
    *,
    default: str | None = None,
    required: bool = False,
    strip: bool = True,
    required_error: str | None = None,
) -> str:
    prompt = (
        questionary.text(message, default=default)
        if default is not None
        else questionary.text(message)
    )
    value = prompt.ask()
    if value is None:
        raise UserCancelled()
    result = value.strip() if strip else value
    if required and not result.strip():
        raise ValidationError(required_error or "This field is required.")
    return result


def prompt_optional_text(
    message: str,
    *,
    preserve_raw: bool = False,
) -> str | None:
    value = questionary.text(message).ask()
    if value is None:
        raise UserCancelled()
    if not value.strip():
        return None
    return value if preserve_raw else value.strip()


def prompt_path(message: str) -> str:
    value = questionary.path(message).ask()
    if not value:
        raise UserCancelled()
    return value


_CANCELLED = object()


def prompt_select(
    message: str,
    choices: Sequence[questionary.Choice],
) -> Any:
    try:
        chosen = questionary.select(message, choices=list(choices)).unsafe_ask()
    except KeyboardInterrupt:
        print("Cancelled by user")
        chosen = _CANCELLED
    if chosen is _CANCELLED:
        raise UserCancelled()
    return chosen


def prompt_confirm(message: str, *, default: bool = False) -> bool:
    result = questionary.confirm(message, default=default).ask()
    if result is None:
        raise UserCancelled()
    return bool(result)


def prompt_int(
    message: str,
    *,
    default: int | None = None,
    min_value: int | None = None,
    max_value: int | None = None,
    label: str = "Value",
) -> int:
    raw = prompt_text(
        message,
        default=str(default) if default is not None else None,
        required=True,
        required_error=f"{label} is required.",
    )
    range_hint = (
        f" between {min_value} and {max_value}"
        if min_value is not None and max_value is not None
        else ""
    )
    try:
        value = int(raw)
    except ValueError as exc:
        raise ValidationError(f"{label} must be an integer{range_hint}.") from exc
    if (min_value is not None and value < min_value) or (
        max_value is not None and value > max_value
    ):
        raise ValidationError(f"{label} must be an integer{range_hint}.")
    return value


def prompt_float(
    message: str,
    *,
    default: float | None = None,
    min_value: float | None = None,
    max_value: float | None = None,
    label: str = "Value",
) -> float:
    raw = prompt_text(
        message,
        default=str(default) if default is not None else None,
        required=True,
        required_error=f"{label} is required.",
    )
    range_hint = (
        f" between {min_value} and {max_value}"
        if min_value is not None and max_value is not None
        else ""
    )
    try:
        value = float(raw)
    except ValueError as exc:
        raise ValidationError(f"{label} must be a number{range_hint}.") from exc
    if (
        not math.isfinite(value)
        or (min_value is not None and value < min_value)
        or (max_value is not None and value > max_value)
    ):
        raise ValidationError(f"{label} must be a number{range_hint}.")
    return value


def prompt_json_object(
    message: str,
    *,
    default: str = "{}",
    label: str = "JSON",
) -> dict[str, Any]:
    raw = prompt_text(message, default=default)
    try:
        parsed = json.loads(raw or "{}")
    except json.JSONDecodeError as exc:
        raise ValidationError(f"Invalid JSON for {label}: {exc}") from exc
    if not isinstance(parsed, dict):
        raise ValidationError(f"{label} must be a JSON object.")
    return parsed


def confirm_action(
    action_description: str,
    *,
    cancel_message: str = "Cancelled.",
) -> None:
    if not sys.stdin.isatty():
        raise ValidationError("Confirmation requires an interactive terminal.")
    try:
        answer = input(
            f"Press Enter to {action_description} (or type 'n' / Ctrl+C to cancel): ",
        ).strip().lower()
    except (KeyboardInterrupt, EOFError) as exc:
        print(f"\n{cancel_message}")
        raise UserCancelled() from exc
    if answer not in ("", "y", "yes"):
        print(cancel_message)
        raise UserCancelled()


def browse_paginated(
    *,
    title: str,
    fetch_page: Callable[[int, int], dict[str, Any]],
    items_key: str,
    format_label: Callable[[dict[str, Any]], str],
    empty_message: str,
    page_limit: int = PAGE_LIMIT,
    format_non_tty: Callable[[dict[str, Any]], str] | None = None,
) -> dict[str, Any] | None:
    page = 1
    while True:
        data = fetch_page(page, page_limit)
        items = data.get(items_key) or []
        pagination = data.get("pagination") or {}
        total = int(pagination.get("total", len(items)))
        total_pages = int(pagination.get("total_pages", 1 if items else 0))

        if total == 0 or not items:
            print(empty_message)
            return None

        if not is_tty():
            line_formatter = format_non_tty or format_label
            for item in items:
                print(line_formatter(item))
            return None

        choices: list[questionary.Choice] = [
            questionary.Choice(title=format_label(item), value=item)
            for item in items
        ]
        if pagination.get("has_next"):
            choices.append(questionary.Choice(title="Next page ->", value="__next__"))
        if pagination.get("has_prev"):
            choices.append(questionary.Choice(title="<- Previous page", value="__prev__"))

        prompt = f"{title} (page {page}/{max(total_pages, 1)}, {total} total):"
        selected = prompt_select(prompt, choices)
        if selected == "__next__":
            page += 1
            continue
        if selected == "__prev__":
            page = max(1, page - 1)
            continue
        return selected
