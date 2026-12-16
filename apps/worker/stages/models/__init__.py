from pathlib import Path
from typing import Any
from stages.models.kokoro import KokoroModel
from stages.models.model import TTSModel, content_type_for_format
from stages.models.phonon import PhononModel
from stages.models.zonos3 import Zonos3MiniGpuModel, Zonos3MiniModel

MODEL_REGISTRY: dict[str, type[TTSModel]] = {
    KokoroModel.engine_id: KokoroModel,
    PhononModel.engine_id: PhononModel,
    Zonos3MiniModel.engine_id: Zonos3MiniModel,
    Zonos3MiniGpuModel.engine_id: Zonos3MiniGpuModel,
}


class ModelManager:
    """Keeps at most one TTSModel loaded in memory at a time."""

    def __init__(
        self,
        *,
        models_dir: Path | None = None,
        registry: dict[str, type[TTSModel]] | None = None,
    ) -> None:
        self.models_dir = models_dir
        self._registry = registry if registry is not None else MODEL_REGISTRY
        self._active_key: tuple[str, str] | None = None
        self._active_model: TTSModel | None = None

    def acquire(
        self,
        engine_id: str,
        model_name: str,
        *,
        config: dict[str, Any],
    ) -> TTSModel:
        normalized_engine = engine_id.strip().lower()
        model_cls = self._registry.get(normalized_engine)
        if model_cls is None:
            raise KeyError(f"Unsupported TTS engine '{engine_id}'")

        key = (normalized_engine, model_name)
        if self._active_key == key and self._active_model is not None:
            if not self._active_model.is_loaded:
                self._active_model.load(config)
            return self._active_model

        self.unload_all()
        model = model_cls(model_name=model_name, models_dir=self.models_dir)
        model.load(config)
        self._active_key = key
        self._active_model = model
        return model

    def unload_all(self) -> None:
        if self._active_model is not None:
            try:
                self._active_model.unload()
            finally:
                self._active_model = None
                self._active_key = None


__all__ = [
    "KokoroModel",
    "MODEL_REGISTRY",
    "ModelManager",
    "PhononModel",
    "TTSModel",
    "Zonos3MiniGpuModel",
    "Zonos3MiniModel",
    "content_type_for_format",
]
