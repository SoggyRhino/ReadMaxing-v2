import logging
from pathlib import Path
from typing import Any
import urllib.request
from stages.models.model import TTSModel

logger = logging.getLogger(__name__)

DEFAULT_VOICE = "af_heart"
DEFAULT_SPEED = 1.0
DEFAULT_LANG = "en-us"
DEFAULT_PAUSE_MS = 200

KOKORO_RELEASE_BASE = (
    "https://github.com/thewh1teagle/kokoro-onnx/releases/download/model-files-v1.0"
)
KOKORO_DEFAULT_MODEL_URL = f"{KOKORO_RELEASE_BASE}/kokoro-v1.0.onnx"
KOKORO_DEFAULT_VOICES_URL = f"{KOKORO_RELEASE_BASE}/voices-v1.0.bin"


def _download_file(url: str, dest: Path) -> None:
    dest.parent.mkdir(parents=True, exist_ok=True)
    tmp = dest.with_suffix(dest.suffix + ".part")
    logger.info("Downloading %s -> %s", url, dest)
    try:
        with urllib.request.urlopen(url, timeout=300) as resp, open(tmp, "wb") as out:
            while True:
                buf = resp.read(1024 * 1024)
                if not buf:
                    break
                out.write(buf)
        tmp.replace(dest)
    except Exception:
        if tmp.exists():
            tmp.unlink(missing_ok=True)
        raise


class KokoroModel(TTSModel):
    """Wrapper around kokoro-onnx that interprets Kokoro-specific tts_stages.config fields."""

    engine_id = "kokoro"

    def __init__(self, *, model_name: str = "kokoro-v1.0", models_dir: Path | None = None) -> None:
        super().__init__(model_name=model_name, models_dir=models_dir)
        self._kokoro: Any = None
        self._loaded_paths: tuple[Path, Path] | None = None

    def _resolve_model_paths(self, config: dict[str, Any]) -> tuple[Path, Path]:
        raw_model = config.get("model_path")
        if isinstance(raw_model, str) and raw_model.strip():
            model_path = Path(raw_model.strip()).expanduser().resolve()
        else:
            filename = (
                self.model_name
                if self.model_name.endswith(".onnx")
                else f"{self.model_name}.onnx"
            )
            model_path = (self.models_dir / filename).resolve()

        raw_voices = config.get("voices_path")
        if isinstance(raw_voices, str) and raw_voices.strip():
            voices_path = Path(raw_voices.strip()).expanduser().resolve()
        else:
            primary = (self.models_dir / "voices-v1.0.bin").resolve()
            fallback = (self.models_dir / "voices.bin").resolve()
            voices_path = primary if primary.is_file() or not fallback.is_file() else fallback

        return model_path, voices_path

    def load_signature(self, config: dict[str, Any]) -> tuple[Any, ...]:
        return self._resolve_model_paths(config)

    def load(self, config: dict[str, Any]) -> None:
        model_path, voices_path = self._resolve_model_paths(config)
        if self._loaded and self._loaded_paths == (model_path, voices_path):
            return

        auto_download = bool(config.get("auto_download", False))
        if auto_download:
            if not model_path.is_file():
                _download_file(str(config.get("model_url") or KOKORO_DEFAULT_MODEL_URL), model_path)
            if not voices_path.is_file():
                _download_file(
                    str(config.get("voices_url") or KOKORO_DEFAULT_VOICES_URL),
                    voices_path,
                )

        if not model_path.is_file():
            raise FileNotFoundError(f"Kokoro ONNX model not found at {model_path}")
        if not voices_path.is_file():
            raise FileNotFoundError(f"Kokoro voices file not found at {voices_path}")

        try:
            from kokoro_onnx import Kokoro  # type: ignore[import-not-found]
        except ImportError as exc:
            raise RuntimeError(
                "kokoro-onnx is not installed. Install it on TTS worker nodes (`uv pip install kokoro-onnx`).",
            ) from exc

        logger.info("Loading Kokoro model=%s voices=%s", model_path, voices_path)
        self._kokoro = Kokoro(str(model_path), str(voices_path))
        self._loaded_paths = (model_path, voices_path)
        self._loaded = True

    def unload(self) -> None:
        if self._kokoro is not None:
            logger.info("Unloading Kokoro model '%s'", self.model_name)
        self._kokoro = None
        self._loaded_paths = None
        self._loaded = False

    def _prepare_synthesis(self, config: dict[str, Any]) -> dict[str, Any]:
        voice = str(config.get("voice") or DEFAULT_VOICE).strip()
        lang = str(config.get("lang") or DEFAULT_LANG).strip()
        raw_speed = config.get("speed", DEFAULT_SPEED)
        try:
            speed = float(raw_speed)
        except (TypeError, ValueError) as exc:
            raise ValueError(f"Invalid Kokoro speed '{raw_speed}'") from exc
        if speed <= 0.0 or speed > 4.0:
            raise ValueError(f"Kokoro speed must be in (0.0, 4.0], got {speed}")
        return {"voice": voice, "lang": lang, "speed": speed}

    def _synthesize_chunk(self, text: str, state: Any) -> tuple[Any, int]:
        samples, chunk_rate = self._kokoro.create(
            text,
            voice=state["voice"],
            speed=state["speed"],
            lang=state["lang"],
        )
        return samples, int(chunk_rate)
