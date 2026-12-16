from pathlib import Path
from typing import Any
import unittest
from pipeline import Pipeline
from stages import ChapterContext, ModelManager, UnsupportedStageError
from stages.models import TTSModel
from stages.models.model import encode_pcm16, float32_to_pcm16_bytes


class _StubClient:
    def __init__(self) -> None:
        self.ai_inputs: list[str] = []

    def run_ai_stage(self, *, text: str, **kwargs: Any) -> dict[str, Any]:
        self.ai_inputs.append(text)
        return {"text": f"[AI] {text}", "cached": False}


class _StubTTSModel(TTSModel):
    engine_id = "kokoro"

    def __init__(self, *, model_name: str, models_dir: Path | None = None) -> None:
        super().__init__(model_name=model_name, models_dir=models_dir)
        self.texts: list[str] = []

    def load(self, config: dict[str, Any]) -> None:
        self._loaded = True

    def unload(self) -> None:
        self._loaded = False

    def synthesize(
        self,
        text: str,
        *,
        sample_rate_hz: int,
        bitrate_kbps: int,
        audio_format: str,
        config: dict[str, Any],
    ) -> bytes:
        self.texts.append(text)
        return encode_pcm16(
            float32_to_pcm16_bytes([0.1, -0.1]),
            sample_rate_hz,
            audio_format=audio_format,
            sample_rate_hz=sample_rate_hz,
            bitrate_kbps=bitrate_kbps,
        )


class TestPipeline(unittest.TestCase):
    def test_runs_ordered_regex_ai_and_tts_steps(self) -> None:
        client = _StubClient()
        manager = ModelManager(registry={"kokoro": _StubTTSModel})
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
            client=client,  # type: ignore[arg-type]
            model_manager=manager,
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
