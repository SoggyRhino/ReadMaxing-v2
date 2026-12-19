import logging
from pathlib import Path
from typing import Any
from stages.models.model import (
    DEFAULT_MAX_CHUNK_CHARS,
    TTSModel,
    chunk_text,
    encode_pcm16,
    float32_to_pcm16_bytes,
)

logger = logging.getLogger(__name__)

DEFAULT_PHONON_MODEL = "hf://gradium/phonon-40m-en"
DEFAULT_LANG = "en"
DEFAULT_QUANT = "q8_0"
DEFAULT_VOICE = "Zoey"
DEFAULT_TEMPERATURE = 0.3
DEFAULT_PAUSE_MS = 200

_MODEL_ALIASES: dict[str, str] = {
    "phonon-40m": "hf://gradium/phonon-40m-en",
    "phonon-40m-en": "hf://gradium/phonon-40m-en",
    "phonon-31m": "hf://gradium/phonon-31m-en",
    "phonon-31m-en": "hf://gradium/phonon-31m-en",
}


def resolve_phonon_model_ref(model_name: str, *, models_dir: Path | None = None) -> str:
    cleaned = model_name.strip()
    if not cleaned:
        return DEFAULT_PHONON_MODEL
    if cleaned.startswith("hf://"):
        return cleaned
    alias = _MODEL_ALIASES.get(cleaned.lower())
    if alias:
        return alias
    local_candidate = Path(cleaned).expanduser()
    if local_candidate.exists():
        return str(local_candidate.resolve())
    if models_dir is not None:
        under_models_dir = models_dir / cleaned
        if under_models_dir.exists():
            return str(under_models_dir.resolve())
    if "/" in cleaned:
        return f"hf://{cleaned}"
    return cleaned


class PhononModel(TTSModel):
    """Wrapper around Gradium's `ptts` runtime (Phonon 40M / 31M)."""

    engine_id = "phonon"

    def __init__(
        self,
        *,
        model_name: str = DEFAULT_PHONON_MODEL,
        models_dir: Path | None = None,
    ) -> None:
        super().__init__(model_name=model_name, models_dir=models_dir)
        self._tts: Any = None
        self._loaded_signature: tuple[Any, ...] | None = None

    def _parse_load_params(self, config: dict[str, Any]) -> dict[str, Any]:
        model_ref = resolve_phonon_model_ref(
            str(config.get("model") or self.model_name),
            models_dir=self.models_dir,
        )
        lang = str(config.get("lang") or DEFAULT_LANG).strip()
        quant = str(config.get("quant") or DEFAULT_QUANT).strip()
        device = config.get("device")
        device_str = str(device).strip() if isinstance(device, str) and device.strip() else None
        voice = config.get("voice")
        voice_str = str(voice).strip() if isinstance(voice, str) and voice.strip() else DEFAULT_VOICE
        temperature = float(config.get("temperature", DEFAULT_TEMPERATURE))
        seed = int(config["seed"]) if config.get("seed") is not None else None
        cfg_coef = float(config["cfg_coef"]) if config.get("cfg_coef") is not None else None
        rewrites = str(config["rewrites"]) if config.get("rewrites") is not None else None
        return {
            "model_ref": model_ref,
            "lang": lang,
            "quant": quant,
            "device": device_str,
            "voice": voice_str,
            "temperature": temperature,
            "seed": seed,
            "cfg_coef": cfg_coef,
            "rewrites": rewrites,
        }

    def load_signature(self, config: dict[str, Any]) -> tuple[Any, ...]:
        params = self._parse_load_params(config)
        return (
            params["model_ref"],
            params["lang"],
            params["quant"],
            params["device"],
            params["voice"],
            params["temperature"],
            params["seed"],
            params["cfg_coef"],
            params["rewrites"],
        )

    def load(self, config: dict[str, Any]) -> None:
        params = self._parse_load_params(config)
        sig = (
            params["model_ref"],
            params["lang"],
            params["quant"],
            params["device"],
            params["voice"],
            params["temperature"],
            params["seed"],
            params["cfg_coef"],
            params["rewrites"],
        )
        if self._loaded and self._loaded_signature == sig:
            return

        try:
            import ptts  # type: ignore[import-not-found]
        except ImportError as exc:
            raise RuntimeError(
                "ptts is not installed. Install it on TTS worker nodes (`uv pip install ptts`).",
            ) from exc

        kwargs: dict[str, Any] = {
            "lang": params["lang"],
            "quant": params["quant"],
            "voice": params["voice"],
            "temperature": params["temperature"],
        }
        for key in ("device", "seed", "cfg_coef", "rewrites"):
            if params[key] is not None:
                kwargs[key] = params[key]

        logger.info(
            "Loading Phonon model=%s lang=%s quant=%s",
            params["model_ref"],
            params["lang"],
            params["quant"],
        )
        self._tts = ptts.TTS(params["model_ref"], **kwargs)
        self._loaded_signature = sig
        self._loaded = True

    def unload(self) -> None:
        if self._tts is not None:
            logger.info("Unloading Phonon model '%s'", self.model_name)
        self._tts = None
        self._loaded_signature = None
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
        if not self._loaded or self._tts is None:
            self.load(config)

        voice = config.get("voice")
        voice_str = str(voice).strip() if isinstance(voice, str) and voice.strip() else None
        synth_kwargs: dict[str, Any] = {}
        if voice_str is not None:
            synth_kwargs["voice"] = voice_str
        if config.get("temperature") is not None:
            synth_kwargs["temperature"] = float(config["temperature"])
        if config.get("seed") is not None:
            synth_kwargs["seed"] = int(config["seed"])
        if config.get("cfg_coef") is not None:
            synth_kwargs["cfg_coef"] = float(config["cfg_coef"])

        max_chunk_chars = int(config.get("max_chunk_chars", DEFAULT_MAX_CHUNK_CHARS))
        pause_ms = max(0, int(config.get("pause_ms", DEFAULT_PAUSE_MS)))
        chunks = chunk_text(text, max_chars=max(50, max_chunk_chars))
        if not chunks:
            raise ValueError("Cannot synthesize empty chapter text")

        source_rate = int(getattr(self._tts, "sample_rate", 24000))
        pcm_parts: list[bytes] = []

        for idx, chunk in enumerate(chunks):
            samples = self._tts.synth(chunk, **synth_kwargs)
            pcm_parts.append(float32_to_pcm16_bytes(samples))
            if pause_ms > 0 and idx < len(chunks) - 1:
                silence_samples = int(source_rate * (pause_ms / 1000.0))
                pcm_parts.append(b"\x00\x00" * silence_samples)

        return encode_pcm16(
            b"".join(pcm_parts),
            source_rate,
            audio_format=audio_format,
            sample_rate_hz=sample_rate_hz,
            bitrate_kbps=bitrate_kbps,
        )
