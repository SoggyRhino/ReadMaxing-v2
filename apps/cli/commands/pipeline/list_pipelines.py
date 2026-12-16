import json
import questionary
import sys
import urllib.error
import urllib.parse
import urllib.request
from commands.base import Command
from commands.cloudflare.env import get_env_value
from datetime import datetime, timezone
from typing import Any

PAGE_LIMIT = 20


def _fetch_json(url: str, auth_token: str) -> dict[str, Any]:
    req = urllib.request.Request(
        url,
        method="GET",
        headers={
            "Authorization": f"Bearer {auth_token}",
            "Accept": "application/json",
            "User-Agent": "readmaxing-cli/0.1",
        },
    )
    with urllib.request.urlopen(req, timeout=15) as resp:
        return json.loads(resp.read().decode("utf-8"))


def fetch_pipelines_page(
    worker_url: str,
    auth_token: str,
    *,
    page: int = 1,
    limit: int = PAGE_LIMIT,
) -> dict[str, Any]:
    query = urllib.parse.urlencode({"page": page, "limit": limit})
    return _fetch_json(f"{worker_url.rstrip('/')}/pipelines?{query}", auth_token)


def fetch_pipeline_detail(
    worker_url: str,
    auth_token: str,
    pipeline_id: str,
) -> dict[str, Any]:
    encoded_id = urllib.parse.quote(pipeline_id, safe="")
    return _fetch_json(f"{worker_url.rstrip('/')}/pipelines/{encoded_id}", auth_token)


def _format_choice_label(pipeline: dict[str, Any]) -> str:
    name = str(pipeline.get("name") or "(unnamed)")
    steps = pipeline.get("step_count", 0)
    step_word = "step" if steps == 1 else "steps"
    description = str(pipeline.get("description") or "").strip()
    if description:
        return f"{name} ({steps} {step_word}) — {description}"
    return f"{name} ({steps} {step_word})"


def print_pipeline_summary(pipeline: dict[str, Any]) -> None:
    name = str(pipeline.get("name") or "(unnamed)")
    pipeline_id = pipeline.get("id", "")
    description = pipeline.get("description")
    created_at = pipeline.get("created_at")
    steps = pipeline.get("steps") or []

    print()
    print("Pipeline Summary")
    print("----------------")
    print(f"Name        : {name}")
    print(f"ID          : {pipeline_id}")
    print(f"Description : {description if description else '(none)'}")
    if isinstance(created_at, (int, float)):
        created_utc = datetime.fromtimestamp(created_at, tz=timezone.utc).strftime(
            "%Y-%m-%d %H:%M:%S UTC",
        )
        print(f"Created     : {created_utc}")
    print(f"Steps       : {len(steps)}")
    for step in steps:
        if isinstance(step, dict):
            order = step.get("step_order", "")
            stage_type = str(step.get("stage_type") or "")
            stage_name = str(step.get("stage_name") or "(unnamed)")
            stage_id = step.get("stage_id", "")
            print(f"  #{order} [{stage_type:<5}] {stage_name} ({stage_id})")
    print()


class ListPipelinesCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="list",
            aliases=("list-pipelines", "ls"),
        )

    def run(self) -> int:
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

        page = 1
        while True:
            try:
                data = fetch_pipelines_page(worker_url, auth_token, page=page, limit=PAGE_LIMIT)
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

            pipelines = data.get("pipelines") or []
            pagination = data.get("pagination") or {}
            total = int(pagination.get("total", len(pipelines)))
            total_pages = int(pagination.get("total_pages", 1 if pipelines else 0))

            if total == 0 or not pipelines:
                print("No pipelines in the database.")
                return 0

            if not (sys.stdin.isatty() and sys.stdout.isatty()):
                for pipeline in pipelines:
                    print(f"{pipeline.get('id', '')}  {_format_choice_label(pipeline)}")
                return 0

            choices: list[questionary.Choice] = [
                questionary.Choice(title=_format_choice_label(pipeline), value=pipeline)
                for pipeline in pipelines
            ]
            if pagination.get("has_next"):
                choices.append(questionary.Choice(title="Next page ->", value="__next__"))
            if pagination.get("has_prev"):
                choices.append(questionary.Choice(title="<- Previous page", value="__prev__"))

            prompt = f"Pipelines (page {page}/{max(total_pages, 1)}, {total} total):"
            selected = questionary.select(prompt, choices=choices).ask()
            if selected is None:
                return 0
            if selected == "__next__":
                page += 1
                continue
            if selected == "__prev__":
                page = max(1, page - 1)
                continue

            pipeline_id = str(selected.get("id") or "")
            try:
                detail = fetch_pipeline_detail(worker_url, auth_token, pipeline_id)
            except urllib.error.HTTPError as exc:
                err_detail = exc.reason
                try:
                    raw = exc.read().decode("utf-8")
                    err_body = json.loads(raw)
                    if isinstance(err_body, dict) and err_body.get("error"):
                        err_detail = str(err_body["error"])
                except Exception:
                    pass
                print(
                    f"HTTP {exc.code} from {worker_url}/pipelines/{pipeline_id}: {err_detail}",
                    file=sys.stderr,
                )
                return 1
            except urllib.error.URLError as exc:
                print(
                    f"Failed to reach {worker_url}/pipelines/{pipeline_id}: {exc.reason}",
                    file=sys.stderr,
                )
                return 1

            print_pipeline_summary(detail)
            return 0
