import threading
from typing import Any
import unittest
from client import PulledMessage, WorkerApiError
from fakes import DummyTTSModel
from simple_runner import RunOutcome, SimpleRunner
from stages.models import ModelManager


class FakeWorkerClient:
    def __init__(
        self,
        *,
        pulled_batches: list[list[PulledMessage]],
        pipelines: dict[str, dict[str, Any]],
        chapters: dict[tuple[str, int], dict[str, Any]],
    ) -> None:
        self._batches = list(pulled_batches)
        self._pipelines = pipelines
        self._chapters = chapters
        self.pipeline_fetches: list[str] = []
        self.ai_calls: list[dict[str, Any]] = []
        self.uploaded_audio: list[dict[str, Any]] = []
        self.completed: list[dict[str, Any]] = []
        self.failed: list[dict[str, Any]] = []

    def run_ai_stage(self, **kwargs: Any) -> dict[str, Any]:
        self.ai_calls.append(kwargs)
        return {"text": f"AI:{kwargs['text']}", "cached": False}

    def upload_chapter_audio(self, **kwargs: Any) -> dict[str, Any]:
        self.uploaded_audio.append(kwargs)
        return {"id": f"audio-{kwargs['chapter_number']}"}

    def pull(self, *, batch_size: int = 1, visibility_timeout_ms: int = 300_000) -> list[PulledMessage]:
        if not self._batches:
            return []
        return self._batches.pop(0)

    def get_pipeline(self, pipeline_id: str) -> dict[str, Any]:
        self.pipeline_fetches.append(pipeline_id)
        return self._pipelines[pipeline_id]

    def get_chapter(self, novel_id: str, chapter_number: int) -> dict[str, Any]:
        return self._chapters[(novel_id, chapter_number)]

    def complete(self, **kwargs: Any) -> dict[str, Any]:
        self.completed.append(kwargs)
        return {"acked": True, "feed": {"dispatched": []}}

    def fail(self, **kwargs: Any) -> dict[str, Any]:
        self.failed.append(kwargs)
        return {"acked": True}


class TestSimpleRunner(unittest.TestCase):
    def _msg(self, chapter_number: int = 1, *, pipeline_id: str = "pipe-1", attempts: int = 1) -> PulledMessage:
        return PulledMessage(
            id=f"m-{chapter_number}",
            lease_id=f"lease-{chapter_number}",
            attempts=attempts,
            timestamp_ms=1700000000000,
            novel_id="novel-1",
            pipeline_id=pipeline_id,
            chapter_number=chapter_number,
        )

    def test_empty_queue_returns_false(self) -> None:
        client = FakeWorkerClient(pulled_batches=[[]], pipelines={}, chapters={})
        runner = SimpleRunner(client)  # type: ignore[arg-type]
        self.assertEqual(runner.run_once(), RunOutcome.IDLE)
        self.assertEqual(client.completed, [])
        self.assertEqual(client.failed, [])

    def test_runs_regex_pipeline_caches_pipeline_and_completes(self) -> None:
        client = FakeWorkerClient(
            pulled_batches=[[self._msg(1)], [self._msg(2)]],
            pipelines={
                "pipe-1": {
                    "id": "pipe-1",
                    "name": "Strip Footnotes",
                    "steps": [
                        {
                            "step_order": 1,
                            "stage_type": "REGEX",
                            "stage_id": "r1",
                            "stage_name": "Strip",
                            "config": {"rules": [{"pattern": r"\[\d+\]", "replacement": "", "flags": "m"}]},
                        },
                        {
                            "step_order": 2,
                            "stage_type": "AI",
                            "stage_id": "ai-1",
                            "stage_name": "Polish",
                            "config": {"provider": "gemini", "model_name": "gemini-2.5-flash"},
                        },
                        {
                            "step_order": 3,
                            "stage_type": "TTS",
                            "stage_id": "tts-1",
                            "stage_name": "Kokoro",
                            "config": {
                                "engine_id": "kokoro",
                                "model_name": "kokoro-v1.0",
                                "sample_rate_hz": 24000,
                                "bitrate_kbps": 32,
                                "audio_format": "wav",
                                "config": {"voice": "af_heart"},
                            },
                        },
                    ],
                },
            },
            chapters={
                ("novel-1", 1): {"chapter_title": "Ch 1", "raw_content": "Hello [1] world"},
                ("novel-1", 2): {"chapter_title": "Ch 2", "raw_content": "Next [2] chapter"},
            },
        )
        manager = ModelManager(registry={"kokoro": DummyTTSModel})
        runner = SimpleRunner(client, model_manager=manager)  # type: ignore[arg-type]
        self.assertEqual(runner.run_once(), RunOutcome.COMPLETED)
        self.assertEqual(runner.run_once(), RunOutcome.COMPLETED)

        # Pipeline was fetched once and cached for chapter 2
        self.assertEqual(client.pipeline_fetches, ["pipe-1"])
        self.assertEqual([c["text"] for c in client.ai_calls], ["Hello  world", "Next  chapter"])
        self.assertEqual(len(client.uploaded_audio), 2)
        self.assertEqual([c["audio_id"] for c in client.completed], ["audio-1", "audio-2"])
        self.assertEqual([c["chapter_number"] for c in client.completed], [1, 2])
        self.assertEqual(client.failed, [])

    def test_unsupported_engine_retries_until_max_attempts(self) -> None:
        client = FakeWorkerClient(
            pulled_batches=[
                [self._msg(1, pipeline_id="pipe-tts", attempts=1)],
                [self._msg(1, pipeline_id="pipe-tts", attempts=3)],
            ],
            pipelines={
                "pipe-tts": {
                    "id": "pipe-tts",
                    "name": "Unknown TTS Pipe",
                    "steps": [
                        {
                            "step_order": 1,
                            "stage_type": "TTS",
                            "stage_id": "tts-1",
                            "stage_name": "FutureEngine",
                            "config": {"engine_id": "future_tts", "model_name": "v1"},
                        },
                    ],
                },
            },
            chapters={("novel-1", 1): {"chapter_title": "Ch 1", "raw_content": "text"}},
        )
        runner = SimpleRunner(client, model_manager=ModelManager(registry={}), max_attempts=3)  # type: ignore[arg-type]
        self.assertEqual(runner.run_once(), RunOutcome.FAILED)
        self.assertEqual(runner.run_once(), RunOutcome.FAILED)

        self.assertEqual(len(client.failed), 2)
        self.assertFalse(client.failed[0]["permanent"])
        self.assertEqual(client.failed[0]["failed_stage_type"], "TTS")
        self.assertTrue(client.failed[1]["permanent"])

    def test_invalid_regex_fails_permanently_on_first_attempt(self) -> None:
        client = FakeWorkerClient(
            pulled_batches=[[self._msg(1, pipeline_id="pipe-bad", attempts=1)]],
            pipelines={
                "pipe-bad": {
                    "id": "pipe-bad",
                    "name": "Broken Regex",
                    "steps": [
                        {
                            "step_order": 1,
                            "stage_type": "REGEX",
                            "stage_id": "r-bad",
                            "stage_name": "Broken",
                            "config": {"rules": [{"pattern": "[unclosed", "replacement": "", "flags": "m"}]},
                        },
                    ],
                },
            },
            chapters={("novel-1", 1): {"chapter_title": "Ch 1", "raw_content": "text"}},
        )
        runner = SimpleRunner(client, max_attempts=3)  # type: ignore[arg-type]
        self.assertEqual(runner.run_once(), RunOutcome.FAILED)

        self.assertEqual(len(client.failed), 1)
        self.assertTrue(client.failed[0]["permanent"])
        self.assertEqual(client.failed[0]["failed_stage_type"], "REGEX")
        self.assertEqual(client.failed[0]["failed_step_order"], 1)

    def test_non_retryable_client_error_fails_permanently(self) -> None:
        client = FakeWorkerClient(
            pulled_batches=[[self._msg(1, pipeline_id="pipe-1", attempts=1)]],
            pipelines={"pipe-1": {"id": "pipe-1", "name": "Empty", "steps": []}},
            chapters={},
        )

        def _missing_chapter(novel_id: str, chapter_number: int) -> dict[str, Any]:
            raise WorkerApiError("https://edge/chapter", "Not found", status_code=404)

        client.get_chapter = _missing_chapter  # type: ignore[method-assign]
        runner = SimpleRunner(client, max_attempts=3)  # type: ignore[arg-type]
        self.assertEqual(runner.run_once(), RunOutcome.FAILED)
        self.assertEqual(len(client.failed), 1)
        self.assertTrue(client.failed[0]["permanent"])

    def test_auth_error_is_fatal_and_not_swallowed(self) -> None:
        client = FakeWorkerClient(
            pulled_batches=[[self._msg(1, pipeline_id="pipe-1", attempts=1)]],
            pipelines={},
            chapters={},
        )

        def _unauthorized(pipeline_id: str) -> dict[str, Any]:
            raise WorkerApiError("https://edge/pipeline", "Unauthorized", status_code=401)

        client.get_pipeline = _unauthorized  # type: ignore[method-assign]
        runner = SimpleRunner(client, max_attempts=3)  # type: ignore[arg-type]
        with self.assertRaises(WorkerApiError) as ctx:
            runner.run_once()
        self.assertEqual(ctx.exception.status_code, 401)
        self.assertEqual(client.failed, [])

    def test_run_forever_backs_off_on_failure(self) -> None:
        client = FakeWorkerClient(
            pulled_batches=[[self._msg(1, pipeline_id="pipe-bad", attempts=1)]],
            pipelines={
                "pipe-bad": {
                    "id": "pipe-bad",
                    "name": "Broken",
                    "steps": [
                        {
                            "step_order": 1,
                            "stage_type": "REGEX",
                            "stage_id": "r-bad",
                            "stage_name": "Broken",
                            "config": {"rules": [{"pattern": "[unclosed", "replacement": "", "flags": "m"}]},
                        },
                    ],
                },
            },
            chapters={("novel-1", 1): {"chapter_title": "Ch 1", "raw_content": "text"}},
        )
        stop_event = threading.Event()
        waits: list[float] = []
        original_wait = stop_event.wait

        def _fake_wait(timeout: float | None = None) -> bool:
            if timeout is not None:
                waits.append(timeout)
            stop_event.set()
            return True

        stop_event.wait = _fake_wait  # type: ignore[method-assign]
        runner = SimpleRunner(client, poll_interval_s=2.0, max_poll_interval_s=10.0)  # type: ignore[arg-type]
        runner.run_forever(stop_event=stop_event)
        stop_event.wait = original_wait  # type: ignore[method-assign]
        self.assertEqual(waits, [2.0])

    def test_reports_stage_timings_and_telemetry_state(self) -> None:
        from telemetry import WorkerTelemetryState

        client = FakeWorkerClient(
            pulled_batches=[[self._msg(1)]],
            pipelines={
                "pipe-1": {
                    "id": "pipe-1",
                    "name": "Timed Pipe",
                    "steps": [
                        {
                            "step_order": 1,
                            "stage_type": "REGEX",
                            "stage_id": "r1",
                            "stage_name": "Strip",
                            "config": {"rules": [{"pattern": r"\[\d+\]", "replacement": "", "flags": "m"}]},
                        },
                        {
                            "step_order": 2,
                            "stage_type": "TTS",
                            "stage_id": "tts-1",
                            "stage_name": "Kokoro",
                            "config": {
                                "engine_id": "kokoro",
                                "model_name": "kokoro-v1.0",
                                "sample_rate_hz": 24000,
                                "bitrate_kbps": 32,
                                "audio_format": "wav",
                                "config": {"voice": "af_heart"},
                            },
                        },
                    ],
                },
            },
            chapters={("novel-1", 1): {"chapter_title": "Ch 1", "raw_content": "Hello [1]"}},
        )
        telemetry = WorkerTelemetryState(started_at=1000)
        manager = ModelManager(registry={"kokoro": DummyTTSModel})
        runner = SimpleRunner(client, model_manager=manager, telemetry=telemetry)  # type: ignore[arg-type]

        self.assertEqual(runner.run_once(), RunOutcome.COMPLETED)
        self.assertEqual(len(client.completed), 1)
        completed = client.completed[0]
        self.assertIsInstance(completed["duration_ms"], int)
        self.assertGreaterEqual(completed["duration_ms"], 0)
        self.assertIn("REGEX", completed["stage_timings"])
        self.assertIn("TTS", completed["stage_timings"])
        self.assertIn("UPLOAD", completed["stage_timings"])
        # Telemetry returns to IDLE after job completes
        state, _, job = telemetry.snapshot()
        self.assertEqual(state, "IDLE")
        self.assertIsNone(job)

    def test_pipeline_cache_expires_after_ttl(self) -> None:
        from unittest import mock

        client = FakeWorkerClient(
            pulled_batches=[[self._msg(1)], [self._msg(2)]],
            pipelines={"pipe-1": {"id": "pipe-1", "name": "Cached", "steps": []}},
            chapters={
                ("novel-1", 1): {"chapter_title": "Ch 1", "raw_content": "a"},
                ("novel-1", 2): {"chapter_title": "Ch 2", "raw_content": "b"},
            },
        )
        runner = SimpleRunner(client, pipeline_cache_ttl_s=10.0)  # type: ignore[arg-type]
        with mock.patch("simple_runner.time.monotonic", side_effect=[100.0, 100.0, 100.0, 111.0, 111.0, 111.0]):
            self.assertEqual(runner.run_once(), RunOutcome.COMPLETED)
            self.assertEqual(runner.run_once(), RunOutcome.COMPLETED)
        self.assertEqual(client.pipeline_fetches, ["pipe-1", "pipe-1"])


if __name__ == "__main__":
    unittest.main()
