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

DEFAULT_ZONOS3_MODEL = "Zyphra/ZONOS3-Mini-hf"
DEFAULT_VOICE = "Savannah"
DEFAULT_LANGUAGE = "en_us"
DEFAULT_PAUSE_MS = 200

_MODEL_ALIASES: dict[str, str] = {
    "zonos3-mini": "Zyphra/ZONOS3-Mini-hf",
    "zonos3-mini-hf": "Zyphra/ZONOS3-Mini-hf",
    "zyphra/zonos3-mini": "Zyphra/ZONOS3-Mini-hf",
}


def resolve_zonos3_model_id(model_name: str) -> str:
    cleaned = model_name.strip()
    if not cleaned:
        return DEFAULT_ZONOS3_MODEL
    return _MODEL_ALIASES.get(cleaned.lower(), cleaned)


class Zonos3MiniModel(TTSModel):
    """CPU wrapper around Zyphra/ZONOS3-Mini-hf via Hugging Face `transformers`."""

    engine_id = "zonos3"
    default_device = "cpu"

    def __init__(
        self,
        *,
        model_name: str = DEFAULT_ZONOS3_MODEL,
        models_dir: Path | None = None,
    ) -> None:
        super().__init__(model_name=model_name, models_dir=models_dir)
        self._model: Any = None
        self._device: str = self.default_device
        self._loaded_signature: tuple[Any, ...] | None = None

    def _resolve_device_and_dtype(self, torch: Any, config: dict[str, Any]) -> tuple[str, Any]:
        raw_device = config.get("device")
        if isinstance(raw_device, str) and raw_device.strip():
            device = raw_device.strip()
        else:
            device = self.default_device

        if device.startswith("cuda") and not torch.cuda.is_available():
            raise RuntimeError(
                f"CUDA GPU is not available for '{self.engine_id}' "
                "(install a CUDA-enabled PyTorch wheel matching your NVIDIA driver, or use 'zonos3' on CPU).",
            )

        raw_dtype = config.get("dtype")
        if isinstance(raw_dtype, str) and raw_dtype.strip():
            dtype_map = {
                "float32": torch.float32,
                "fp32": torch.float32,
                "bfloat16": torch.bfloat16,
                "bf16": torch.bfloat16,
                "float16": torch.float16,
                "fp16": torch.float16,
            }
            dtype = dtype_map.get(raw_dtype.strip().lower())
            if dtype is None:
                raise ValueError(f"Unsupported ZONOS3 dtype '{raw_dtype}'")
            return device, dtype

        if device.startswith("cuda"):
            bf16_fn = getattr(torch.cuda, "is_bf16_supported", None)
            bf16_ok = False
            if callable(bf16_fn):
                try:
                    bf16_ok = bool(bf16_fn(including_emulation=False))
                except TypeError:
                    bf16_ok = bool(bf16_fn())
            return device, (torch.bfloat16 if bf16_ok else torch.float16)

        return device, torch.float32

    def _resolve_model_ref(self, config: dict[str, Any]) -> str:
        model_id = resolve_zonos3_model_id(str(config.get("model") or self.model_name))
        local_candidate = self.models_dir / model_id
        if local_candidate.exists():
            return str(local_candidate.resolve())
        return model_id

    def load_signature(self, config: dict[str, Any]) -> tuple[Any, ...]:
        model_ref = self._resolve_model_ref(config)
        raw_device = config.get("device")
        device = raw_device.strip() if isinstance(raw_device, str) and raw_device.strip() else self.default_device
        raw_dtype = config.get("dtype")
        dtype = raw_dtype.strip().lower() if isinstance(raw_dtype, str) and raw_dtype.strip() else "auto"
        return (model_ref, device, dtype)

    def load(self, config: dict[str, Any]) -> None:
        model_id = self._resolve_model_ref(config)

        try:
            import torch  # type: ignore[import-not-found]
            from transformers import AutoModel  # type: ignore[import-not-found]
        except ImportError as exc:
            raise RuntimeError(
                "torch and transformers are required for ZONOS3-Mini "
                "(`uv pip install torch transformers safetensors huggingface-hub`).",
            ) from exc

        device, dtype = self._resolve_device_and_dtype(torch, config)

        sig = self.load_signature(config)
        if self._loaded and self._loaded_signature == sig:
            return

        logger.info(
            "Loading %s model=%s device=%s dtype=%s",
            self.engine_id,
            model_id,
            device,
            dtype,
        )
        load_kwargs: dict[str, Any] = {
            "trust_remote_code": True,
            "cache_dir": str(self.models_dir),
        }
        if dtype is not None:
            load_kwargs["dtype"] = dtype
        model = AutoModel.from_pretrained(model_id, **load_kwargs)
        model = model.to(device)
        model.eval()
        self._model = model
        self._device = device
        self._loaded_signature = sig
        self._loaded = True

    def unload(self) -> None:
        if self._model is not None:
            logger.info("Unloading %s model '%s'", self.engine_id, self.model_name)
        self._model = None
        self._loaded_signature = None
        self._loaded = False
        try:
            import torch  # type: ignore[import-not-found]

            if torch.cuda.is_available():
                torch.cuda.empty_cache()
        except Exception:
            pass

    def synthesize(
        self,
        text: str,
        *,
        sample_rate_hz: int | None,
        bitrate_kbps: int,
        audio_format: str,
        config: dict[str, Any],
    ) -> bytes:
        if not self._loaded or self._model is None:
            self.load(config)

        voice = str(config.get("voice") or DEFAULT_VOICE).strip()
        language = str(config.get("language") or DEFAULT_LANGUAGE).strip()

        gen_kwargs: dict[str, Any] = {
            "voice": voice,
            "language": language,
        }
        if config.get("seed") is not None:
            gen_kwargs["seed"] = int(config["seed"])
        if config.get("speaker_mode") is not None:
            gen_kwargs["speaker_mode"] = str(config["speaker_mode"])
        if config.get("speaker_cfg_scale") is not None:
            gen_kwargs["speaker_cfg_scale"] = float(config["speaker_cfg_scale"])

        max_chunk_chars = int(config.get("max_chunk_chars", DEFAULT_MAX_CHUNK_CHARS))
        pause_ms = max(0, int(config.get("pause_ms", DEFAULT_PAUSE_MS)))
        chunks = chunk_text(text, max_chars=max(50, max_chunk_chars))
        if not chunks:
            raise ValueError("Cannot synthesize empty chapter text")

        pcm_parts: list[bytes] = []
        source_rate: int | None = None

        torch_mod: Any = None
        try:
            import torch  # type: ignore[import-not-found]

            torch_mod = torch
        except ImportError:
            pass

        for idx, chunk in enumerate(chunks):
            if torch_mod is not None:
                with torch_mod.inference_mode():
                    out = self._model.generate(chunk, **gen_kwargs)
            else:
                out = self._model.generate(chunk, **gen_kwargs)
            waveform = out.waveform
            if hasattr(waveform, "detach"):
                waveform = waveform.detach().cpu().float().numpy()
            chunk_rate = int(getattr(out, "sampling_rate", 44100))
            if source_rate is None:
                source_rate = chunk_rate
            pcm_parts.append(float32_to_pcm16_bytes(waveform))
            if pause_ms > 0 and idx < len(chunks) - 1:
                silence_samples = int(source_rate * (pause_ms / 1000.0))
                pcm_parts.append(b"\x00\x00" * silence_samples)

        assert source_rate is not None
        return encode_pcm16(
            b"".join(pcm_parts),
            source_rate,
            audio_format=audio_format,
            sample_rate_hz=sample_rate_hz,
            bitrate_kbps=bitrate_kbps,
        )


class Zonos3MiniGpuModel(Zonos3MiniModel):
    """CUDA GPU wrapper around Zyphra/ZONOS3-Mini-hf."""

    engine_id = "zonos3-gpu"
    default_device = "cuda"
