from typing import Any
import unittest
from client import WorkerApiError
from stages.ai_stage import AIStage
from stages.stage import ChapterContext, StageError, StageRuntime


class FakeAIClient:
    def __init__(self, response: dict[str, Any] | None = None, error: Exception | None = None) -> None:
        self._response = response or {}
        self._error = error
        self.calls: list[dict[str, Any]] = []

    def run_ai_stage(self, **kwargs: Any) -> dict[str, Any]:
        self.calls.append(kwargs)
        if self._error is not None:
            raise self._error
        return self._response


class TestAIStage(unittest.TestCase):
    def _ctx(self, text: str = "Raw chapter text.") -> ChapterContext:
        return ChapterContext(
            novel_id="novel-1",
            pipeline_id="pipe-1",
            chapter_number=7,
            chapter_title="Chapter 7",
            text=text,
        )

    def _stage(self) -> AIStage:
        return AIStage.from_step(
            {
                "step_order": 2,
                "stage_type": "AI",
                "stage_id": "ai-1",
                "stage_name": "Polish narration",
                "config": {
                    "provider": "gemini",
                    "model_name": "gemini-2.5-flash",
                },
            },
        )

    def test_calls_edge_ai_run_and_replaces_chapter_text(self) -> None:
        client = FakeAIClient(
            response={
                "text": "Polished chapter text.",
                "cached": True,
                "provider": "gemini",
                "model": "gemini-2.5-flash",
            },
        )
        out = self._stage().run(self._ctx("Raw chapter text."), StageRuntime(client=client))
        self.assertEqual(out.text, "Polished chapter text.")
        self.assertEqual(
            client.calls,
            [
                {
                    "ai_stage_id": "ai-1",
                    "novel_id": "novel-1",
                    "text": "Raw chapter text.",
                    "chapter_title": "Chapter 7",
                },
            ],
        )

    def test_treats_rate_limit_and_5xx_as_retryable(self) -> None:
        for code in (429, 502, 503):
            client = FakeAIClient(
                error=WorkerApiError("https://example.com/ai/run", "upstream error", status_code=code),
            )
            with self.assertRaises(StageError) as exc_ctx:
                self._stage().run(self._ctx(), StageRuntime(client=client))
            self.assertTrue(exc_ctx.exception.retryable)
            self.assertEqual(exc_ctx.exception.stage_type, "AI")
            self.assertEqual(exc_ctx.exception.step_order, 2)

    def test_treats_404_as_non_retryable(self) -> None:
        client = FakeAIClient(
            error=WorkerApiError("https://example.com/ai/run", "AI stage not found", status_code=404),
        )
        with self.assertRaises(StageError) as exc_ctx:
            self._stage().run(self._ctx(), StageRuntime(client=client))
        self.assertFalse(exc_ctx.exception.retryable)

    def test_rejects_empty_output_as_retryable(self) -> None:
        client = FakeAIClient(response={"text": "   ", "cached": False})
        with self.assertRaises(StageError) as exc_ctx:
            self._stage().run(self._ctx(), StageRuntime(client=client))
        self.assertTrue(exc_ctx.exception.retryable)


if __name__ == "__main__":
    unittest.main()
