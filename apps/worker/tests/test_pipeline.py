from typing import Any
import unittest
from pipeline import Pipeline
from stages import ChapterContext, UnsupportedStageError


class _StubClient:
    def __init__(self) -> None:
        self.ai_inputs: list[str] = []

    def run_ai_stage(self, *, text: str, **kwargs: Any) -> dict[str, Any]:
        self.ai_inputs.append(text)
        return {"text": f"[AI] {text}", "cached": False}


class TestPipeline(unittest.TestCase):
    def test_runs_ordered_regex_and_ai_steps(self) -> None:
        client = _StubClient()
        pipeline = Pipeline.from_api(
            {
                "id": "pipe-1",
                "name": "Regex + AI",
                "steps": [
                    {
                        "step_order": 3,
                        "stage_type": "AI",
                        "stage_id": "ai-1",
                        "stage_name": "Polish",
                        "config": {"provider": "gemini", "model_name": "gemini-2.5-flash"},
                    },
                    {
                        "step_order": 2,
                        "stage_type": "REGEX",
                        "stage_id": "r2",
                        "stage_name": "Collapse spaces",
                        "config": {
                            "rules": [{"pattern": r"  +", "replacement": " ", "flags": "m"}],
                        },
                    },
                    {
                        "step_order": 1,
                        "stage_type": "REGEX",
                        "stage_id": "r1",
                        "stage_name": "Strip tags",
                        "config": {
                            "rules": [{"pattern": r"<[^>]+>", "replacement": " ", "flags": "s"}],
                        },
                    },
                ],
            },
            client=client,  # type: ignore[arg-type]
        )

        ctx = ChapterContext(
            novel_id="n1",
            pipeline_id="pipe-1",
            chapter_number=1,
            chapter_title="One",
            text="<p>Hello</p>   <b>world</b>",
        )
        out = pipeline.run(ctx)
        self.assertEqual(client.ai_inputs, [" Hello world "])
        self.assertEqual(out.text, "[AI]  Hello world ")

    def test_raises_unsupported_stage_for_tts(self) -> None:
        with self.assertRaises(UnsupportedStageError) as exc_ctx:
            Pipeline.from_api(
                {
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
            )
        self.assertEqual(exc_ctx.exception.stage_type, "TTS")
        self.assertEqual(exc_ctx.exception.step_order, 1)
        self.assertTrue(exc_ctx.exception.retryable)


if __name__ == "__main__":
    unittest.main()
