from api.client import EdgeClient, ValidationError
from api.env import set_env_value
from pathlib import Path
from typing import Any


def check_health(client: EdgeClient) -> tuple[int, str, dict[str, Any]]:
    status, data = client.request("GET", "/health", timeout=10)
    return status, client.url("/health"), data


def mint_pairing_code(
    client: EdgeClient,
    *,
    role: str,
    label: str | None = None,
) -> dict[str, Any]:
    body: dict[str, str] = {"role": role.upper()}
    if label:
        body["label"] = label
    return client.post("/auth/pair", body)


def redeem_pairing_code(
    client: EdgeClient,
    *,
    code: str,
    device_name: str,
    save_to_env: bool = True,
) -> tuple[dict[str, Any], str, Path | None]:
    cleaned_name = device_name.strip()
    if not cleaned_name:
        raise ValidationError("Device name is required.")

    cleaned_code = code.strip()
    if not cleaned_code:
        raise ValidationError("Pairing code is required.")

    data = client.post(
        "/auth/redeem",
        {"code": cleaned_code, "device_name": cleaned_name},
    )
    role = str(data.get("role", ""))
    token = str(data.get("token", ""))
    env_key = "ADMIN_TOKEN" if role.upper() == "ADMIN" else "WORKER_TOKEN"
    saved_path = set_env_value(env_key, token) if (save_to_env and token) else None
    return data, env_key, saved_path
