import json
import questionary
import sys
import urllib.error
import urllib.request
from commands.base import Command
from commands.cloudflare.env import get_env_value
from commands.stage.list_stages import (
    _format_choice_label,
    _stage_type,
    fetch_stages_page,
)
from typing import Any


def fetch_all_stages(worker_url: str, auth_token: str) -> list[dict[str, Any]]:
    stages: list[dict[str, Any]] = []
    page = 1
    while True:
        data = fetch_stages_page(worker_url, auth_token, page=page, limit=100)
        batch = data.get("stages") or []
        stages.extend(s for s in batch if isinstance(s, dict))
        pagination = data.get("pagination") or {}
        if not pagination.get("has_next") or not batch:
            break
        page += 1
    return stages


def create_pipeline(
    worker_url: str,
    auth_token: str,
    *,
    name: str,
    description: str | None,
    steps: list[dict[str, str]],
) -> dict[str, Any]:
    payload: dict[str, Any] = {
        "name": name,
        "description": description,
        "steps": steps,
    }
    url = f"{worker_url.rstrip('/')}/pipelines"
    req = urllib.request.Request(
        url,
        data=json.dumps(payload).encode("utf-8"),
        method="POST",
        headers={
            "Authorization": f"Bearer {auth_token}",
            "Content-Type": "application/json",
            "Accept": "application/json",
            "User-Agent": "readmaxing-cli/0.1",
        },
    )
    with urllib.request.urlopen(req, timeout=15) as resp:
        return json.loads(resp.read().decode("utf-8"))


class CreatePipelineCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="create",
            aliases=("add", "create-pipeline"),
        )

    def run(self) -> int:
        if not (sys.stdin.isatty() and sys.stdout.isatty()):
            print("Interactive input requires a TTY.", file=sys.stderr)
            return 1

        worker_url = get_env_value("WORKER_URL").strip().rstrip("/")
        if not worker_url:
            print("WORKER_URL is not set in environment or .env.local", file=sys.stderr)
            return 1

        auth_token = get_env_value("ADMIN_TOKEN").strip()
        if not auth_token:
            print(
                "ADMIN_TOKEN is not set in environment or .env.local",
                file=sys.stderr,
            )
            return 1

        try:
            available_stages = fetch_all_stages(worker_url, auth_token)
        except urllib.error.HTTPError as exc:
            detail = exc.reason
            try:
                raw = exc.read().decode("utf-8")
                err_body = json.loads(raw)
                if isinstance(err_body, dict) and err_body.get("error"):
                    detail = str(err_body["error"])
            except Exception:
                pass
            print(f"HTTP {exc.code} from {worker_url}/stages: {detail}", file=sys.stderr)
            return 1
        except urllib.error.URLError as exc:
            print(f"Failed to reach {worker_url}/stages: {exc.reason}", file=sys.stderr)
            return 1

        if not available_stages:
            print(
                "No stages found. Create at least one stage first (`just cli stage create`).",
                file=sys.stderr,
            )
            return 1

        name = questionary.text("Pipeline name:").ask()
        if name is None:
            return 0
        name = name.strip()
        if not name:
            print("Pipeline name is required.", file=sys.stderr)
            return 1

        raw_description = questionary.text(
            "Description (optional; leave empty for none):",
        ).ask()
        if raw_description is None:
            return 0
        description = raw_description.strip() or None

        stage_choices = [
            questionary.Choice(title=_format_choice_label(stage), value=stage)
            for stage in available_stages
        ]

        selected_stages: list[dict[str, Any]] = []
        while True:
            step_num = len(selected_stages) + 1
            chosen = questionary.select(
                f"Step #{step_num} — Select stage:",
                choices=stage_choices,
            ).ask()
            if chosen is None:
                return 0

            selected_stages.append(chosen)
            if _stage_type(chosen) == "TTS":
                print("TTS stage added as the final step.")
                break

            add_more = questionary.confirm("Add another step?", default=True).ask()
            if add_more is None:
                return 0
            if not add_more:
                break

        steps_payload = [
            {
                "stage_type": _stage_type(stage),
                "stage_id": str(stage.get("id") or ""),
            }
            for stage in selected_stages
        ]

        print()
        print("Pipeline Summary")
        print("----------------")
        print(f"Name        : {name}")
        print(f"Description : {description if description is not None else '(none)'}")
        print(f"Steps       : {len(selected_stages)}")
        for idx, stage in enumerate(selected_stages, start=1):
            kind = _stage_type(stage)
            stage_name = str(stage.get("name") or "(unnamed)")
            stage_id = stage.get("id", "")
            print(f"  #{idx} [{kind:<5}] {stage_name} ({stage_id})")
        print()

        try:
            answer = input(
                f"Press Enter to save to {worker_url}/pipelines (or type 'n' / "
                f"Ctrl+C to cancel): ",
            ).strip().lower()
        except (KeyboardInterrupt, EOFError):
            print("\nCancelled.")
            return 0
        if answer not in ("", "y", "yes"):
            print("Cancelled.")
            return 0

        try:
            created = create_pipeline(
                worker_url,
                auth_token,
                name=name,
                description=description,
                steps=steps_payload,
            )
        except urllib.error.HTTPError as exc:
            detail = exc.reason
            try:
                raw = exc.read().decode("utf-8")
                err_body = json.loads(raw)
                if isinstance(err_body, dict) and err_body.get("error"):
                    detail = str(err_body["error"])
            except Exception:
                pass
            print(f"HTTP {exc.code} from {worker_url}/pipelines: {detail}", file=sys.stderr)
            return 1
        except urllib.error.URLError as exc:
            print(f"Failed to reach {worker_url}/pipelines: {exc.reason}", file=sys.stderr)
            return 1

        print(
            f"Created pipeline '{created.get('name')}' "
            f"(id={created.get('id')}, steps={len(created.get('steps') or [])}).",
        )
        return 0
