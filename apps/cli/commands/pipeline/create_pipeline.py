import questionary
from api.client import EdgeClient, ValidationError
from api.pipelines import create_pipeline
from api.stages import list_all_stages, stage_type
from commands.base import Command
from typing import Any
from ui.formatters import format_stage_label, print_pipeline_summary
from ui.prompts import (
    confirm_action,
    prompt_confirm,
    prompt_optional_text,
    prompt_select,
    prompt_text,
)


class CreatePipelineCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="create",
            aliases=("add", "create-pipeline"),
            requires_tty=True,
        )

    def run(self) -> int:
        client = EdgeClient.from_env()
        available_stages = list_all_stages(client)
        if not available_stages:
            raise ValidationError(
                "No stages found. Create at least one stage first (`just cli stage create`).",
            )

        name = prompt_text(
            "Pipeline name:",
            required=True,
            required_error="Pipeline name is required.",
        )
        description = prompt_optional_text(
            "Description (optional; leave empty for none):",
        )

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
                print("TTS stage added as the final step.")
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
            {
                "stage_type": step["stage_type"],
                "stage_id": step["stage_id"],
            }
            for step in steps_preview
        ]

        print_pipeline_summary(
            {
                "name": name,
                "description": description,
                "steps": steps_preview,
            },
        )
        confirm_action(f"save to {client.url('/pipelines')}")

        created = create_pipeline(
            client,
            name=name,
            description=description,
            steps=steps_payload,
        )
        print(
            f"Created pipeline '{created.get('name')}' "
            f"(id={created.get('id')}, steps={len(created.get('steps') or [])}).",
        )
        return 0
