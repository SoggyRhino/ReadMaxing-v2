from dataclasses import dataclass
import http.client
import json
import urllib.error
import urllib.parse
import urllib.request
from typing import Any

USER_AGENT = "readmaxing-worker/0.1"
AUTH_ERROR_STATUS_CODES = frozenset({401, 403})
PERMANENT_CLIENT_ERROR_STATUS_CODES = frozenset({400, 404, 413})


class WorkerConfigError(Exception):
    pass


class WorkerApiError(Exception):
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


@dataclass(frozen=True)
class PulledMessage:
    id: str
    lease_id: str
    attempts: int
    timestamp_ms: int
    novel_id: str
    pipeline_id: str
    chapter_number: int

    @classmethod
    def from_api(cls, raw: dict[str, Any]) -> "PulledMessage":
        body = raw.get("body")
        if isinstance(body, str):
            try:
                body = json.loads(body)
            except json.JSONDecodeError as exc:
                raise ValueError(f"Queue message body is not valid JSON: {exc}") from exc
        if not isinstance(body, dict):
            raise ValueError(f"Expected queue message body to be a JSON object, got {type(body).__name__}")
        return cls(
            id=str(raw.get("id") or ""),
            lease_id=str(raw["lease_id"]),
            attempts=int(raw.get("attempts") or 1),
            timestamp_ms=int(raw.get("timestamp_ms") or 0),
            novel_id=str(body["novel_id"]),
            pipeline_id=str(body["pipeline_id"]),
            chapter_number=int(body["chapter_number"]),
        )


def _extract_error_detail(exc: urllib.error.HTTPError) -> str:
    detail = str(exc.reason)
    try:
        raw = exc.read().decode("utf-8")
        parsed = json.loads(raw)
        if isinstance(parsed, dict) and parsed.get("error"):
            return str(parsed["error"])
    except Exception:
        pass
    return detail


class WorkerClient:
    def __init__(self, worker_url: str, worker_token: str, *, timeout: float = 30.0) -> None:
        clean_url = worker_url.strip().rstrip("/")
        clean_token = worker_token.strip()
        if not clean_url:
            raise WorkerConfigError("WORKER_URL is required")
        if not clean_token:
            raise WorkerConfigError("WORKER_TOKEN is required")
        self.worker_url = clean_url
        self.worker_token = clean_token
        self.timeout = timeout

    def _url(self, path: str) -> str:
        return f"{self.worker_url}/{path.lstrip('/')}"

    def _request(
        self,
        method: str,
        path: str,
        *,
        params: dict[str, Any] | None = None,
        payload: dict[str, Any] | None = None,
        raw_body: bytes | None = None,
        content_type: str | None = None,
        extra_headers: dict[str, str] | None = None,
        timeout: float | None = None,
    ) -> dict[str, Any]:
        target_url = self._url(path)
        if params:
            target_url = f"{target_url}?{urllib.parse.urlencode(params)}"
        headers: dict[str, str] = {
            "Accept": "application/json",
            "Authorization": f"Bearer {self.worker_token}",
            "User-Agent": USER_AGENT,
        }
        if extra_headers:
            headers.update(extra_headers)
        data: bytes | None = None
        if raw_body is not None:
            headers["Content-Type"] = content_type or "application/octet-stream"
            data = raw_body
        elif payload is not None:
            headers["Content-Type"] = "application/json"
            data = json.dumps(payload).encode("utf-8")

        req = urllib.request.Request(
            target_url,
            data=data,
            method=method,
            headers=headers,
        )
        try:
            with urllib.request.urlopen(req, timeout=timeout or self.timeout) as resp:
                status_code = getattr(resp, "status", None)
                try:
                    raw = resp.read().decode("utf-8")
                except (UnicodeDecodeError, TimeoutError, http.client.HTTPException, OSError) as exc:
                    raise WorkerApiError(
                        target_url,
                        f"Failed reading response body: {exc}",
                        status_code=status_code,
                    ) from exc
                try:
                    parsed = json.loads(raw)
                except json.JSONDecodeError as exc:
                    raise WorkerApiError(
                        target_url,
                        f"Invalid JSON response body: {exc}",
                        status_code=status_code,
                    ) from exc
                return parsed if isinstance(parsed, dict) else {}
        except urllib.error.HTTPError as exc:
            raise WorkerApiError(
                target_url,
                _extract_error_detail(exc),
                status_code=exc.code,
            ) from exc
        except urllib.error.URLError as exc:
            raise WorkerApiError(target_url, str(exc.reason)) from exc
        except (TimeoutError, http.client.HTTPException, OSError) as exc:
            raise WorkerApiError(target_url, str(exc) or type(exc).__name__) from exc

    def pull(
        self,
        *,
        batch_size: int = 1,
        visibility_timeout_ms: int = 300_000,
    ) -> list[PulledMessage]:
        data = self._request(
            "POST",
            "/work/pull",
            payload={
                "batch_size": batch_size,
                "visibility_timeout_ms": visibility_timeout_ms,
            },
        )
        raw_messages = data.get("messages") or []
        return [PulledMessage.from_api(m) for m in raw_messages if isinstance(m, dict)]

    def get_pipeline(self, pipeline_id: str) -> dict[str, Any]:
        encoded = urllib.parse.quote(pipeline_id, safe="")
        return self._request("GET", f"/pipelines/{encoded}")

    def get_chapter(self, novel_id: str, chapter_number: int) -> dict[str, Any]:
        encoded_novel = urllib.parse.quote(novel_id, safe="")
        return self._request("GET", f"/novels/{encoded_novel}/chapters/{chapter_number}")

    def run_ai_stage(
        self,
        *,
        ai_stage_id: str,
        novel_id: str,
        text: str,
        chapter_title: str | None = None,
        bypass_cache: bool = False,
        timeout: float = 120.0,
    ) -> dict[str, Any]:
        payload: dict[str, Any] = {
            "ai_stage_id": ai_stage_id,
            "novel_id": novel_id,
            "text": text,
        }
        if chapter_title is not None:
            payload["chapter_title"] = chapter_title
        if bypass_cache:
            payload["bypass_cache"] = True
        return self._request("POST", "/ai/run", payload=payload, timeout=timeout)

    def upload_chapter_audio(
        self,
        *,
        novel_id: str,
        chapter_number: int,
        pipeline_id: str,
        tts_stage_id: str,
        audio_bytes: bytes,
        content_type: str,
        sha256_hex: str,
        timeout: float = 120.0,
    ) -> dict[str, Any]:
        encoded_novel = urllib.parse.quote(novel_id, safe="")
        return self._request(
            "PUT",
            f"/novels/{encoded_novel}/chapters/{chapter_number}/audio",
            params={
                "pipeline_id": pipeline_id,
                "tts_stage_id": tts_stage_id,
            },
            raw_body=audio_bytes,
            content_type=content_type,
            extra_headers={"X-Audio-Sha256": sha256_hex},
            timeout=timeout,
        )

    def complete(
        self,
        *,
        lease_id: str,
        novel_id: str,
        pipeline_id: str,
        chapter_number: int,
        audio_id: str | None = None,
    ) -> dict[str, Any]:
        payload: dict[str, Any] = {
            "lease_id": lease_id,
            "novel_id": novel_id,
            "pipeline_id": pipeline_id,
            "chapter_number": chapter_number,
        }
        if audio_id is not None:
            payload["audio_id"] = audio_id
        return self._request("POST", "/work/complete", payload=payload)

    def fail(
        self,
        *,
        lease_id: str,
        novel_id: str,
        pipeline_id: str,
        chapter_number: int,
        error_message: str,
        failed_stage_type: str | None = None,
        failed_step_order: int | None = None,
        attempts: int = 1,
        permanent: bool = False,
        retry_delay_seconds: int = 30,
    ) -> dict[str, Any]:
        payload: dict[str, Any] = {
            "lease_id": lease_id,
            "novel_id": novel_id,
            "pipeline_id": pipeline_id,
            "chapter_number": chapter_number,
            "error_message": error_message,
            "attempts": attempts,
            "permanent": permanent,
            "retry_delay_seconds": retry_delay_seconds,
        }
        if failed_stage_type is not None:
            payload["failed_stage_type"] = failed_stage_type
        if failed_step_order is not None:
            payload["failed_step_order"] = failed_step_order
        return self._request("POST", "/work/fail", payload=payload)
