AUTH_ERROR_STATUS_CODES = frozenset({401, 403})
PERMANENT_CLIENT_ERROR_STATUS_CODES = frozenset({400, 404, 413})


class EdgeConfigError(Exception):
    """Raised when required Edge client configuration is missing or invalid."""


class EdgeApiError(Exception):
    """Raised when an Edge API request fails due to HTTP, network, timeout, or JSON errors."""

    def __init__(
        self,
        url: str,
        message: str,
        *,
        status_code: int | None = None,
        retry_after: float | None = None,
    ) -> None:
        self.url = url
        self.message = message
        self.status_code = status_code
        self.retry_after = retry_after
        if status_code is not None:
            full = f"HTTP {status_code} from {url}: {message}"
        else:
            full = f"Failed to reach {url}: {message}"
        super().__init__(full)

    @property
    def is_auth_error(self) -> bool:
        return self.status_code in AUTH_ERROR_STATUS_CODES

    @property
    def is_permanent_client_error(self) -> bool:
        return self.status_code in PERMANENT_CLIENT_ERROR_STATUS_CODES

    @property
    def is_rate_limited(self) -> bool:
        return self.status_code == 429
