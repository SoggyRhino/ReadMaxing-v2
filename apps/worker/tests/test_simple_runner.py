from typing import Any
import unittest
from client import PulledMessage
from simple_runner import SimpleRunner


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
        self.completed: list[dict[str, Any]] = []
        self.failed: list[dict[str, Any]] = []

    def run_ai_stage(self, **kwargs: Any) -> dict[str, Any]:
        self.ai_calls.append(kwargs)
        return {"text": f"AI:{kwargs['text']}", "cached": False}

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
        self.assertFalse(runner.run_once())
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
                    ],
                },
            },
            chapters={
                ("novel-1", 1): {"chapter_title": "Ch 1", "raw_content": "Hello [1] world"},
                ("novel-1", 2): {"chapter_title": "Ch 2", "raw_content": "Next [2] chapter"},
            },
        )
        runner = SimpleRunner(client)  # type: ignore[arg-type]
        self.assertTrue(runner.run_once())
        self.assertTrue(runner.run_once())

        # Pipeline was fetched once and cached for chapter 2
        self.assertEqual(client.pipeline_fetches, ["pipe-1"])
        self.assertEqual([c["text"] for c in client.ai_calls], ["Hello  world", "Next  chapter"])
        self.assertEqual([c["chapter_number"] for c in client.completed], [1, 2])
        self.assertEqual(client.failed, [])

    def test_unsupported_stage_retries_until_max_attempts(self) -> None:
        client = FakeWorkerClient(
            pulled_batches=[
                [self._msg(1, pipeline_id="pipe-tts", attempts=1)],
                [self._msg(1, pipeline_id="pipe-tts", attempts=3)],
            ],
            pipelines={
                "pipe-tts": {
                    "id": "pipe-tts",
                    "name": "TTS Pipe",
                    "steps": [
                        {
                            "step_order": 1,
                            "stage_type": "TTS",
                            "stage_id": "tts-1",
                            "stage_name": "Kokoro",
                            "config": {},
                        },
                    ],
                },
            },
            chapters={("novel-1", 1): {"chapter_title": "Ch 1", "raw_content": "text"}},
        )
        runner = SimpleRunner(client, max_attempts=3)  # type: ignore[arg-type]
        self.assertTrue(runner.run_once())
        self.assertTrue(runner.run_once())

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
        self.assertTrue(runner.run_once())

        self.assertEqual(len(client.failed), 1)
        self.assertTrue(client.failed[0]["permanent"])
        self.assertEqual(client.failed[0]["failed_stage_type"], "REGEX")
        self.assertEqual(client.failed[0]["failed_step_order"], 1)


if __name__ == "__main__":
    unittest.main()
