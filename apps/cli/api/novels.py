import os
from pathlib import Path
from typing import Any, Callable

from api.client import ApiError, EdgeClient, ValidationError, quote_segment
from integrations.epub_cli import normalize_chapters


def upload_novel(
    client: EdgeClient,
    parsed: dict[str, Any],
    *,
    simplify_html: bool,
) -> dict[str, Any]:
    title = str(parsed.get("title") or "").strip()
    if not title:
        raise ValidationError("Cannot upload novel: Parsed EPUB has an empty title")

    normalized_chapters = normalize_chapters(parsed.get("chapters") or [])
    if not normalized_chapters:
        raise ValidationError("Cannot upload novel: Parsed EPUB contains no chapters")

    authors = [str(a).strip() for a in (parsed.get("authors") or []) if str(a).strip()]
    tags = [str(t).strip() for t in (parsed.get("tags") or []) if str(t).strip()]
    file_hash = str(parsed.get("hash") or "")

    payload: dict[str, Any] = {
        "title": title,
        "author": ", ".join(authors) if authors else None,
        "metadata": {
            "authors": authors,
            "tags": tags,
            "hash": file_hash,
            "simplify_html": simplify_html,
        },
        "chapters": normalized_chapters,
    }
    return client.post("/novels", payload, timeout=120)


def list_novels(
    client: EdgeClient,
    *,
    page: int = 1,
    limit: int = 20,
) -> dict[str, Any]:
    return client.get("/novels", params={"page": page, "limit": limit})


def get_novel(client: EdgeClient, novel_id: str) -> dict[str, Any]:
    return client.get(f"/novels/{quote_segment(novel_id)}")


def download_novel_page(
    client: EdgeClient,
    novel_id: str,
    *,
    pipeline_id: str | None = None,
    from_chapter: int | None = None,
    to_chapter: int | None = None,
    page: int = 1,
    limit: int = 100,
    timeout: float = 60,
) -> dict[str, Any]:
    params: dict[str, Any] = {
        "page": page,
        "limit": limit,
    }
    if pipeline_id:
        params["pipeline_id"] = pipeline_id
    if from_chapter is not None:
        params["from_chapter"] = from_chapter
    if to_chapter is not None:
        params["to_chapter"] = to_chapter
    return client.get(f"/novels/{quote_segment(novel_id)}/download", params=params, timeout=timeout)


def download_novel(
    client: EdgeClient,
    novel_id: str,
    *,
    pipeline_id: str | None = None,
    from_chapter: int | None = None,
    to_chapter: int | None = None,
    page_limit: int = 100,
    max_pages: int = 1000,
    on_page: Callable[[int, int, int], None] | None = None,
) -> dict[str, Any]:
    page = 1
    novel: dict[str, Any] | None = None
    pipeline: dict[str, Any] | None = None
    all_chapters: list[dict[str, Any]] = []
    processed_total = 0
    uncached_total = 0

    while True:
        data = download_novel_page(
            client,
            novel_id,
            pipeline_id=pipeline_id,
            from_chapter=from_chapter,
            to_chapter=to_chapter,
            page=page,
            limit=page_limit,
        )
        if novel is None:
            novel = data.get("novel") if isinstance(data.get("novel"), dict) else {}
            pipeline = data.get("pipeline") if isinstance(data.get("pipeline"), dict) else None

        chapters = [ch for ch in (data.get("chapters") or []) if isinstance(ch, dict)]
        all_chapters.extend(chapters)

        stats = data.get("stats") if isinstance(data.get("stats"), dict) else {}
        processed_total += int(stats.get("processed_chapters", 0))
        uncached_total += int(stats.get("uncached_chapters", 0))

        pagination = data.get("pagination") if isinstance(data.get("pagination"), dict) else {}
        total_pages = int(pagination.get("total_pages", page))
        if on_page is not None:
            on_page(page, max(total_pages, page), len(all_chapters))

        if not chapters or not pagination.get("has_next"):
            break
        if page >= max_pages:
            raise ApiError(
                client.url(f"/novels/{quote_segment(novel_id)}/download"),
                f"Pagination exceeded max_pages ({max_pages})",
            )
        page += 1

    return {
        "novel": novel or {},
        "pipeline": pipeline,
        "chapters": all_chapters,
        "stats": {
            "total_chapters": len(all_chapters),
            "processed_chapters": processed_total,
            "uncached_chapters": uncached_total,
        },
    }


def download_chapter(
    client: EdgeClient,
    novel_id: str,
    chapter_number: int,
    *,
    pipeline_id: str | None = None,
    timeout: float = 30,
) -> dict[str, Any]:
    params: dict[str, Any] | None = {"pipeline_id": pipeline_id} if pipeline_id else None
    return client.get(
        f"/novels/{quote_segment(novel_id)}/download/chapters/{chapter_number}",
        params=params,
        timeout=timeout,
    )


def list_chapters(
    client: EdgeClient,
    novel_id: str,
    *,
    page: int = 1,
    limit: int = 20,
    include_content: bool = False,
) -> dict[str, Any]:
    params: dict[str, Any] = {"page": page, "limit": limit}
    if include_content:
        params["include_content"] = "true"
    return client.get(f"/novels/{quote_segment(novel_id)}/chapters", params=params)


def list_audio(
    client: EdgeClient,
    novel_id: str,
    *,
    pipeline_id: str | None = None,
    page: int = 1,
    limit: int = 20,
) -> dict[str, Any]:
    params: dict[str, Any] = {"page": page, "limit": limit}
    if pipeline_id:
        params["pipeline_id"] = pipeline_id
    return client.get(f"/novels/{quote_segment(novel_id)}/audio", params=params)


def download_chapter_audio(
    client: EdgeClient,
    novel_id: str,
    chapter_number: int,
    *,
    pipeline_id: str,
    output_path: Path,
    timeout: float = 120.0,
) -> int:
    destination = output_path.expanduser().resolve()
    destination.parent.mkdir(parents=True, exist_ok=True)
    tmp_path = destination.with_name(f".{destination.name}.part")
    written = 0
    try:
        with client.stream_download(
            f"/novels/{quote_segment(novel_id)}/chapters/{chapter_number}/audio",
            params={"pipeline_id": pipeline_id},
            timeout=timeout,
        ) as resp:
            with tmp_path.open("wb") as fh:
                for chunk in resp.iter_bytes():
                    fh.write(chunk)
                    written += len(chunk)
        os.replace(tmp_path, destination)
    except BaseException:
        tmp_path.unlink(missing_ok=True)
        raise
    return written


def delete_novel(client: EdgeClient, novel_id: str) -> dict[str, Any]:
    return client.delete(f"/novels/{quote_segment(novel_id)}")
