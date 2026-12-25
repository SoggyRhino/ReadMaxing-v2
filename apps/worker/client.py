from dataclasses import dataclass
import json
from pathlib import Path
from typing import Any

import httpx
from edge_client import (
    AUTH_ERROR_STATUS_CODES,
    EdgeApiError as WorkerApiError,
    EdgeClient,
    EdgeConfigError as WorkerConfigError,
    PERMANENT_CLIENT_ERROR_STATUS_CODES,
    quote_segment,
)

USER_AGENT = "readmaxing-worker/0.1"

__all__ = [
    "AUTH_ERROR_STATUS_CODES",
    "PERMANENT_CLIENT_ERROR_STATUS_CODES",
    "PulledMessage",
    "USER_AGENT",
    "WorkerApiError",
    "WorkerClient",
    "WorkerConfigError",
]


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


class WorkerClient:
    def __init__(
        self,
        worker_url: str,
        worker_token: str,
        *,
        timeout: float = 30.0,
        transport: httpx.BaseTransport | None = None,
    ) -> None:
        clean_url = worker_url.strip().rstrip("/")
        clean_token = worker_token.strip()
        if not clean_url:
            raise WorkerConfigError("WORKER_URL is required")
        if not clean_token:
            raise WorkerConfigError("WORKER_TOKEN is required")
        self.worker_url = clean_url
        self.worker_token = clean_token
        self.timeout = timeout
        self._edge = EdgeClient(
            clean_url,
            clean_token,
            timeout=timeout,
            user_agent=USER_AGENT,
            transport=transport,
        )

    @classmethod
    def from_env(
        cls,
        *,
        worker_url: str | None = None,
        worker_token: str | None = None,
        timeout: float = 30.0,
        env_file: Path | None = None,
        start_dir: Path | None = None,
        transport: httpx.BaseTransport | None = None,
    ) -> "WorkerClient":
        edge = EdgeClient.from_env(
            require_auth=True,
            token_env_keys=("WORKER_TOKEN",),
            base_url=worker_url,
            token=worker_token,
            env_file=env_file,
            start_dir=start_dir,
            timeout=timeout,
            user_agent=USER_AGENT,
            transport=transport,
        )
        instance = cls.__new__(cls)
        instance.worker_url = edge.base_url
        instance.worker_token = edge.token or ""
        instance.timeout = timeout
        instance._edge = edge
        return instance

    def __enter__(self) -> "WorkerClient":
        return self

    def __exit__(self, *_: object) -> None:
        self.close()

    def close(self) -> None:
        self._edge.close()

    def pull(
        self,
        *,
        batch_size: int = 1,
        visibility_timeout_ms: int = 300_000,
    ) -> list[PulledMessage]:
        data = self._edge.post(
            "/work/pull",
            payload={
                "batch_size": batch_size,
                "visibility_timeout_ms": visibility_timeout_ms,
            },
        )
        raw_messages = data.get("messages") or []
        return [PulledMessage.from_api(m) for m in raw_messages if isinstance(m, dict)]

    def get_pipeline(self, pipeline_id: str) -> dict[str, Any]:
        return self._edge.get(f"/pipelines/{quote_segment(pipeline_id)}")

    def get_chapter(self, novel_id: str, chapter_number: int) -> dict[str, Any]:
        return self._edge.get(f"/novels/{quote_segment(novel_id)}/chapters/{chapter_number}")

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
        return self._edge.post("/ai/run", payload=payload, timeout=timeout)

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
        return self._edge.put(
            f"/novels/{quote_segment(novel_id)}/chapters/{chapter_number}/audio",
            params={
                "pipeline_id": pipeline_id,
                "tts_stage_id": tts_stage_id,
            },
            content=audio_bytes,
            content_type=content_type,
            headers={"X-Audio-Sha256": sha256_hex},
            timeout=timeout,
        )

    def heartbeat(
        self,
        payload: dict[str, Any],
        *,
        timeout: float = 10.0,
    ) -> dict[str, Any]:
        return self._edge.post("/work/heartbeat", payload=payload, timeout=timeout)

    def complete(
        self,
        *,
        lease_id: str,
        novel_id: str,
        pipeline_id: str,
        chapter_number: int,
        audio_id: str | None = None,
        duration_ms: int | None = None,
        stage_timings: dict[str, int] | None = None,
    ) -> dict[str, Any]:
        payload: dict[str, Any] = {
            "lease_id": lease_id,
            "novel_id": novel_id,
            "pipeline_id": pipeline_id,
            "chapter_number": chapter_number,
        }
        if audio_id is not None:
            payload["audio_id"] = audio_id
        if duration_ms is not None:
            payload["duration_ms"] = int(duration_ms)
        if stage_timings is not None:
            payload["stage_timings"] = {k: int(v) for k, v in stage_timings.items()}
        return self._edge.post("/work/complete", payload=payload)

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
        duration_ms: int | None = None,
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
        if duration_ms is not None:
            payload["duration_ms"] = int(duration_ms)
        return self._edge.post("/work/fail", payload=payload)
