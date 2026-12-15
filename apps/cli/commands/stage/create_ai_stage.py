import json
import math
import questionary
import sys
import urllib.error
import urllib.request
from commands.base import Command
from commands.cloudflare.env import get_env_value
from typing import Any

DEFAULT_MODELS: dict[str, str] = {
    "gemini": "gemini-2.5-flash",
    "cloudflare": "@cf/meta/llama-3.1-8b-instruct-fast",
}
DEFAULT_TEMPERATURE = 0.2


def create_ai_stage(
    worker_url: str,
    auth_token: str,
    *,
    name: str,
    provider: str,
    model_name: str,
    system_prompt: str | None,
    user_prompt_template: str,
    temperature: float,
) -> dict[str, Any]:
    payload: dict[str, Any] = {
        "name": name,
        "provider": provider,
        "model_name": model_name,
        "system_prompt": system_prompt,
        "user_prompt_template": user_prompt_template,
        "temperature": temperature,
    }
    url = f"{worker_url.rstrip('/')}/stages/ai"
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


class CreateAIStageCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="ai",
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

        name = questionary.text("Stage name:").ask()
        if name is None:
            return 0
        name = name.strip()
        if not name:
            print("Stage name is required.", file=sys.stderr)
            return 1

        provider = questionary.select(
            "AI provider:",
            choices=[
                questionary.Choice(
                    title="gemini (Google AI)",
                    value="gemini",
                ),
                questionary.Choice(
                    title="cloudflare (Workers AI)",
                    value="cloudflare",
                ),
            ],
        ).ask()
        if provider is None:
            return 0

        default_model = DEFAULT_MODELS[provider]
        model_name = questionary.text("Model name:", default=default_model).ask()
        if model_name is None:
            return 0
        model_name = model_name.strip()
        if not model_name:
            print("Model name is required.", file=sys.stderr)
            return 1

        raw_system_prompt = questionary.text(
            "System prompt (optional; leave empty for none):",
        ).ask()
        if raw_system_prompt is None:
            return 0
        system_prompt = raw_system_prompt if raw_system_prompt.strip() else None

        user_prompt_template = questionary.text(
            "User prompt template (use {{text}} for chapter text):",
        ).ask()
        if user_prompt_template is None:
            return 0
        if not user_prompt_template.strip():
            print("User prompt template is required.", file=sys.stderr)
            return 1

        raw_temperature = questionary.text(
            "Temperature (0.0 to 2.0):",
            default=str(DEFAULT_TEMPERATURE),
        ).ask()
        if raw_temperature is None:
            return 0
        try:
            temperature = float(raw_temperature.strip())
        except ValueError:
            print("Temperature must be a number between 0 and 2.", file=sys.stderr)
            return 1
        if not math.isfinite(temperature) or temperature < 0 or temperature > 2:
            print("Temperature must be a number between 0 and 2.", file=sys.stderr)
            return 1

        print()
        print("AI Stage Summary")
        print("----------------")
        print(f"Name        : {name}")
        print(f"Provider    : {provider}")
        print(f"Model       : {model_name}")
        print(f"Temperature : {temperature}")
        print(f"System      : {system_prompt if system_prompt is not None else '(none)'}")
        print(f"User Prompt : {user_prompt_template}")
        print()

        try:
            answer = input(
                f"Press Enter to save to {worker_url}/stages/ai (or type 'n' / "
                f"Ctrl+C to cancel): ",
            ).strip().lower()
        except (KeyboardInterrupt, EOFError):
            print("\nCancelled.")
            return 0
        if answer not in ("", "y", "yes"):
            print("Cancelled.")
            return 0

        try:
            created = create_ai_stage(
                worker_url,
                auth_token,
                name=name,
                provider=provider,
                model_name=model_name,
                system_prompt=system_prompt,
                user_prompt_template=user_prompt_template,
                temperature=temperature,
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
            print(f"HTTP {exc.code} from {worker_url}/stages/ai: {detail}", file=sys.stderr)
            return 1
        except urllib.error.URLError as exc:
            print(f"Failed to reach {worker_url}/stages/ai: {exc.reason}", file=sys.stderr)
            return 1

        print(
            f"Created AI stage '{created.get('name')}' "
            f"(id={created.get('id')}, provider={created.get('provider')}, "
            f"model={created.get('model_name')}).",
        )
        return 0
