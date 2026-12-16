import urllib.parse
from api.client import EdgeClient
from typing import Any

CURSOR_STATUSES: tuple[str, ...] = ("ACTIVE", "PENDING", "STOPPED", "COMPLETED")
CREATE_CURSOR_STATUSES: tuple[str, ...] = ("ACTIVE", "PENDING", "STOPPED")

MIN_CURSOR_PRIORITY = -1000
MAX_CURSOR_PRIORITY = 1000
MAX_WINDOW_SIZE = 500

_UNSET: Any = object()


def list_cursors(client: EdgeClient) -> dict[str, Any]:
    return client.get("/cursors")


def get_cursor(client: EdgeClient, cursor_id: str) -> dict[str, Any]:
    encoded_id = urllib.parse.quote(cursor_id, safe="")
    return client.get(f"/cursors/{encoded_id}")


def create_cursor(
    client: EdgeClient,
    *,
    novel_id: str,
    pipeline_id: str,
    status: str = "PENDING",
    priority: int = 0,
    seek_chapter: int | None = None,
    loop_to_start: bool = False,
    auto_advance: bool = True,
    window_size: int | None = None,
    trigger: bool | None = None,
) -> dict[str, Any]:
    payload: dict[str, Any] = {
        "novel_id": novel_id,
        "pipeline_id": pipeline_id,
        "status": status,
        "priority": priority,
        "loop_to_start": loop_to_start,
        "auto_advance": auto_advance,
        "window_size": window_size,
    }
    if seek_chapter is not None:
        payload["seek_chapter"] = seek_chapter
    if trigger is not None:
        payload["trigger"] = trigger
    return client.post("/cursors", payload)


def update_cursor(
    client: EdgeClient,
    cursor_id: str,
    *,
    status: str = _UNSET,
    priority: int = _UNSET,
    seek_chapter: int = _UNSET,
    loop_to_start: bool = _UNSET,
    auto_advance: bool = _UNSET,
    window_size: int | None = _UNSET,
    trigger: bool = _UNSET,
) -> dict[str, Any]:
    payload: dict[str, Any] = {}
    if status is not _UNSET:
        payload["status"] = status
    if priority is not _UNSET:
        payload["priority"] = priority
    if seek_chapter is not _UNSET:
        payload["seek_chapter"] = seek_chapter
    if loop_to_start is not _UNSET:
        payload["loop_to_start"] = loop_to_start
    if auto_advance is not _UNSET:
        payload["auto_advance"] = auto_advance
    if window_size is not _UNSET:
        payload["window_size"] = window_size
    if trigger is not _UNSET:
        payload["trigger"] = trigger
    encoded_id = urllib.parse.quote(cursor_id, safe="")
    return client.patch(f"/cursors/{encoded_id}", payload)


def delete_cursor(client: EdgeClient, cursor_id: str) -> dict[str, Any]:
    encoded_id = urllib.parse.quote(cursor_id, safe="")
    return client.delete(f"/cursors/{encoded_id}")


def trigger_feeder(client: EdgeClient) -> dict[str, Any]:
    return client.post("/cursors/trigger")
