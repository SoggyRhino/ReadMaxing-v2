from pathlib import Path
import time
from typing import Any
import unittest
from benchmark import (
    PARAGRAPH_100_WORDS,
    BenchmarkSpec,
    build_source_text,
    format_throughput_table,
    run_benchmark_cell,
)
from stages.models import MODEL_REGISTRY, TTSModel
from stages.models.model import encode_pcm16, float32_to_pcm16_bytes
from stages.models.phonon import PhononModel, resolve_phonon_model_ref
from stages.models.zonos3 import Zonos3MiniGpuModel, Zonos3MiniModel, resolve_zonos3_model_id


class _TimedMockTTSModel(TTSModel):
    engine_id = "mock_tts"

    def __init__(self, *, model_name: str, models_dir: Path | None = None) -> None:
        super().__init__(model_name=model_name, models_dir=models_dir)

    def load(self, config: dict[str, Any]) -> None:
        self._loaded = True

    def unload(self) -> None:
        self._loaded = False

    def synthesize(
        self,
        text: str,
        *,
        sample_rate_hz: int | None,
        bitrate_kbps: int,
        audio_format: str,
        config: dict[str, Any],
    ) -> bytes:
        time.sleep(0.02)
        # 24000 samples @ 24000 Hz = exactly 1.00s of audio
        pcm = float32_to_pcm16_bytes([0.0] * 24000)
        return encode_pcm16(
            pcm,
            24000,
            audio_format=audio_format,
            sample_rate_hz=sample_rate_hz,
            bitrate_kbps=bitrate_kbps,
        )


class TestModelsAndBenchmark(unittest.TestCase):
    def test_paragraph_is_exactly_100_words(self) -> None:
        self.assertEqual(len(PARAGRAPH_100_WORDS.split()), 100)
        text_3 = build_source_text(3)
        self.assertEqual(len(text_3.split()), 300)

    def test_registry_contains_kokoro_phonon_and_zonos3(self) -> None:
        self.assertIn("kokoro", MODEL_REGISTRY)
        self.assertIn("phonon", MODEL_REGISTRY)
        self.assertIn("zonos3", MODEL_REGISTRY)
        self.assertIn("zonos3-gpu", MODEL_REGISTRY)
        self.assertIs(MODEL_REGISTRY["zonos3-gpu"], Zonos3MiniGpuModel)
        self.assertEqual(Zonos3MiniModel.default_device, "cpu")
        self.assertEqual(Zonos3MiniGpuModel.default_device, "cuda")
        self.assertEqual(resolve_phonon_model_ref("phonon-40m"), "hf://gradium/phonon-40m-en")
        self.assertEqual(resolve_zonos3_model_id("ZONOS3-Mini"), "Zyphra/ZONOS3-Mini-hf")

    def test_phonon_wrapper_with_mock_backend(self) -> None:
        class _FakePtts:
            sample_rate = 24000

            def __init__(self) -> None:
                self.calls: list[str] = []

            def synth(self, text: str, **kwargs: Any) -> list[float]:
                self.calls.append(text)
                return [0.0, 0.25, -0.25, 0.0]

        fake = _FakePtts()
        model = PhononModel(model_name="phonon-40m")
        model._tts = fake
        model._loaded = True
        wav = model.synthesize(
            "Hello Phonon.",
            sample_rate_hz=None,
            bitrate_kbps=32,
            audio_format="wav",
            config={"voice": "Zoey"},
        )
        self.assertEqual(fake.calls, ["Hello Phonon."])
        self.assertTrue(wav.startswith(b"RIFF"))

    def test_zonos3_wrapper_with_mock_backend(self) -> None:
        class _FakeOutput:
            sampling_rate = 44100
            waveform = [0.0, 0.5, -0.5, 0.0]

        class _FakeZonos:
            def __init__(self) -> None:
                self.calls: list[tuple[str, dict[str, Any]]] = []

            def generate(self, text: str, **kwargs: Any) -> _FakeOutput:
                self.calls.append((text, kwargs))
                return _FakeOutput()

        fake = _FakeZonos()
        model = Zonos3MiniModel(model_name="ZONOS3-Mini")
        model._model = fake
        model._loaded = True
        wav = model.synthesize(
            "Hello Zonos.",
            sample_rate_hz=None,
            bitrate_kbps=32,
            audio_format="wav",
            config={"voice": "Savannah", "language": "en_us"},
        )
        self.assertEqual(len(fake.calls), 1)
        self.assertEqual(fake.calls[0][0], "Hello Zonos.")
        self.assertTrue(wav.startswith(b"RIFF"))

    def test_benchmark_cell_parallel_throughput_and_table_formatting(self) -> None:
        spec = BenchmarkSpec(label="MockTTS", engine_id="mock_tts", model_name="v1", config={})
        source = build_source_text(1)
        row1 = run_benchmark_cell(
            spec,
            source_text=source,
            paragraphs=1,
            threads=1,
            registry={"mock_tts": _TimedMockTTSModel},
        )
        row2 = run_benchmark_cell(
            spec,
            source_text=source,
            paragraphs=1,
            threads=2,
            registry={"mock_tts": _TimedMockTTSModel},
        )

        self.assertIsNone(row1.error)
        self.assertAlmostEqual(row1.total_audio_s, 1.0, places=2)
        self.assertGreater(row1.speed_hr_per_hr, 1.0)
        self.assertAlmostEqual(row1.speed_hr_per_hr, row1.throughput_hr_per_hr, places=4)

        self.assertIsNone(row2.error)
        self.assertAlmostEqual(row2.total_audio_s, 2.0, places=2)
        self.assertAlmostEqual(row2.throughput_hr_per_hr, row2.speed_hr_per_hr * 2.0, places=4)

        table = format_throughput_table([row1, row2])
        self.assertIn("Speed (hr/hr)", table)
        self.assertIn("Throughput (hr/hr)", table)
        self.assertIn("MockTTS", table)


if __name__ == "__main__":
    unittest.main()
