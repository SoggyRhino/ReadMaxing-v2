import json
import urllib.error
import urllib.parse
import urllib.request
from api.env import get_env_value
from typing import Any

USER_AGENT = "readmaxing-cli/0.1"


class ConfigError(Exception):
    pass


class ValidationError(Exception):
    pass


class ApiError(Exception):
    def __init__(
        self,
        url: str,
        message: str,
        *,
        status_code: int | None = None,
    ) -> None:
        self.url = url
        self.message = message
        self.status_code = status_code
        if status_code is not None:
            full_message = f"HTTP {status_code} from {url}: {message}"
        else:
            full_message = f"Failed to reach {url}: {message}"
        super().__init__(full_message)


def _extract_http_error_detail(exc: urllib.error.HTTPError) -> str:
    detail = str(exc.reason)
    try:
        raw = exc.read().decode("utf-8")
        err_body = json.loads(raw)
        if isinstance(err_body, dict) and err_body.get("error"):
            return str(err_body["error"])
    except Exception:
        pass
    return detail


class EdgeClient:
    def __init__(self, worker_url: str, auth_token: str | None = None) -> None:
        self.worker_url = worker_url.strip().rstrip("/")
        self.auth_token = auth_token.strip() if auth_token else None

    @classmethod
    def from_env(
        cls,
        *,
        require_auth: bool = True,
        allow_bootstrap: bool = False,
        worker_url: str | None = None,
        auth_token: str | None = None,
        url_hint: str = "",
        token_hint: str = "",
    ) -> "EdgeClient":
        resolved_url = (worker_url or get_env_value("WORKER_URL")).strip().rstrip("/")
        if not resolved_url:
            suffix = f" ({url_hint})" if url_hint else ""
            raise ConfigError(
                f"WORKER_URL is not set in environment or .env.local{suffix}",
            )

        resolved_token: str | None = None
        if require_auth:
            candidate = (
                auth_token
                or get_env_value("ADMIN_TOKEN")
                or (get_env_value("BOOTSTRAP_SECRET") if allow_bootstrap else "")
            ).strip()
            if not candidate:
                token_names = (
                    "ADMIN_TOKEN or BOOTSTRAP_SECRET"
                    if allow_bootstrap
                    else "ADMIN_TOKEN"
                )
                suffix = f" ({token_hint})" if token_hint else ""
                raise ConfigError(
                    f"{token_names} is not set in environment or .env.local{suffix}",
                )
            resolved_token = candidate

        return cls(resolved_url, resolved_token)

    def url(self, path: str, params: dict[str, Any] | None = None) -> str:
        clean_path = "/" + path.lstrip("/")
        base = f"{self.worker_url}{clean_path}"
        if params:
            return f"{base}?{urllib.parse.urlencode(params)}"
        return base

    def request(
        self,
        method: str,
        path: str,
        *,
        params: dict[str, Any] | None = None,
        payload: dict[str, Any] | None = None,
        timeout: float = 15,
    ) -> tuple[int, Any]:
        target_url = self.url(path, params)
        headers: dict[str, str] = {
            "Accept": "application/json",
            "User-Agent": USER_AGENT,
        }
        if self.auth_token:
            headers["Authorization"] = f"Bearer {self.auth_token}"

        data: bytes | None = None
        if payload is not None:
            headers["Content-Type"] = "application/json"
            data = json.dumps(payload).encode("utf-8")

        req = urllib.request.Request(
            target_url,
            data=data,
            method=method,
            headers=headers,
        )
        try:
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                raw = resp.read().decode("utf-8")
                return resp.status, json.loads(raw)
        except urllib.error.HTTPError as exc:
            raise ApiError(
                target_url,
                _extract_http_error_detail(exc),
                status_code=exc.code,
            ) from exc
        except urllib.error.URLError as exc:
            raise ApiError(target_url, str(exc.reason)) from exc

    def get(
        self,
        path: str,
        *,
        params: dict[str, Any] | None = None,
        timeout: float = 15,
    ) -> dict[str, Any]:
        _, data = self.request("GET", path, params=params, timeout=timeout)
        return data

    def post(
        self,
        path: str,
        payload: dict[str, Any] | None = None,
        *,
        timeout: float = 15,
    ) -> dict[str, Any]:
        _, data = self.request("POST", path, payload=payload, timeout=timeout)
        return data

    def patch(
        self,
        path: str,
        payload: dict[str, Any],
        *,
        timeout: float = 15,
    ) -> dict[str, Any]:
        _, data = self.request("PATCH", path, payload=payload, timeout=timeout)
        return data

    def delete(
        self,
        path: str,
        *,
        timeout: float = 15,
    ) -> dict[str, Any]:
        _, data = self.request("DELETE", path, timeout=timeout)
        return data
