from typing import Any
from stages.regex_stage import RegexStage
from stages.stage import (
    ChapterContext,
    Stage,
    StageError,
    StageExecutionError,
    UnsupportedStageError,
)


def build_stage(step: dict[str, Any]) -> Stage:
    stage_type = str(step.get("stage_type") or "").strip().upper()
    step_order = int(step.get("step_order") or 1)
    if stage_type == "REGEX":
        return RegexStage.from_step(step)
    raise UnsupportedStageError(stage_type or "UNKNOWN", step_order=step_order)


__all__ = [
    "ChapterContext",
    "RegexStage",
    "Stage",
    "StageError",
    "StageExecutionError",
    "UnsupportedStageError",
    "build_stage",
]
