from pathlib import Path
import threading
from typing import Any
from stages.models.kokoro import KokoroModel
from stages.models.model import TTSModel, content_type_for_format
from stages.models.phonon import PhononModel
from stages.models.zonos3 import Zonos3MiniModel

MODEL_REGISTRY: dict[str, type[TTSModel]] = {
    KokoroModel.engine_id: KokoroModel,
    PhononModel.engine_id: PhononModel,
    Zonos3MiniModel.engine_id: Zonos3MiniModel,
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
        self._lock = threading.Lock()
        self._active_key: tuple[str, str, tuple[Any, ...]] | None = None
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

        with self._lock:
            if (
                self._active_key is not None
                and self._active_model is not None
                and self._active_key[0] == normalized_engine
                and self._active_key[1] == model_name
            ):
                sig = self._active_model.load_signature(config)
                if self._active_key[2] == sig:
                    if not self._active_model.is_loaded:
                        self._active_model.load(config)
                    return self._active_model

            self._unload_locked()
            model = model_cls(model_name=model_name, models_dir=self.models_dir)
            sig = model.load_signature(config)
            model.load(config)
            self._active_key = (normalized_engine, model_name, sig)
            self._active_model = model
            return model

    def _unload_locked(self) -> None:
        if self._active_model is not None:
            try:
                self._active_model.unload()
            finally:
                self._active_model = None
                self._active_key = None

    def unload_all(self) -> None:
        with self._lock:
            self._unload_locked()

    def loaded_models(self) -> list[str]:
        with self._lock:
            if (
                self._active_key is not None
                and self._active_model is not None
                and self._active_model.is_loaded
            ):
                return [f"{self._active_key[0]}:{self._active_key[1]}"]
            return []


__all__ = [
    "KokoroModel",
    "MODEL_REGISTRY",
    "ModelManager",
    "PhononModel",
    "TTSModel",
    "Zonos3MiniModel",
    "content_type_for_format",
]
