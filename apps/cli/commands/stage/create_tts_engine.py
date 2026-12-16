import json
import questionary
import re
import sys
import urllib.error
import urllib.request
from commands.base import Command
from commands.cloudflare.env import get_env_value
from typing import Any

ENGINE_ID_PATTERN = re.compile(r"^[a-z0-9][a-z0-9_-]*$")


def create_tts_engine(
    worker_url: str,
    auth_token: str,
    *,
    engine_id: str,
    name: str,
    description: str | None,
    param_schema: dict[str, Any],
) -> dict[str, Any]:
    payload: dict[str, Any] = {
        "id": engine_id,
        "name": name,
        "description": description,
        "param_schema": param_schema,
    }
    url = f"{worker_url.rstrip('/')}/stages/tts/engines"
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


def prompt_and_create_tts_engine(
    worker_url: str,
    auth_token: str,
) -> tuple[dict[str, Any] | None, int]:
    raw_id = questionary.text(
        "Engine ID slug (e.g. kokoro, chatterbox, piper):",
    ).ask()
    if raw_id is None:
        return None, 0
    engine_id = raw_id.strip().lower()
    if not engine_id or not ENGINE_ID_PATTERN.match(engine_id):
        print(
            "Engine ID must use lowercase letters, digits, '-' or '_'.",
            file=sys.stderr,
        )
        return None, 1

    name = questionary.text("Engine display name:").ask()
    if name is None:
        return None, 0
    name = name.strip()
    if not name:
        print("Engine display name is required.", file=sys.stderr)
        return None, 1

    raw_description = questionary.text(
        "Description (optional; leave empty for none):",
    ).ask()
    if raw_description is None:
        return None, 0
    description = raw_description.strip() or None

    raw_schema = questionary.text(
        "Parameter schema JSON object (optional):",
        default="{}",
    ).ask()
    if raw_schema is None:
        return None, 0
    try:
        param_schema = json.loads(raw_schema.strip() or "{}")
    except json.JSONDecodeError as exc:
        print(f"Invalid JSON for parameter schema: {exc}", file=sys.stderr)
        return None, 1
    if not isinstance(param_schema, dict):
        print("Parameter schema must be a JSON object.", file=sys.stderr)
        return None, 1

    print()
    print("TTS Engine Summary")
    print("------------------")
    print(f"ID          : {engine_id}")
    print(f"Name        : {name}")
    print(f"Description : {description if description is not None else '(none)'}")
    print(f"Schema      : {json.dumps(param_schema)}")
    print()

    try:
        answer = input(
            f"Press Enter to save to {worker_url}/stages/tts/engines (or type 'n' / "
            f"Ctrl+C to cancel): ",
        ).strip().lower()
    except (KeyboardInterrupt, EOFError):
        print("\nCancelled.")
        return None, 0
    if answer not in ("", "y", "yes"):
        print("Cancelled.")
        return None, 0

    try:
        created = create_tts_engine(
            worker_url,
            auth_token,
            engine_id=engine_id,
            name=name,
            description=description,
            param_schema=param_schema,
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
        print(
            f"HTTP {exc.code} from {worker_url}/stages/tts/engines: {detail}",
            file=sys.stderr,
        )
        return None, 1
    except urllib.error.URLError as exc:
        print(
            f"Failed to reach {worker_url}/stages/tts/engines: {exc.reason}",
            file=sys.stderr,
        )
        return None, 1

    print(
        f"Created TTS engine '{created.get('name')}' (id={created.get('id')}).",
    )
    return created, 0


class CreateTTSEngineCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="tts-engine",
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

        _, exit_code = prompt_and_create_tts_engine(worker_url, auth_token)
        return exit_code
