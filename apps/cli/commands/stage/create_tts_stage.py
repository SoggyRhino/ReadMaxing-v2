import json
import questionary
from api.client import EdgeClient, ValidationError
from api.stages import (
    DEFAULT_TTS_AUDIO_FORMAT,
    DEFAULT_TTS_BITRATE_KBPS,
    DEFAULT_TTS_SAMPLE_RATE_HZ,
    MAX_TTS_BITRATE_KBPS,
    MAX_TTS_SAMPLE_RATE_HZ,
    MIN_TTS_BITRATE_KBPS,
    MIN_TTS_SAMPLE_RATE_HZ,
    create_tts_stage,
    list_tts_engines,
)
from commands.base import Command
from commands.stage.create_tts_engine import prompt_and_create_tts_engine
from typing import Any
from ui.formatters import print_stage_summary
from ui.prompts import (
    confirm_action,
    prompt_int,
    prompt_json_object,
    prompt_select,
    prompt_text,
)


def _select_or_create_engine(client: EdgeClient) -> dict[str, Any]:
    engines = list_tts_engines(client)
    if not engines:
        print("No TTS engines registered yet. Register one first:")
        return prompt_and_create_tts_engine(client)

    choices = [
        questionary.Choice(
            title=f"{e.get('id')} ({e.get('name')})" if e.get("name") else str(e.get("id")),
            value=e,
        )
        for e in engines
    ]
    choices.append(
        questionary.Choice(title="+ Register new TTS engine", value="__new__"),
    )
    chosen = prompt_select("TTS engine:", choices)
    if chosen == "__new__":
        return prompt_and_create_tts_engine(client)
    return chosen


class CreateTTSStageCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="tts",
            requires_tty=True,
        )

    def run(self) -> int:
        client = EdgeClient.from_env()
        selected_engine = _select_or_create_engine(client)

        engine_id = str(selected_engine.get("id") or "").strip()
        if not engine_id:
            raise ValidationError("Selected engine has no ID.")

        name = prompt_text(
            "Stage name:",
            required=True,
            required_error="Stage name is required.",
        )
        model_name = prompt_text(
            "Model name:",
            required=True,
            required_error="Model name is required.",
        )
        audio_format = prompt_text(
            "Audio format (e.g. opus, mp3, wav):",
            default=DEFAULT_TTS_AUDIO_FORMAT,
            required=True,
            required_error="Audio format is required.",
        ).lower()
        sample_rate_hz = prompt_int(
            f"Sample rate Hz ({MIN_TTS_SAMPLE_RATE_HZ}-{MAX_TTS_SAMPLE_RATE_HZ}):",
            default=DEFAULT_TTS_SAMPLE_RATE_HZ,
            min_value=MIN_TTS_SAMPLE_RATE_HZ,
            max_value=MAX_TTS_SAMPLE_RATE_HZ,
            label="Sample rate",
        )
        bitrate_kbps = prompt_int(
            f"Bitrate kbps ({MIN_TTS_BITRATE_KBPS}-{MAX_TTS_BITRATE_KBPS}):",
            default=DEFAULT_TTS_BITRATE_KBPS,
            min_value=MIN_TTS_BITRATE_KBPS,
            max_value=MAX_TTS_BITRATE_KBPS,
            label="Bitrate",
        )

        param_schema = selected_engine.get("param_schema")
        if isinstance(param_schema, dict) and param_schema:
            print(f"Engine '{engine_id}' param schema: {json.dumps(param_schema)}")

        config = prompt_json_object(
            "Engine config JSON object:",
            default="{}",
            label="Config",
        )

        print_stage_summary(
            {
                "type": "TTS",
                "name": name,
                "engine_id": engine_id,
                "model_name": model_name,
                "audio_format": audio_format,
                "sample_rate_hz": sample_rate_hz,
                "bitrate_kbps": bitrate_kbps,
                "config": config,
            },
        )
        confirm_action(f"save to {client.url('/stages/tts')}")

        created = create_tts_stage(
            client,
            name=name,
            engine_id=engine_id,
            model_name=model_name,
            sample_rate_hz=sample_rate_hz,
            bitrate_kbps=bitrate_kbps,
            audio_format=audio_format,
            config=config,
        )
        print(
            f"Created TTS stage '{created.get('name')}' "
            f"(id={created.get('id')}, engine={created.get('engine_id')}, "
            f"model={created.get('model_name')}).",
        )
        return 0
