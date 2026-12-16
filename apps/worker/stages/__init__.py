from typing import Any
from client import WorkerClient
from stages.ai_stage import AIStage
from stages.models import ModelManager
from stages.regex_stage import RegexStage
from stages.stage import (
    AudioArtifact,
    ChapterContext,
    Stage,
    StageError,
    StageExecutionError,
    UnsupportedStageError,
)
from stages.tts_stage import TTSStage


def build_stage(
    step: dict[str, Any],
    *,
    client: WorkerClient | None = None,
    model_manager: ModelManager | None = None,
) -> Stage:
    stage_type = str(step.get("stage_type") or "").strip().upper()
    step_order = int(step.get("step_order") or 1)
    if stage_type == "REGEX":
        return RegexStage.from_step(step)
    if stage_type == "AI":
        if client is None:
            raise StageExecutionError(
                "AI stage requires a WorkerClient instance",
                stage_type="AI",
                step_order=step_order,
                retryable=False,
            )
        return AIStage.from_step(step, client=client)
    if stage_type == "TTS":
        manager = model_manager if model_manager is not None else ModelManager()
        return TTSStage.from_step(step, model_manager=manager)
    raise UnsupportedStageError(stage_type or "UNKNOWN", step_order=step_order)


__all__ = [
    "AIStage",
    "AudioArtifact",
    "ChapterContext",
    "ModelManager",
    "RegexStage",
    "Stage",
    "StageError",
    "StageExecutionError",
    "TTSStage",
    "UnsupportedStageError",
    "build_stage",
]
