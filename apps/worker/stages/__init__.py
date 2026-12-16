from typing import Any
from client import WorkerClient
from stages.ai_stage import AIStage
from stages.regex_stage import RegexStage
from stages.stage import (
    ChapterContext,
    Stage,
    StageError,
    StageExecutionError,
    UnsupportedStageError,
)


def build_stage(
    step: dict[str, Any],
    *,
    client: WorkerClient | None = None,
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
    raise UnsupportedStageError(stage_type or "UNKNOWN", step_order=step_order)


__all__ = [
    "AIStage",
    "ChapterContext",
    "RegexStage",
    "Stage",
    "StageError",
    "StageExecutionError",
    "UnsupportedStageError",
    "build_stage",
]
