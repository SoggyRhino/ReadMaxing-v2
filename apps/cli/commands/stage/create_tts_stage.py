import json
import questionary
import sys
import urllib.error
import urllib.parse
import urllib.request
from commands.base import Command
from commands.cloudflare.env import get_env_value
from commands.stage.create_tts_engine import prompt_and_create_tts_engine
from typing import Any

DEFAULT_SAMPLE_RATE_HZ = 24000
MIN_SAMPLE_RATE_HZ = 8000
MAX_SAMPLE_RATE_HZ = 192000

DEFAULT_BITRATE_KBPS = 32
MIN_BITRATE_KBPS = 8
MAX_BITRATE_KBPS = 512

DEFAULT_AUDIO_FORMAT = "opus"


def fetch_tts_engines(worker_url: str, auth_token: str) -> list[dict[str, Any]]:
    query = urllib.parse.urlencode({"page": 1, "limit": 100})
    url = f"{worker_url.rstrip('/')}/stages/tts/engines?{query}"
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
        data = json.loads(resp.read().decode("utf-8"))
    engines = data.get("engines")
    return [e for e in engines if isinstance(e, dict)] if isinstance(engines, list) else []


def create_tts_stage(
    worker_url: str,
    auth_token: str,
    *,
    name: str,
    engine_id: str,
    model_name: str,
    sample_rate_hz: int,
    bitrate_kbps: int,
    audio_format: str,
    config: dict[str, Any],
) -> dict[str, Any]:
    payload: dict[str, Any] = {
        "name": name,
        "engine_id": engine_id,
        "model_name": model_name,
        "sample_rate_hz": sample_rate_hz,
        "bitrate_kbps": bitrate_kbps,
        "audio_format": audio_format,
        "config": config,
    }
    url = f"{worker_url.rstrip('/')}/stages/tts"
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


class CreateTTSStageCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="tts",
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
            engines = fetch_tts_engines(worker_url, auth_token)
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
            return 1
        except urllib.error.URLError as exc:
            print(
                f"Failed to reach {worker_url}/stages/tts/engines: {exc.reason}",
                file=sys.stderr,
            )
            return 1

        selected_engine: dict[str, Any] | None = None
        if not engines:
            print("No TTS engines registered yet. Register one first:")
            selected_engine, exit_code = prompt_and_create_tts_engine(worker_url, auth_token)
            if selected_engine is None:
                return exit_code
        else:
            choices: list[questionary.Choice] = [
                questionary.Choice(
                    title=f"{e.get('id')} ({e.get('name')})"
                    if e.get("name")
                    else str(e.get("id")),
                    value=e,
                )
                for e in engines
            ]
            choices.append(
                questionary.Choice(title="+ Register new TTS engine", value="__new__"),
            )
            chosen = questionary.select("TTS engine:", choices=choices).ask()
            if chosen is None:
                return 0
            if chosen == "__new__":
                selected_engine, exit_code = prompt_and_create_tts_engine(
                    worker_url,
                    auth_token,
                )
                if selected_engine is None:
                    return exit_code
            else:
                selected_engine = chosen

        engine_id = str(selected_engine.get("id") or "").strip()
        if not engine_id:
            print("Selected engine has no ID.", file=sys.stderr)
            return 1

        name = questionary.text("Stage name:").ask()
        if name is None:
            return 0
        name = name.strip()
        if not name:
            print("Stage name is required.", file=sys.stderr)
            return 1

        model_name = questionary.text("Model name:").ask()
        if model_name is None:
            return 0
        model_name = model_name.strip()
        if not model_name:
            print("Model name is required.", file=sys.stderr)
            return 1

        audio_format = questionary.text(
            "Audio format (e.g. opus, mp3, wav):",
            default=DEFAULT_AUDIO_FORMAT,
        ).ask()
        if audio_format is None:
            return 0
        audio_format = audio_format.strip().lower()
        if not audio_format:
            print("Audio format is required.", file=sys.stderr)
            return 1

        raw_sample_rate = questionary.text(
            f"Sample rate Hz ({MIN_SAMPLE_RATE_HZ}-{MAX_SAMPLE_RATE_HZ}):",
            default=str(DEFAULT_SAMPLE_RATE_HZ),
        ).ask()
        if raw_sample_rate is None:
            return 0
        try:
            sample_rate_hz = int(raw_sample_rate.strip())
        except ValueError:
            print(
                f"Sample rate must be an integer between {MIN_SAMPLE_RATE_HZ} and {MAX_SAMPLE_RATE_HZ}.",
                file=sys.stderr,
            )
            return 1
        if sample_rate_hz < MIN_SAMPLE_RATE_HZ or sample_rate_hz > MAX_SAMPLE_RATE_HZ:
            print(
                f"Sample rate must be an integer between {MIN_SAMPLE_RATE_HZ} and {MAX_SAMPLE_RATE_HZ}.",
                file=sys.stderr,
            )
            return 1

        raw_bitrate = questionary.text(
            f"Bitrate kbps ({MIN_BITRATE_KBPS}-{MAX_BITRATE_KBPS}):",
            default=str(DEFAULT_BITRATE_KBPS),
        ).ask()
        if raw_bitrate is None:
            return 0
        try:
            bitrate_kbps = int(raw_bitrate.strip())
        except ValueError:
            print(
                f"Bitrate must be an integer between {MIN_BITRATE_KBPS} and {MAX_BITRATE_KBPS}.",
                file=sys.stderr,
            )
            return 1
        if bitrate_kbps < MIN_BITRATE_KBPS or bitrate_kbps > MAX_BITRATE_KBPS:
            print(
                f"Bitrate must be an integer between {MIN_BITRATE_KBPS} and {MAX_BITRATE_KBPS}.",
                file=sys.stderr,
            )
            return 1

        param_schema = selected_engine.get("param_schema")
        if isinstance(param_schema, dict) and param_schema:
            print(f"Engine '{engine_id}' param schema: {json.dumps(param_schema)}")

        raw_config = questionary.text(
            "Engine config JSON object:",
            default="{}",
        ).ask()
        if raw_config is None:
            return 0
        try:
            config = json.loads(raw_config.strip() or "{}")
        except json.JSONDecodeError as exc:
            print(f"Invalid JSON for config: {exc}", file=sys.stderr)
            return 1
        if not isinstance(config, dict):
            print("Config must be a JSON object.", file=sys.stderr)
            return 1

        print()
        print("TTS Stage Summary")
        print("-----------------")
        print(f"Name    : {name}")
        print(f"Engine  : {engine_id}")
        print(f"Model   : {model_name}")
        print(f"Audio   : {audio_format}, {sample_rate_hz} Hz, {bitrate_kbps} kbps")
        print(f"Config  : {json.dumps(config)}")
        print()

        try:
            answer = input(
                f"Press Enter to save to {worker_url}/stages/tts (or type 'n' / "
                f"Ctrl+C to cancel): ",
            ).strip().lower()
        except (KeyboardInterrupt, EOFError):
            print("\nCancelled.")
            return 0
        if answer not in ("", "y", "yes"):
            print("Cancelled.")
            return 0

        try:
            created = create_tts_stage(
                worker_url,
                auth_token,
                name=name,
                engine_id=engine_id,
                model_name=model_name,
                sample_rate_hz=sample_rate_hz,
                bitrate_kbps=bitrate_kbps,
                audio_format=audio_format,
                config=config,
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
            print(f"HTTP {exc.code} from {worker_url}/stages/tts: {detail}", file=sys.stderr)
            return 1
        except urllib.error.URLError as exc:
            print(f"Failed to reach {worker_url}/stages/tts: {exc.reason}", file=sys.stderr)
            return 1

        print(
            f"Created TTS stage '{created.get('name')}' "
            f"(id={created.get('id')}, engine={created.get('engine_id')}, "
            f"model={created.get('model_name')}).",
        )
        return 0
