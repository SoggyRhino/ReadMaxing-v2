import hashlib
import logging
from typing import Any
from stages.models import content_type_for_format
from stages.stage import (
    AudioArtifact,
    ChapterContext,
    Stage,
    StageError,
    StageRuntime,
)

logger = logging.getLogger(__name__)


class TTSStage(Stage):
    def __init__(
        self,
        *,
        stage_id: str,
        name: str,
        step_order: int,
        engine_id: str,
        model_name: str,
        sample_rate_hz: int,
        bitrate_kbps: int,
        audio_format: str,
        config: dict[str, Any],
    ) -> None:
        super().__init__(
            stage_type="TTS",
            stage_id=stage_id,
            name=name,
            step_order=step_order,
        )
        self.engine_id = engine_id
        self.model_name = model_name
        self.sample_rate_hz = sample_rate_hz
        self.bitrate_kbps = bitrate_kbps
        self.audio_format = audio_format
        self.config = config

    @classmethod
    def from_step(cls, step: dict[str, Any]) -> "TTSStage":
        config = step.get("config") if isinstance(step.get("config"), dict) else {}
        engine_config = config.get("config") if isinstance(config.get("config"), dict) else {}
        return cls(
            stage_id=str(step.get("stage_id") or ""),
            name=str(step.get("stage_name") or "(unnamed)"),
            step_order=int(step.get("step_order") or 1),
            engine_id=str(config.get("engine_id") or "").strip().lower(),
            model_name=str(config.get("model_name") or "").strip(),
            sample_rate_hz=int(config.get("sample_rate_hz") or 24000),
            bitrate_kbps=int(config.get("bitrate_kbps") or 32),
            audio_format=str(config.get("audio_format") or "opus").strip().lower(),
            config=engine_config,
        )

    def run(self, ctx: ChapterContext, runtime: StageRuntime | None = None) -> ChapterContext:
        if not ctx.text.strip():
            raise StageError(
                f"TTS stage '{self.name}' received empty chapter text",
                stage_type="TTS",
                step_order=self.step_order,
                retryable=False,
            )

        model_manager = runtime.model_manager if runtime is not None else None
        if model_manager is None:
            raise StageError(
                "TTS stage requires a ModelManager in StageRuntime",
                stage_type="TTS",
                step_order=self.step_order,
                retryable=False,
            )

        try:
            model = model_manager.acquire(
                self.engine_id,
                self.model_name,
                config=self.config,
            )
        except KeyError as exc:
            raise StageError(
                f"TTS engine '{self.engine_id}' is not supported by this worker",
                stage_type="TTS",
                step_order=self.step_order,
                retryable=True,
            ) from exc
        except ValueError as exc:
            raise StageError(
                f"Invalid TTS config for stage '{self.name}': {exc}",
                stage_type="TTS",
                step_order=self.step_order,
                retryable=False,
            ) from exc
        except (FileNotFoundError, RuntimeError) as exc:
            raise StageError(
                f"TTS engine '{self.engine_id}' unavailable on this node: {exc}",
                stage_type="TTS",
                step_order=self.step_order,
                retryable=True,
            ) from exc

        try:
            audio_bytes = model.synthesize(
                ctx.text,
                sample_rate_hz=self.sample_rate_hz,
                bitrate_kbps=self.bitrate_kbps,
                audio_format=self.audio_format,
                config=self.config,
            )
        except ValueError as exc:
            raise StageError(
                f"Invalid TTS config for stage '{self.name}': {exc}",
                stage_type="TTS",
                step_order=self.step_order,
                retryable=False,
            ) from exc
        except Exception as exc:
            raise StageError(
                f"TTS synthesis failed for stage '{self.name}': {exc}",
                stage_type="TTS",
                step_order=self.step_order,
                retryable=True,
            ) from exc

        if not audio_bytes:
            raise StageError(
                f"TTS stage '{self.name}' produced empty audio output",
                stage_type="TTS",
                step_order=self.step_order,
                retryable=True,
            )

        sha256_hex = hashlib.sha256(audio_bytes).hexdigest()
        ctx.audio = AudioArtifact(
            data=audio_bytes,
            audio_format=self.audio_format,
            content_type=content_type_for_format(self.audio_format),
            sha256_hex=sha256_hex,
            tts_stage_id=self.stage_id,
        )
        logger.info(
            "TTS stage '%s' (%s/%s) synthesized chapter=%d (%d bytes, format=%s)",
            self.name,
            self.engine_id,
            self.model_name,
            ctx.chapter_number,
            len(audio_bytes),
            self.audio_format,
        )
        return ctx
