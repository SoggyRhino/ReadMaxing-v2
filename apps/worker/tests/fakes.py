from pathlib import Path
import time
from typing import Any, Sequence
from stages.models import TTSModel
from stages.models.model import encode_pcm16, float32_to_pcm16_bytes


class DummyTTSModel(TTSModel):
    engine_id = "fake"
    events: list[str] = []
    signature_keys: tuple[str, ...] = ()
    delay_s: float = 0.0
    sample_values: Sequence[float] = (0.0, 0.5, -0.5, 0.25)

    def __init__(self, *, model_name: str, models_dir: Path | None = None) -> None:
        super().__init__(model_name=model_name, models_dir=models_dir)
        self.synth_calls: list[dict[str, Any]] = []
        self.load_configs: list[dict[str, Any]] = []

    def load_signature(self, config: dict[str, Any]) -> tuple[Any, ...]:
        return tuple(config.get(key) for key in self.signature_keys)

    def load(self, config: dict[str, Any]) -> None:
        self._loaded = True
        self.load_configs.append(dict(config))
        self.events.append(f"load:{self.model_name}")

    def unload(self) -> None:
        self._loaded = False
        self.events.append(f"unload:{self.model_name}")

    def synthesize(
        self,
        text: str,
        *,
        sample_rate_hz: int | None,
        bitrate_kbps: int,
        audio_format: str,
        config: dict[str, Any],
    ) -> bytes:
        self.synth_calls.append(
            {
                "text": text,
                "sample_rate_hz": sample_rate_hz,
                "bitrate_kbps": bitrate_kbps,
                "audio_format": audio_format,
                "config": config,
            },
        )
        if self.delay_s > 0:
            time.sleep(self.delay_s)
        rate = sample_rate_hz if sample_rate_hz is not None else 24000
        pcm = float32_to_pcm16_bytes(self.sample_values)
        return encode_pcm16(
            pcm,
            rate,
            audio_format=audio_format,
            sample_rate_hz=rate,
            bitrate_kbps=bitrate_kbps,
        )
