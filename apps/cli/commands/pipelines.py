from typing import Annotated, Any

import questionary
import typer

from api.client import ValidationError
from api.pipelines import create_pipeline, get_pipeline, list_pipelines
from api.stages import list_all_stages, stage_type
from context import get_context
from ui.formatters import format_pipeline_label, format_stage_label, print_pipeline_summary
from ui.prompts import (
    browse_paginated,
    prompt_confirm,
    prompt_optional_text,
    prompt_select,
    prompt_text,
)

app = typer.Typer(help="Manage processing pipelines.", no_args_is_help=True)


@app.command("list")
def list_cmd(
    ctx: typer.Context,
    page: Annotated[int, typer.Option(min=1, help="Page number.")] = 1,
    limit: Annotated[int, typer.Option(min=1, max=100, help="Items per page.")] = 20,
) -> None:
    """List processing pipelines."""
    state = get_context(ctx)
    with state.client() as client:
        if state.as_json or not state.interactive:
            data = list_pipelines(client, page=page, limit=limit)
            if state.as_json:
                state.print_json(data)
                return
            pipelines = [p for p in (data.get("pipelines") or []) if isinstance(p, dict)]
            if not pipelines:
                state.console.print("No pipelines in the database.")
                return
            for pipeline in pipelines:
                print(f"{pipeline.get('id', '')}  {format_pipeline_label(pipeline)}")
            return

        selected = browse_paginated(
            title="Pipelines",
            fetch_page=lambda p, lim: list_pipelines(client, page=p, limit=lim),
            items_key="pipelines",
            format_label=format_pipeline_label,
            format_non_tty=lambda p: f"{p.get('id', '')}  {format_pipeline_label(p)}",
            empty_message="No pipelines in the database.",
        )
        if selected is not None:
            detail = get_pipeline(client, str(selected.get("id") or ""))
            print_pipeline_summary(detail)


@app.command("create")
def create_cmd(ctx: typer.Context) -> None:
    """Create a new processing pipeline interactively."""
    state = get_context(ctx)
    if not state.interactive:
        raise ValidationError("Creating a pipeline interactively requires a TTY (disable --no-input).")

    with state.client() as client:
        available_stages = list_all_stages(client)
        if not available_stages:
            raise ValidationError(
                "No stages found. Create at least one stage first (`just cli stage create`).",
            )

        name = prompt_text("Pipeline name:", required=True, required_error="Pipeline name is required.")
        description = prompt_optional_text("Description (optional; leave empty for none):")

        stage_choices = [
            questionary.Choice(title=format_stage_label(stage), value=stage)
            for stage in available_stages
        ]
        selected_stages: list[dict[str, Any]] = []
        while True:
            step_num = len(selected_stages) + 1
            chosen = prompt_select(f"Step #{step_num} — Select stage:", stage_choices)
            selected_stages.append(chosen)
            if stage_type(chosen) == "TTS":
                state.console.print("TTS stage added as the final step.")
                break
            if not prompt_confirm("Add another step?", default=True):
                break

        steps_preview = [
            {
                "step_order": idx,
                "stage_type": stage_type(stage),
                "stage_id": str(stage.get("id") or ""),
                "stage_name": str(stage.get("name") or "(unnamed)"),
            }
            for idx, stage in enumerate(selected_stages, start=1)
        ]
        steps_payload = [
            {"stage_type": step["stage_type"], "stage_id": step["stage_id"]}
            for step in steps_preview
        ]

        if not state.as_json:
            print_pipeline_summary({"name": name, "description": description, "steps": steps_preview})
        state.confirm(f"save to {client.url('/pipelines')}")
        created = create_pipeline(client, name=name, description=description, steps=steps_payload)

    if state.as_json:
        state.print_json(created)
        return
    state.console.print(
        f"[green]Created pipeline[/green] '{created.get('name')}' "
        f"(id={created.get('id')}, steps={len(created.get('steps') or [])}).",
    )
