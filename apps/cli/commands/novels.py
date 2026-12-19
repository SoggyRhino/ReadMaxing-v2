import json
from pathlib import Path
import re
from typing import Annotated, Any

import questionary
import typer

from api.client import EdgeClient, ValidationError
from api.novels import (
    delete_novel,
    download_chapter_audio,
    download_novel,
    list_audio,
    list_chapters,
    list_novels,
    upload_novel,
)
from api.pipelines import list_pipelines
from context import get_context
from integrations.epub_cli import (
    build_epub_payload_from_download,
    build_epub_with_cli,
    parse_epub_with_cli,
)
from ui.formatters import (
    format_novel_label,
    format_pipeline_label,
    format_size,
    print_audio_table,
    print_chapters_table,
    print_epub_parse_summary,
    print_novel_download_summary,
    print_novel_summary,
    print_novels_table,
)
from ui.prompts import (
    browse_paginated,
    prompt_confirm,
    prompt_optional_text,
    prompt_path,
    prompt_select,
    prompt_text,
)

app = typer.Typer(help="Upload, list, and download novels.", no_args_is_help=True)

_FILENAME_SAFE_REGEX = re.compile(r"[^A-Za-z0-9._ -]+")
_NO_PIPELINE = object()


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


def _pick_optional_pipeline(client: EdgeClient) -> dict[str, Any] | None:
    data = list_pipelines(client, page=1, limit=100)
    pipelines = [p for p in (data.get("pipelines") or []) if isinstance(p, dict)]
    if not pipelines:
        return None
    choices = [
        questionary.Choice(title="(None — raw chapters)", value=_NO_PIPELINE),
        *[questionary.Choice(title=format_pipeline_label(p), value=p) for p in pipelines],
    ]
    chosen = prompt_select("Apply a pipeline (regex + cached AI outputs)?", choices)
    return None if chosen is _NO_PIPELINE else chosen


@app.command("list")
def list_cmd(
    ctx: typer.Context,
    page: Annotated[int, typer.Option(min=1, help="Page number.")] = 1,
    limit: Annotated[int, typer.Option(min=1, max=100, help="Items per page.")] = 20,
) -> None:
    """List novels in the database."""
    state = get_context(ctx)
    with state.client() as client:
        if state.as_json or not state.interactive:
            data = list_novels(client, page=page, limit=limit)
            if state.as_json:
                state.print_json(data)
                return
            novels = [n for n in (data.get("novels") or []) if isinstance(n, dict)]
            if not novels:
                state.console.print("No novels in the database.")
                return
            print_novels_table(novels, console=state.console)
            return

        selected = browse_paginated(
            title="Novels",
            fetch_page=lambda p, lim: list_novels(client, page=p, limit=lim),
            items_key="novels",
            format_label=format_novel_label,
            format_non_tty=lambda n: f"{n.get('id', '')}  {format_novel_label(n)}",
            empty_message="No novels in the database.",
        )
        if selected is not None:
            print_novel_summary(selected)


@app.command("create")
def create_cmd(
    ctx: typer.Context,
    file: Annotated[Path | None, typer.Argument(help="Path to the .epub file.")] = None,
    simplify_html: Annotated[
        bool | None,
        typer.Option("--simplify-html/--no-simplify-html", help="Simplify chapter HTML before uploading."),
    ] = None,
) -> None:
    """Parse an EPUB via tools/epub-cli and upload it to the Edge API."""
    state = get_context(ctx)
    epub_path = file
    if epub_path is None:
        file_str = state.require_interactive(
            lambda: prompt_path("Path to EPUB file:"),
            hint="Pass <file.epub> as an argument.",
        )
        epub_path = Path(file_str)

    if simplify_html is None:
        simplify = (
            prompt_confirm("Simplify chapter HTML?", default=False)
            if state.interactive and file is None
            else False
        )
    else:
        simplify = simplify_html

    parsed = parse_epub_with_cli(
        epub_path,
        simplify_html=simplify,
        on_build_start=lambda: state.err_console.print("Building :tools:epub-cli (installDist)..."),
    )
    if not state.as_json:
        print_epub_parse_summary(parsed, simplify_html=simplify)

    with state.client() as client:
        state.confirm(f"upload to {client.url('/novels')}", cancel_message="Upload cancelled.")
        created = upload_novel(client, parsed, simplify_html=simplify)

    if state.as_json:
        state.print_json(created)
        return
    state.console.print(
        f"[green]Uploaded novel[/green] '{created.get('title')}' "
        f"(id={created.get('id')}, chapters={created.get('chapter_count')}).",
    )


@app.command("download")
def download_cmd(
    ctx: typer.Context,
    novel_id: Annotated[str | None, typer.Argument(help="ID of the novel to download.")] = None,
    out: Annotated[Path | None, typer.Option("-o", "--out", help="Destination file path.")] = None,
    pipeline: Annotated[str | None, typer.Option("-p", "--pipeline", help="Optional pipeline ID to apply.")] = None,
    from_chapter: Annotated[int | None, typer.Option("--from-chapter", min=1, help="First chapter (inclusive).")] = None,
    to_chapter: Annotated[int | None, typer.Option("--to-chapter", min=1, help="Last chapter (inclusive).")] = None,
    require_cached: Annotated[
        bool,
        typer.Option("--require-cached", help="Abort if any chapter misses AI cache."),
    ] = False,
    plain_text: Annotated[bool, typer.Option("--plain-text", help="Force plain text paragraphs.")] = False,
    html: Annotated[bool, typer.Option("--html", help="Force HTML/XHTML chapters.")] = False,
    output_format: Annotated[str, typer.Option("--format", help="Output format: epub or json.")] = "epub",
) -> None:
    """Download a novel from the Edge API and build an .epub (or save JSON)."""
    state = get_context(ctx)
    if plain_text and html:
        raise ValidationError("Cannot specify both --plain-text and --html.")
    if output_format not in ("epub", "json"):
        raise ValidationError("--format must be 'epub' or 'json'.")

    with state.client() as client:
        resolved_novel_id = novel_id
        resolved_pipeline = pipeline
        resolved_from = from_chapter
        resolved_to = to_chapter
        resolved_out = out

        if not resolved_novel_id:
            if not state.interactive:
                raise ValidationError("novel_id is required when running non-interactively.")
            selected = browse_paginated(
                title="Select a novel to download",
                fetch_page=lambda p, lim: list_novels(client, page=p, limit=lim),
                items_key="novels",
                format_label=format_novel_label,
                format_non_tty=lambda n: f"{n.get('id', '')}  {format_novel_label(n)}",
                empty_message="No novels in the database.",
            )
            if selected is None:
                return
            resolved_novel_id = str(selected.get("id") or "")
            title = str(selected.get("title") or "novel")
            if resolved_pipeline is None:
                chosen_pipeline = _pick_optional_pipeline(client)
                resolved_pipeline = str(chosen_pipeline["id"]) if chosen_pipeline else None
            if resolved_from is None:
                resolved_from = _parse_optional_positive_int(
                    prompt_optional_text("From chapter (leave empty for start):"),
                    label="From chapter",
                )
            if resolved_to is None:
                resolved_to = _parse_optional_positive_int(
                    prompt_optional_text("To chapter (leave empty for end):"),
                    label="To chapter",
                )
            if resolved_out is None:
                default_out = _default_output_filename(title, extension=output_format)
                resolved_out = Path(prompt_text("Output path:", default=default_out, required=True))

        if (
            resolved_from is not None
            and resolved_to is not None
            and resolved_from > resolved_to
        ):
            raise ValidationError("--to-chapter must be greater than or equal to --from-chapter.")

        if not state.as_json:
            state.console.print(f"Downloading novel {resolved_novel_id}...")

        downloaded = download_novel(
            client,
            resolved_novel_id,
            pipeline_id=resolved_pipeline,
            from_chapter=resolved_from,
            to_chapter=resolved_to,
            on_page=(
                None
                if state.as_json
                else lambda p, total, count: state.console.print(
                    f"  Fetched page {p}/{total} ({count} chapters)...",
                )
            ),
        )

    stats = downloaded.get("stats") or {}
    uncached = int(stats.get("uncached_chapters", 0))
    if require_cached and uncached > 0:
        raise ValidationError(
            f"{uncached} chapter(s) missed AI cache for pipeline '{resolved_pipeline}'. "
            "Re-run without --require-cached to include pre-AI text.",
        )

    novel = downloaded.get("novel") or {}
    title = str(novel.get("title") or "novel")
    ext = "json" if output_format == "json" else "epub"
    destination = (
        resolved_out.expanduser().resolve()
        if resolved_out is not None
        else Path(_default_output_filename(title, extension=ext)).resolve()
    )

    if output_format == "json":
        destination.parent.mkdir(parents=True, exist_ok=True)
        encoded = json.dumps(downloaded, indent=2, ensure_ascii=False).encode("utf-8")
        destination.write_bytes(encoded)
        size_bytes = len(encoded)
    else:
        plain_override: bool | None = True if plain_text else (False if html else None)
        payload = build_epub_payload_from_download(downloaded, plain_text=plain_override)
        result = build_epub_with_cli(
            payload,
            destination,
            on_build_start=lambda: state.err_console.print("Building :tools:epub-cli (installDist)..."),
        )
        size_bytes = int(result.get("size_bytes") or result.get("sizeBytes") or destination.stat().st_size)

    if state.as_json:
        state.print_json(
            {
                "output_path": str(destination),
                "size_bytes": size_bytes,
                "stats": stats,
            },
        )
        return

    print_novel_download_summary(downloaded, output_path=str(destination), size_bytes=size_bytes)
    if uncached > 0:
        state.console.print(
            f"[yellow]Warning:[/yellow] {uncached} chapter(s) did not have cached AI output and fell back to pre-AI text.",
        )


@app.command("chapters")
def chapters_cmd(
    ctx: typer.Context,
    novel_id: Annotated[str, typer.Argument(help="Novel ID.")],
    page: Annotated[int, typer.Option(min=1, help="Page number.")] = 1,
    limit: Annotated[int, typer.Option(min=1, max=100, help="Items per page.")] = 20,
    include_content: Annotated[bool, typer.Option("--include-content", help="Include raw chapter content.")] = False,
) -> None:
    """List chapters for a novel."""
    state = get_context(ctx)
    with state.client() as client:
        data = list_chapters(
            client,
            novel_id,
            page=page,
            limit=limit,
            include_content=include_content,
        )
    if state.as_json:
        state.print_json(data)
        return
    chapters = [c for c in (data.get("chapters") or []) if isinstance(c, dict)]
    if not chapters:
        state.console.print("No chapters found.")
        return
    print_chapters_table(chapters, console=state.console)


@app.command("audio")
def audio_cmd(
    ctx: typer.Context,
    novel_id: Annotated[str, typer.Argument(help="Novel ID.")],
    pipeline: Annotated[str | None, typer.Option("-p", "--pipeline", help="Filter by (or download for) pipeline ID.")] = None,
    chapter: Annotated[int | None, typer.Option("-c", "--chapter", min=1, help="Chapter number to download audio for.")] = None,
    out: Annotated[Path | None, typer.Option("-o", "--out", help="Destination path when downloading chapter audio.")] = None,
    page: Annotated[int, typer.Option(min=1, help="Page number.")] = 1,
    limit: Annotated[int, typer.Option(min=1, max=100, help="Items per page.")] = 20,
) -> None:
    """List generated chapter audio for a novel, or download a chapter's audio file."""
    state = get_context(ctx)
    if chapter is not None:
        if not pipeline:
            raise ValidationError("--pipeline is required when downloading chapter audio with --chapter.")
        destination = out or Path(f"chapter_{chapter}.audio")
        with state.client() as client:
            size_bytes = download_chapter_audio(
                client,
                novel_id,
                chapter,
                pipeline_id=pipeline,
                output_path=destination,
            )
        resolved = destination.expanduser().resolve()
        if state.as_json:
            state.print_json({"output_path": str(resolved), "size_bytes": size_bytes})
            return
        state.console.print(f"[green]Saved audio[/green] to {resolved} ({format_size(size_bytes)}).")
        return

    with state.client() as client:
        data = list_audio(client, novel_id, pipeline_id=pipeline, page=page, limit=limit)
    if state.as_json:
        state.print_json(data)
        return
    items = [a for a in (data.get("audio") or []) if isinstance(a, dict)]
    if not items:
        state.console.print("No audio found for this novel.")
        return
    print_audio_table(items, console=state.console)


@app.command("delete")
def delete_cmd(
    ctx: typer.Context,
    novel_id: Annotated[str, typer.Argument(help="Novel ID to delete.")],
) -> None:
    """Delete a novel and its associated R2 audio objects."""
    state = get_context(ctx)
    state.confirm(f"delete novel {novel_id} and its audio objects", cancel_message="Delete cancelled.")
    with state.client() as client:
        data = delete_novel(client, novel_id)
    if state.as_json:
        state.print_json(data)
        return
    state.console.print(
        f"[green]Deleted novel[/green] {data.get('id', novel_id)} "
        f"(removed {data.get('deleted_audio_objects', 0)} audio object(s)).",
    )
