import argparse
import json
import questionary
import re
from api.client import EdgeClient, ValidationError
from api.novels import (
    build_epub_payload_from_download,
    build_epub_with_cli,
    download_novel,
    list_novels,
)
from api.pipelines import list_pipelines
from commands.base import Command
from pathlib import Path
from typing import Any, Sequence
from ui.formatters import (
    format_novel_label,
    format_pipeline_label,
    print_novel_download_summary,
)
from ui.prompts import (
    browse_paginated,
    is_tty,
    prompt_optional_text,
    prompt_select,
    prompt_text,
)

_FILENAME_SAFE_REGEX = re.compile(r"[^A-Za-z0-9._ -]+")


def _default_output_filename(title: str, *, extension: str) -> str:
    cleaned = _FILENAME_SAFE_REGEX.sub("", title).strip()
    cleaned = re.sub(r"\s+", "_", cleaned)
    stem = cleaned[:80].strip("._") or "novel"
    return f"{stem}.{extension}"


def _parse_optional_positive_int(raw: str | None, *, label: str) -> int | None:
    if raw is None or not raw.strip():
        return None
    try:
        val = int(raw.strip())
    except ValueError as exc:
        raise ValidationError(f"{label} must be a positive integer.") from exc
    if val < 1:
        raise ValidationError(f"{label} must be a positive integer.")
    return val


def run_download_novel(
    *,
    novel_id: str,
    output_path: Path | None = None,
    pipeline_id: str | None = None,
    from_chapter: int | None = None,
    to_chapter: int | None = None,
    require_cached: bool = False,
    plain_text: bool | None = None,
    output_format: str = "epub",
) -> int:
    if (
        from_chapter is not None
        and to_chapter is not None
        and from_chapter > to_chapter
    ):
        raise ValidationError("--to-chapter must be greater than or equal to --from-chapter.")

    client = EdgeClient.from_env()
    print(f"Downloading novel {novel_id}...")
    downloaded = download_novel(
        client,
        novel_id,
        pipeline_id=pipeline_id,
        from_chapter=from_chapter,
        to_chapter=to_chapter,
        on_page=lambda page, total, count: print(
            f"  Fetched page {page}/{total} ({count} chapters)...",
        ),
    )

    stats = downloaded.get("stats") or {}
    uncached = int(stats.get("uncached_chapters", 0))
    if require_cached and uncached > 0:
        raise ValidationError(
            f"{uncached} chapter(s) missed AI cache for pipeline '{pipeline_id}'. "
            "Re-run without --require-cached to include pre-AI text.",
        )

    novel = downloaded.get("novel") or {}
    title = str(novel.get("title") or "novel")
    ext = "json" if output_format == "json" else "epub"
    destination = (
        output_path.expanduser().resolve()
        if output_path is not None
        else Path(_default_output_filename(title, extension=ext)).resolve()
    )

    if output_format == "json":
        destination.parent.mkdir(parents=True, exist_ok=True)
        encoded = json.dumps(downloaded, indent=2, ensure_ascii=False).encode("utf-8")
        destination.write_bytes(encoded)
        size_bytes = len(encoded)
    else:
        payload = build_epub_payload_from_download(downloaded, plain_text=plain_text)
        result = build_epub_with_cli(
            payload,
            destination,
            on_build_start=lambda: print("Building :tools:epub-cli (installDist)..."),
        )
        size_bytes = int(result.get("sizeBytes") or destination.stat().st_size)

    print_novel_download_summary(
        downloaded,
        output_path=str(destination),
        size_bytes=size_bytes,
    )
    if uncached > 0:
        print(
            f"Warning: {uncached} chapter(s) did not have cached AI output and fell back to pre-AI text.",
        )
    return 0


_NO_PIPELINE = object()


def _pick_optional_pipeline(client: EdgeClient) -> dict[str, Any] | None:
    data = list_pipelines(client, page=1, limit=100)
    pipelines = [p for p in (data.get("pipelines") or []) if isinstance(p, dict)]
    if not pipelines:
        return None
    choices = [
        questionary.Choice(title="(None — raw chapters)", value=_NO_PIPELINE),
        *[
            questionary.Choice(title=format_pipeline_label(p), value=p)
            for p in pipelines
        ],
    ]
    chosen = prompt_select("Apply a pipeline (regex + cached AI outputs)?", choices)
    return None if chosen is _NO_PIPELINE else chosen


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="just cli novel download",
        description="Download a novel from the Edge API and build an .epub via tools/epub-cli.",
    )
    parser.add_argument(
        "novel_id",
        nargs="?",
        help="ID of the novel to download.",
    )
    parser.add_argument(
        "-o",
        "--out",
        help="Destination file path (defaults to ./<novel-title>.epub).",
    )
    parser.add_argument(
        "-p",
        "--pipeline",
        dest="pipeline_id",
        help="Optional pipeline ID to apply regex stages and cached AI outputs.",
    )
    parser.add_argument(
        "--from-chapter",
        type=int,
        help="First chapter number to include (inclusive).",
    )
    parser.add_argument(
        "--to-chapter",
        type=int,
        help="Last chapter number to include (inclusive).",
    )
    parser.add_argument(
        "--require-cached",
        action="store_true",
        help="Abort if any chapter misses AI cache when using --pipeline.",
    )
    mode_group = parser.add_mutually_exclusive_group()
    mode_group.add_argument(
        "--plain-text",
        action="store_true",
        help="Force chapters to be treated as plain text paragraphs.",
    )
    mode_group.add_argument(
        "--html",
        action="store_true",
        help="Force chapters to be treated as HTML/XHTML.",
    )
    parser.add_argument(
        "--format",
        choices=("epub", "json"),
        default="epub",
        help="Output format (default: epub).",
    )
    return parser


class DownloadNovelCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="download",
            description="Download as EPUB",
            aliases=("download-novel",),
            requires_tty=True,
            tty_error="Interactive mode requires a TTY. Use: just cli novel download <novel_id>",
        )

    def execute(self, args: Sequence[str] = ()) -> int:
        if args:
            return main(args)
        result = super().execute()
        return 0 if result is None else result

    def run(self) -> int:
        client = EdgeClient.from_env()
        selected = browse_paginated(
            title="Select a novel to download",
            fetch_page=lambda page, limit: list_novels(client, page=page, limit=limit),
            items_key="novels",
            format_label=format_novel_label,
            format_non_tty=lambda n: f"{n.get('id', '')}  {format_novel_label(n)}",
            empty_message="No novels in the database.",
        )
        if selected is None:
            return 0

        novel_id = str(selected.get("id") or "")
        title = str(selected.get("title") or "novel")

        pipeline = _pick_optional_pipeline(client)
        pipeline_id = str(pipeline["id"]) if pipeline else None

        from_raw = prompt_optional_text("From chapter (leave empty for start):")
        to_raw = prompt_optional_text("To chapter (leave empty for end):")
        from_chapter = _parse_optional_positive_int(from_raw, label="From chapter")
        to_chapter = _parse_optional_positive_int(to_raw, label="To chapter")

        default_out = _default_output_filename(title, extension="epub")
        out_str = prompt_text("Output EPUB path:", default=default_out, required=True)

        return run_download_novel(
            novel_id=novel_id,
            output_path=Path(out_str),
            pipeline_id=pipeline_id,
            from_chapter=from_chapter,
            to_chapter=to_chapter,
        )


def main(argv: Sequence[str] | None = None) -> int:
    parser = _build_parser()
    args = parser.parse_args(argv)

    if not args.novel_id:
        if is_tty():
            return DownloadNovelCommand().execute()
        parser.error("novel_id is required when running non-interactively")

    plain_text: bool | None = None
    if args.plain_text:
        plain_text = True
    elif args.html:
        plain_text = False

    return run_download_novel(
        novel_id=args.novel_id,
        output_path=Path(args.out) if args.out else None,
        pipeline_id=args.pipeline_id,
        from_chapter=args.from_chapter,
        to_chapter=args.to_chapter,
        require_cached=args.require_cached,
        plain_text=plain_text,
        output_format=args.format,
    )
