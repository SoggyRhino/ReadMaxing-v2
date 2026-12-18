import json
import os
import re
import subprocess
import urllib.parse
from api.client import EdgeClient, ValidationError
from api.env import REPO_ROOT
from pathlib import Path
from typing import Any, Callable

_HTML_TAG_REGEX = re.compile(
    r"<\s*(?:!doctype|html|body|p|div|h[1-6]|br|hr|ul|ol|li|blockquote|pre|table|section|article|img)\b",
    re.IGNORECASE,
)


def _epub_cli_binary() -> Path:
    bin_name = "epub-cli.bat" if os.name == "nt" else "epub-cli"
    return (
        REPO_ROOT
        / "tools"
        / "epub-cli"
        / "build"
        / "install"
        / "epub-cli"
        / "bin"
        / bin_name
    )


def _gradle_wrapper() -> Path:
    return REPO_ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")


def ensure_epub_cli_built(
    *,
    force_rebuild: bool = False,
    on_build_start: Callable[[], None] | None = None,
) -> Path:
    binary = _epub_cli_binary()
    if not force_rebuild and binary.is_file():
        return binary

    gradlew = _gradle_wrapper()
    if not gradlew.is_file():
        raise RuntimeError(f"Gradle wrapper not found at {gradlew}")

    if on_build_start is not None:
        on_build_start()

    proc = subprocess.run(
        [str(gradlew), ":tools:epub-cli:installDist"],
        cwd=str(REPO_ROOT),
        check=False,
    )
    if proc.returncode != 0 or not binary.is_file():
        raise RuntimeError("Failed to build :tools:epub-cli via Gradle")
    return binary


def _extract_epub_cli_error(proc: subprocess.CompletedProcess[str]) -> str:
    detail = proc.stderr.strip() or proc.stdout.strip() or f"exit code {proc.returncode}"
    try:
        err_json = json.loads(detail)
        if isinstance(err_json, dict) and err_json.get("error"):
            return str(err_json["error"])
    except Exception:
        pass
    return detail


def _normalize_chapters(chapters: Any) -> list[dict[str, Any]]:
    if not isinstance(chapters, list):
        return []
    normalized: list[dict[str, Any]] = []
    for idx, ch in enumerate(chapters, start=1):
        if not isinstance(ch, dict):
            continue
        ch_num = ch.get("chapter_number")
        if ch_num is None:
            ch_num = ch.get("chapterNumber", idx)
        ch_title = ch.get("chapter_title")
        if ch_title is None:
            ch_title = ch.get("chapterTitle")
        raw_content = ch.get("raw_content")
        if raw_content is None:
            raw_content = ch.get("rawContent", "")
        title_str = str(ch_title).strip() if ch_title is not None else ""
        normalized.append(
            {
                "chapter_number": int(ch_num),
                "chapter_title": title_str or None,
                "raw_content": str(raw_content),
            },
        )
    return normalized


def parse_epub_with_cli(
    epub_path: Path,
    *,
    simplify_html: bool = False,
    on_build_start: Callable[[], None] | None = None,
) -> dict[str, Any]:
    resolved_path = epub_path.expanduser().resolve()
    if not resolved_path.is_file():
        raise ValidationError(f"EPUB file not found: {resolved_path}")

    binary = ensure_epub_cli_built(on_build_start=on_build_start)
    cmd = [str(binary), "parse", str(resolved_path)]
    if simplify_html:
        cmd.append("--simplify-html")

    proc = subprocess.run(
        cmd,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        check=False,
    )

    if proc.returncode != 0:
        raise RuntimeError(f"epub-cli failed: {_extract_epub_cli_error(proc)}")

    try:
        parsed = json.loads(proc.stdout)
    except json.JSONDecodeError as exc:
        raise RuntimeError(f"epub-cli returned invalid JSON: {exc}") from exc

    if not isinstance(parsed, dict):
        raise RuntimeError("epub-cli returned unexpected JSON payload")

    parsed["chapters"] = _normalize_chapters(parsed.get("chapters"))
    return parsed


def build_epub_with_cli(
    payload: dict[str, Any],
    output_path: Path,
    *,
    on_build_start: Callable[[], None] | None = None,
) -> dict[str, Any]:
    resolved_output = output_path.expanduser().resolve()
    binary = ensure_epub_cli_built(on_build_start=on_build_start)
    serialized = json.dumps(payload, ensure_ascii=False)

    def _run(bin_path: Path) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            [str(bin_path), "build", "--out", str(resolved_output)],
            input=serialized,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            check=False,
        )

    proc = _run(binary)
    if proc.returncode != 0 and "build" in (proc.stderr or "").lower():
        # Handle stale pre-subcommand installDist binary by rebuilding once.
        rebuilt = ensure_epub_cli_built(
            force_rebuild=True,
            on_build_start=on_build_start,
        )
        proc = _run(rebuilt)

    if proc.returncode != 0:
        raise RuntimeError(f"epub-cli build failed: {_extract_epub_cli_error(proc)}")

    try:
        result = json.loads(proc.stdout)
    except json.JSONDecodeError as exc:
        raise RuntimeError(f"epub-cli build returned invalid JSON: {exc}") from exc

    if not isinstance(result, dict):
        raise RuntimeError("epub-cli build returned unexpected JSON payload")
    return result


def upload_novel(
    client: EdgeClient,
    parsed: dict[str, Any],
    *,
    simplify_html: bool,
) -> dict[str, Any]:
    title = str(parsed.get("title") or "").strip()
    if not title:
        raise ValidationError("Cannot upload novel: Parsed EPUB has an empty title")

    chapters = parsed.get("chapters") or []
    normalized_chapters = _normalize_chapters(chapters)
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
    encoded_id = urllib.parse.quote(novel_id, safe="")
    return client.get(f"/novels/{encoded_id}")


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
    encoded_id = urllib.parse.quote(novel_id, safe="")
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
    return client.get(f"/novels/{encoded_id}/download", params=params, timeout=timeout)


def download_novel(
    client: EdgeClient,
    novel_id: str,
    *,
    pipeline_id: str | None = None,
    from_chapter: int | None = None,
    to_chapter: int | None = None,
    page_limit: int = 100,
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

        if not pagination.get("has_next"):
            break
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
    encoded_id = urllib.parse.quote(novel_id, safe="")
    params: dict[str, Any] | None = {"pipeline_id": pipeline_id} if pipeline_id else None
    return client.get(
        f"/novels/{encoded_id}/download/chapters/{chapter_number}",
        params=params,
        timeout=timeout,
    )


def _looks_like_html(content: str) -> bool:
    return bool(_HTML_TAG_REGEX.search(content))


def build_epub_payload_from_download(
    downloaded: dict[str, Any],
    *,
    plain_text: bool | None = None,
) -> dict[str, Any]:
    novel = downloaded.get("novel") if isinstance(downloaded.get("novel"), dict) else {}
    metadata = novel.get("metadata") if isinstance(novel.get("metadata"), dict) else {}

    title = str(novel.get("title") or "").strip()
    if not title:
        raise ValidationError("Downloaded novel has an empty title.")

    raw_authors = metadata.get("authors")
    if isinstance(raw_authors, list):
        authors = [str(a).strip() for a in raw_authors if str(a).strip()]
    else:
        author_str = str(novel.get("author") or "").strip()
        authors = [a.strip() for a in author_str.split(",") if a.strip()] if author_str else []

    raw_tags = metadata.get("tags")
    tags = (
        [str(t).strip() for t in raw_tags if str(t).strip()]
        if isinstance(raw_tags, list)
        else []
    )

    chapters_in = downloaded.get("chapters") or []
    if not chapters_in:
        raise ValidationError("Downloaded novel contains no chapters in the requested range.")

    chapters_out: list[dict[str, Any]] = []
    for idx, ch in enumerate(chapters_in, start=1):
        ch_num = ch.get("chapter_number", idx)
        raw_title = str(ch.get("chapter_title") or "").strip()
        ch_title = raw_title or f"Chapter {ch_num}"
        content = str(ch.get("content") or "")
        is_plain = plain_text if plain_text is not None else (not _looks_like_html(content))
        chapters_out.append(
            {
                "chapterTitle": ch_title,
                "content": content,
                "plainText": is_plain,
            },
        )

    payload: dict[str, Any] = {
        "title": title,
        "authors": authors,
        "tags": tags,
        "chapters": chapters_out,
    }
    language = metadata.get("language")
    if isinstance(language, str) and language.strip():
        payload["language"] = language.strip()
    description = metadata.get("description")
    if isinstance(description, str) and description.strip():
        payload["description"] = description.strip()
    return payload
