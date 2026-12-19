from typing import Annotated

import typer

from api.client import ValidationError
from api.work import clear_failure, clear_failures, list_failures
from context import get_context
from ui.formatters import print_failures_table, print_feed_summary

app = typer.Typer(help="Inspect and retry failed chapter work items.", no_args_is_help=True)


@app.command("failures")
def failures_cmd(
    ctx: typer.Context,
    novel: Annotated[str | None, typer.Option("--novel", "-n", help="Filter by novel ID.")] = None,
    pipeline: Annotated[str | None, typer.Option("--pipeline", "-p", help="Filter by pipeline ID.")] = None,
    page: Annotated[int, typer.Option(min=1, help="Page number.")] = 1,
    limit: Annotated[int, typer.Option(min=1, max=100, help="Items per page.")] = 20,
) -> None:
    """List failed chapter receipts."""
    state = get_context(ctx)
    with state.client() as client:
        data = list_failures(
            client,
            novel_id=novel,
            pipeline_id=pipeline,
            page=page,
            limit=limit,
        )
    if state.as_json:
        state.print_json(data)
        return
    failures = [f for f in (data.get("failures") or []) if isinstance(f, dict)]
    if not failures:
        state.console.print("No chapter failures found.")
        return
    print_failures_table(failures, console=state.console)


@app.command("retry")
def retry_cmd(
    ctx: typer.Context,
    failure_id: Annotated[str | None, typer.Option("--id", help="Clear a single failure by ID.")] = None,
    novel: Annotated[str | None, typer.Option("--novel", "-n", help="Clear failures for this novel ID.")] = None,
    pipeline: Annotated[str | None, typer.Option("--pipeline", "-p", help="Clear failures for this pipeline ID.")] = None,
    chapter: Annotated[int | None, typer.Option("--chapter", "-c", min=1, help="Clear failure for this chapter number.")] = None,
    trigger: Annotated[bool, typer.Option("--trigger/--no-trigger", help="Immediately trigger the window feeder.")] = True,
) -> None:
    """Clear failed chapter receipts so cursors can re-dispatch them."""
    state = get_context(ctx)
    if failure_id and (novel or pipeline or chapter is not None):
        raise ValidationError("Specify either --id or filter flags (--novel/--pipeline/--chapter), not both.")
    if not failure_id and not (novel or pipeline or chapter is not None):
        raise ValidationError("Specify --id or at least one of --novel, --pipeline, or --chapter.")

    target_desc = f"failure {failure_id}" if failure_id else "matching chapter failures"
    state.confirm(f"clear {target_desc}", cancel_message="Retry cancelled.")

    with state.client() as client:
        if failure_id:
            data = clear_failure(client, failure_id, trigger=trigger)
        else:
            data = clear_failures(
                client,
                novel_id=novel,
                pipeline_id=pipeline,
                chapter_number=chapter,
                trigger=trigger,
            )

    if state.as_json:
        state.print_json(data)
        return
    deleted = data.get("deleted")
    count = 1 if deleted is True else int(deleted or 0)
    state.console.print(f"[green]Cleared {count} failure receipt(s).[/green]")
    print_feed_summary(data.get("feed"))
