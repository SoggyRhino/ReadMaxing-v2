from collections.abc import Callable, Iterable, Iterator, Mapping, Sequence
from contextlib import contextmanager
from datetime import datetime, timezone
from email.utils import parsedate_to_datetime
import json
from pathlib import Path
import random
import time
from typing import Any
import urllib.parse

import httpx

from edge_client.env import get_env_value
from edge_client.errors import EdgeApiError, EdgeConfigError

DEFAULT_USER_AGENT = "readmaxing-edge-client/0.1"
DEFAULT_TIMEOUT = 30.0
DEFAULT_MAX_RETRIES = 2
DEFAULT_MAX_RETRY_AFTER = 60.0
DEFAULT_MAX_PAGES = 1000
_LOOPBACK_HOSTS: frozenset[str] = frozenset({"localhost", "127.0.0.1", "::1"})


def _validate_base_url(raw_url: str, *, allow_insecure_http: bool) -> str:
    clean_url = raw_url.strip().rstrip("/")
    if not clean_url:
        raise EdgeConfigError("WORKER_URL is required")
    parsed = urllib.parse.urlparse(clean_url)
    scheme = parsed.scheme.lower()
    if scheme not in ("https", "http") or not parsed.hostname:
        raise EdgeConfigError(
            f"WORKER_URL must be an http:// or https:// URL, got '{clean_url}'",
        )
    if scheme == "http":
        hostname = parsed.hostname.lower()
        if hostname not in _LOOPBACK_HOSTS and not allow_insecure_http:
            raise EdgeConfigError(
                f"Refusing insecure http:// WORKER_URL '{clean_url}'. "
                "Use https:// or pass allow_insecure_http=True for local development.",
            )
    return clean_url


def quote_segment(value: str | int) -> str:
    """Percent-encode a single URL path segment."""
    return urllib.parse.quote(str(value), safe="")


def _parse_retry_after(header_value: str | None) -> float | None:
    if not header_value:
        return None
    stripped = header_value.strip()
    if not stripped:
        return None
    try:
        return max(0.0, float(stripped))
    except ValueError:
        pass
    try:
        dt = parsedate_to_datetime(stripped)
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
        delay = (dt - datetime.now(timezone.utc)).total_seconds()
        return max(0.0, delay)
    except (TypeError, ValueError, OverflowError):
        return None


def _extract_error_detail(response: httpx.Response) -> str:
    fallback = response.reason_phrase or f"HTTP {response.status_code}"
    try:
        raw = response.text
        if raw:
            parsed = json.loads(raw)
            if isinstance(parsed, dict) and parsed.get("error"):
                return str(parsed["error"])
    except Exception:
        pass
    return fallback


class EdgeClient:
    """Shared synchronous HTTP client for the ReadMaxing Edge API."""

    def __init__(
        self,
        base_url: str,
        token: str | None = None,
        *,
        timeout: float = DEFAULT_TIMEOUT,
        user_agent: str = DEFAULT_USER_AGENT,
        max_retries: int = DEFAULT_MAX_RETRIES,
        max_retry_after: float = DEFAULT_MAX_RETRY_AFTER,
        allow_insecure_http: bool = False,
        follow_redirects: bool = False,
        sleep_fn: Callable[[float], None] = time.sleep,
        transport: httpx.BaseTransport | None = None,
    ) -> None:
        clean_url = _validate_base_url(base_url, allow_insecure_http=allow_insecure_http)
        clean_token = token.strip() if token else None

        self.base_url = clean_url
        self.token = clean_token or None
        self.timeout = timeout
        self.user_agent = user_agent
        self.max_retries = max(0, max_retries)
        self.max_retry_after = max(0.0, max_retry_after)
        self._sleep = sleep_fn
        self._client = httpx.Client(
            timeout=timeout,
            transport=transport,
            follow_redirects=follow_redirects,
        )

    def __enter__(self) -> "EdgeClient":
        return self

    def __exit__(self, *_: object) -> None:
        self.close()

    def close(self) -> None:
        self._client.close()

    @classmethod
    def from_env(
        cls,
        *,
        require_auth: bool = True,
        token_env_keys: Sequence[str] = ("ADMIN_TOKEN",),
        base_url: str | None = None,
        token: str | None = None,
        url_env_key: str = "WORKER_URL",
        url_hint: str = "",
        token_hint: str = "",
        env_file: Path | None = None,
        start_dir: Path | None = None,
        **client_kwargs: Any,
    ) -> "EdgeClient":
        resolved_url = (
            base_url
            or get_env_value(url_env_key, env_file=env_file, start_dir=start_dir)
        ).strip().rstrip("/")
        if not resolved_url:
            suffix = f" ({url_hint})" if url_hint else ""
            raise EdgeConfigError(
                f"{url_env_key} is not set in environment or .env.local{suffix}",
            )

        resolved_token: str | None = None
        if require_auth:
            candidate = (token or "").strip()
            if not candidate:
                for env_key in token_env_keys:
                    candidate = get_env_value(
                        env_key,
                        env_file=env_file,
                        start_dir=start_dir,
                    )
                    if candidate:
                        break
            if not candidate:
                names = " or ".join(token_env_keys) if token_env_keys else "auth token"
                suffix = f" ({token_hint})" if token_hint else ""
                raise EdgeConfigError(
                    f"{names} is not set in environment or .env.local{suffix}",
                )
            resolved_token = candidate
        elif token and token.strip():
            resolved_token = token.strip()

        return cls(resolved_url, resolved_token, **client_kwargs)

    def url(self, path: str, params: Mapping[str, Any] | None = None) -> str:
        clean_path = "/" + path.lstrip("/")
        base = f"{self.base_url}{clean_path}"
        if params:
            filtered = {k: v for k, v in params.items() if v is not None}
            if filtered:
                return f"{base}?{urllib.parse.urlencode(filtered, doseq=True)}"
        return base

    def _build_headers(
        self,
        *,
        accept: str = "application/json",
        content_type: str | None = None,
        extra_headers: Mapping[str, str] | None = None,
    ) -> dict[str, str]:
        headers: dict[str, str] = {
            "Accept": accept,
            "User-Agent": self.user_agent,
        }
        if self.token:
            headers["Authorization"] = f"Bearer {self.token}"
        if content_type:
            headers["Content-Type"] = content_type
        if extra_headers:
            headers.update(extra_headers)
        return headers

    def _retry_delay(self, response: httpx.Response, attempt: int) -> float | None:
        if response.status_code != 429 or attempt >= self.max_retries:
            return None
        parsed = _parse_retry_after(response.headers.get("Retry-After"))
        if parsed is not None:
            delay = parsed
        else:
            # Apply jitter only to fallback exponential backoff so explicit Retry-After is respected.
            delay = float(2**attempt) * (0.5 + 0.5 * random.random())
        return min(delay, self.max_retry_after)

    def _raise_for_error_response(self, target_url: str, response: httpx.Response) -> None:
        retry_after = (
            _parse_retry_after(response.headers.get("Retry-After"))
            if response.status_code == 429
            else None
        )
        raise EdgeApiError(
            target_url,
            _extract_error_detail(response),
            status_code=response.status_code,
            retry_after=retry_after,
        )

    def _send_with_retry(
        self,
        method: str,
        path: str,
        *,
        params: Mapping[str, Any] | None = None,
        payload: Any = None,
        content: bytes | Iterable[bytes] | None = None,
        content_type: str | None = None,
        accept: str = "application/json",
        extra_headers: Mapping[str, str] | None = None,
        timeout: float | None = None,
    ) -> tuple[str, httpx.Response]:
        target_url = self.url(path, params)
        effective_content_type = content_type
        body: bytes | Iterable[bytes] | None = content
        if body is not None:
            effective_content_type = effective_content_type or "application/octet-stream"
        elif payload is not None:
            effective_content_type = effective_content_type or "application/json"
            body = json.dumps(payload).encode("utf-8")

        headers = self._build_headers(
            accept=accept,
            content_type=effective_content_type,
            extra_headers=extra_headers,
        )
        effective_timeout = self.timeout if timeout is None else timeout
        is_replayable = body is None or isinstance(body, (bytes, bytearray, memoryview))

        attempt = 0
        while True:
            try:
                response = self._client.request(
                    method,
                    target_url,
                    content=body,
                    headers=headers,
                    timeout=effective_timeout,
                )
            except (httpx.TimeoutException, TimeoutError) as exc:
                raise EdgeApiError(target_url, f"Request timed out: {exc}") from exc
            except (httpx.HTTPError, OSError) as exc:
                raise EdgeApiError(target_url, str(exc) or type(exc).__name__) from exc

            if response.status_code == 429 and is_replayable:
                delay = self._retry_delay(response, attempt)
                if delay is not None:
                    self._sleep(delay)
                    attempt += 1
                    continue

            if response.status_code >= 400:
                self._raise_for_error_response(target_url, response)

            return target_url, response

    def request(
        self,
        method: str,
        path: str,
        *,
        params: Mapping[str, Any] | None = None,
        payload: Any = None,
        content: bytes | Iterable[bytes] | None = None,
        content_type: str | None = None,
        headers: Mapping[str, str] | None = None,
        timeout: float | None = None,
    ) -> tuple[int, Any]:
        target_url, response = self._send_with_retry(
            method,
            path,
            params=params,
            payload=payload,
            content=content,
            content_type=content_type,
            accept="application/json",
            extra_headers=headers,
            timeout=timeout,
        )
        if response.status_code == 204 or not response.content:
            return response.status_code, {}
        try:
            return response.status_code, response.json()
        except (ValueError, json.JSONDecodeError) as exc:
            raise EdgeApiError(
                target_url,
                f"Invalid JSON response body: {exc}",
                status_code=response.status_code,
            ) from exc

    def get(
        self,
        path: str,
        *,
        params: Mapping[str, Any] | None = None,
        headers: Mapping[str, str] | None = None,
        timeout: float | None = None,
    ) -> dict[str, Any]:
        _, data = self.request("GET", path, params=params, headers=headers, timeout=timeout)
        return data if isinstance(data, dict) else {"data": data}

    def post(
        self,
        path: str,
        payload: Any = None,
        *,
        params: Mapping[str, Any] | None = None,
        headers: Mapping[str, str] | None = None,
        timeout: float | None = None,
    ) -> dict[str, Any]:
        _, data = self.request(
            "POST",
            path,
            params=params,
            payload=payload,
            headers=headers,
            timeout=timeout,
        )
        return data if isinstance(data, dict) else {"data": data}

    def put(
        self,
        path: str,
        payload: Any = None,
        *,
        params: Mapping[str, Any] | None = None,
        content: bytes | Iterable[bytes] | None = None,
        content_type: str | None = None,
        headers: Mapping[str, str] | None = None,
        timeout: float | None = None,
    ) -> dict[str, Any]:
        _, data = self.request(
            "PUT",
            path,
            params=params,
            payload=payload,
            content=content,
            content_type=content_type,
            headers=headers,
            timeout=timeout,
        )
        return data if isinstance(data, dict) else {"data": data}

    def patch(
        self,
        path: str,
        payload: Any,
        *,
        params: Mapping[str, Any] | None = None,
        headers: Mapping[str, str] | None = None,
        timeout: float | None = None,
    ) -> dict[str, Any]:
        _, data = self.request(
            "PATCH",
            path,
            params=params,
            payload=payload,
            headers=headers,
            timeout=timeout,
        )
        return data if isinstance(data, dict) else {"data": data}

    def delete(
        self,
        path: str,
        *,
        params: Mapping[str, Any] | None = None,
        headers: Mapping[str, str] | None = None,
        timeout: float | None = None,
    ) -> dict[str, Any]:
        _, data = self.request("DELETE", path, params=params, headers=headers, timeout=timeout)
        return data if isinstance(data, dict) else {"data": data}

    def get_bytes(
        self,
        path: str,
        *,
        params: Mapping[str, Any] | None = None,
        accept: str = "*/*",
        headers: Mapping[str, str] | None = None,
        timeout: float | None = None,
    ) -> tuple[bytes, httpx.Headers]:
        _, response = self._send_with_retry(
            "GET",
            path,
            params=params,
            accept=accept,
            extra_headers=headers,
            timeout=timeout,
        )
        return response.content, response.headers

    @contextmanager
    def stream_download(
        self,
        path: str,
        *,
        params: Mapping[str, Any] | None = None,
        accept: str = "*/*",
        headers: Mapping[str, str] | None = None,
        timeout: float | None = None,
    ) -> Iterator[httpx.Response]:
        """Stream a binary GET response with 429 Retry-After and error wrapping."""
        target_url = self.url(path, params)
        req_headers = self._build_headers(accept=accept, extra_headers=headers)
        effective_timeout = self.timeout if timeout is None else timeout

        attempt = 0
        while True:
            stream_cm = self._client.stream(
                "GET",
                target_url,
                headers=req_headers,
                timeout=effective_timeout,
            )
            try:
                response = stream_cm.__enter__()
            except (httpx.TimeoutException, TimeoutError) as exc:
                raise EdgeApiError(target_url, f"Request timed out: {exc}") from exc
            except (httpx.HTTPError, OSError) as exc:
                raise EdgeApiError(target_url, str(exc) or type(exc).__name__) from exc

            if response.status_code == 429:
                delay = self._retry_delay(response, attempt)
                if delay is not None:
                    stream_cm.__exit__(None, None, None)
                    self._sleep(delay)
                    attempt += 1
                    continue

            if response.status_code >= 400:
                try:
                    response.read()
                    self._raise_for_error_response(target_url, response)
                finally:
                    stream_cm.__exit__(None, None, None)

            try:
                yield response
            except (httpx.TimeoutException, TimeoutError) as exc:
                raise EdgeApiError(
                    target_url,
                    f"Stream timed out: {exc}",
                    status_code=response.status_code,
                ) from exc
            except (httpx.HTTPError, OSError) as exc:
                raise EdgeApiError(
                    target_url,
                    f"Failed reading stream: {exc}",
                    status_code=response.status_code,
                ) from exc
            finally:
                stream_cm.__exit__(None, None, None)
            return

    def paginate(
        self,
        path: str,
        *,
        params: Mapping[str, Any] | None = None,
        items_key: str = "items",
        limit: int = 100,
        start_page: int = 1,
        max_pages: int = DEFAULT_MAX_PAGES,
        timeout: float | None = None,
    ) -> Iterator[Any]:
        """Yield items across all pages from a paginated Edge API endpoint."""
        page = start_page
        pages_fetched = 0
        base_params = dict(params or {})
        while True:
            page_params = {**base_params, "page": page, "limit": limit}
            body = self.get(path, params=page_params, timeout=timeout)
            pages_fetched += 1
            items = body.get(items_key)
            if not isinstance(items, list) or not items:
                break
            yield from items
            pagination = body.get("pagination")
            if not isinstance(pagination, dict) or not pagination.get("has_next"):
                break
            if pages_fetched >= max_pages:
                raise EdgeApiError(
                    self.url(path, page_params),
                    f"Pagination exceeded max_pages ({max_pages})",
                )
            page += 1
