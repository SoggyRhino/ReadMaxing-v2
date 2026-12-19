import re
from api.client import EdgeClient
from typing import Any

STAGE_TYPE_LABELS: dict[str, str] = {
    "REGEX": "Regex",
    "AI": "AI",
    "TTS": "TTS",
}

DEFAULT_AI_MODELS: dict[str, str] = {
    "gemini": "gemini-2.5-flash",
    "cloudflare": "@cf/meta/llama-3.1-8b-instruct-fast",
}
DEFAULT_AI_TEMPERATURE = 0.2

ENGINE_ID_PATTERN = re.compile(r"^[a-z0-9][a-z0-9_-]*$")

DEFAULT_TTS_SAMPLE_RATE_HZ = 24000
MIN_TTS_SAMPLE_RATE_HZ = 8000
MAX_TTS_SAMPLE_RATE_HZ = 192000

DEFAULT_TTS_BITRATE_KBPS = 32
MIN_TTS_BITRATE_KBPS = 8
MAX_TTS_BITRATE_KBPS = 512

DEFAULT_TTS_AUDIO_FORMAT = "opus"


def stage_type(stage: dict[str, Any]) -> str:
    raw = str(stage.get("type") or "").upper()
    if raw in STAGE_TYPE_LABELS:
        return raw
    if "rules" in stage:
        return "REGEX"
    if "model_name" in stage and "user_prompt_template" in stage:
        return "AI"
    if "engine_id" in stage and "model_name" in stage:
        return "TTS"
    return raw or "UNKNOWN"


def list_stages(
    client: EdgeClient,
    *,
    stage_type_filter: str | None = None,
    page: int = 1,
    limit: int = 20,
) -> dict[str, Any]:
    path = "/stages"
    if stage_type_filter:
        kind = stage_type_filter.strip().lower()
        if kind not in ("regex", "ai", "tts"):
            raise ValueError("Stage type must be one of: regex, ai, tts")
        path = f"/stages/{kind}"
    return client.get(path, params={"page": page, "limit": limit})


def list_all_stages(client: EdgeClient) -> list[dict[str, Any]]:
    stages: list[dict[str, Any]] = []
    page = 1
    while True:
        data = list_stages(client, page=page, limit=100)
        batch = data.get("stages") or []
        stages.extend(s for s in batch if isinstance(s, dict))
        pagination = data.get("pagination") or {}
        if not pagination.get("has_next") or not batch:
            break
        page += 1
    return stages


def create_regex_stage(
    client: EdgeClient,
    *,
    name: str,
    rules: list[dict[str, str]],
) -> dict[str, Any]:
    return client.post(
        "/stages/regex",
        {"name": name, "rules": rules},
    )


def create_ai_stage(
    client: EdgeClient,
    *,
    name: str,
    provider: str,
    model_name: str,
    system_prompt: str | None,
    user_prompt_template: str,
    temperature: float,
) -> dict[str, Any]:
    return client.post(
        "/stages/ai",
        {
            "name": name,
            "provider": provider,
            "model_name": model_name,
            "system_prompt": system_prompt,
            "user_prompt_template": user_prompt_template,
            "temperature": temperature,
        },
    )


def list_tts_engines(
    client: EdgeClient,
    *,
    page: int = 1,
    limit: int = 100,
) -> list[dict[str, Any]]:
    data = client.get("/stages/tts/engines", params={"page": page, "limit": limit})
    engines = data.get("engines")
    return [e for e in engines if isinstance(e, dict)] if isinstance(engines, list) else []


def create_tts_engine(
    client: EdgeClient,
    *,
    engine_id: str,
    name: str,
    description: str | None,
    param_schema: dict[str, Any],
) -> dict[str, Any]:
    return client.post(
        "/stages/tts/engines",
        {
            "id": engine_id,
            "name": name,
            "description": description,
            "param_schema": param_schema,
        },
    )


def create_tts_stage(
    client: EdgeClient,
    *,
    name: str,
    engine_id: str,
    model_name: str,
    sample_rate_hz: int,
    bitrate_kbps: int,
    audio_format: str,
    config: dict[str, Any],
) -> dict[str, Any]:
    return client.post(
        "/stages/tts",
        {
            "name": name,
            "engine_id": engine_id,
            "model_name": model_name,
            "sample_rate_hz": sample_rate_hz,
            "bitrate_kbps": bitrate_kbps,
            "audio_format": audio_format,
            "config": config,
        },
    )
