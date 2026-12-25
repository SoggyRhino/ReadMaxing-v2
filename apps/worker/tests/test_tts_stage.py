import io
from pathlib import Path
import subprocess
import tempfile
from typing import Any
import unittest
from unittest import mock
import wave
from fakes import DummyTTSModel
from stages.models import ModelManager
from stages.models.kokoro import KokoroModel
from stages.models.model import chunk_text, encode_pcm16, float32_to_pcm16_bytes
from stages.models.phonon import resolve_phonon_model_ref
from stages.stage import ChapterContext, StageError, StageRuntime
from stages.tts_stage import TTSStage


class TestTTSStageAndModels(unittest.TestCase):
    def setUp(self) -> None:
        DummyTTSModel.events = []

    def test_chunk_text_respects_paragraphs_and_sentences(self) -> None:
        text = "First sentence. Second sentence is slightly longer.\n\nThird paragraph here!"
        chunks = chunk_text(text, max_chars=35)
        self.assertEqual(
            chunks,
            [
                "First sentence.",
                "Second sentence is slightly longer.",
                "Third paragraph here!",
            ],
        )

    def test_model_manager_keeps_single_model_in_memory(self) -> None:
        manager = ModelManager(registry={"fake": DummyTTSModel})
        m1 = manager.acquire("fake", "model-a", config={})
        m1_again = manager.acquire("fake", "model-a", config={})
        self.assertIs(m1, m1_again)

        m2 = manager.acquire("fake", "model-b", config={})
        self.assertIsNot(m1, m2)
        self.assertFalse(m1.is_loaded)
        self.assertTrue(m2.is_loaded)

        manager.unload_all()
        self.assertFalse(m2.is_loaded)
        self.assertEqual(
            DummyTTSModel.events,
            ["load:model-a", "unload:model-a", "load:model-b", "unload:model-b"],
        )

    def test_tts_stage_synthesizes_wav_and_populates_audio_artifact(self) -> None:
        manager = ModelManager(registry={"fake": DummyTTSModel})
        stage = TTSStage.from_step(
            {
                "step_order": 3,
                "stage_type": "TTS",
                "stage_id": "tts-1",
                "stage_name": "Fake Narrator",
                "config": {
                    "engine_id": "fake",
                    "model_name": "v1",
                    "sample_rate_hz": 24000,
                    "bitrate_kbps": 32,
                    "audio_format": "wav",
                    "config": {"voice": "af_heart", "speed": 1.1},
                },
            },
        )

        ctx = ChapterContext(
            novel_id="novel-1",
            pipeline_id="pipe-1",
            chapter_number=1,
            chapter_title="Ch 1",
            text="Hello narrator.",
        )
        out = stage.run(ctx, StageRuntime(model_manager=manager))
        self.assertIsNotNone(out.audio)
        assert out.audio is not None
        self.assertEqual(out.audio.audio_format, "wav")
        self.assertEqual(out.audio.content_type, "audio/wav")
        self.assertEqual(out.audio.tts_stage_id, "tts-1")
        self.assertEqual(len(out.audio.sha256_hex), 64)

        with wave.open(io.BytesIO(out.audio.data), "rb") as wf:
            self.assertEqual(wf.getnchannels(), 1)
            self.assertEqual(wf.getframerate(), 24000)
            self.assertEqual(wf.getnframes(), 4)

    def test_kokoro_wrapper_chunks_and_encodes_with_mock_backend(self) -> None:
        class _FakeKokoroEngine:
            def __init__(self) -> None:
                self.calls: list[tuple[str, str, float, str]] = []

            def create(self, text: str, *, voice: str, speed: float, lang: str):
                self.calls.append((text, voice, speed, lang))
                return [0.0, 0.25, -0.25, 0.0], 24000

        fake_engine = _FakeKokoroEngine()
        model = KokoroModel(model_name="kokoro-v1.0")
        model._kokoro = fake_engine
        model._loaded = True

        wav_bytes = model.synthesize(
            "Para one.\n\nPara two.",
            sample_rate_hz=24000,
            bitrate_kbps=32,
            audio_format="wav",
            config={"voice": "af_sarah", "speed": 1.2, "lang": "en-gb", "pause_ms": 100},
        )

        self.assertEqual(
            fake_engine.calls,
            [
                ("Para one.", "af_sarah", 1.2, "en-gb"),
                ("Para two.", "af_sarah", 1.2, "en-gb"),
            ],
        )
        with wave.open(io.BytesIO(wav_bytes), "rb") as wf:
            # 4 samples chunk 1 + 2400 silence samples (100ms @ 24kHz) + 4 samples chunk 2
            self.assertEqual(wf.getnframes(), 2408)

    def test_unknown_engine_raises_retryable_tts_error(self) -> None:
        manager = ModelManager(registry={})
        stage = TTSStage.from_step(
            {
                "step_order": 2,
                "stage_type": "TTS",
                "stage_id": "tts-x",
                "stage_name": "Unknown",
                "config": {"engine_id": "chatterbox", "model_name": "v1"},
            },
        )
        ctx = ChapterContext("n", "p", 1, None, "hello")
        with self.assertRaises(StageError) as exc_ctx:
            stage.run(ctx, StageRuntime(model_manager=manager))
        self.assertEqual(exc_ctx.exception.stage_type, "TTS")
        self.assertTrue(exc_ctx.exception.retryable)

    def test_model_manager_reloads_when_load_signature_changes(self) -> None:
        class SigModel(DummyTTSModel):
            engine_id = "sig"
            signature_keys = ("device",)
            events: list[str] = []

        manager = ModelManager(registry={"sig": SigModel})
        m1 = manager.acquire("sig", "m1", config={"device": "cpu"})
        m1_again = manager.acquire("sig", "m1", config={"device": "cpu"})
        self.assertIs(m1, m1_again)

        m2 = manager.acquire("sig", "m1", config={"device": "cuda"})
        self.assertIsNot(m1, m2)
        self.assertEqual(SigModel.events, ["load:m1", "unload:m1", "load:m1"])

    def test_phonon_resolves_local_path_under_models_dir(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            models_dir = Path(tmp)
            local_model = models_dir / "custom-phonon"
            local_model.mkdir()
            self.assertEqual(
                resolve_phonon_model_ref("custom-phonon", models_dir=models_dir),
                str(local_model.resolve()),
            )

    def test_encode_pcm16_empty_guard_formats_opus_resample_and_timeout(self) -> None:
        with self.assertRaises(ValueError):
            encode_pcm16(b"", 24000, audio_format="wav", sample_rate_hz=24000, bitrate_kbps=32)

        pcm = float32_to_pcm16_bytes([0.0, 0.25])
        recorded_cmds: list[list[str]] = []

        def _fake_run(cmd: list[str], **kwargs: Any) -> subprocess.CompletedProcess[bytes]:
            recorded_cmds.append(cmd)
            return subprocess.CompletedProcess(cmd, 0, stdout=b"encoded", stderr=b"")

        with mock.patch("stages.models.model.shutil.which", return_value="/usr/bin/ffmpeg"), mock.patch(
            "stages.models.model.subprocess.run", side_effect=_fake_run
        ):
            encode_pcm16(pcm, 44100, audio_format="opus", sample_rate_hz=44100, bitrate_kbps=32)
            encode_pcm16(pcm, 24000, audio_format="m4a", sample_rate_hz=24000, bitrate_kbps=64)
            encode_pcm16(pcm, 24000, audio_format="aac", sample_rate_hz=24000, bitrate_kbps=64)

        self.assertIn("48000", recorded_cmds[0])
        self.assertIn("mp4", recorded_cmds[1])
        self.assertIn("+frag_keyframe+empty_moov", recorded_cmds[1])
        self.assertIn("adts", recorded_cmds[2])

        with mock.patch("stages.models.model.shutil.which", return_value="/usr/bin/ffmpeg"), mock.patch(
            "stages.models.model.subprocess.run",
            side_effect=subprocess.TimeoutExpired(cmd="ffmpeg", timeout=1.0),
        ):
            with self.assertRaises(RuntimeError):
                encode_pcm16(
                    pcm,
                    24000,
                    audio_format="mp3",
                    sample_rate_hz=24000,
                    bitrate_kbps=64,
                    timeout=1.0,
                )

    def test_encode_pcm16_ffmpeg_error_paths_and_resampling(self) -> None:
        pcm = float32_to_pcm16_bytes([0.0, 0.25])

        with mock.patch("stages.models.model.shutil.which", return_value=None):
            with self.assertRaises(RuntimeError):
                encode_pcm16(pcm, 24000, audio_format="mp3", sample_rate_hz=24000, bitrate_kbps=64)

        with mock.patch("stages.models.model.shutil.which", return_value="/usr/bin/ffmpeg"):
            with self.assertRaises(ValueError):
                encode_pcm16(pcm, 24000, audio_format="midi", sample_rate_hz=24000, bitrate_kbps=64)

        with mock.patch("stages.models.model.shutil.which", return_value="/usr/bin/ffmpeg"), mock.patch(
            "stages.models.model.subprocess.run",
            return_value=subprocess.CompletedProcess(["ffmpeg"], 1, stdout=b"", stderr=b"boom"),
        ):
            with self.assertRaises(RuntimeError) as exc_ctx:
                encode_pcm16(pcm, 24000, audio_format="flac", sample_rate_hz=24000, bitrate_kbps=64)
            self.assertIn("boom", str(exc_ctx.exception))

        recorded_cmds: list[list[str]] = []

        def _fake_run(cmd: list[str], **kwargs: Any) -> subprocess.CompletedProcess[bytes]:
            recorded_cmds.append(cmd)
            return subprocess.CompletedProcess(cmd, 0, stdout=b"ok", stderr=b"")

        with mock.patch("stages.models.model.shutil.which", return_value="/usr/bin/ffmpeg"), mock.patch(
            "stages.models.model.subprocess.run", side_effect=_fake_run
        ):
            encode_pcm16(pcm, 24000, audio_format="mp3", sample_rate_hz=16000, bitrate_kbps=48)
            encode_pcm16(pcm, 24000, audio_format="wav", sample_rate_hz=16000, bitrate_kbps=48)

        self.assertEqual(recorded_cmds[0].count("-ar"), 2)
        self.assertIn("16000", recorded_cmds[0])
        self.assertIn("pcm_s16le", recorded_cmds[1])

    def test_kokoro_validates_download_urls_redirects_paths_and_speed(self) -> None:
        import urllib.request
        from stages.models.kokoro import _SafeRedirectHandler, _validate_download_url

        for bad_url in (
            "file:///etc/passwd",
            "http://github.com/thewh1teagle/kokoro-onnx/releases/download/v1/model.onnx",
            "https://evil.example.com/model.onnx",
        ):
            with self.assertRaises(ValueError):
                _validate_download_url(bad_url)

        with mock.patch(
            "stages.models.kokoro.socket.getaddrinfo",
            return_value=[(2, 1, 6, "", ("127.0.0.1", 443))],
        ):
            with self.assertRaises(ValueError):
                _validate_download_url("https://github.com/owner/repo/model.onnx")

        handler = _SafeRedirectHandler()
        req = urllib.request.Request("https://github.com/owner/repo/model.onnx")
        with self.assertRaises(ValueError):
            handler.redirect_request(req, None, 302, "Found", {}, "https://evil.example.com/x")

        with tempfile.TemporaryDirectory() as tmp:
            models_dir = Path(tmp) / "models"
            models_dir.mkdir()
            model = KokoroModel(models_dir=models_dir)
            with self.assertRaises(ValueError):
                model._resolve_model_paths({"model_path": "../outside.onnx"})
            with self.assertRaises(ValueError):
                model._resolve_model_paths({"voices_path": str(Path(tmp) / "outside.bin")})

            for bad_speed in (float("nan"), float("inf"), float("-inf"), 0.0, 5.0):
                with self.assertRaises(ValueError):
                    model._prepare_synthesis({"speed": bad_speed})

    def test_phonon_path_containment_and_invalid_numeric_config_is_permanent(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            models_dir = Path(tmp) / "models"
            models_dir.mkdir()
            with self.assertRaises(ValueError):
                resolve_phonon_model_ref("../escape", models_dir=models_dir)
            with self.assertRaises(ValueError):
                resolve_phonon_model_ref(str(Path(tmp) / "escape"), models_dir=models_dir)

        class _BadConfigModel(DummyTTSModel):
            engine_id = "badcfg"

            def load(self, config: dict[str, Any]) -> None:
                raise ValueError("Invalid Phonon temperature 'abc'")

        manager = ModelManager(registry={"badcfg": _BadConfigModel})
        stage = TTSStage.from_step(
            {
                "step_order": 1,
                "stage_type": "TTS",
                "stage_id": "tts-bad",
                "stage_name": "BadConfig",
                "config": {"engine_id": "badcfg", "model_name": "v1", "config": {"temperature": "abc"}},
            },
        )
        with self.assertRaises(StageError) as exc_ctx:
            stage.run(ChapterContext("n", "p", 1, None, "hello"), StageRuntime(model_manager=manager))
        self.assertFalse(exc_ctx.exception.retryable)

    def test_zonos3_rejects_untrusted_model_and_path_traversal(self) -> None:
        from stages.models.zonos3 import Zonos3MiniModel

        with tempfile.TemporaryDirectory() as tmp:
            models_dir = Path(tmp) / "models"
            models_dir.mkdir()
            model = Zonos3MiniModel(models_dir=models_dir)

            with self.assertRaises(ValueError):
                model.load({"model": "attacker/evil-tts"})
            with self.assertRaises(ValueError):
                model._resolve_model_ref({"model": "../outside"})
            with self.assertRaises(ValueError):
                model._resolve_model_ref({"model": str(Path(tmp) / "outside")})

            # Worker-side env allowlist permits the configured repo without failing trust check.
            with mock.patch.dict("os.environ", {"READMAXING_ALLOW_REMOTE_CODE_MODELS": "attacker/approved"}):
                model_ref, is_trusted = model._resolve_model_ref_and_trust({"model": "attacker/approved"})
                self.assertEqual(model_ref, "attacker/approved")
                self.assertTrue(is_trusted)


if __name__ == "__main__":
    unittest.main()
