from api.client import EdgeClient, ValidationError
from api.stages import ENGINE_ID_PATTERN, create_tts_engine
from commands.base import Command
from typing import Any
from ui.formatters import print_tts_engine_summary
from ui.prompts import (
    confirm_action,
    prompt_json_object,
    prompt_optional_text,
    prompt_text,
)


def prompt_and_create_tts_engine(client: EdgeClient) -> dict[str, Any]:
    engine_id = prompt_text(
        "Engine ID slug (e.g. kokoro, chatterbox, piper):",
    ).lower()
    if not engine_id or not ENGINE_ID_PATTERN.match(engine_id):
        raise ValidationError(
            "Engine ID must use lowercase letters, digits, '-' or '_'.",
        )

    name = prompt_text(
        "Engine display name:",
        required=True,
        required_error="Engine display name is required.",
    )
    description = prompt_optional_text(
        "Description (optional; leave empty for none):",
    )
    param_schema = prompt_json_object(
        "Parameter schema JSON object (optional):",
        default="{}",
        label="Parameter schema",
    )

    print_tts_engine_summary(
        {
            "id": engine_id,
            "name": name,
            "description": description,
            "param_schema": param_schema,
        },
    )
    confirm_action(f"save to {client.url('/stages/tts/engines')}")

    created = create_tts_engine(
        client,
        engine_id=engine_id,
        name=name,
        description=description,
        param_schema=param_schema,
    )
    print(f"Created TTS engine '{created.get('name')}' (id={created.get('id')}).")
    return created


class CreateTTSEngineCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="tts-engine",
            requires_tty=True,
        )

    def run(self) -> int:
        client = EdgeClient.from_env()
        prompt_and_create_tts_engine(client)
        return 0
