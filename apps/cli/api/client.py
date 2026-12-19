from pathlib import Path
from typing import Any

from edge_client import (
    EdgeApiError as ApiError,
    EdgeClient as _BaseEdgeClient,
    EdgeConfigError as ConfigError,
    quote_segment,
)

USER_AGENT = "readmaxing-cli/0.1"


class ValidationError(Exception):
    pass


class EdgeClient(_BaseEdgeClient):
    """CLI-flavored EdgeClient with ADMIN_TOKEN / BOOTSTRAP_SECRET defaults."""

    def __init__(
        self,
        worker_url: str,
        auth_token: str | None = None,
        *,
        timeout: float = 30.0,
        **kwargs: Any,
    ) -> None:
        kwargs.setdefault("user_agent", USER_AGENT)
        super().__init__(worker_url, auth_token, timeout=timeout, **kwargs)
        self.worker_url = self.base_url
        self.auth_token = self.token

    @classmethod
    def from_env(  # type: ignore[override]
        cls,
        *,
        require_auth: bool = True,
        allow_bootstrap: bool = False,
        worker_url: str | None = None,
        auth_token: str | None = None,
        url_hint: str = "",
        token_hint: str = "",
        env_file: Path | None = None,
        start_dir: Path | None = None,
        **kwargs: Any,
    ) -> "EdgeClient":
        token_keys = ("ADMIN_TOKEN", "BOOTSTRAP_SECRET") if allow_bootstrap else ("ADMIN_TOKEN",)
        kwargs.setdefault("user_agent", USER_AGENT)
        return super().from_env(
            require_auth=require_auth,
            token_env_keys=token_keys,
            base_url=worker_url,
            token=auth_token,
            url_hint=url_hint,
            token_hint=token_hint,
            env_file=env_file,
            start_dir=start_dir,
            **kwargs,
        )


__all__ = [
    "ApiError",
    "ConfigError",
    "EdgeClient",
    "USER_AGENT",
    "ValidationError",
    "quote_segment",
]
