import logging
from pathlib import Path
from typing import Any
from stages.models.model import TTSModel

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
    if models_dir is not None:
        models_root = models_dir.resolve()
        if local_candidate.is_absolute():
            resolved = local_candidate.resolve()
            if not resolved.is_relative_to(models_root):
                raise ValueError(
                    f"Phonon model path '{cleaned}' escapes models directory {models_root}",
                )
            if resolved.exists():
                return str(resolved)
        under_models_dir = (models_root / cleaned).resolve()
        if not under_models_dir.is_relative_to(models_root):
            raise ValueError(
                f"Phonon model path '{cleaned}' escapes models directory {models_root}",
            )
        if under_models_dir.exists():
            return str(under_models_dir)
    elif local_candidate.exists():
        return str(local_candidate.resolve())
    if "/" in cleaned:
        return f"hf://{cleaned}"
    return cleaned


def _parse_float(raw: Any, label: str) -> float:
    try:
        return float(raw)
    except (TypeError, ValueError) as exc:
        raise ValueError(f"Invalid Phonon {label} '{raw}'") from exc


def _parse_int(raw: Any, label: str) -> int:
    try:
        return int(raw)
    except (TypeError, ValueError) as exc:
        raise ValueError(f"Invalid Phonon {label} '{raw}'") from exc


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
        temperature = _parse_float(config.get("temperature", DEFAULT_TEMPERATURE), "temperature")
        seed = _parse_int(config["seed"], "seed") if config.get("seed") is not None else None
        cfg_coef = _parse_float(config["cfg_coef"], "cfg_coef") if config.get("cfg_coef") is not None else None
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

    def _prepare_synthesis(self, config: dict[str, Any]) -> dict[str, Any]:
        voice = config.get("voice")
        voice_str = str(voice).strip() if isinstance(voice, str) and voice.strip() else None
        synth_kwargs: dict[str, Any] = {}
        if voice_str is not None:
            synth_kwargs["voice"] = voice_str
        if config.get("temperature") is not None:
            synth_kwargs["temperature"] = _parse_float(config["temperature"], "temperature")
        if config.get("seed") is not None:
            synth_kwargs["seed"] = _parse_int(config["seed"], "seed")
        if config.get("cfg_coef") is not None:
            synth_kwargs["cfg_coef"] = _parse_float(config["cfg_coef"], "cfg_coef")
        return synth_kwargs

    def _synthesize_chunk(self, text: str, state: Any) -> tuple[Any, int]:
        samples = self._tts.synth(text, **state)
        return samples, int(getattr(self._tts, "sample_rate", 24000))
