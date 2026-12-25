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


def list_ai_providers(
    client: EdgeClient,
    *,
    include_disabled: bool = False,
) -> dict[str, Any]:
    params = {"include_disabled": "true"} if include_disabled else None
    return client.get("/ai/providers", params=params)


def patch_ai_provider(
    client: EdgeClient,
    provider_id: str,
    *,
    enabled: bool | None = None,
    display_name: str | None = None,
    sort_order: int | None = None,
) -> dict[str, Any]:
    clean_id = provider_id.strip().lower()
    if not clean_id:
        raise ValidationError("Provider ID is required.")
    payload: dict[str, Any] = {}
    if enabled is not None:
        payload["enabled"] = enabled
    if display_name is not None:
        payload["display_name"] = display_name.strip()
    if sort_order is not None:
        payload["sort_order"] = sort_order
    if not payload:
        raise ValidationError("At least one field to update is required.")
    return client.patch(f"/ai/providers/{clean_id}", payload)


def add_ai_provider_model(
    client: EdgeClient,
    provider_id: str,
    *,
    model_id: str,
    display_name: str | None = None,
    sort_order: int | None = None,
) -> dict[str, Any]:
    clean_provider = provider_id.strip().lower()
    clean_model = model_id.strip()
    if not clean_provider:
        raise ValidationError("Provider ID is required.")
    if not clean_model:
        raise ValidationError("Model ID is required.")
    payload: dict[str, Any] = {"model_id": clean_model}
    if display_name is not None and display_name.strip():
        payload["display_name"] = display_name.strip()
    if sort_order is not None:
        payload["sort_order"] = sort_order
    return client.post(f"/ai/providers/{clean_provider}/models", payload)


def delete_ai_provider_model(
    client: EdgeClient,
    provider_id: str,
    *,
    model_id: str,
) -> dict[str, Any]:
    clean_provider = provider_id.strip().lower()
    clean_model = model_id.strip()
    if not clean_provider:
        raise ValidationError("Provider ID is required.")
    if not clean_model:
        raise ValidationError("Model ID is required.")
    return client.delete(
        f"/ai/providers/{clean_provider}/models",
        params={"model_id": clean_model},
    )
