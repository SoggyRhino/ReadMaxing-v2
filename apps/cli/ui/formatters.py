from datetime import datetime, timezone
import json
from typing import Any, Sequence

from rich.console import Console
from rich.table import Table

from api.stages import STAGE_TYPE_LABELS, stage_type

INFO_MAX_LEN = 50
_DEFAULT_CONSOLE = Console()


def truncate(text: str, max_len: int = INFO_MAX_LEN) -> str:
    collapsed = " ".join(text.split())
    if len(collapsed) <= max_len:
        return collapsed
    return collapsed[: max_len - 3].rstrip() + "..."


def format_utc_timestamp(ts: int | float) -> str:
    return datetime.fromtimestamp(ts, tz=timezone.utc).strftime("%Y-%m-%d %H:%M:%S UTC")


def format_size(num_bytes: int) -> str:
    if num_bytes < 1024:
        return f"{num_bytes} B"
    if num_bytes < 1024 * 1024:
        return f"{num_bytes / 1024:.1f} KB"
    return f"{num_bytes / (1024 * 1024):.2f} MB"


def print_summary(
    title: str,
    fields: Sequence[tuple[str, str]],
    *,
    lines: Sequence[str] = (),
    console: Console | None = None,
) -> None:
    target = console or _DEFAULT_CONSOLE
    table = Table(title=title, show_header=False, box=None, pad_edge=False)
    table.add_column("Field", style="bold cyan", no_wrap=True)
    table.add_column("Value")
    for label, value in fields:
        table.add_row(label, value)
    target.print()
    target.print(table)
    for line in lines:
        target.print(line)
    target.print()


def print_novels_table(
    novels: Sequence[dict[str, Any]],
    *,
    console: Console | None = None,
) -> None:
    target = console or _DEFAULT_CONSOLE
    table = Table(title="Novels")
    table.add_column("ID", style="dim", no_wrap=True)
    table.add_column("Title", style="bold")
    table.add_column("Author")
    table.add_column("Chapters", justify="right")
    for novel in novels:
        table.add_row(
            str(novel.get("id") or ""),
            str(novel.get("title") or "(untitled)"),
            str(novel.get("author") or ""),
            str(novel.get("chapter_count", 0)),
        )
    target.print(table)


def print_stages_table(
    stages: Sequence[dict[str, Any]],
    *,
    console: Console | None = None,
) -> None:
    target = console or _DEFAULT_CONSOLE
    table = Table(title="Stages")
    table.add_column("ID", style="dim", no_wrap=True)
    table.add_column("Type", style="cyan", no_wrap=True)
    table.add_column("Name", style="bold")
    table.add_column("Details")
    for stage in stages:
        kind = stage_type(stage)
        table.add_row(
            str(stage.get("id") or ""),
            STAGE_TYPE_LABELS.get(kind, kind),
            str(stage.get("name") or "(unnamed)"),
            _stage_preview_info(stage),
        )
    target.print(table)


def print_pipelines_table(
    pipelines: Sequence[dict[str, Any]],
    *,
    console: Console | None = None,
) -> None:
    target = console or _DEFAULT_CONSOLE
    table = Table(title="Pipelines")
    table.add_column("ID", style="dim", no_wrap=True)
    table.add_column("Name", style="bold")
    table.add_column("Steps", justify="right")
    table.add_column("Description")
    for pipeline in pipelines:
        table.add_row(
            str(pipeline.get("id") or ""),
            str(pipeline.get("name") or "(unnamed)"),
            str(pipeline.get("step_count", 0)),
            str(pipeline.get("description") or ""),
        )
    target.print(table)


def print_cursors_table(
    cursors: Sequence[dict[str, Any]],
    *,
    console: Console | None = None,
) -> None:
    target = console or _DEFAULT_CONSOLE
    table = Table(title="Cursors")
    table.add_column("ID", style="dim", no_wrap=True)
    table.add_column("Status", style="cyan", no_wrap=True)
    table.add_column("Novel", style="bold")
    table.add_column("Pipeline")
    table.add_column("Seek", justify="right")
    table.add_column("Progress", justify="right")
    table.add_column("Prio", justify="right")
    for cursor in cursors:
        completed = cursor.get("completed_chapters")
        total = cursor.get("total_chapters")
        progress = f"{completed}/{total}" if completed is not None and total is not None else str(total or "")
        table.add_row(
            str(cursor.get("id") or ""),
            str(cursor.get("status") or "PENDING"),
            truncate(str(cursor.get("novel_title") or cursor.get("novel_id") or ""), 32),
            truncate(str(cursor.get("pipeline_name") or cursor.get("pipeline_id") or ""), 24),
            f"#{cursor.get('seek_chapter', 1)}",
            progress,
            str(cursor.get("priority", 0)),
        )
    target.print(table)


def print_tokens_table(
    tokens: Sequence[dict[str, Any]],
    *,
    console: Console | None = None,
) -> None:
    target = console or _DEFAULT_CONSOLE
    table = Table(title="Auth Tokens")
    table.add_column("ID", style="dim", no_wrap=True)
    table.add_column("Name", style="bold")
    table.add_column("Role", style="cyan", no_wrap=True)
    table.add_column("Created")
    table.add_column("Last Used")
    table.add_column("Status")
    for tok in tokens:
        created = tok.get("created_at")
        last_used = tok.get("last_used_at")
        revoked = tok.get("revoked_at")
        status = f"revoked ({format_utc_timestamp(revoked)})" if isinstance(revoked, (int, float)) else "active"
        table.add_row(
            str(tok.get("id") or ""),
            str(tok.get("name") or ""),
            str(tok.get("role") or ""),
            format_utc_timestamp(created) if isinstance(created, (int, float)) else "",
            format_utc_timestamp(last_used) if isinstance(last_used, (int, float)) else "(never)",
            status,
        )
    target.print(table)


def print_chapters_table(
    chapters: Sequence[dict[str, Any]],
    *,
    console: Console | None = None,
) -> None:
    target = console or _DEFAULT_CONSOLE
    table = Table(title="Chapters")
    table.add_column("#", justify="right", style="cyan", no_wrap=True)
    table.add_column("Title", style="bold")
    table.add_column("Created")
    for ch in chapters:
        created = ch.get("created_at")
        table.add_row(
            str(ch.get("chapter_number", "")),
            str(ch.get("chapter_title") or "(untitled)"),
            format_utc_timestamp(created) if isinstance(created, (int, float)) else "",
        )
    target.print(table)


def print_audio_table(
    items: Sequence[dict[str, Any]],
    *,
    console: Console | None = None,
) -> None:
    target = console or _DEFAULT_CONSOLE
    table = Table(title="Chapter Audio")
    table.add_column("Ch #", justify="right", style="cyan", no_wrap=True)
    table.add_column("Pipeline", style="dim")
    table.add_column("Format")
    table.add_column("Size", justify="right")
    table.add_column("Expires")
    for item in items:
        expires = item.get("expires_at")
        size = int(item.get("size_bytes") or 0)
        fmt = f"{item.get('audio_format', '')} ({item.get('sample_rate_hz', '')}Hz/{item.get('bitrate_kbps', '')}kbps)"
        table.add_row(
            str(item.get("chapter_number", "")),
            str(item.get("pipeline_id") or ""),
            fmt,
            format_size(size),
            format_utc_timestamp(expires) if isinstance(expires, (int, float)) else "",
        )
    target.print(table)


def print_failures_table(
    failures: Sequence[dict[str, Any]],
    *,
    console: Console | None = None,
) -> None:
    target = console or _DEFAULT_CONSOLE
    table = Table(title="Work Failures")
    table.add_column("ID", style="dim", no_wrap=True)
    table.add_column("Novel", style="bold")
    table.add_column("Pipeline")
    table.add_column("Ch #", justify="right", style="cyan")
    table.add_column("Stage")
    table.add_column("Attempts", justify="right")
    table.add_column("Error")
    for failure in failures:
        stage_label = str(failure.get("failed_stage_type") or "")
        if failure.get("failed_step_order") is not None:
            stage_label = f"{stage_label}#{failure['failed_step_order']}"
        table.add_row(
            str(failure.get("id") or ""),
            truncate(str(failure.get("novel_title") or failure.get("novel_id") or ""), 24),
            truncate(str(failure.get("pipeline_name") or failure.get("pipeline_id") or ""), 20),
            str(failure.get("chapter_number", "")),
            stage_label,
            str(failure.get("attempt_count", "")),
            truncate(str(failure.get("error_message") or ""), 45),
        )
    target.print(table)


def format_regex_rule(rule: dict[str, Any]) -> str:
    pattern = str(rule.get("pattern") or "")
    flags = str(rule.get("flags") or "")
    replacement = rule.get("replacement", "")
    rep_display = "(delete)" if replacement == "" else repr(replacement)
    return f"/{pattern}/{flags} -> {rep_display}"


def _stage_preview_info(stage: dict[str, Any]) -> str:
    kind = stage_type(stage)
    if kind == "REGEX":
        rules = stage.get("rules") or []
        if not rules:
            return "(no rules)"
        parts = [format_regex_rule(r) for r in rules if isinstance(r, dict)]
        return truncate("; ".join(parts))

    if kind == "AI":
        provider = str(stage.get("provider") or "").strip()
        model_name = str(stage.get("model_name") or "").strip()
        model_info = (
            f"{provider}/{model_name}"
            if provider and model_name
            else (model_name or provider)
        )
        prompt = str(stage.get("user_prompt_template") or "").strip()
        if model_info and prompt:
            return truncate(f"{model_info} — {prompt}")
        return truncate(model_info or prompt)

    if kind == "TTS":
        engine_id = str(stage.get("engine_id") or "").strip()
        model_name = str(stage.get("model_name") or "").strip()
        model_info = (
            f"{engine_id}/{model_name}"
            if engine_id and model_name
            else (model_name or engine_id)
        )
        audio_parts = []
        if stage.get("audio_format"):
            audio_parts.append(str(stage["audio_format"]))
        if stage.get("sample_rate_hz") is not None:
            audio_parts.append(f"{stage['sample_rate_hz']}Hz")
        if stage.get("bitrate_kbps") is not None:
            audio_parts.append(f"{stage['bitrate_kbps']}kbps")
        audio_info = ", ".join(audio_parts)
        if model_info and audio_info:
            return truncate(f"{model_info} ({audio_info})")
        return truncate(model_info or audio_info)

    return ""


def format_stage_label(stage: dict[str, Any]) -> str:
    kind = stage_type(stage)
    type_label = STAGE_TYPE_LABELS.get(kind, kind)
    name = str(stage.get("name") or "(unnamed)")
    info = _stage_preview_info(stage)
    if info:
        return f"{type_label:<5} {name}  {info}"
    return f"{type_label:<5} {name}"


def print_stage_summary(stage: dict[str, Any]) -> None:
    kind = stage_type(stage)
    type_label = STAGE_TYPE_LABELS.get(kind, kind)
    fields: list[tuple[str, str]] = [
        ("Type", type_label),
        ("Name", str(stage.get("name") or "(unnamed)")),
    ]
    if stage.get("id"):
        fields.append(("ID", str(stage["id"])))
    created_at = stage.get("created_at")
    if isinstance(created_at, (int, float)):
        fields.append(("Created", format_utc_timestamp(created_at)))

    extra_lines: list[str] = []
    if kind == "REGEX":
        rules = [r for r in (stage.get("rules") or []) if isinstance(r, dict)]
        fields.append(("Rules", str(len(rules))))
        for idx, rule in enumerate(rules, start=1):
            extra_lines.append(f"  #{idx} {format_regex_rule(rule)}")
    elif kind == "AI":
        fields.append(("Provider", str(stage.get("provider") or "(none)")))
        fields.append(("Model", str(stage.get("model_name") or "(none)")))
        if stage.get("temperature") is not None:
            fields.append(("Temperature", str(stage["temperature"])))
        system_prompt = stage.get("system_prompt")
        fields.append(("System", str(system_prompt) if system_prompt else "(none)"))
        fields.append(("User Prompt", str(stage.get("user_prompt_template") or "")))
    elif kind == "TTS":
        fields.append(("Engine", str(stage.get("engine_id") or "(none)")))
        fields.append(("Model", str(stage.get("model_name") or "(none)")))
        audio_format = stage.get("audio_format") or "(none)"
        sample_rate_hz = stage.get("sample_rate_hz")
        bitrate_kbps = stage.get("bitrate_kbps")
        fields.append(("Audio", f"{audio_format}, {sample_rate_hz} Hz, {bitrate_kbps} kbps"))
        config = stage.get("config") if isinstance(stage.get("config"), dict) else {}
        fields.append(("Config", json.dumps(config)))

    print_summary("Stage Summary", fields, lines=extra_lines)


def print_tts_engine_summary(engine: dict[str, Any]) -> None:
    description = engine.get("description")
    schema = (
        engine.get("param_schema")
        if isinstance(engine.get("param_schema"), dict)
        else {}
    )
    fields: list[tuple[str, str]] = [
        ("ID", str(engine.get("id") or "")),
        ("Name", str(engine.get("name") or "(unnamed)")),
        ("Description", str(description) if description else "(none)"),
        ("Schema", json.dumps(schema)),
    ]
    created_at = engine.get("created_at")
    if isinstance(created_at, (int, float)):
        fields.append(("Created", format_utc_timestamp(created_at)))
    print_summary("TTS Engine Summary", fields)


def format_pipeline_label(pipeline: dict[str, Any]) -> str:
    name = str(pipeline.get("name") or "(unnamed)")
    steps = pipeline.get("step_count", 0)
    step_word = "step" if steps == 1 else "steps"
    description = str(pipeline.get("description") or "").strip()
    if description:
        return f"{name} ({steps} {step_word}) — {description}"
    return f"{name} ({steps} {step_word})"


def print_pipeline_summary(pipeline: dict[str, Any]) -> None:
    fields: list[tuple[str, str]] = [
        ("Name", str(pipeline.get("name") or "(unnamed)")),
    ]
    if pipeline.get("id"):
        fields.append(("ID", str(pipeline["id"])))
    description = pipeline.get("description")
    fields.append(("Description", str(description) if description else "(none)"))
    created_at = pipeline.get("created_at")
    if isinstance(created_at, (int, float)):
        fields.append(("Created", format_utc_timestamp(created_at)))

    steps = [s for s in (pipeline.get("steps") or []) if isinstance(s, dict)]
    fields.append(("Steps", str(len(steps))))
    extra_lines = [
        f"  #{step.get('step_order', idx)} [{str(step.get('stage_type') or ''):<5}] "
        f"{step.get('stage_name') or '(unnamed)'} ({step.get('stage_id', '')})"
        for idx, step in enumerate(steps, start=1)
    ]
    print_summary("Pipeline Summary", fields, lines=extra_lines)


def format_novel_label(novel: dict[str, Any]) -> str:
    title = str(novel.get("title") or "(untitled)")
    author = novel.get("author")
    chapters = novel.get("chapter_count", 0)
    chapter_word = "chapter" if chapters == 1 else "chapters"
    if author:
        return f"{title} — {author} ({chapters} {chapter_word})"
    return f"{title} ({chapters} {chapter_word})"


def print_novel_summary(novel: dict[str, Any]) -> None:
    metadata = novel.get("metadata") if isinstance(novel.get("metadata"), dict) else {}
    fields: list[tuple[str, str]] = [
        ("Title", str(novel.get("title") or "(untitled)")),
        ("Author", str(novel.get("author") or "(none)")),
        ("Chapters", str(novel.get("chapter_count", 0))),
    ]
    if novel.get("id"):
        fields.append(("ID", str(novel["id"])))
    created_at = novel.get("created_at")
    if isinstance(created_at, (int, float)):
        fields.append(("Created", format_utc_timestamp(created_at)))
    tags = metadata.get("tags")
    if isinstance(tags, list) and tags:
        fields.append(("Tags", ", ".join(str(t) for t in tags)))
    if "simplify_html" in metadata:
        fields.append(("HTML", "simplified" if metadata["simplify_html"] else "raw"))
    file_hash = metadata.get("hash")
    if isinstance(file_hash, str) and file_hash:
        fields.append(("SHA-256", f"{file_hash[:16]}..."))
    print_summary("Novel Summary", fields)


def print_epub_parse_summary(parsed: dict[str, Any], *, simplify_html: bool) -> None:
    title = str(parsed.get("title") or "").strip() or "(untitled)"
    authors = [str(a).strip() for a in (parsed.get("authors") or []) if str(a).strip()]
    tags = [str(t).strip() for t in (parsed.get("tags") or []) if str(t).strip()]
    chapters = parsed.get("chapters") or []
    file_hash = str(parsed.get("hash") or "")
    total_bytes = sum(
        len(str(ch.get("raw_content") or "").encode("utf-8")) for ch in chapters
    )

    fields: list[tuple[str, str]] = [
        ("Title", title),
        ("Author(s)", ", ".join(authors) if authors else "(none)"),
    ]
    if tags:
        fields.append(("Tags", ", ".join(tags)))
    fields.append(("Chapters", f"{len(chapters)} ({format_size(total_bytes)} text)"))
    if chapters:
        first_title = chapters[0].get("chapter_title") or "(untitled)"
        fields.append(("First chapter", f"#1 {first_title}"))
        if len(chapters) > 1:
            last_ch = chapters[-1]
            last_num = last_ch.get("chapter_number", len(chapters))
            last_title = last_ch.get("chapter_title") or "(untitled)"
            fields.append(("Last chapter", f"#{last_num} {last_title}"))
    fields.append(("Simplify HTML", "yes" if simplify_html else "no"))
    if file_hash:
        fields.append(("SHA-256", f"{file_hash[:16]}..."))
    print_summary("EPUB Parse Summary", fields)


def print_novel_download_summary(
    downloaded: dict[str, Any],
    *,
    output_path: str | None = None,
    size_bytes: int | None = None,
) -> None:
    novel = downloaded.get("novel") if isinstance(downloaded.get("novel"), dict) else {}
    pipeline = downloaded.get("pipeline") if isinstance(downloaded.get("pipeline"), dict) else None
    chapters = downloaded.get("chapters") or []
    stats = downloaded.get("stats") if isinstance(downloaded.get("stats"), dict) else {}

    fields: list[tuple[str, str]] = [
        ("Title", str(novel.get("title") or "(untitled)")),
        ("Author", str(novel.get("author") or "(none)")),
        (
            "Pipeline",
            f"{pipeline.get('name')} ({pipeline.get('id')})"
            if pipeline
            else "(none — raw chapters)",
        ),
        ("Chapters", str(len(chapters))),
    ]
    if pipeline is not None:
        processed = int(stats.get("processed_chapters", 0))
        uncached = int(stats.get("uncached_chapters", 0))
        fields.append(("Processed", f"{processed}/{len(chapters)} ({uncached} uncached AI)"))
    if output_path:
        fields.append(("Output", output_path))
    if size_bytes is not None:
        fields.append(("Size", format_size(size_bytes)))
    print_summary("Novel Download Summary", fields)


def format_cursor_label(cursor: dict[str, Any]) -> str:
    status = str(cursor.get("status") or "PENDING")
    novel_title = str(cursor.get("novel_title") or cursor.get("novel_id") or "(unknown novel)")
    pipeline_name = str(
        cursor.get("pipeline_name") or cursor.get("pipeline_id") or "(unknown pipeline)",
    )
    seek = cursor.get("seek_chapter", 1)
    total = cursor.get("total_chapters")
    completed = cursor.get("completed_chapters")
    priority = cursor.get("priority", 0)

    meta: list[str] = [f"seek #{seek}"]
    if completed is not None and total is not None:
        meta.append(f"{completed}/{total} done")
    elif total is not None:
        meta.append(f"{total} ch")
    if status == "PENDING" or priority != 0:
        meta.append(f"prio {priority}")
    if cursor.get("loop_to_start"):
        meta.append("loop")
    if cursor.get("window_size") is not None:
        meta.append(f"win {cursor['window_size']}")

    return f"[{status:<9}] {truncate(novel_title, 32)} | {truncate(pipeline_name, 24)} — {', '.join(meta)}"


def print_cursor_summary(cursor: dict[str, Any], *, title: str = "Cursor Summary") -> None:
    novel_title = str(cursor.get("novel_title") or "(unknown)")
    novel_id = str(cursor.get("novel_id") or "")
    novel_display = f"{novel_title} ({novel_id})" if novel_id else novel_title

    pipeline_name = str(cursor.get("pipeline_name") or "(unknown)")
    pipeline_id = str(cursor.get("pipeline_id") or "")
    pipeline_display = f"{pipeline_name} ({pipeline_id})" if pipeline_id else pipeline_name

    fields: list[tuple[str, str]] = []
    if cursor.get("id"):
        fields.append(("ID", str(cursor["id"])))
    fields.extend(
        [
            ("Novel", novel_display),
            ("Pipeline", pipeline_display),
            ("Status", str(cursor.get("status") or "PENDING")),
            ("Priority", str(cursor.get("priority", 0))),
            ("Seek Chapter", f"#{cursor.get('seek_chapter', 1)}"),
            ("Loop to Start", "yes" if cursor.get("loop_to_start") else "no"),
            ("Auto-Advance", "yes" if cursor.get("auto_advance", True) else "no"),
            (
                "Window Size",
                str(cursor["window_size"])
                if cursor.get("window_size") is not None
                else "(worker default)",
            ),
        ],
    )

    total = cursor.get("total_chapters")
    completed = cursor.get("completed_chapters")
    in_flight = cursor.get("in_flight_chapters")
    if total is not None and completed is not None:
        progress = f"{completed}/{total} completed"
        if in_flight is not None:
            progress += f", {in_flight} in-flight"
        fields.append(("Progress", progress))
    elif total is not None:
        fields.append(("Chapters", str(total)))

    created_at = cursor.get("created_at")
    if isinstance(created_at, (int, float)):
        fields.append(("Created", format_utc_timestamp(created_at)))
    updated_at = cursor.get("updated_at")
    if isinstance(updated_at, (int, float)):
        fields.append(("Updated", format_utc_timestamp(updated_at)))

    print_summary(title, fields)


def print_feed_summary(feed: dict[str, Any] | None) -> None:
    if not isinstance(feed, dict):
        return
    dispatched = feed.get("dispatched") or []
    in_flight = feed.get("in_flight", 0)
    window_size = feed.get("window_size", 0)
    promoted_id = feed.get("promoted_cursor_id")

    if promoted_id:
        _DEFAULT_CONSOLE.print(f"Auto-promoted next pending cursor: {promoted_id}")

    if dispatched:
        chapters = [str(m.get("chapter_number")) for m in dispatched if isinstance(m, dict)]
        if len(chapters) <= 6:
            ch_list = ", ".join(f"#{c}" for c in chapters)
        else:
            ch_list = f"#{chapters[0]}..#{chapters[-1]}"
        _DEFAULT_CONSOLE.print(
            f"Dispatched {len(dispatched)} chapter(s) ({ch_list}); "
            f"in-flight {in_flight}/{window_size}.",
        )
    else:
        status = feed.get("active_cursor_status")
        if status == "COMPLETED":
            _DEFAULT_CONSOLE.print(f"Active cursor completed; in-flight {in_flight}/{window_size}.")
        elif feed.get("active_cursor_id") is None:
            _DEFAULT_CONSOLE.print(f"No active cursor to dispatch; in-flight {in_flight}/{window_size}.")
        else:
            _DEFAULT_CONSOLE.print(f"Queue already topped up; in-flight {in_flight}/{window_size}.")
