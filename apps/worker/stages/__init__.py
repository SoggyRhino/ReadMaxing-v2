from typing import Any
from stages.ai_stage import AIStage
from stages.models import ModelManager
from stages.regex_stage import RegexStage
from stages.stage import (
    AudioArtifact,
    ChapterContext,
    Stage,
    StageError,
    StageRuntime,
    UnsupportedStageError,
)
from stages.tts_stage import TTSStage


def build_stage(step: dict[str, Any]) -> Stage:
    stage_type = str(step.get("stage_type") or "").strip().upper()
    step_order = int(step.get("step_order") or 1)
    if stage_type == "REGEX":
        return RegexStage.from_step(step)
    if stage_type == "AI":
        return AIStage.from_step(step)
    if stage_type == "TTS":
        return TTSStage.from_step(step)
    raise UnsupportedStageError(stage_type or "UNKNOWN", step_order=step_order)


__all__ = [
    "AIStage",
    "AudioArtifact",
    "ChapterContext",
    "ModelManager",
    "RegexStage",
    "Stage",
    "StageError",
    "StageRuntime",
    "TTSStage",
    "UnsupportedStageError",
    "build_stage",
]
