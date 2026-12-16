import unittest
from pipeline import Pipeline
from stages import ChapterContext, UnsupportedStageError


class TestPipeline(unittest.TestCase):
    def test_runs_ordered_regex_steps(self) -> None:
        pipeline = Pipeline.from_api(
            {
                "id": "pipe-1",
                "name": "Regex Cleanup",
                "steps": [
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
        )

        ctx = ChapterContext(
            novel_id="n1",
            pipeline_id="pipe-1",
            chapter_number=1,
            chapter_title="One",
            text="<p>Hello</p>   <b>world</b>",
        )
        out = pipeline.run(ctx)
        self.assertEqual(out.text.strip(), "Hello world")

    def test_raises_unsupported_stage_for_ai_and_tts(self) -> None:
        with self.assertRaises(UnsupportedStageError) as exc_ctx:
            Pipeline.from_api(
                {
                    "id": "pipe-ai",
                    "name": "AI Pipe",
                    "steps": [
                        {
                            "step_order": 1,
                            "stage_type": "AI",
                            "stage_id": "ai-1",
                            "stage_name": "Polish",
                            "config": {},
                        },
                    ],
                },
            )
        self.assertEqual(exc_ctx.exception.stage_type, "AI")
        self.assertEqual(exc_ctx.exception.step_order, 1)
        self.assertTrue(exc_ctx.exception.retryable)


if __name__ == "__main__":
    unittest.main()
