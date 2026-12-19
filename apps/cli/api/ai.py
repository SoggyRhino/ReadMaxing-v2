from typing import Any

from api.client import EdgeClient, ValidationError


def generate_ai(
    client: EdgeClient,
    *,
    provider: str,
    model: str,
    prompt: str,
    system_prompt: str | None = None,
    temperature: float | None = None,
    timeout: float = 120.0,
) -> dict[str, Any]:
    payload: dict[str, Any] = {
        "provider": provider.strip().lower(),
        "model": model.strip(),
        "prompt": prompt,
    }
    if system_prompt is not None:
        payload["system_prompt"] = system_prompt
    if temperature is not None:
        payload["temperature"] = temperature
    return client.post("/ai/generate", payload, timeout=timeout)


def run_ai_stage(
    client: EdgeClient,
    *,
    ai_stage_id: str,
    novel_id: str,
    text: str,
    chapter_title: str | None = None,
    bypass_cache: bool = False,
    timeout: float = 120.0,
) -> dict[str, Any]:
    payload: dict[str, Any] = {
        "ai_stage_id": ai_stage_id.strip(),
        "novel_id": novel_id.strip(),
        "text": text,
        "bypass_cache": bypass_cache,
    }
    if chapter_title is not None:
        payload["chapter_title"] = chapter_title
    return client.post("/ai/run", payload, timeout=timeout)


def clear_ai_cache(
    client: EdgeClient,
    *,
    novel_id: str | None = None,
    ai_stage_id: str | None = None,
) -> dict[str, Any]:
    params: dict[str, Any] = {}
    if novel_id and novel_id.strip():
        params["novel_id"] = novel_id.strip()
    if ai_stage_id and ai_stage_id.strip():
        params["ai_stage_id"] = ai_stage_id.strip()
    if not params:
        raise ValidationError("At least one of --novel or --stage is required.")
    return client.delete("/ai/cache", params=params)
