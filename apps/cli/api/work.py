from typing import Any

from api.client import EdgeClient, ValidationError, quote_segment


def list_failures(
    client: EdgeClient,
    *,
    novel_id: str | None = None,
    pipeline_id: str | None = None,
    page: int = 1,
    limit: int = 20,
) -> dict[str, Any]:
    params: dict[str, Any] = {"page": page, "limit": limit}
    if novel_id:
        params["novel_id"] = novel_id
    if pipeline_id:
        params["pipeline_id"] = pipeline_id
    return client.get("/work/failures", params=params)


def clear_failures(
    client: EdgeClient,
    *,
    novel_id: str | None = None,
    pipeline_id: str | None = None,
    chapter_number: int | None = None,
    trigger: bool = False,
) -> dict[str, Any]:
    params: dict[str, Any] = {}
    if novel_id:
        params["novel_id"] = novel_id
    if pipeline_id:
        params["pipeline_id"] = pipeline_id
    if chapter_number is not None:
        params["chapter_number"] = chapter_number
    if not params:
        raise ValidationError("At least one of --novel, --pipeline, or --chapter is required.")
    if trigger:
        params["trigger"] = "true"
    return client.delete("/work/failures", params=params)


def clear_failure(
    client: EdgeClient,
    failure_id: str,
    *,
    trigger: bool = False,
) -> dict[str, Any]:
    params: dict[str, Any] | None = {"trigger": "true"} if trigger else None
    return client.delete(f"/work/failures/{quote_segment(failure_id)}", params=params)
