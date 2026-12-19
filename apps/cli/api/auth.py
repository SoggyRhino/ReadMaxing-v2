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


def list_tokens(
    client: EdgeClient,
    *,
    page: int = 1,
    limit: int = 20,
) -> dict[str, Any]:
    return client.get("/auth/tokens", params={"page": page, "limit": limit})


def revoke_token(client: EdgeClient, token_id: str) -> dict[str, Any]:
    cleaned = token_id.strip()
    if not cleaned:
        raise ValidationError("Token ID is required.")
    return client.post("/auth/revoke", {"id": cleaned})


def get_me(client: EdgeClient) -> dict[str, Any]:
    return client.get("/auth/me")
