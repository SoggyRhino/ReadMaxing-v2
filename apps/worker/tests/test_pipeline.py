from typing import Any
import unittest
from fakes import DummyTTSModel
from pipeline import Pipeline
from stages import ChapterContext, ModelManager, StageRuntime, UnsupportedStageError


class _StubClient:
    def __init__(self) -> None:
        self.ai_inputs: list[str] = []

    def run_ai_stage(self, *, text: str, **kwargs: Any) -> dict[str, Any]:
        self.ai_inputs.append(text)
        return {"text": f"[AI] {text}", "cached": False}


class TestPipeline(unittest.TestCase):
    def test_runs_ordered_regex_ai_and_tts_steps(self) -> None:
        client = _StubClient()
        manager = ModelManager(registry={"kokoro": DummyTTSModel})
        pipeline = Pipeline.from_api(
            {
                "id": "pipe-1",
                "name": "Regex + AI + TTS",
                "steps": [
                    {
                        "step_order": 4,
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
        )

        ctx = ChapterContext(
            novel_id="n1",
            pipeline_id="pipe-1",
            chapter_number=1,
            chapter_title="One",
            text="<p>Hello</p>   <b>world</b>",
        )
        out = pipeline.run(ctx, StageRuntime(client=client, model_manager=manager))
        self.assertEqual(client.ai_inputs, [" Hello world "])
        self.assertEqual(out.text, "[AI]  Hello world ")
        self.assertIsNotNone(out.audio)
        assert out.audio is not None
        self.assertEqual(out.audio.tts_stage_id, "tts-1")
        self.assertTrue(out.audio.data.startswith(b"RIFF"))

    def test_raises_unsupported_stage_for_unknown_stage_type(self) -> None:
        with self.assertRaises(UnsupportedStageError) as exc_ctx:
            Pipeline.from_api(
                {
                    "id": "pipe-x",
                    "name": "Future Pipe",
                    "steps": [
                        {
                            "step_order": 1,
                            "stage_type": "CUSTOM",
                            "stage_id": "c-1",
                            "stage_name": "Custom",
                            "config": {},
                        },
                    ],
                },
            )
        self.assertEqual(exc_ctx.exception.stage_type, "CUSTOM")
        self.assertEqual(exc_ctx.exception.step_order, 1)
        self.assertTrue(exc_ctx.exception.retryable)


if __name__ == "__main__":
    unittest.main()
